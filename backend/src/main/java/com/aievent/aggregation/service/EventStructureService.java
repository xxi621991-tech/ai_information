// 将单篇文章的有效提取结果汇总到事件。
// 每个字段仍保留原文位置和文章来源。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.dto.ExtractionDtos;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

@Service
public class EventStructureService {
    private final ArticleExtractionRepository records;private final ArticleRepository articles;private final ExtractionSnapshotService snapshots;private final ExtractionValidator validator;private final ObjectMapper mapper;
    public EventStructureService(ArticleExtractionRepository records,ArticleRepository articles,ExtractionSnapshotService snapshots,ExtractionValidator validator,ObjectMapper mapper){this.records=records;this.articles=articles;this.snapshots=snapshots;this.validator=validator;this.mapper=mapper;}
    @Transactional(readOnly=true)
    public Structure summarize(List<Article> members){Map<Long,ArticleExtraction> stored=new HashMap<>();records.findAllById(members.stream().map(Article::getId).toList()).forEach(r->stored.put(r.getArticleId(),r));return summarize(members,stored);}
    /** One article/result fetch for the complete event search, rather than a database query per event. */
    @Transactional(readOnly=true)
    public Map<Long,Structure> searchIndex(){
        Map<Long,ArticleExtraction> stored=new HashMap<>();records.findAll().forEach(r->stored.put(r.getArticleId(),r));
        if(stored.isEmpty())return Map.of();Map<Long,List<Article>> groups=new HashMap<>();
        articles.findAllById(stored.keySet()).forEach(a->groups.computeIfAbsent(a.getEvent().getId(),id->new ArrayList<>()).add(a));
        Map<Long,Structure> result=new HashMap<>();groups.forEach((id,members)->result.put(id,summarize(members,stored)));return result;
    }
    // 从当前事件的全部报道汇总结构化信息。
    // 过期、缺失或提取失败的记录有各自的处理结果。
    private Structure summarize(List<Article> members,Map<Long,ArticleExtraction> stored){
        List<ArticleStructure> perArticle=new ArrayList<>();int fresh=0,pending=0,stale=0,failed=0;boolean truncated=false;
        for(Article article:members){
            ArticleExtraction row=stored.get(article.getId());String state;Result value=null;Document document=snapshots.document(article);
            if(row==null){state="PENDING";pending++;}
            else if(!ExtractionSnapshotService.current(row,document)){state="STALE";stale++;}
            else try{
                value=mapper.readValue(row.getResultJson(),Result.class);validator.validate(new Request(1,ExtractionDtos.VERSION,ExtractionDtos.METHOD,ExtractionDtos.OFFSET,List.of(document)),new Response(1,ExtractionDtos.VERSION,ExtractionDtos.METHOD,ExtractionDtos.OFFSET,List.of(value)));
                state=value.status();fresh++;truncated|=value.truncated();
            }catch(Exception ex){state="FAILED";failed++;value=null;}
            List<String> warnings=new ArrayList<>();
            if(value!=null){warnings.addAll(value.warnings());if(!"full".equals(article.getContentStatus()))warnings.add("当前来源仅有摘要，字段可能不完整");if(value.truncated())warnings.add("正文只处理前12000个Unicode字符");}
            perArticle.add(new ArticleStructure(article.getId(),article.getTitle(),article.getSourceName(),article.getUrl(),state,row==null?null:row.getExtractedAt(),value!=null&&value.truncated(),
                fields(article,value==null?List.of():value.organizations()),fields(article,value==null?List.of():value.products()),fields(article,value==null?List.of():value.eventTypes()),
                fields(article,value==null?List.of():value.eventTimes()),fields(article,value==null?List.of():value.keyFacts()),List.copyOf(new LinkedHashSet<>(warnings))));
        }
        List<Field> organizations=aggregate(perArticle,ArticleStructure::organizations,false),products=aggregate(perArticle,ArticleStructure::products,false),types=aggregate(perArticle,ArticleStructure::eventTypes,true),times=aggregate(perArticle,ArticleStructure::eventTimes,false),facts=aggregate(perArticle,ArticleStructure::keyFacts,false);
        boolean empty=organizations.isEmpty()&&products.isEmpty()&&types.isEmpty()&&times.isEmpty()&&facts.isEmpty();
        String state=members.isEmpty()?"EMPTY":fresh==members.size()?(empty?"EMPTY":"READY"):fresh>0?"PARTIAL":stale>0?"STALE":failed>0?"FAILED":"PENDING";
        List<String> warnings=new ArrayList<>();if(pending>0)warnings.add("部分来源尚未提取结构化信息");if(stale>0)warnings.add("部分来源正文或提取版本已变化，旧字段已隐藏");if(failed>0)warnings.add("部分来源提取结果不可读取，相关字段已隐藏");if(truncated)warnings.add("部分长文仅处理前12000个Unicode字符");
        return new Structure(state,ExtractionDtos.METHOD,ExtractionDtos.VERSION,ExtractionDtos.OFFSET,members.size(),fresh,pending,stale,failed,truncated,organizations,products,types,times,facts,warnings,perArticle);
    }
    private static List<Field> fields(Article article,List<Claim> claims){return claims.stream().map(c->new Field(c.value(),c.normalizedValue(),c.attributes(),c.modality(),List.of(new SourceEvidence(article.getId(),article.getTitle(),article.getSourceName(),article.getUrl(),c.evidence().field(),c.evidence().start(),c.evidence().end(),c.evidence().quote(),c.modality())))).toList();}
    // 归并可合在一起的字段时收集每个来源的证据，同时保留原文表达和不同的语气。
    private static List<Field> aggregate(List<ArticleStructure> results,Function<ArticleStructure,List<Field>> accessor,boolean affirmative){
        Map<String,Field> grouped=new LinkedHashMap<>();
        for(ArticleStructure article:results)for(Field field:accessor.apply(article)){
            if(affirmative&&!Set.of("REPORTED","PLANNED").contains(field.modality()))continue;
            // Raw mention is part of the key: every grouped evidence must still contain the displayed value.
            String key=field.value()+"|"+Objects.toString(field.normalizedValue(),"")+"|"+field.modality()+"|"+field.attributes();
            Field old=grouped.get(key);
            if(old==null)grouped.put(key,field);else{
                List<SourceEvidence> evidence=new ArrayList<>(old.evidence());for(SourceEvidence item:field.evidence())if(!evidence.contains(item))evidence.add(item);
                grouped.put(key,new Field(old.value(),old.normalizedValue(),old.attributes(),old.modality(),List.copyOf(evidence)));
            }
        }
        return List.copyOf(grouped.values());
    }
    public static boolean contains(Structure structure,String kind,String query){
        if(query==null||query.isBlank())return true;if(structure==null)return false;
        List<Field> fields=switch(kind){case "organizations"->structure.organizations();case "products"->structure.products();case "eventTypes"->structure.eventTypes();default->List.of();};
        String lower=query.strip().toLowerCase(Locale.ROOT);return fields.stream().anyMatch(f->(f.value()+" "+Objects.toString(f.normalizedValue(),"")).toLowerCase(Locale.ROOT).contains(lower));
    }
    public static String searchText(Structure structure){if(structure==null)return "";StringBuilder text=new StringBuilder();
        for(List<Field> group:List.of(structure.organizations(),structure.products(),structure.eventTypes(),structure.eventTimes(),structure.keyFacts()))for(Field f:group){text.append(' ').append(f.value()).append(' ').append(Objects.toString(f.normalizedValue(),""));if(f.attributes()!=null)for(String attribute:Arrays.asList(f.attributes().family(),f.attributes().version(),f.attributes().variant()))if(attribute!=null&&!attribute.isBlank())text.append(' ').append(attribute);}
        return text.toString();}
}

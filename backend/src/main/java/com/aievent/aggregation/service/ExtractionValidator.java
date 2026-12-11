// 检查 Python 返回的字段、日期、版本和证据位置。
// 每段原句必须能回到输入文本核对。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.dto.ExtractionDtos;
import org.springframework.stereotype.Component;
import java.time.*;
import java.time.format.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

@Component
public class ExtractionValidator {
    private static final Set<String> MODALITIES=Set.of("REPORTED","PLANNED","NEGATED","UNCERTAIN","COMPARISON");
    private static final Map<String,String> TYPE_CUES=Map.ofEntries(
        Map.entry("MODEL_RELEASE","发布|推出|上线|亮相|release|launch|introduc|unveil"),Map.entry("OPEN_SOURCE","开源|开放.{0,10}(?:权重|代码|源码)|open.source|open.weight|released? .{0,15}weights"),
        Map.entry("PAPER","论文|研究|技术报告|paper|research|technical report|study|preprint|arxiv"),Map.entry("PARTNERSHIP","合作|协议|partnership|partner|agreement"),
        Map.entry("FUNDING","融资|募资|funding|financing|rais|investment"),Map.entry("ACQUISITION","收购|并购|acquir|acquisition"),
        Map.entry("PRICING","价格|定价|降价|涨价|费用|收费|pricing|price|cost"),Map.entry("SECURITY","安全|漏洞|泄露|security|vulnerab|breach|leak"),
        Map.entry("CONFERENCE","大会|峰会|研讨会|会议|conference|summit|workshop|event"),Map.entry("OTHER","宣布|发布|推出|举行|announce|release|launch|event"));
    private static final Pattern DATE_ACTION=Pattern.compile("发布|推出|上线|开源|举办|举行|召开|融资|募资|收购|达成合作|宣布合作|价格.{0,6}(?:调整|下调|上调)|降价|涨价|release|launch|introduc|open[- ]sourc|held|hold|host|tak(?:e|es|ing) place|funding|rais|acqui|partner|pricing",Pattern.CASE_INSENSITIVE);
    private static final Map<String,String> ORGANIZATIONS=organizations();
    private static Map<String,String> organizations(){
        Map<String,String> m=new HashMap<>();
        String[][] aliases={{"OpenAI","OpenAI"},{"Anthropic","Anthropic"},{"Google","Google","谷歌"},{"Google DeepMind","Google DeepMind","DeepMind","谷歌DeepMind"},
            {"Microsoft","Microsoft","微软"},{"Meta","Meta"},{"NVIDIA","NVIDIA","英伟达"},{"Alibaba","Alibaba","阿里巴巴"},{"Alibaba Cloud","Alibaba Cloud","阿里云"},
            {"Baidu","Baidu","百度"},{"Tencent","Tencent","腾讯"},{"ByteDance","ByteDance","字节跳动"},{"DeepSeek","DeepSeek","深度求索"},{"Hugging Face","Hugging Face"},
            {"Apple","Apple","苹果公司"},{"Amazon","Amazon","亚马逊"},{"Amazon Web Services","Amazon Web Services","AWS","亚马逊云科技"},{"Stability AI","Stability AI"},{"Mistral AI","Mistral AI"}};
        for(String[] row:aliases)for(int i=1;i<row.length;i++)m.put(nfkc(row[i]).toLowerCase(Locale.ROOT),row[0]);return Map.copyOf(m);
    }
    // 先检查输出协议和文章编号覆盖，再对每条字段核对它是否确实来自这一篇原文。
    public void validate(Request request,Response response) {
        if(response==null||response.schemaVersion()!=1||!ExtractionDtos.VERSION.equals(response.extractorVersion())||!ExtractionDtos.METHOD.equals(response.method())||!ExtractionDtos.OFFSET.equals(response.offsetUnit()))bad("结构化协议或版本不匹配");
        if(response.results()==null||response.results().size()!=request.documents().size())bad("结构化结果未完整覆盖输入文章");
        Map<Long,Document> docs=new HashMap<>();request.documents().forEach(d->docs.put(d.articleId(),d));Set<Long> seen=new HashSet<>();
        for(Result result:response.results()){
            if(result==null||result.articleId()==null||!seen.add(result.articleId())||!docs.containsKey(result.articleId()))bad("结果含重复或未知文章ID");
            Document doc=docs.get(result.articleId());
            if(!doc.inputHash().equals(result.inputHash())||!result.inputHash().matches("[a-f0-9]{64}"))bad("结果输入哈希不匹配");
            if(!Set.of("EXTRACTED","EMPTY").contains(result.status()==null?"":result.status())||result.truncated()!=doc.truncated())bad("结果状态或截断标记无效");
            checkList(doc,result.organizations(),20,"organizations");checkList(doc,result.products(),30,"products");checkList(doc,result.eventTypes(),10,"eventTypes");
            checkList(doc,result.eventTimes(),10,"eventTimes");checkList(doc,result.keyFacts(),5,"keyFacts");
            int claims=result.organizations().size()+result.products().size()+result.eventTypes().size()+result.eventTimes().size()+result.keyFacts().size();
            if((claims==0)!= "EMPTY".equals(result.status()))bad("EMPTY状态与实际字段不符");
            if(result.warnings()==null||result.warnings().size()>20)bad("警告字段超限");
            for(String warning:result.warnings())limited(warning,300,"警告");
        }
    }
    // 通过起止位置取回原句，比对证据文本，并对日期、产品和机构等字段按各自规则检查。
    private void checkList(Document document,List<Claim> claims,int max,String kind){
        if(claims==null||claims.size()>max)bad("结构化字段数量超限: "+kind);
        for(Claim claim:claims){
            if(claim==null||!MODALITIES.contains(claim.modality()==null?"":claim.modality()))bad("结构化模态不合法");
            limited(claim.value(),600,"字段值");if(claim.normalizedValue()!=null)limited(claim.normalizedValue(),200,"规范值");
            Evidence e=claim.evidence();if(e==null||e.start()==null||e.end()==null)bad("缺少原文证据");
            String original=switch(e.field()==null?"":e.field()){case "title"->document.title();case "summary"->document.summary();case "content"->document.content();default->throw new IllegalArgumentException("证据字段不合法");};
            limited(e.quote(),600,"证据原句");int length=original.codePointCount(0,original.length());
            if(e.start()<0||e.end()<=e.start()||e.end()>length)bad("证据Unicode位置越界");
            String actual=original.substring(original.offsetByCodePoints(0,e.start()),original.offsetByCodePoints(0,e.end()));
            if(!actual.equals(e.quote()))bad("证据与原文位置不匹配");
            if(!"eventTypes".equals(kind)&&!e.quote().contains(claim.value()))bad("字段值未出现在证据中");
            if(!"products".equals(kind)&&claim.attributes()!=null)bad("非产品字段不能包含产品属性");
            switch(kind){
                case "organizations"->{String expected=ORGANIZATIONS.get(nfkc(claim.value()).toLowerCase(Locale.ROOT));if(expected==null||!expected.equals(claim.normalizedValue()))bad("机构别名规范化无依据");}
                case "products"->{
                    if(claim.normalizedValue()!=null||claim.attributes()==null)bad("产品规范值或属性无效");Attributes a=claim.attributes();
                    if(a.family()!=null){limited(a.family(),100,"产品家族");if(!letters(claim.value()).contains(letters(a.family())))bad("产品家族不属于当前提及");}
                    if(a.variant()!=null){limited(a.variant(),60,"产品变体");if(!nfkc(claim.value()).toLowerCase(Locale.ROOT).contains(nfkc(a.variant()).toLowerCase(Locale.ROOT)))bad("产品变体不属于当前提及");}
                    if(a.version()!=null){limited(a.version(),60,"产品版本");Matcher token=Pattern.compile("(?i)[rv]?\\d+(?:\\.\\d+)*(?:[a-z])?").matcher(nfkc(claim.value()));boolean match=false;String v=a.version().toLowerCase(Locale.ROOT).replaceFirst("^v(?=\\d)","");while(token.find())if(token.group().toLowerCase(Locale.ROOT).replaceFirst("^v(?=\\d)","").equals(v))match=true;if(!match)bad("产品版本不能从其它产品借用");}
                }
                case "eventTypes"->{if(claim.normalizedValue()!=null||!TYPE_CUES.containsKey(claim.value())||!Pattern.compile(TYPE_CUES.get(claim.value()),Pattern.CASE_INSENSITIVE).matcher(e.quote()).find())bad("事件类型缺少对应原句依据");}
                case "eventTimes"->{LocalDate date=parseDate(claim.value());if(date==null||!date.toString().equals(claim.normalizedValue()))bad("事件日期缺少年月日或与原文不符");boolean action=DATE_ACTION.matcher(e.quote()).find();if(!action)bad("事件日期缺少同句事件依据");}
                case "keyFacts"->{if(claim.normalizedValue()!=null||!claim.value().equals(e.quote()))bad("关键事实只能保留原句");}
                default->bad("未知结构化字段");
            }
        }
    }
    private static LocalDate parseDate(String value){
        String raw=nfkc(value).strip();Matcher date=Pattern.compile("^(\\d{4})(?:年|[-/])(\\d{1,2})(?:月|[-/])(\\d{1,2})日?$").matcher(raw.replaceAll("\\s+",""));
        try{if(date.matches())return LocalDate.of(Integer.parseInt(date.group(1)),Integer.parseInt(date.group(2)),Integer.parseInt(date.group(3)));}
        catch(DateTimeException ex){return null;}
        String clean=raw.replaceAll("(?i)(\\d)(st|nd|rd|th)","$1");
        for(String pattern:List.of("MMMM d, uuuu","MMMM d uuuu","d MMMM uuuu","MMM d, uuuu","d MMM uuuu"))try{return LocalDate.parse(clean,new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT));}catch(DateTimeException ignored){}
        return null;
    }
    private static String nfkc(String value){return Normalizer.normalize(value,Normalizer.Form.NFKC);}
    private static String letters(String value){return nfkc(value).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");}
    private static void limited(String value,int limit,String label){if(value==null||value.isBlank()||value.codePointCount(0,value.length())>limit)bad(label+"为空或超限");}
    private static void bad(String message){throw new IllegalArgumentException(message);}
}

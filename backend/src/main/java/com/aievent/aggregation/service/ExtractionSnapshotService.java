// 把当前文章整理成提取器输入并计算指纹。
// 指纹用于识别重跑时哪些文章需要重新处理。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.dto.ExtractionDtos;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.ArticleRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ExtractionSnapshotService {
    public static final int MAX_ARTICLES=500, CONTENT_CODE_POINTS=12000, BATCH_SIZE=50;
    public record Snapshot(Long eventId,List<Document> documents,String hash) {}
    private final ArticleRepository articles;
    private final EventCanonicalService canonical;
    private final ObjectMapper mapper;
    public ExtractionSnapshotService(ArticleRepository articles,EventCanonicalService canonical,ObjectMapper mapper){this.articles=articles;this.canonical=canonical;this.mapper=mapper;}
    @Transactional(readOnly=true)
    public Snapshot capture(Long requestedEventId) {
        Long eventId=requestedEventId==null?null:canonical.resolve(requestedEventId).getId();
        if(eventId==null && articles.count()>MAX_ARTICLES)throw new IllegalArgumentException("结构化提取每轮最多500篇，未截断或写入部分结果");
        List<Article> rows=(eventId==null?articles.findAll():articles.findAllByEventIdOrderByCollectedAtAsc(eventId)).stream().sorted(Comparator.comparing(Article::getId)).toList();
        if(rows.size()>MAX_ARTICLES)throw new IllegalArgumentException("该事件超过500篇文章，未截断或写入部分结果");
        List<Document> documents=rows.stream().map(this::document).toList();
        try {return new Snapshot(eventId,documents,SemanticSnapshotService.sha256(mapper.writeValueAsString(documents.stream().map(d->List.of(d.articleId(),d.inputHash())).toList())));}
        catch(Exception ex){throw new IllegalStateException("结构化快照编码失败",ex);}
    }
    // 把文章的标题、摘要、可用正文和内容状态整理成提取器需要的一条输入。
    public Document document(Article a){
        String content=text(a.getContent());boolean truncated=content.codePointCount(0,content.length())>CONTENT_CODE_POINTS;
        if(truncated)content=content.substring(0,content.offsetByCodePoints(0,CONTENT_CODE_POINTS));
        return new Document(a.getId(),inputHash(a),text(a.getTitle()),text(a.getSummary()),content,text(a.getContentStatus()),truncated);
    }
    public static String inputHash(Article a) {
        StringBuilder framed=new StringBuilder("rules-v1:raw-fields-v1:content-cp12000|");
        for(String value:Arrays.asList(a.getTitle(),a.getSummary(),a.getContent(),a.getContentStatus())) {
            String raw=text(value);framed.append(raw.length()).append(':').append(raw);
        }
        return SemanticSnapshotService.sha256(framed.toString());
    }
    // 只有输入指纹和提取版本仍对应当前正文时，旧结构化结果才可继续使用。
    public static boolean current(ArticleExtraction row,Document document) {
        return row!=null && document.inputHash().equals(row.getInputHash()) && ExtractionDtos.VERSION.equals(row.getExtractorVersion())
            && ExtractionDtos.METHOD.equals(row.getMethod()) && Set.of("EXTRACTED","EMPTY").contains(row.getStatus());
    }
    static String text(String value){return value==null?"":value;}
}

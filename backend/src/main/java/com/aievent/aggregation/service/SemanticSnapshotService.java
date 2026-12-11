// 把数据库中文章按稳定次序组成聚类快照。
// 再次计算相同输入的指纹，可以发现预览后是否有新变化。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.SemanticDtos.*;
import com.aievent.aggregation.entity.Article;
import com.aievent.aggregation.repository.ArticleRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;

@Service
public class SemanticSnapshotService {
    public record Snapshot(Request request,String json,String hash,int currentEvents,Map<Long,String> sourceNames) {}
    private final ArticleRepository articles;
    private final EventCanonicalService canonical;
    private final ObjectMapper mapper;
    public SemanticSnapshotService(ArticleRepository articles,EventCanonicalService canonical,ObjectMapper mapper){this.articles=articles;this.canonical=canonical;this.mapper=mapper;}
    @Transactional(readOnly=true)
    public Snapshot capture(int windowHours,double threshold) { return capture(windowHours,threshold,"SEMANTIC"); }
    @Transactional(readOnly=true)
    // 将数据库里的报道按稳定顺序整理成一份固定输入。
    // 计划执行前可用指纹确认这批输入是否变化。
    public Snapshot capture(int windowHours,double threshold,String requestedMode) {
        String mode=com.aievent.aggregation.dto.SemanticDtos.mode(requestedMode);
        if(articles.count()>500) throw new IllegalArgumentException("本轮最多处理500篇文章，请先缩小数据规模");
        List<Article> rows=articles.findAll().stream().sorted(Comparator.comparing(Article::getId)).toList();
        List<Document> docs=new ArrayList<>();
        List<List<Object>> fingerprint=new ArrayList<>();
        Map<Long,String> sourceNames=new LinkedHashMap<>();
        for(Article article:rows) {
            Long eventId=canonical.resolve(article.getEvent().getId()).getId();
            String normalized=Normalizer.normalize(article.getContent()==null?"":article.getContent(),Normalizer.Form.NFKC).replaceAll("\\s+"," ").strip();
            String contentHash="full".equals(article.getContentStatus()) && normalized.length()>=200 ? sha256(normalized) : null;
            docs.add(new Document(article.getId(),eventId,article.getTitle(),article.getSummary(),contentHash,article.getPublishedAt(),article.getCollectedAt(),article.getSourceId(),article.getUrl(),article.getSourceName()));
            fingerprint.add(Arrays.asList(article.getId(),eventId,article.getTitle(),article.getSummary(),sha256(normalized),article.getPublishedAt(),
                article.getCollectedAt(),article.getSourceId(),article.getSourceName(),article.getUrl(),article.getCoverImageUrl(),article.getAuthor(),article.getContentStatus()));
            sourceNames.put(article.getId(),article.getSourceName());
        }
        Request request=new Request(1,"EXACT".equals(mode)?com.aievent.aggregation.dto.SemanticDtos.EXACT_ALGORITHM:com.aievent.aggregation.dto.SemanticDtos.ALGORITHM,windowHours,threshold,docs,mode);
        try {
            String json=mapper.writeValueAsString(request);
            if(json.getBytes(StandardCharsets.UTF_8).length>4*1024*1024)throw new IllegalArgumentException("语义快照超过4MiB输入上限");
            return new Snapshot(request,json,sha256(mapper.writeValueAsString(Arrays.asList(mode,fingerprint))),(int)docs.stream().map(Document::eventId).distinct().count(),sourceNames);
        } catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw new IllegalStateException("快照编码失败",ex);}
    }
    static String sha256(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception ex){throw new IllegalStateException(ex);}
    }
}


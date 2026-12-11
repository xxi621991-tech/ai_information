// 约定 Java 与 Python 交换聚类数据的格式，包括文章快照、分组、代表文章和判定依据。
package com.aievent.aggregation.dto;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

public final class SemanticDtos {
    public static final String MODEL_ID="sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2";
    public static final String MODEL_REVISION="e8f8c211226b894fcb81acc59f3b34ba3efd5f42";
    public static final String ALGORITHM="semantic-v1";
    public static final String EXACT_ALGORITHM="exact-v1";
    public static final String EXACT_MODEL_ID="builtin-exact-rules";
    public static String mode(String value){String mode=value==null?"SEMANTIC":value.strip().toUpperCase(java.util.Locale.ROOT);if(!java.util.Set.of("EXACT","SEMANTIC").contains(mode))throw new IllegalArgumentException("任务模式需为EXACT或SEMANTIC");return mode;}
    public record Document(Long id,Long eventId,String title,String summary,
        @JsonInclude(JsonInclude.Include.NON_NULL) String contentHash,Instant publishedAt,Instant collectedAt,String sourceId,String url,String sourceName) {
        public Document(Long id,Long eventId,String title,String summary,String contentHash,Instant publishedAt,Instant collectedAt,String sourceId,String url){this(id,eventId,title,summary,contentHash,publishedAt,collectedAt,sourceId,url,null);}
    }
    public record Request(int schemaVersion,String algorithmVersion,int windowHours,double threshold,List<Document> documents,String mode) {
        public Request { mode=SemanticDtos.mode(mode); }
        public Request(int schemaVersion,String algorithmVersion,int windowHours,double threshold,List<Document> documents){this(schemaVersion,algorithmVersion,windowHours,threshold,documents,"SEMANTIC");}
    }
    @JsonIgnoreProperties(ignoreUnknown=true)
    public record Model(String id,String revision,int dimension) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    public record Group(List<Long> articleIds,Long representativeArticleId,boolean reviewRequired,List<String> reviewReasons) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    public record Decision(Long articleId,Long matchedArticleId,String method,Double score,String reason) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    public record Plan(int schemaVersion,Model model,String algorithmVersion,List<Group> groups,List<Decision> decisions,JsonNode stats) {}
    public record PreviewMember(Long id,Long articleId,Long eventId,Long currentEventId,String title,String sourceName) {}
    public record PreviewGroup(List<Long> articleIds,Long representativeArticleId,Long canonicalEventId,
        List<PreviewMember> articles,boolean reviewRequired,List<String> reviewReasons) {}
    private SemanticDtos() {}
}


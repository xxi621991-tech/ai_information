// 约定 Java 与 Python 交换结构化提取数据的格式，包括版本、文章快照、字段和原文证据。
package com.aievent.aggregation.dto;
import java.time.Instant;
import java.util.List;

/** Extraction offsets are Unicode code points, never Java UTF-16 indices. */
public final class ExtractionDtos {
    private ExtractionDtos() {}
    public static final String VERSION="rules-v1", METHOD="RULES", OFFSET="UNICODE_CODE_POINT";
    public record Evidence(String field,Integer start,Integer end,String quote) {}
    public record Attributes(String family,String version,String variant) {}
    public record Claim(String value,String normalizedValue,String modality,Evidence evidence,Attributes attributes) {}
    public record Document(Long articleId,String inputHash,String title,String summary,String content,String contentStatus,boolean truncated) {}
    public record Request(int schemaVersion,String extractorVersion,String method,String offsetUnit,List<Document> documents) {}
    public record Result(Long articleId,String inputHash,String status,boolean truncated,List<Claim> organizations,List<Claim> products,
        List<Claim> eventTypes,List<Claim> eventTimes,List<Claim> keyFacts,List<String> warnings) {}
    public record Response(int schemaVersion,String extractorVersion,String method,String offsetUnit,List<Result> results) {}
    public record SourceEvidence(Long articleId,String articleTitle,String sourceName,String url,String field,int start,int end,String quote,String modality) {}
    public record Field(String value,String normalizedValue,Attributes attributes,String modality,List<SourceEvidence> evidence) {}
    public record ArticleStructure(Long articleId,String articleTitle,String sourceName,String url,String status,Instant extractedAt,boolean truncated,
        List<Field> organizations,List<Field> products,List<Field> eventTypes,List<Field> eventTimes,List<Field> keyFacts,List<String> warnings) {}
    public record Structure(String status,String method,String extractorVersion,String offsetUnit,int totalArticles,int extractedArticles,
        int pendingArticles,int staleArticles,int failedArticles,boolean truncated,List<Field> organizations,List<Field> products,
        List<Field> eventTypes,List<Field> eventTimes,List<Field> keyFacts,List<String> warnings,List<ArticleStructure> articleResults) {}
}

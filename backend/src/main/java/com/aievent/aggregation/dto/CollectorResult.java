// 描述 Python 采集器输出的 JSON 结构，包括来源状态、文章数组和错误。
// Java 据此解析采集结果。
package com.aievent.aggregation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CollectorResult(String sourceId, String sourceName, String feedUrl, Instant fetchedAt,
                              String status, List<CollectedArticle> articles, List<CollectionError> errors) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CollectedArticle(String title, String url, Instant publishedAt, String content,
                                   String summary, String coverImageUrl, String contentStatus,
                                   String category, String author) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CollectionError(String url, String message) {}
}


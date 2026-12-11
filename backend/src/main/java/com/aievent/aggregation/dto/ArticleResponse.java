// 定义详情页看到的一篇报道，包含原文、来源、内容完整度和聚类依据。
package com.aievent.aggregation.dto;
import com.aievent.aggregation.entity.Article;
import java.time.Instant;
public record ArticleResponse(Long id, String title, String url, String sourceId, String sourceName,
                              String content, String summary, String coverImageUrl, Instant publishedAt,
                              Instant collectedAt, String contentStatus, String author, String clusteringMethod, Double clusteringScore, String clusteringReason, Long matchedArticleId, String clusteringAlgorithmVersion) {
    public static ArticleResponse from(Article article) {
        return new ArticleResponse(article.getId(), article.getTitle(), article.getUrl(), article.getSourceId(),
            article.getSourceName(), article.getContent(), article.getSummary(),
            "qbitai".equals(article.getSourceId()) && com.aievent.aggregation.service.CoverPolicy.isQbitImage(article.getCoverImageUrl()) ? "/api/articles/" + article.getId() + "/cover" : article.getCoverImageUrl(),
            article.getPublishedAt(), article.getCollectedAt(), article.getContentStatus(), article.getAuthor(),
            article.getClusteringMethod(),article.getClusteringScore(),article.getClusteringReason(),article.getMatchedArticleId(),article.getClusteringAlgorithmVersion());
    }
}




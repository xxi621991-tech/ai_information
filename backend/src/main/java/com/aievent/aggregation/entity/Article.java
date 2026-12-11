// 保存一篇来源报道。
// 文章属于一个事件，同时保留自己的地址、正文、来源和聚类说明。
package com.aievent.aggregation.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "articles", indexes = @Index(name = "idx_article_event", columnList = "event_id"))
public class Article {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "event_id") private Event event;
    @Column(nullable = false, unique = true, length = 64) private String urlHash;
    @Column(nullable = false, length = 2048) private String url;
    @Column(nullable = false, length = 32) private String sourceId;
    @Column(nullable = false, length = 100) private String sourceName;
    @Column(nullable = false, length = 500) private String title;
    @Lob private String content;
    @Column(length = 1200) private String summary;
    @Column(length = 2048) private String coverImageUrl;
    private Instant publishedAt;
    @Column(nullable = false) private Instant collectedAt;
    @Column(nullable = false, length = 32) private String contentStatus;
    @Column(length = 500) private String author;

    @Column(length=32) private String clusteringMethod;
    private Double clusteringScore;
    @Column(length=2000) private String clusteringReason;
    private Long matchedArticleId;
    @Column(length=40) private String clusteringAlgorithmVersion;
    public Article() {}
    public Article(Event event, String urlHash, String url, String sourceId, String sourceName, String title,
                   String content, String summary, String coverImageUrl, Instant publishedAt,
                   Instant collectedAt, String contentStatus, String author) {
        this.event = event; this.urlHash = urlHash; this.url = url; this.sourceId = sourceId;
        this.sourceName = sourceName; this.title = title; this.content = content; this.summary = summary;
        this.coverImageUrl = coverImageUrl; this.publishedAt = publishedAt; this.collectedAt = collectedAt;
        this.contentStatus = contentStatus; this.author = author;
    }

    /** Enrich a previously collected URL without replacing a successful extraction with a failed one. */
    public boolean supplement(String newContent, String newSummary, String newCover, Instant newPublishedAt,
                              String newStatus, String newAuthor) {
        boolean changed = false;
        boolean full = "full".equals(contentStatus) && content != null && !content.isBlank();
        boolean incomingFull = "full".equals(newStatus) && newContent != null && !newContent.isBlank();
        int length = content == null ? 0 : content.length();
        if (incomingFull && (!full || newContent.length() > length)) {
            content = newContent; contentStatus = "full"; changed = true;
            if (newSummary != null && !newSummary.isBlank()) summary = newSummary;
        } else if (!full && (content == null || content.isBlank()) && newContent != null && !newContent.isBlank()) {
            content = newContent; changed = true;
        }
        if ((summary == null || summary.isBlank()) && newSummary != null && !newSummary.isBlank()) { summary = newSummary; changed = true; }
        if ((coverImageUrl == null || coverImageUrl.isBlank()) && newCover != null && !newCover.isBlank()) { coverImageUrl = newCover; changed = true; }
        if (publishedAt == null && newPublishedAt != null) { publishedAt = newPublishedAt; changed = true; }
        if ((author == null || author.isBlank()) && newAuthor != null && !newAuthor.isBlank()) { author = newAuthor; changed = true; }
        return changed;
    }

    public void setEvent(Event value) { event=value; }
    public void setClusteringEvidence(String method,Double score,String reason,Long matched,String version) {
        clusteringMethod=method;clusteringScore=score;clusteringReason=reason;matchedArticleId=matched;clusteringAlgorithmVersion=version;
    }
    public String getClusteringMethod(){return clusteringMethod;}
    public Double getClusteringScore(){return clusteringScore;}
    public String getClusteringReason(){return clusteringReason;}
    public Long getMatchedArticleId(){return matchedArticleId;}
    public String getClusteringAlgorithmVersion(){return clusteringAlgorithmVersion;}
    public Long getId() { return id; }
    public Event getEvent() { return event; }
    public String getUrlHash() { return urlHash; }
    public String getUrl() { return url; }
    public String getSourceId() { return sourceId; }
    public String getSourceName() { return sourceName; }
    public void setSourceName(String value) { sourceName=value; }
    public String getTitle() { return title; }
    public String getContent() { return content; }
    public String getSummary() { return summary; }
    public String getCoverImageUrl() { return coverImageUrl; }
    public Instant getPublishedAt() { return publishedAt; }
    public Instant getCollectedAt() { return collectedAt; }
    public String getContentStatus() { return contentStatus; }
    public String getAuthor() { return author; }
}




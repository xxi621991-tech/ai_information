// 表示一个可在信息流中展示的事件，一篇或多篇报道可归在同一事件。
// 被合并的旧事件保留新事件编号。
package com.aievent.aggregation.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "events")
public class Event {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false, length = 32) private String category;
    @Column(nullable = false, length = 64) private String categoryLabel;
    @Column(nullable = false, length = 240) private String title;
    @Column(nullable = false, length = 1200) private String summary;
    @Column(nullable = false) private Integer sourceCount;
    @Column(nullable = false, length = 800) private String sourceNames;
    private Instant publishedAt;
    private Instant collectedAt;
    @Column(length = 40) private String imageClass;
    @Column(length = 2048) private String coverImageUrl;
    @Column(length = 64, unique = true) private String titleKey;

    private Long mergedIntoId;
    private Integer articleCount;
    public Event() {}
    public Event(String category, String categoryLabel, String title, String summary, Integer sourceCount,
                 String sourceNames, Instant publishedAt, String imageClass) {
        this.category = category; this.categoryLabel = categoryLabel; this.title = title; this.summary = summary;
        this.sourceCount = sourceCount; this.sourceNames = sourceNames; this.publishedAt = publishedAt;
        this.imageClass = imageClass; this.collectedAt = Instant.now();
    }
    public Long getMergedIntoId() { return mergedIntoId; }
    public void setMergedIntoId(Long value) { mergedIntoId = value; }
    public Integer getArticleCount() { return articleCount; }
    public void setArticleCount(Integer value) { articleCount = value; }
    public void setTitle(String value) { title = value.substring(0, Math.min(240, value.length())); }
    public Long getId() { return id; }
    public String getCategory() { return category; }
    public String getCategoryLabel() { return categoryLabel; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public Integer getSourceCount() { return sourceCount; }
    public String getSourceNames() { return sourceNames; }
    public Instant getPublishedAt() { return publishedAt; }
    public Instant getCollectedAt() { return collectedAt; }
    public String getImageClass() { return imageClass; }
    public String getCoverImageUrl() { return coverImageUrl; }
    public String getTitleKey() { return titleKey; }
    public void setTitleKey(String value) { titleKey = value; }
    public void setCoverImageUrl(String value) { coverImageUrl = value; }
    public void setPublishedAt(Instant value) { publishedAt = value; }
    public void setCollectedAt(Instant value) { collectedAt = value; }
    public void setSummary(String value) { summary = value; }
    public void setSources(java.util.Collection<String> names) {
        sourceNames = String.join(",", names); sourceCount = names.size();
    }
}



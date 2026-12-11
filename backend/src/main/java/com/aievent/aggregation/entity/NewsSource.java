// 保存数据源当前配置与最近采集结果。
// 程序用稳定的来源编号找到对应的采集规则。
package com.aievent.aggregation.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "news_sources")
public class NewsSource {
    @Id @Column(length = 32) private String id;
    @Column(nullable = false, length = 100) private String name;
    @Column(nullable = false, length = 2048) private String feedUrl;
    @Column(nullable = false) private boolean enabled = true;
    private Instant lastAttemptAt;
    private Instant lastSuccessAt;
    @Column(length = 32) private String lastStatus;
    public NewsSource() {}
    public NewsSource(String id, String name, String feedUrl) {
        this.id = id; this.name = name; this.feedUrl = feedUrl;
    }
    public void configure(String name,String feedUrl,boolean enabled){this.name=name;this.feedUrl=feedUrl;this.enabled=enabled;}
    public String getId() { return id; }
    public String getName() { return name; }
    public String getFeedUrl() { return feedUrl; }
    public boolean isEnabled() { return enabled; }
    public Instant getLastAttemptAt() { return lastAttemptAt; }
    public Instant getLastSuccessAt() { return lastSuccessAt; }
    public String getLastStatus() { return lastStatus; }
    public void record(String status) {
        lastAttemptAt = Instant.now(); lastStatus = status;
        if ("success".equals(status) || "partial".equals(status)) lastSuccessAt = lastAttemptAt;
    }
}


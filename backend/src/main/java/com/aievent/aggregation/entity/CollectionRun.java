// 记录一轮采集的触发方式、任务进度、数量和错误说明，后台据此区分自动与手动任务。
package com.aievent.aggregation.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "collection_runs")
public class CollectionRun {
    public enum TriggerType { MANUAL, SCHEDULED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false, length = 32) private String sourceId;
    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", length = 16)
    private TriggerType triggerType;
    @Column(nullable = false, length = 16) private String status = "QUEUED";
    @Column(nullable = false) private Instant startedAt = Instant.now();
    private Instant finishedAt;
    private int fetchedCount;
    private int insertedCount;
    private int skippedCount;
    private int errorCount;
    @Lob private String messages = "";
    public CollectionRun() {}
    public CollectionRun(String sourceId, TriggerType triggerType) {
        this.sourceId = sourceId == null ? "all" : sourceId;
        this.triggerType = triggerType;
    }
    public Long getId() { return id; }
    public String getSourceId() { return sourceId; }
    public TriggerType getTriggerType() { return triggerType; }
    public String getStatus() { return status; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public int getFetchedCount() { return fetchedCount; }
    public int getInsertedCount() { return insertedCount; }
    public int getSkippedCount() { return skippedCount; }
    public int getErrorCount() { return errorCount; }
    public String getMessages() { return messages; }
    public void start() { status = "RUNNING"; }
    public void add(int fetched, int inserted, int skipped, int errors, String message) {
        fetchedCount += fetched; insertedCount += inserted; skippedCount += skipped; errorCount += errors;
        if (message != null && !message.isBlank()) messages = (messages + message + "\n").substring(0, Math.min(16000, messages.length() + message.length() + 1));
    }
    public void finish(String value) { status = value; finishedAt = Instant.now(); }
}

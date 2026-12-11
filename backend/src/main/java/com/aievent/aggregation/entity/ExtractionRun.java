// 记录一次结构化提取任务的范围、状态和处理统计。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity
@Table(name="extraction_runs")
public class ExtractionRun {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @Column(nullable=false,length=16) private String status="QUEUED";
    private Long eventId;
    private boolean force;
    private int articleCount,processedCount,skippedCount,extractedCount,emptyCount,truncatedCount;
    @Column(length=3000) private String message="";
    @Column(nullable=false) private Instant startedAt=Instant.now();
    private Instant finishedAt;
    @Column(length=40) private String extractorVersion="rules-v1";
    @Column(length=20) private String method="RULES";
    public ExtractionRun() {}
    public ExtractionRun(Long eventId,boolean force){this.eventId=eventId;this.force=force;}
    public Long getId(){return id;} public String getStatus(){return status;} public Long getEventId(){return eventId;} public boolean isForce(){return force;}
    public int getArticleCount(){return articleCount;} public int getProcessedCount(){return processedCount;} public int getSkippedCount(){return skippedCount;}
    public int getExtractedCount(){return extractedCount;} public int getEmptyCount(){return emptyCount;} public int getTruncatedCount(){return truncatedCount;}
    public String getMessage(){return message;} public Instant getStartedAt(){return startedAt;} public Instant getFinishedAt(){return finishedAt;}
    public String getExtractorVersion(){return extractorVersion;} public String getMethod(){return method;}
    public void start(int total,int skipped){status="RUNNING";articleCount=total;skippedCount=skipped;}
    public void completed(int processed,int extracted,int empty,int truncated){processedCount=processed;extractedCount=extracted;emptyCount=empty;truncatedCount=truncated;}
    public void finish(String state,String message){status=state;finishedAt=Instant.now();this.message=message==null?"":message.substring(0,Math.min(3000,message.length()));}
}

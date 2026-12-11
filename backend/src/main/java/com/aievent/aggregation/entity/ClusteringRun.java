// 记录一轮聚类从排队到结束的状态、预览计划和统计，供后台查询和复用预览。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="clustering_runs")
public class ClusteringRun {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @Column(nullable=false,length=16) private String status="QUEUED";
    @Column(nullable=false) private boolean dryRun;
    private Long previewRunId;
    @Column(length=16) private String mode="SEMANTIC";
    @Column(length=64) private String snapshotHash;
    @Column(length=160) private String modelId;
    @Column(length=64) private String modelRevision;
    private Integer modelDimension;
    @Column(length=40) private String algorithmVersion;
    private int articleCount;
    private int currentEventCount;
    private int projectedEventCount;
    private int mergeCount;
    private int mergeGroups;
    private double threshold;
    private int windowHours;
    @Column(nullable=false) private Instant startedAt=Instant.now();
    private Instant finishedAt;
    @Column(length=3000) private String message="";
    @Lob @Column(columnDefinition="LONGTEXT") private String requestJson;
    @Lob @Column(columnDefinition="LONGTEXT") private String planJson;
    public ClusteringRun() {}
    public ClusteringRun(boolean dryRun,Long previewRunId,double threshold,int windowHours) {
        this.dryRun=dryRun;this.previewRunId=previewRunId;this.threshold=threshold;this.windowHours=windowHours;
    }
    public String getMode(){return mode==null?"SEMANTIC":mode;}
    public void setMode(String mode){this.mode=com.aievent.aggregation.dto.SemanticDtos.mode(mode);}
    public Long getId(){return id;} public String getStatus(){return status;} public boolean isDryRun(){return dryRun;}
    public Long getPreviewRunId(){return previewRunId;} public String getSnapshotHash(){return snapshotHash;}
    public String getModelId(){return modelId;} public String getModelRevision(){return modelRevision;}
    public Integer getModelDimension(){return modelDimension;} public String getAlgorithmVersion(){return algorithmVersion;}
    public int getArticleCount(){return articleCount;} public int getCurrentEventCount(){return currentEventCount;}
    public int getProjectedEventCount(){return projectedEventCount;} public int getMergeCount(){return mergeCount;}
    public int getMergeGroups(){return mergeGroups;} public double getThreshold(){return threshold;}
    public int getWindowHours(){return windowHours;} public Instant getStartedAt(){return startedAt;}
    public Instant getFinishedAt(){return finishedAt;} public String getMessage(){return message;}
    public String getRequestJson(){return requestJson;} public String getPlanJson(){return planJson;}
    public void start(){status="RUNNING";}
    public void snapshot(String hash,String request,int articles,int events){snapshotHash=hash;requestJson=request;articleCount=articles;currentEventCount=events;}
    public void planned(String plan,String modelId,String revision,int dimension,String algorithm,int projected,int mergeGroups){
        planJson=plan;this.modelId=modelId;modelRevision=revision;modelDimension=dimension;algorithmVersion=algorithm;
        projectedEventCount=projected;mergeCount=currentEventCount-projected;this.mergeGroups=mergeGroups;
    }
    public void finish(String state,String message){status=state;finishedAt=Instant.now();this.message=message==null?"":message.substring(0,Math.min(3000,message.length()));}
}


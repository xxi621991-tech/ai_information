// 组织精确去重与语义聚类任务。
// 预览阶段产出计划，应用阶段写入归属；自动任务直接走后台流程。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.SemanticDtos.*;
import com.aievent.aggregation.entity.ClusteringRun;
import com.aievent.aggregation.repository.ClusteringRunRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.*;

@Service
public class ClusteringService {
    public record RunResponse(Long id,String status,String mode,boolean dryRun,Long previewRunId,String snapshotHash,String modelId,String modelRevision,
        String algorithmVersion,int articleCount,int articlesScanned,int currentEventCount,int projectedEventCount,int groupCount,
        int mergeCount,int mergeGroups,String message,java.time.Instant startedAt,java.time.Instant finishedAt,
        List<PreviewGroup> groups,List<Decision> decisions) {}
    private final ClusteringRunRepository runs;
    private final BackgroundTaskGate gate;
    private final SemanticSnapshotService snapshots;
    private final SemanticProcess process;
    private final SemanticPlanValidator validator;
    private final ClusteringApplyService apply;
    private final ObjectMapper mapper;
    private final ExecutorService executor=Executors.newSingleThreadExecutor(task->{Thread t=new Thread(task,"semantic-clustering");t.setDaemon(true);return t;});
    public ClusteringService(ClusteringRunRepository runs,BackgroundTaskGate gate,SemanticSnapshotService snapshots,SemanticProcess process,
        SemanticPlanValidator validator,ClusteringApplyService apply,ObjectMapper mapper){this.runs=runs;this.gate=gate;this.snapshots=snapshots;this.process=process;this.validator=validator;this.apply=apply;this.mapper=mapper;}

    public RunResponse start(boolean dryRun,Long previewRunId,double threshold,int windowHours) {return start(dryRun,previewRunId,threshold,windowHours,null);}
    // 管理员入口区分预览和应用。
    // 预览只计算拟合并方案，应用需引用已经完成的预览并重新核对快照。
    public RunResponse start(boolean dryRun,Long previewRunId,double threshold,int windowHours,String requestedMode) {
        String mode=com.aievent.aggregation.dto.SemanticDtos.mode(requestedMode);
        if(!Double.isFinite(threshold)||threshold<0.5||threshold>0.99||windowHours<1||windowHours>720)throw bad("阈值需为0.5至0.99，时间窗口需为1至720小时");
        if(!dryRun&&previewRunId==null)throw bad("应用合并必须指定预览任务");
        gate.acquire();
        try {
            ClusteringRun preview=null;
            SemanticSnapshotService.Snapshot snapshot;
            Plan plan=null;
            if(!dryRun) {
                preview=runs.findById(previewRunId).orElseThrow(()->bad("预览任务不存在"));
                if(runs.existsByPreviewRunIdAndStatus(previewRunId,"SUCCESS")) throw new ResponseStatusException(HttpStatus.CONFLICT,"该预览已经应用，请重新预览");
                if(!preview.isDryRun()||!"SUCCESS".equals(preview.getStatus())||preview.getPlanJson()==null)throw bad("只能应用已成功的预览任务");
                if(requestedMode!=null && !mode.equals(preview.getMode()))throw bad("不能跨任务模式应用预览，请重新预览");
                mode=preview.getMode();
                threshold=preview.getThreshold();windowHours=preview.getWindowHours();
                snapshot=snapshots.capture(windowHours,threshold,mode);
                if(!snapshot.hash().equals(preview.getSnapshotHash()))throw new ResponseStatusException(HttpStatus.CONFLICT,"预览已过期，请重新预览");
                plan=decode(preview.getPlanJson());validator.validate(snapshot.request(),plan);
            } else snapshot=null;
            ClusteringRun created=new ClusteringRun(dryRun,previewRunId,threshold,windowHours);created.setMode(mode);
            ClusteringRun run=runs.saveAndFlush(created);
            Plan validated=plan;Long id=run.getId();
            executor.submit(()->{try{execute(id,snapshot,validated);}finally{gate.release();}});
            return response(run,false);
        } catch(RuntimeException ex){gate.release();throw ex;}
    }

    /** Collection already holds the shared gate, so automatic clustering must run inline without reacquiring it. */
    // 自动采集结束后可在同一任务流程内运行聚类，无需等管理员手动操作界面。
    public ClusteringRun automatic() {
        ClusteringRun run=runs.saveAndFlush(new ClusteringRun(false,null,0.84,168));
        execute(run.getId(),null,null);
        return runs.findById(run.getId()).orElseThrow();
    }

    private void execute(Long id,SemanticSnapshotService.Snapshot supplied,Plan validated) {
        ClusteringRun run=runs.findById(id).orElseThrow();
        try {
            run.start();runs.saveAndFlush(run);
            // 有经过验证的预览时复用已有输入和计划，否则从库中重新生成本次输入。
            var snapshot=supplied==null?snapshots.capture(run.getWindowHours(),run.getThreshold(),run.getMode()):supplied;
            run.snapshot(snapshot.hash(),snapshot.json(),snapshot.request().documents().size(),snapshot.currentEvents());runs.saveAndFlush(run);
            Plan plan=validated==null?process.execute(snapshot.json()):validated;
            validator.validate(snapshot.request(),plan);
            int mergeGroups=(int)plan.groups().stream().filter(group->eventIds(snapshot.request(),group).size()>1).count();
            // 把计划和算法元信息写入任务日志，后台可展示出了哪些分组以及为什么这么分。
            run.planned(mapper.writeValueAsString(plan),plan.model().id(),plan.model().revision(),plan.model().dimension(),plan.algorithmVersion(),plan.groups().size(),mergeGroups);
            runs.saveAndFlush(run);
            if(!run.isDryRun()) apply.apply(snapshot,plan);
            run.finish("SUCCESS",run.isDryRun()?"预览已完成，尚未写入合并":"合并已应用，保留全部原文和旧事件链接");
        } catch(Exception ex) {
            String message=ex.getMessage()==null?"语义聚类失败，未应用合并":ex.getMessage();
            run.finish("FAILED",message);
        } finally {runs.saveAndFlush(run);}
    }
    private static Set<Long> eventIds(Request request,Group group){
        Set<Long> result=new HashSet<>();request.documents().stream().filter(d->group.articleIds().contains(d.id())).forEach(d->result.add(d.eventId()));return result;
    }
    private Plan decode(String json){try{return mapper.readValue(json,Plan.class);}catch(Exception ex){throw bad("预览计划不可读取，请重新预览");}}
    public List<RunResponse> list(){return runs.findTop50ByOrderByStartedAtDesc().stream().map(run->response(run,false)).toList();}
    public RunResponse get(Long id){return response(runs.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"聚类任务不存在")),true);}
    private RunResponse response(ClusteringRun run,boolean detail){
        List<PreviewGroup> groups=List.of();List<Decision> decisions=List.of();
        if(detail&&run.getPlanJson()!=null&&run.getRequestJson()!=null){
            try{
                Plan plan=decode(run.getPlanJson());Request request=mapper.readValue(run.getRequestJson(),Request.class);
                Map<Long,Document> docs=new HashMap<>();request.documents().forEach(d->docs.put(d.id(),d));
                groups=plan.groups().stream().map(group->new PreviewGroup(group.articleIds(),group.representativeArticleId(),
                    group.articleIds().stream().map(id->docs.get(id).eventId()).min(Long::compareTo).orElse(null),
                    group.articleIds().stream().map(id->{Document d=docs.get(id);return new PreviewMember(id,id,d.eventId(),d.eventId(),d.title(),d.sourceName()==null?sourceName(d.sourceId()):d.sourceName());}).toList(),
                    group.reviewRequired(),group.reviewReasons()==null?List.of():group.reviewReasons())).toList();
                decisions=plan.decisions();
            }catch(Exception ex){throw new IllegalStateException("保存的聚类计划无法读取",ex);}
        }
        return new RunResponse(run.getId(),run.getStatus(),run.getMode(),run.isDryRun(),run.getPreviewRunId(),run.getSnapshotHash(),run.getModelId(),run.getModelRevision(),
            run.getAlgorithmVersion(),run.getArticleCount(),run.getArticleCount(),run.getCurrentEventCount(),run.getProjectedEventCount(),run.getProjectedEventCount(),
            run.getMergeCount(),run.getMergeGroups(),run.getMessage(),run.getStartedAt(),run.getFinishedAt(),groups,decisions);
    }
    private static String sourceName(String id){return com.aievent.aggregation.config.SourceCatalog.find(id).map(com.aievent.aggregation.config.SourceCatalog.Source::name).orElse(id);}
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
    @PreDestroy void shutdown(){executor.shutdownNow();}
}



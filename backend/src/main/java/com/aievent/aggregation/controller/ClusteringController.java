// 开放管理员的去重与聚类入口。
// 管理员可以先查看拟合并结果，再决定是否写入。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.service.ClusteringService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.util.List;
import com.aievent.aggregation.entity.User;
import com.aievent.aggregation.service.AdminAuditService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

@RestController
@RequestMapping("/api/admin/clustering-runs")
public class ClusteringController {
    public record ClusteringRequest(Boolean dryRun,Long previewRunId,Double threshold,Integer windowHours,String mode) {}
    private final ClusteringService service;
    private final AdminAuditService audit;
    public ClusteringController(ClusteringService service,AdminAuditService audit){this.service=service;this.audit=audit;}
    @PostMapping public ResponseEntity<ClusteringService.RunResponse> start(@RequestBody(required=false) ClusteringRequest request,@AuthenticationPrincipal User actor){
        boolean dry=request==null||request.dryRun()==null||request.dryRun();
        var run=service.start(dry,request==null?null:request.previewRunId(),
            request==null||request.threshold()==null?0.84:request.threshold(),request==null||request.windowHours()==null?168:request.windowHours(),request==null?null:request.mode());
        if(actor!=null)audit.record(actor,run.mode()+"_"+(dry?"PREVIEW":"APPLY"),"CLUSTERING_RUN",String.valueOf(run.id()),dry?"手动生成分组预览":"应用已核对的分组预览");
        return ResponseEntity.accepted().body(run);
    }
    @GetMapping public List<ClusteringService.RunResponse> list(){return service.list();}
    @GetMapping("/{id}") public ClusteringService.RunResponse get(@PathVariable Long id){return service.get(id);}
}


// 接收管理员提交的结构化提取任务，并提供任务状态和处理结果查询。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.service.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/admin/extraction-runs")
public class ExtractionController {
    public record StartRequest(Long eventId,Boolean force) {}
    private final ExtractionService service;private final AdminAuditService audit;
    public ExtractionController(ExtractionService service,AdminAuditService audit){this.service=service;this.audit=audit;}
    @PostMapping public ResponseEntity<ExtractionRun> start(@RequestBody(required=false) StartRequest request,@AuthenticationPrincipal User actor){
        ExtractionRun run=service.start(request==null?null:request.eventId(),request!=null&&Boolean.TRUE.equals(request.force()));
        audit.record(actor,"EXTRACTION_START","EXTRACTION_RUN",run.getId().toString(),"重建文章结构化字段，保留原文及证据");return ResponseEntity.accepted().body(run);
    }
    @GetMapping public List<ExtractionRun> list(){return service.list();}
    @GetMapping("/{id}") public ExtractionRun get(@PathVariable Long id){return service.get(id);}
}

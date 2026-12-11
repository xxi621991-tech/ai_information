// 提供公开来源列表和管理员采集接口。
// 开始采集后可按任务编号查询状态和统计。
package com.aievent.aggregation.controller;

import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.NewsSourceRepository;
import com.aievent.aggregation.service.CollectionService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.aievent.aggregation.service.AdminAuditService;

@RestController
public class CollectionController {
    public record CollectionRequest(String sourceId, Integer limit) {}
    private final CollectionService collections;
    private final NewsSourceRepository sources;
    private final AdminAuditService audit;
    public CollectionController(CollectionService collections, NewsSourceRepository sources,AdminAuditService audit) { this.collections=collections; this.sources=sources;this.audit=audit; }

    @GetMapping("/api/sources")
    public List<NewsSource> sources() { return sources.findAll(); }
    @PostMapping("/api/admin/collection-runs")
    public ResponseEntity<CollectionRun> start(@RequestBody(required=false) CollectionRequest request,@AuthenticationPrincipal User actor) {
        CollectionRun run = collections.start(request == null ? null : request.sourceId(), request == null || request.limit() == null ? 4 : request.limit());
        if(actor!=null)audit.record(actor,"COLLECTION_START","COLLECTION_RUN",String.valueOf(run.getId()),"手动触发采集");
        return ResponseEntity.accepted().body(run);
    }
    @GetMapping("/api/admin/collection-runs")
    public List<CollectionRun> runs() { return collections.list(); }
    @GetMapping("/api/admin/collection-runs/{id}")
    public CollectionRun run(@PathVariable Long id) { return collections.get(id); }
}


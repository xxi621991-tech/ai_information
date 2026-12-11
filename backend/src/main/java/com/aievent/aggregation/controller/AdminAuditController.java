// 提供后台操作记录查询入口，把筛选和分页交给 AdminAuditService。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.service.AdminAuditService;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/admin/audit-logs")
public class AdminAuditController {
    private final AdminAuditService audit;
    public AdminAuditController(AdminAuditService audit){this.audit=audit;}
    @GetMapping public PageResult<AuditResponse> list(@RequestParam(required=false) String action,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return audit.list(action,page,size);}
}

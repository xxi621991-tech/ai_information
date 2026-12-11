// 提供后台读取、编辑来源配置的入口，更新前由业务层检查名称、地址和启停状态。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.service.SourceConfigurationService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/admin/sources")
public class SourceConfigurationController {
    public record SourceUpdate(String name,String feedUrl,Boolean enabled){}
    private final SourceConfigurationService service;
    public SourceConfigurationController(SourceConfigurationService service){this.service=service;}
    @GetMapping public List<NewsSource> list(){return service.list();}
    @PutMapping("/{id}") public NewsSource update(@PathVariable String id,@RequestBody SourceUpdate request,@AuthenticationPrincipal User actor){
        return service.update(id,request.name(),request.feedUrl(),request.enabled(),actor);
    }
}

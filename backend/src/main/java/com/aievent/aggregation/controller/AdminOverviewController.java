// 把后台首页的统计请求交给概览服务，返回数据供前端绘制概览。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.AdminDtos.Overview;
import com.aievent.aggregation.service.AdminOverviewService;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/admin/overview")
public class AdminOverviewController {
    private final AdminOverviewService overview;
    public AdminOverviewController(AdminOverviewService overview){this.overview=overview;}
    @GetMapping public Overview get(){return overview.get();}
}

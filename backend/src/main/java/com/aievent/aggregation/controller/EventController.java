// 首页列表与详情页的后端入口。
// 这里接收 URL 查询参数或事件编号，如何筛选和拼装数据由 EventService 决定。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.service.EventService;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/events")
public class EventController {
    private final EventService events;
    public EventController(EventService events) { this.events=events; }
    @GetMapping
    public List<EventResponse> list(@RequestParam(required=false) String category, @RequestParam(required=false) String source,
        @RequestParam(required=false) String search, @RequestParam(required=false) String date,
        @RequestParam(required=false) String dateFrom, @RequestParam(required=false) String dateTo,
        @RequestParam(required=false) String organization,@RequestParam(required=false) String product,@RequestParam(required=false) String eventType) {
        return events.search(category,source,search,date,dateFrom,dateTo,organization,product,eventType);
    }
    @GetMapping("/{id}") public EventDetailResponse detail(@PathVariable Long id) { return events.get(id); }
}


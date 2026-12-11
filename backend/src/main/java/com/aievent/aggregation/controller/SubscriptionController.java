// 普通用户的订阅入口。
// 用户身份取自认证结果，事件编号取自请求。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.service.SubscriptionService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import java.security.Principal;
import java.util.List;
@RestController @RequestMapping("/api/subscriptions")
public class SubscriptionController {
    private final SubscriptionService subscriptions;
    public SubscriptionController(SubscriptionService subscriptions){this.subscriptions=subscriptions;}
    @GetMapping("/event-ids") public List<Long> ids(Principal p){return subscriptions.eventIds(p.getName());}
    @GetMapping public PageResult<SubscriptionResponse> mine(Principal p,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return subscriptions.mine(p.getName(),page,size);}
    @PutMapping("/events/{eventId}") public SubscriptionResponse subscribe(Principal p,@PathVariable Long eventId){return subscriptions.subscribe(p.getName(),eventId);}
    @DeleteMapping("/events/{eventId}") @ResponseStatus(HttpStatus.NO_CONTENT) public void unsubscribe(Principal p,@PathVariable Long eventId){subscriptions.unsubscribe(p.getName(),eventId);}
}

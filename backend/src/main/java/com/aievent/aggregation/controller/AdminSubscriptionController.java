// 接收后台的订阅查询、取消和恢复请求，实际修改由订阅服务负责。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.service.SubscriptionService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import java.security.Principal;
@RestController @RequestMapping("/api/admin/subscriptions")
public class AdminSubscriptionController {
    private final SubscriptionService subscriptions;
    public AdminSubscriptionController(SubscriptionService subscriptions){this.subscriptions=subscriptions;}
    @GetMapping public PageResult<SubscriptionResponse> list(@RequestParam(required=false) String email,@RequestParam(required=false) Long eventId,@RequestParam(required=false) Boolean active,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return subscriptions.adminList(email,eventId,active,page,size);}
    @PatchMapping("/{id}") public SubscriptionResponse change(Principal p,@PathVariable Long id,@RequestBody ActiveRequest request){return subscriptions.adminSet(p.getName(),id,request.active());}
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void cancel(Principal p,@PathVariable Long id){subscriptions.adminSet(p.getName(),id,false);}
}

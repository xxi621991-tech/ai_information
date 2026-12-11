// 负责用户订阅、取消和管理员调整。
// 状态落库后，即使刷新页面也能读回。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
@Service
public class SubscriptionService {
    private final SubscriptionRepository subscriptions;private final UserRepository users;private final EventCanonicalService canonical;private final SubscriptionConcurrencyGuard guard;private final AdminAuditService audit;
    public SubscriptionService(SubscriptionRepository subscriptions,UserRepository users,EventCanonicalService canonical,SubscriptionConcurrencyGuard guard,AdminAuditService audit){this.subscriptions=subscriptions;this.users=users;this.canonical=canonical;this.guard=guard;this.audit=audit;}
    private User current(String email){User user=users.findByEmailIgnoreCase(email).orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"请先登录"));if(!user.isEnabled())throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"账号已停用");return user;}
    @Transactional
    // 先把请求的旧事件编号解析成主事件，然后复用或建立关注记录，重复订阅会落到同一条记录上。
    public SubscriptionResponse subscribe(String email,Long eventId){guard.lock();User user=current(email);Event event=canonical.resolve(eventId);Subscription s=subscriptions.findByUserIdAndEventId(user.getId(),event.getId()).orElseGet(()->new Subscription(user,event));s.setActive(true);s.setMergedIntoSubscriptionId(null);subscriptions.saveAndFlush(s);return response(s,false);}
    @Transactional
    // 取消订阅时把状态改为不活跃，历史记录仍可保留。
    public void unsubscribe(String email,Long eventId){guard.lock();User user=current(email);Event event=canonical.resolve(eventId);subscriptions.findByUserIdAndEventId(user.getId(),event.getId()).ifPresent(s->s.setActive(false));}
    @Transactional(readOnly=true)
    public List<Long> eventIds(String email){User user=current(email);return subscriptions.activeForUser(user.getId()).stream().map(s->canonical.resolve(s.getEvent().getId()).getId()).distinct().toList();}
    @Transactional(readOnly=true)
    public PageResult<SubscriptionResponse> mine(String email,int page,int size){User user=current(email);var found=subscriptions.activeForUser(user.getId(),AdminPaging.page(page,size));return new PageResult<>(found.map(s->response(s,false)).getContent(),found.getTotalElements(),page,size);}
    @Transactional(readOnly=true)
    public PageResult<SubscriptionResponse> adminList(String email,Long eventId,Boolean active,int page,int size){Long id=eventId==null?null:canonical.resolve(eventId).getId();var found=subscriptions.search(AdminPaging.query(email,160),id,active,AdminPaging.page(page,size));return new PageResult<>(found.map(s->response(s,true)).getContent(),found.getTotalElements(),page,size);}
    @Transactional
    // 管理员修改订阅时复用已有记录和合并关系，变更成功后写入审计。
    public SubscriptionResponse adminSet(String actorEmail,Long id,Boolean active){
        if(active==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"active必填");guard.lock();User actor=current(actorEmail);
        if(actor.getRole()!=User.Role.ADMIN)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"需要管理员权限");
        Subscription original=subscriptions.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"订阅不存在"));Subscription target=resolve(original);
        if(active&&!target.getUser().isEnabled())throw new ResponseStatusException(HttpStatus.CONFLICT,"用户已停用，不能恢复订阅");
        if(target.isActive()!=active){target.setActive(active);audit.record(actor,"SUBSCRIPTION_STATUS","subscription",String.valueOf(target.getId()),"active="+active);}
        subscriptions.flush();return response(target,true);
    }
    private Subscription resolve(Subscription value){Set<Long> seen=new HashSet<>();for(int depth=0;depth<64;depth++){if(!seen.add(value.getId()))throw new IllegalStateException("订阅合并记录异常");if(value.getMergedIntoSubscriptionId()==null)return value;value=subscriptions.findById(value.getMergedIntoSubscriptionId()).orElseThrow(()->new IllegalStateException("订阅合并记录不存在"));}throw new IllegalStateException("订阅合并链过长");}
    private SubscriptionResponse response(Subscription s,boolean admin){Event event=canonical.resolve(s.getEvent().getId());return new SubscriptionResponse(s.getId(),event.getId(),s.isActive(),s.getCreatedAt(),s.getUpdatedAt(),EventResponse.from(event),admin?s.getUser().getId():null,admin?s.getUser().getEmail():null,s.getMergedIntoSubscriptionId());}
}

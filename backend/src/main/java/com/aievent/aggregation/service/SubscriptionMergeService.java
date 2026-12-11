// 事件聚类时迁移相关订阅。
// 同一用户对多个旧事件的关注可以折叠到一条有效记录。
package com.aievent.aggregation.service;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
@Service
public class SubscriptionMergeService {
    private final SubscriptionRepository subscriptions;private final EventRepository events;private final SubscriptionConcurrencyGuard guard;
    public SubscriptionMergeService(SubscriptionRepository subscriptions,EventRepository events,SubscriptionConcurrencyGuard guard){this.subscriptions=subscriptions;this.events=events;this.guard=guard;}
    @Transactional(propagation=Propagation.MANDATORY) public void lockForMerge(){guard.lock();}
    @Transactional(propagation=Propagation.MANDATORY)
    public void mergeInto(Long canonicalEventId,Collection<Long> eventIds){
        guard.lock();
        if(eventIds.size()<2)return;
        Event canonical=events.findById(canonicalEventId).orElseThrow();
        Map<Long,List<Subscription>> byUser=new LinkedHashMap<>();
        subscriptions.findAllByEventIdInOrderByIdAsc(eventIds).forEach(s->byUser.computeIfAbsent(s.getUser().getId(),k->new ArrayList<>()).add(s));
        // 以用户为单位合并。
        // 只要其中有一条订阅还生效，保留下来的记录就继续生效，并继承最早的订阅时间。
        for(var group:byUser.values()){
            // Prefer the existing canonical row to respect the durable (user,event) unique key.
            Subscription survivor=group.stream().filter(s->s.getEvent().getId().equals(canonicalEventId)).findFirst().orElseGet(()->group.stream().min(Comparator.comparing(Subscription::getCreatedAt).thenComparing(Subscription::getId)).orElseThrow());
            boolean active=group.stream().anyMatch(Subscription::isActive);
            var first=group.stream().map(Subscription::getCreatedAt).min(Comparator.naturalOrder()).orElseThrow();
            survivor.setEvent(canonical);survivor.setActive(active);survivor.setCreatedAt(first);survivor.setMergedIntoSubscriptionId(null);
            List<Long> mergedIds=new ArrayList<>();
            for(Subscription s:group)if(!s.getId().equals(survivor.getId())){s.setActive(false);s.setMergedIntoSubscriptionId(survivor.getId());mergedIds.add(s.getId());}
            if(!mergedIds.isEmpty())for(Subscription old:subscriptions.findAllByMergedIntoSubscriptionIdIn(mergedIds)){old.setActive(false);old.setMergedIntoSubscriptionId(survivor.getId());}
        }
        subscriptions.flush();
    }
}

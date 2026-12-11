// 在事务内执行已验证的合并计划，同时迁移文章和订阅、维护旧事件入口并刷新代表信息。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.SemanticDtos.*;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ClusteringApplyService {
    private final SemanticSnapshotService snapshots;
    private final SemanticPlanValidator validator;
    private final EventRepository events;
    private final ArticleRepository articles;
    private final EventAggregationService aggregation;
    private final SubscriptionMergeService subscriptions;
    public ClusteringApplyService(SemanticSnapshotService snapshots,SemanticPlanValidator validator,EventRepository events,
        ArticleRepository articles,EventAggregationService aggregation,SubscriptionMergeService subscriptions){this.snapshots=snapshots;this.validator=validator;this.events=events;this.articles=articles;this.aggregation=aggregation;this.subscriptions=subscriptions;}
    @Transactional
    public void apply(SemanticSnapshotService.Snapshot expected,Plan plan) {
        // Acquire the subscription lock before any consistent read: MySQL REPEATABLE READ must see prior subscribers after waiting.
        // 先锁订阅的公共记录，再读取本事务的文章和订阅。
        // 等锁期间若有用户订阅过，合并时也应看到这条记录。
        subscriptions.lockForMerge();
        SemanticSnapshotService.Snapshot current=snapshots.capture(expected.request().windowHours(),expected.request().threshold(),expected.request().mode());
        // 对比当前与预览时的输入指纹。
        // 如果文章已有变化，本次计划要由管理员重新预览。
        if(!current.hash().equals(expected.hash()))throw new IllegalStateException("预览已过期，请重新预览");
        validator.validate(expected.request(),plan);
        Map<Long,Article> members=new HashMap<>(); articles.findAll().forEach(a->members.put(a.getId(),a));
        Map<Long,Decision> decisions=new HashMap<>();plan.decisions().forEach(d->decisions.put(d.articleId(),d));
        for(Group group:plan.groups()) {
            Set<Long> eventIds=new LinkedHashSet<>();group.articleIds().forEach(id->eventIds.add(members.get(id).getEvent().getId()));
            // 每组保留最小的事件编号作为主入口。
            // 读者打开其他旧编号时会沿归并指向找到它。
            Long retained=eventIds.stream().min(Long::compareTo).orElseThrow();
            Event canonical=events.findById(retained).orElseThrow();
            if(canonical.getMergedIntoId()!=null)throw new IllegalStateException("事件状态已改变，请重新预览");
            // 先迁移用户订阅，再逐篇改事件归属，并为每篇报道保存模型或规则的合并依据。
            subscriptions.mergeInto(retained,eventIds);
            for(Long articleId:group.articleIds()){
                Article article=members.get(articleId);
                Decision decision=decisions.get(articleId);
                article.setEvent(canonical);
                article.setClusteringEvidence(decision.method(),decision.score(),decision.reason(),decision.matchedArticleId(),plan.algorithmVersion());
            }
            articles.flush();
            for(Long eventId:eventIds)if(!eventId.equals(retained)){
                Event alias=events.findById(eventId).orElseThrow();alias.setMergedIntoId(retained);alias.setArticleCount(0);events.save(alias);
            }
            // Flatten older aliases so durable links cannot acquire arbitrarily long chains.
            for(Event alias:events.findAll())if(alias.getMergedIntoId()!=null && eventIds.contains(alias.getMergedIntoId()) && !alias.getId().equals(retained)){
                alias.setMergedIntoId(retained);events.save(alias);
            }
            // 用计划中的代表文章更新标题，再从整组报道重新统计来源、封面、摘要和篇数。
            Article representative=members.get(group.representativeArticleId());
            canonical.setTitle(representative.getTitle());
            aggregation.refresh(canonical);
        }
        events.flush();
    }
}


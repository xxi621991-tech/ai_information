// 检查 Python 的合并计划与原始文章快照是否匹配，防止遗漏文章或放行缺少依据的合并。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.SemanticDtos;
import com.aievent.aggregation.dto.SemanticDtos.*;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class SemanticPlanValidator {
    // 核对版本、分组是否完整、组内代表是否存在和证据是否站得住。
    // Python 给出建议，Java 决定能否应用。
    public void validate(Request request,Plan plan) {
        boolean exact="EXACT".equals(request.mode());
        String algorithm=exact?SemanticDtos.EXACT_ALGORITHM:SemanticDtos.ALGORITHM;
        String modelId=exact?SemanticDtos.EXACT_MODEL_ID:SemanticDtos.MODEL_ID;
        String revision=exact?SemanticDtos.EXACT_ALGORITHM:SemanticDtos.MODEL_REVISION;
        if(plan==null || plan.schemaVersion()!=1 || !algorithm.equals(plan.algorithmVersion()) || plan.model()==null
            || !modelId.equals(plan.model().id()) || !revision.equals(plan.model().revision()) || plan.model().dimension()!=(exact?0:384))
            fail("任务模式、模型或协议版本不匹配");
        if(plan.groups()==null || plan.decisions()==null || plan.groups().size()>500 || plan.decisions().size()>500)fail("聚类结果不完整");
        Map<Long,Document> docs=new HashMap<>();
        request.documents().forEach(doc->docs.put(doc.id(),doc));
        Map<Long,Integer> membership=new HashMap<>();
        Map<Long,Integer> oldEventGroup=new HashMap<>();
        for(int index=0;index<plan.groups().size();index++) {
            Group group=plan.groups().get(index);
            if(group==null || group.articleIds()==null || group.articleIds().isEmpty() || !group.articleIds().contains(group.representativeArticleId()))fail("聚类代表文章无效");
            if(group.reviewReasons()!=null && (group.reviewReasons().size()>20 || group.reviewReasons().stream().anyMatch(r->r==null || r.length()>1000)))fail("聚类说明过长");
            for(Long articleId:group.articleIds()) {
                if(!docs.containsKey(articleId) || membership.putIfAbsent(articleId,index)!=null)fail("聚类包含未知或重复文章");
                Integer previous=oldEventGroup.putIfAbsent(docs.get(articleId).eventId(),index);
                if(previous!=null && previous!=index)fail("现有事件不可被自动拆分");
            }
        }
        if(!membership.keySet().equals(docs.keySet()))fail("聚类结果未完整覆盖快照");
        Map<Long,Decision> decisions=new HashMap<>();
        Map<Long,Long> connected=new HashMap<>();
        docs.values().forEach(d->connected.put(d.eventId(),d.eventId()));
        for(Decision decision:plan.decisions()) {
            if(decision==null || !docs.containsKey(decision.articleId()) || decisions.putIfAbsent(decision.articleId(),decision)!=null)fail("聚类决策包含未知或重复文章");
            if(decision.score()==null || !Double.isFinite(decision.score()) || decision.score()<0 || decision.score()>1)fail("聚类分数必须是0至1之间的有限数");
            if(decision.method()==null || !Set.of("exact_title","exact_content","semantic","singleton","existing_event").contains(decision.method()))fail("未知聚类方法");
            if(exact && "semantic".equals(decision.method()))fail("精确去重不能使用语义匹配证据");
            if(decision.reason()==null || decision.reason().isBlank() || decision.reason().length()>2000)fail("聚类决策缺少有效原因");
            Long matched=decision.matchedArticleId();
            if(matched!=null && (!docs.containsKey(matched) || matched.equals(decision.articleId()) || !membership.get(matched).equals(membership.get(decision.articleId()))))fail("聚类匹配文章无效");
            if(Set.of("exact_title","exact_content","semantic").contains(decision.method())) {
                if(matched==null)fail("聚类合并缺少匹配证据");
                if("semantic".equals(decision.method()) && decision.score()+1e-6<request.threshold())fail("语义分数低于本轮阈值");
                union(connected,docs.get(decision.articleId()).eventId(),docs.get(matched).eventId());
            } else if("singleton".equals(decision.method()) && matched!=null)fail("独立文章不能有匹配对象");
            if("existing_event".equals(decision.method()) && matched!=null && !docs.get(matched).eventId().equals(docs.get(decision.articleId()).eventId()))fail("已有事件证据不能扩大合并");
        }
        if(!decisions.keySet().equals(docs.keySet()))fail("聚类决策未完整覆盖快照");
        for(Group group:plan.groups()) {
            Set<Long> eventIds=new HashSet<>();
            group.articleIds().forEach(id->eventIds.add(docs.get(id).eventId()));
            if(eventIds.stream().map(id->find(connected,id)).distinct().count()!=1)fail("聚类合并缺少连接所有事件的证据");
            if(group.reviewRequired() && eventIds.size()>1)fail("存在内部冲突的旧事件不能扩大合并");
        }
    }
    private static Long find(Map<Long,Long> parents,Long id){while(!parents.get(id).equals(id))id=parents.get(id);return id;}
    private static void union(Map<Long,Long> parents,Long left,Long right){parents.put(find(parents,left),find(parents,right));}
    private static void fail(String message){throw new IllegalArgumentException(message);}
}



// 从事件下的全部报道重新计算篇数、来源、时间、摘要和封面。
// 导入、改来源名和聚类后都会用到。
package com.aievent.aggregation.service;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class EventAggregationService {
    private final ArticleRepository articles;
    private final EventRepository events;
    public EventAggregationService(ArticleRepository articles,EventRepository events){this.articles=articles;this.events=events;}
    @Transactional
    public void refresh(Event event) {
        List<Article> members=articles.findAllByEventIdOrderByCollectedAtAsc(event.getId());
        event.setArticleCount(members.size());
        if(members.isEmpty())return;
        // 同一个来源可能有多篇报道，用集合去重后显示来源数，报道数仍按文章条数计算。
        Set<String> names=new LinkedHashSet<>(); members.forEach(a->names.add(a.getSourceName()));
        event.setSources(names);
        event.setPublishedAt(members.stream().map(Article::getPublishedAt).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null));
        event.setCollectedAt(members.stream().map(Article::getCollectedAt).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(event.getCollectedAt()));
        members.stream().map(Article::getCoverImageUrl).filter(v->v!=null&&!v.isBlank()).findFirst().ifPresent(event::setCoverImageUrl);
        // 摘要优先选有正文且摘要可用的报道，找不到这类报道时再回退到任意非空摘要。
        members.stream().filter(a->"full".equals(a.getContentStatus())&&a.getSummary()!=null&&!a.getSummary().isBlank()).findFirst()
            .or(()->members.stream().filter(a->a.getSummary()!=null&&!a.getSummary().isBlank()).findFirst())
            .ifPresent(a->event.setSummary(a.getSummary().substring(0,Math.min(1000,a.getSummary().length()))));
        events.save(event);
    }
}


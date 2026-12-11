// 负责事件信息流筛选与详情组装，向上交给接口响应，向下调用文章和事件查询。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.entity.Event;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class EventService {
    private final EventRepository events;
    private final ArticleRepository articles;
    private final EventCanonicalService canonical;
    private final EventStructureService structures;
    public EventService(EventRepository events, ArticleRepository articles, EventCanonicalService canonical,EventStructureService structures) { this.events=events; this.articles=articles; this.canonical=canonical;this.structures=structures; }

    @Transactional(readOnly=true)
    public List<EventResponse> search(String category, String source, String search, String date, String dateFrom, String dateTo) {
        return search(category,source,search,date,dateFrom,dateTo,null,null,null);
    }
    @Transactional(readOnly=true)
    public List<EventResponse> search(String category,String source,String search,String date,String dateFrom,String dateTo,String organization,String product,String eventType) {
        for(String value:Arrays.asList(organization,product,eventType))if(value!=null&&value.length()>160)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"结构化筛选条件过长");
        if(eventType!=null&&!eventType.isBlank()&&!Set.of("MODEL_RELEASE","OPEN_SOURCE","PAPER","PARTNERSHIP","FUNDING","ACQUISITION","PRICING","SECURITY","CONFERENCE","OTHER").contains(eventType.toUpperCase(Locale.ROOT)))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"事件类型无效");
        String categoryValue=normalize(category), sourceValue=normalize(source), query=normalize(search).toLowerCase(Locale.ROOT);
        boolean needStructure=!query.isBlank()||!normalize(organization).isBlank()||!normalize(product).isBlank()||!normalize(eventType).isBlank();
        Map<Long,ExtractionDtos.Structure> structureIndex=needStructure?structures.searchIndex():Map.of();
        Instant now=Instant.now(), from=parseDate(dateFrom,false), to=parseDate(dateTo,true);
        if (from != null && to != null && !from.isBefore(to)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"结束日期不能早于开始日期");
        // 先排除已被归并的事件，再按分类、来源、关键词、时间以及结构化字段组合筛选。
        return events.findAll().stream().filter(event -> event.getMergedIntoId()==null).filter(event -> {
            boolean categoryMatch=categoryValue.isBlank() || "all".equals(categoryValue) || event.getCategory().equalsIgnoreCase(categoryValue);
            boolean sourceMatch=sourceValue.isBlank() || "全部来源".equals(sourceValue) || event.getSourceNames().toLowerCase(Locale.ROOT).contains(sourceValue.toLowerCase(Locale.ROOT));
            var structure=structureIndex.get(event.getId());
            boolean queryMatch=query.isBlank() || (event.getTitle()+" "+event.getSummary()+" "+event.getCategoryLabel()+" "+EventStructureService.searchText(structure)).toLowerCase(Locale.ROOT).contains(query);
            boolean structureMatch=EventStructureService.contains(structure,"organizations",organization)&&EventStructureService.contains(structure,"products",product)&&EventStructureService.contains(structure,"eventTypes",eventType);
            Instant published=event.getPublishedAt();
            long days=switch(normalize(date)) { case "day" -> 1; case "three-days" -> 3; case "week" -> 7; case "month" -> 30; default -> 0; };
            boolean hasFilter=from!=null || to!=null || days>0;
            boolean dateMatch=!hasFilter || (published!=null && (from==null || !published.isBefore(from)) && (to==null || published.isBefore(to)) && (days==0 || !published.isBefore(now.minusSeconds(days*86400))));
            return categoryMatch && sourceMatch && queryMatch && dateMatch && structureMatch;
        }).sorted(Comparator.comparing((Event event)->event.getPublishedAt()==null ? event.getCollectedAt() : event.getPublishedAt(),Comparator.nullsLast(Comparator.reverseOrder())))
        .map(EventResponse::from).toList();
    }
    @Transactional(readOnly=true)
    public EventDetailResponse get(Long id) {
        Event event=canonical.resolve(id);
        // 查询最终事件下所有报道，前端因此可以在同一详情页切换来源。
        var members=articles.findAllByEventIdOrderByCollectedAtAsc(event.getId());
        return EventDetailResponse.from(event,members.stream().map(ArticleResponse::from).toList(),structures.summarize(members));
    }
    private static String normalize(String value) { return value==null ? "" : value.strip(); }
    private static Instant parseDate(String value, boolean endExclusive) {
        if (value==null || value.isBlank()) return null;
        try { LocalDate date=LocalDate.parse(value.strip()); return (endExclusive?date.plusDays(1):date).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant(); }
        catch(DateTimeException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"日期格式应为 YYYY-MM-DD"); }
    }
}



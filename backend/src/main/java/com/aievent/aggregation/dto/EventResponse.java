// 把数据库中的事件转换成列表卡片。
// 报道篇数和去重后的来源数分别计算，页面可据此展示两个数量。
package com.aievent.aggregation.dto;
import com.aievent.aggregation.entity.Event;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

public record EventResponse(Long id, String category, String categoryLabel, String title, String summary,
                            Integer sources, List<String> sourceNames, String time, String date,
                            String imageClass, String coverImageUrl, Instant publishedAt, Instant collectedAt, int articleCount) {
    public static EventResponse from(Event event) {
        Instant published = event.getPublishedAt();
        long hours = published == null ? 0 : Math.max(0, Duration.between(published, Instant.now()).toHours());
        String time = published == null ? "发布时间未知" : hours < 1 ? "刚刚" : hours < 24 ? hours + " 小时前" : hours / 24 + " 天前";
        String date = published == null ? "unknown" : hours < 24 ? "today" : hours < 72 ? "yesterday" : hours < 168 ? "week" : hours < 720 ? "month" : "older";
        List<String> names = Arrays.stream(event.getSourceNames().split(",")).map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
        return new EventResponse(event.getId(), event.getCategory(), event.getCategoryLabel(), event.getTitle(),
                event.getSummary(), names.size(), names, time, date, event.getImageClass(),
                com.aievent.aggregation.service.CoverPolicy.isQbitImage(event.getCoverImageUrl()) ? "/api/events/" + event.getId() + "/cover" : event.getCoverImageUrl(),
                published, event.getCollectedAt(), event.getArticleCount()==null?0:event.getArticleCount());
    }
}




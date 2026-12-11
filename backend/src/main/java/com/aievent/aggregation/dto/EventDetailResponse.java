// 定义事件详情响应。
// 在事件基础信息上附上全部报道和结构化字段，供读者切换来源及查看证据。
package com.aievent.aggregation.dto;
import com.aievent.aggregation.entity.Event;
import java.time.Instant;
import java.util.List;
public record EventDetailResponse(Long id, String category, String categoryLabel, String title, String summary,
                                  Integer sources, List<String> sourceNames, String time, String date,
                                  String imageClass, String coverImageUrl, Instant publishedAt,
                                  Instant collectedAt, List<ArticleResponse> articles, int articleCount, ExtractionDtos.Structure structure) {
    public static EventDetailResponse from(Event event, List<ArticleResponse> articles,ExtractionDtos.Structure structure) {
        EventResponse response = EventResponse.from(event);
        return new EventDetailResponse(response.id(), response.category(), response.categoryLabel(), response.title(),
            response.summary(), response.sources(), response.sourceNames(), response.time(), response.date(),
            response.imageClass(), response.coverImageUrl(), response.publishedAt(), response.collectedAt(), articles, articles.size(),structure);
    }
}



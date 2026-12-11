// 把采集器的返回值写入数据库。
// 已有 URL 补齐已有报道，新 URL 创建独立报道和初始事件。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class IngestionService {
    public record ImportStats(int fetched, int inserted, int skipped, int errors, List<String> messages) {}
    private final ArticleRepository articles;
    private final EventRepository events;
    private final NewsSourceRepository sources;
    private final EventAggregationService aggregation;
    private static final Map<String, String> CATEGORY_NAMES = Map.of("model", "模型发布", "paper", "论文", "industry", "行业动态", "open-source", "开源项目");

    public IngestionService(ArticleRepository articles, EventRepository events, NewsSourceRepository sources, EventAggregationService aggregation) {
        this.articles = articles; this.events = events; this.sources = sources; this.aggregation = aggregation;
    }

    @Transactional
    // 先核对返回的来源和条数，再在事务内保存数据。
    // 本文进入哪个来源由本次任务确定。
    public ImportStats ingest(String expectedSourceId, CollectorResult result) {
        NewsSource source = sources.findById(expectedSourceId).orElseThrow(() -> new IllegalArgumentException("未知数据源"));
        if (!expectedSourceId.equals(result.sourceId())) throw new IllegalArgumentException("采集结果来源不匹配");
        if (!List.of("success", "partial", "failed").contains(result.status() == null ? "" : result.status())) throw new IllegalArgumentException("采集结果状态无效");
        List<CollectorResult.CollectedArticle> rows = result.articles() == null ? List.of() : result.articles();
        if (rows.size() > 20) throw new IllegalArgumentException("单源采集结果超过20条限制");
        int inserted = 0, skipped = 0, errors = 0;
        List<String> messages = new ArrayList<>();
        // 逐条清洗标题、链接和正文等字段。
        // 处理失败的单条文章会记入统计。
        for (var row : rows) {
            try {
                String url = canonicalUrl(row.url());
                String hash = sha256(url);

                String title = trim(row.title(), 500);
                if (title.isBlank()) throw new IllegalArgumentException("文章标题为空");
                String titleKey = hash;
                String content = trim(row.content(), 150000);
                String summary = trim(row.summary(), 1000);
                if (summary.isBlank()) summary = trim(content, 1000);
                String category = row.category() != null && CATEGORY_NAMES.containsKey(row.category()) ? row.category() : "industry";
                String cover = validImage(row.coverImageUrl());
                Instant collectedAt = Instant.now();
                String status = "full".equals(row.contentStatus()) && !content.isBlank() ? "full" : "summary_only";
                Article existing = articles.findByUrlHash(hash).orElse(null);
                // 同一个规范化链接再次出现时，复用文章和事件归属。
                // 若采集到更完整的数据，补到原记录上。
                if (existing != null) {
                    if (existing.supplement(content, summary, cover, row.publishedAt(), status, trim(row.author(), 500))) {
                        articles.save(existing);
                        aggregation.refresh(existing.getEvent());
                        messages.add("已补全文章: " + existing.getId());
                    }
                    skipped++;
                    continue;
                }
                // Each new URL stays independent until a validated semantic plan merges it.
                Event event = new Event(category, CATEGORY_NAMES.get(category), trim(title, 240), summary,
                    1, source.getName(), row.publishedAt(), "tile-" + (category.equals("open-source") ? "code" : category));
                event.setTitleKey(titleKey); event.setCoverImageUrl(cover); event.setCollectedAt(collectedAt);
                event = events.save(event);
                articles.save(new Article(event, hash, url, source.getId(), source.getName(), title, content, summary,
                    cover, row.publishedAt(), collectedAt, status, trim(row.author(), 500)));
                aggregation.refresh(event);
                inserted++;
            } catch (IllegalArgumentException ex) {
                errors++; messages.add(ex.getMessage());
            }
        }
        source.record(result.status() == null ? "failed" : result.status());
        sources.save(source);
        return new ImportStats(rows.size(), inserted, skipped, errors, messages);
    }


    // 把大小写、默认端口、尾部斜杠和常见追踪参数做统一处理。
    // 将整理后的链接用作文章去重的依据。
    public static String canonicalUrl(String value) {
        if (value == null || value.length() > 2048) throw new IllegalArgumentException("无效文章链接");
        try {
            URI uri = URI.create(value.trim()).normalize();
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (!(scheme.equals("https") || scheme.equals("http")) || host == null || uri.getUserInfo() != null) throw new IllegalArgumentException("无效文章链接");
            host = host.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            String path = uri.getRawPath();
            if (path == null || path.isBlank()) path = "/";
            if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
            String query = uri.getRawQuery();
            if (query != null) query = Arrays.stream(query.split("&")).filter(s -> !Pattern.compile("(?i)^(utm_[^=]*|fbclid|gclid)=").matcher(s).find()).sorted().reduce((a, b) -> a + "&" + b).orElse("");
            return scheme + "://" + host + (port < 0 || (port == 443 && scheme.equals("https")) || (port == 80 && scheme.equals("http")) ? "" : ":" + port)
                + path + (query == null || query.isBlank() ? "" : "?" + query);
        } catch (RuntimeException ex) { throw new IllegalArgumentException("无效文章链接"); }
    }
    private static String validImage(String value) {
        if (value == null || value.isBlank()) return null;
        try { return canonicalUrl(value); } catch (IllegalArgumentException ex) { return null; }
    }
    private static String trim(String text, int length) {
        if (text == null) return "";
        String normalized = text.strip();
        return normalized.substring(0, Math.min(length, normalized.length()));
    }
    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}






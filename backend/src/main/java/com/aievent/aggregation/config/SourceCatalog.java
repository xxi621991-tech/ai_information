// 维护程序能处理的资讯源、默认 RSS 地址和可接受的官方地址范围。
// 数据库保存这些来源当前的启停及地址配置。
package com.aievent.aggregation.config;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class SourceCatalog {
    public record Source(String id, String name, String feedUrl, Set<String> feedHosts, Pattern feedPath) {}

    private static final List<Source> SOURCES = List.of(
        source("huggingface", "Hugging Face Blog", "https://huggingface.co/blog/feed.xml",
            Set.of("huggingface.co"), "/blog/feed[.]xml"),
        source("qbitai", "量子位", "https://www.qbitai.com/feed",
            Set.of("www.qbitai.com", "qbitai.com"), "/feed(?:/|/atom/?)?"),
        source("arxiv", "arXiv cs.AI", "https://rss.arxiv.org/rss/cs.AI",
            Set.of("rss.arxiv.org", "export.arxiv.org", "arxiv.org", "www.arxiv.org"), "/rss/[A-Za-z0-9.+_-]+"),
        source("ithome", "IT之家 AI", "https://www.ithome.com/rss/",
            Set.of("www.ithome.com", "ithome.com"), "/rss/?"),
        source("openai", "OpenAI News", "https://openai.com/news/rss.xml",
            Set.of("openai.com"), "/news/rss[.]xml"),
        source("deepmind", "Google DeepMind", "https://deepmind.google/blog/rss.xml",
            Set.of("deepmind.google"), "/blog/rss[.]xml")
    );

    private SourceCatalog() {}

    private static Source source(String id, String name, String feedUrl, Set<String> hosts, String path) {
        return new Source(id, name, feedUrl, hosts, Pattern.compile(path));
    }

    public static List<Source> all() { return SOURCES; }

    public static Optional<Source> find(String id) {
        return SOURCES.stream().filter(source -> source.id().equals(id)).findFirst();
    }
}

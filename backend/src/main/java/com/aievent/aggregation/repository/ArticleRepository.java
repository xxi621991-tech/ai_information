// 提供文章的查询和保存入口，支持按 URL 去重键、事件和来源查找报道。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.Article;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface ArticleRepository extends JpaRepository<Article, Long> {
    java.util.Optional<Article> findByUrlHash(String urlHash);
    List<Article> findAllByEventIdOrderByCollectedAtAsc(Long eventId);
}



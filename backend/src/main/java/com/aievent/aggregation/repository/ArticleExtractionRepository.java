// 按文章编号读取保存过的提取结果，供增量提取和事件详情拼装使用。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.ArticleExtraction;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ArticleExtractionRepository extends JpaRepository<ArticleExtraction,Long> {}

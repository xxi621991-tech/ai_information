// 通过来源编号查询启停、RSS 地址和最新采集状态。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.NewsSource;
import org.springframework.data.jpa.repository.JpaRepository;
public interface NewsSourceRepository extends JpaRepository<NewsSource, String> {}


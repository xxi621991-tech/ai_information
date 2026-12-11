// 访问事件表，包括公开信息流使用的有效事件和用于兼容旧链接的合并记录。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
public interface EventRepository extends JpaRepository<Event, Long> {
    List<Event> findAllByOrderByPublishedAtDesc();
    Optional<Event> findByTitleKey(String titleKey);
}


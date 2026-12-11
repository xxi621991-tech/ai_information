// 访问采集任务日志，支持读取近期任务与任务状态。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.CollectionRun;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface CollectionRunRepository extends JpaRepository<CollectionRun, Long> {
    List<CollectionRun> findTop50ByOrderByStartedAtDesc();
}


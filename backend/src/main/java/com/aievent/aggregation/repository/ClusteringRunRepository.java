// 访问聚类任务日志，支持读取近期任务或查找某个预览。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.ClusteringRun;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface ClusteringRunRepository extends JpaRepository<ClusteringRun,Long> {
    List<ClusteringRun> findTop50ByOrderByStartedAtDesc();
    boolean existsByPreviewRunIdAndStatus(Long previewRunId,String status);
}



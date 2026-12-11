// 访问结构化提取任务表，供启动恢复和管理员查询使用。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.ExtractionRun;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface ExtractionRunRepository extends JpaRepository<ExtractionRun,Long> {List<ExtractionRun> findTop50ByOrderByStartedAtDesc();}

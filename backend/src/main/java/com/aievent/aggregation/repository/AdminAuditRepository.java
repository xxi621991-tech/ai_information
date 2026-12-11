// 封装审计日志检索，把操作类型和分页条件交给数据库处理。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.AdminAuditLog;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.domain.*;
import org.springframework.data.repository.query.Param;
public interface AdminAuditRepository extends JpaRepository<AdminAuditLog,Long> {
    @Query("select a from AdminAuditLog a where (:action='' or a.action=:action)")
    Page<AdminAuditLog> search(@Param("action") String action,Pageable page);
}

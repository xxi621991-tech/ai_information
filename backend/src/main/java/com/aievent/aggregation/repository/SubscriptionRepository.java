// 读写订阅表，并支持用户分页、运营筛选和事件合并时批量加载关联订阅。
package com.aievent.aggregation.repository;
import com.aievent.aggregation.entity.Subscription;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.domain.*;
import org.springframework.data.repository.query.Param;
import java.util.*;
public interface SubscriptionRepository extends JpaRepository<Subscription,Long> {
    Optional<Subscription> findByUserIdAndEventId(Long userId,Long eventId);
    @Query("select s from Subscription s where s.user.id=:userId and s.active=true and s.mergedIntoSubscriptionId is null")
    Page<Subscription> activeForUser(@Param("userId") Long userId,Pageable page);
    @Query("select s from Subscription s where s.user.id=:userId and s.active=true and s.mergedIntoSubscriptionId is null order by s.id")
    List<Subscription> activeForUser(@Param("userId") Long userId);
    @Query("select s from Subscription s where (:email='' or lower(s.user.email) like lower(concat('%',:email,'%'))) and (:eventId is null or s.event.id=:eventId or s.event.mergedIntoId=:eventId) and (:active is null or s.active=:active)")
    Page<Subscription> search(@Param("email") String email,@Param("eventId") Long eventId,@Param("active") Boolean active,Pageable page);
    List<Subscription> findAllByEventIdInOrderByIdAsc(Collection<Long> ids);
    List<Subscription> findAllByMergedIntoSubscriptionIdIn(Collection<Long> ids);
    long countByActiveTrueAndMergedIntoSubscriptionIdIsNull();
}

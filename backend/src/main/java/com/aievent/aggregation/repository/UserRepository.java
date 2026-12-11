// 按邮箱、编号或筛选条件读写用户，管理员状态变更时还会锁定相关记录。
package com.aievent.aggregation.repository;

import com.aievent.aggregation.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.domain.*;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.role=:role order by u.id")
    List<User> lockAdministrators(@Param("role") User.Role role);
    @Query("select u from User u where (:email='' or lower(u.email) like lower(concat('%',:email,'%'))) and (:enabled is null or u.enabled=:enabled)")
    Page<User> search(@Param("email") String email,@Param("enabled") Boolean enabled,Pageable page);
}

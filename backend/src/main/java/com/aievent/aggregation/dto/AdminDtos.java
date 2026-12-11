// 整理后台接口使用的输入和输出格式。
// 前端收到的是定义好的字段，服务层继续操作数据库实体。
package com.aievent.aggregation.dto;
import com.aievent.aggregation.entity.*;
import java.time.Instant;
import java.util.List;
public final class AdminDtos {
    private AdminDtos() {}
    public record PageResult<T>(List<T> items,long total,int page,int size) {}
    public record UserResponse(Long id,String email,String role,boolean enabled,Instant createdAt) {
        public static UserResponse from(User user){return new UserResponse(user.getId(),user.getEmail(),user.getRole().name(),user.isEnabled(),user.getCreatedAt());}
    }
    public record EnabledRequest(Boolean enabled) {}
    public record ActiveRequest(Boolean active) {}
    public record SubscriptionResponse(Long id,Long eventId,boolean active,Instant createdAt,Instant updatedAt,
        EventResponse event,Long userId,String userEmail,Long mergedIntoSubscriptionId) {}
    public record AuditResponse(Long id,Long actorUserId,String actorEmail,String action,String targetType,String targetId,String detail,Instant createdAt) {
        public static AuditResponse from(AdminAuditLog log){return new AuditResponse(log.getId(),log.getActorUserId(),log.getActorEmail(),log.getAction(),log.getTargetType(),log.getTargetId(),log.getDetail(),log.getCreatedAt());}
    }
    public record Overview(long users,long enabledUsers,long disabledUsers,long articles,long events,long subscriptions,long sources,long enabledSources) {}
}

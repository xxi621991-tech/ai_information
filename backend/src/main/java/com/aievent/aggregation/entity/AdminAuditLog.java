// 存储一条管理员操作记录，包含操作者、动作、对象和摘要。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity @Table(name="admin_audit_logs",indexes=@Index(name="idx_audit_created",columnList="created_at"))
public class AdminAuditLog {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    private Long actorUserId;
    @Column(nullable=false,length=160) private String actorEmail;
    @Column(nullable=false,length=64) private String action;
    @Column(nullable=false,length=64) private String targetType;
    @Column(nullable=false,length=100) private String targetId;
    @Column(nullable=false,length=600) private String detail;
    @Column(nullable=false,updatable=false) private Instant createdAt;
    protected AdminAuditLog() {}
    public AdminAuditLog(Long actorUserId,String actorEmail,String action,String targetType,String targetId,String detail){
        this.actorUserId=actorUserId;this.actorEmail=limit(actorEmail,160);this.action=limit(action,64);
        this.targetType=limit(targetType,64);this.targetId=limit(targetId,100);this.detail=limit(detail,600);createdAt=Instant.now();
    }
    private static String limit(String value,int max){String s=value==null?"":value;return s.substring(0,Math.min(max,s.length()));}
    public Long getId(){return id;} public Long getActorUserId(){return actorUserId;} public String getActorEmail(){return actorEmail;}
    public String getAction(){return action;} public String getTargetType(){return targetType;} public String getTargetId(){return targetId;}
    public String getDetail(){return detail;} public Instant getCreatedAt(){return createdAt;}
}

// 保存一个用户与一个事件的关注关系。
// 取消和合并时可以保留原订阅记录，便于恢复和审计。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity @Table(name="subscriptions",uniqueConstraints=@UniqueConstraint(name="uq_subscription_user_event",columnNames={"user_id","event_id"}),indexes={@Index(name="idx_subscription_user",columnList="user_id"),@Index(name="idx_subscription_event",columnList="event_id")})
public class Subscription {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="user_id",nullable=false) private User user;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="event_id",nullable=false) private Event event;
    @Column(nullable=false) private boolean active=true;
    private Long mergedIntoSubscriptionId;
    @Column(nullable=false) private Instant createdAt;
    @Column(nullable=false) private Instant updatedAt;
    protected Subscription() {}
    public Subscription(User user,Event event){this.user=user;this.event=event;createdAt=Instant.now();updatedAt=createdAt;}
    @PrePersist void created(){if(createdAt==null)createdAt=Instant.now();if(updatedAt==null)updatedAt=createdAt;}
    @PreUpdate void updated(){updatedAt=Instant.now();}
    public Long getId(){return id;} public User getUser(){return user;} public Event getEvent(){return event;} public boolean isActive(){return active;}
    public Instant getCreatedAt(){return createdAt;} public Instant getUpdatedAt(){return updatedAt;} public Long getMergedIntoSubscriptionId(){return mergedIntoSubscriptionId;}
    public void setActive(boolean active){this.active=active;} public void setEvent(Event event){this.event=event;}
    public void setCreatedAt(Instant createdAt){this.createdAt=createdAt;} public void setMergedIntoSubscriptionId(Long id){mergedIntoSubscriptionId=id;}
}

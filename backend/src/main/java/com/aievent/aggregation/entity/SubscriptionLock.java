// 数据库中的固定锁记录。
// 订阅操作与事件合并用它协调写入顺序。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
@Entity @Table(name="subscription_locks")
public class SubscriptionLock {
    @Id private Long id;
    public SubscriptionLock() {} public SubscriptionLock(Long id){this.id=id;}
    public Long getId(){return id;}
}

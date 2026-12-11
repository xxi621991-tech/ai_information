// 串行化订阅写入与事件归并。
// 事务拿到数据库锁后再读写，防止同时点击订阅和合并互相覆盖。
package com.aievent.aggregation.service;
import com.aievent.aggregation.entity.SubscriptionLock;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
@Service
public class SubscriptionConcurrencyGuard {
    private final EntityManager em;private final PlatformTransactionManager transactions;
    public SubscriptionConcurrencyGuard(EntityManager em,PlatformTransactionManager transactions){this.em=em;this.transactions=transactions;}
    @PostConstruct void initialize(){new TransactionTemplate(transactions).executeWithoutResult(status->{if(em.find(SubscriptionLock.class,1L)==null)em.persist(new SubscriptionLock(1L));});}
    @Transactional(propagation=Propagation.MANDATORY)
    public void lock(){em.find(SubscriptionLock.class,1L,LockModeType.PESSIMISTIC_WRITE);}
}

// 统计后台首页使用的数量，例如账户、文章、有效事件、订阅和启用来源。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.AdminDtos.Overview;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class AdminOverviewService {
    private final EntityManager em;
    public AdminOverviewService(EntityManager em){this.em=em;}
    private long count(String query){return em.createQuery(query,Long.class).getSingleResult();}
    @Transactional(readOnly=true)
    public Overview get(){long total=count("select count(u) from User u");long enabled=count("select count(u) from User u where u.enabled=true");return new Overview(total,enabled,total-enabled,count("select count(a) from Article a"),count("select count(e) from Event e where e.mergedIntoId is null"),count("select count(s) from Subscription s where s.active=true and s.mergedIntoSubscriptionId is null"),count("select count(n) from NewsSource n"),count("select count(n) from NewsSource n where n.enabled=true"));}
}

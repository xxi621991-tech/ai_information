// 准备采集需要的数据库初始状态。
// 启动时补齐缺失来源，整理上次中断的任务，刷新事件统计，并按运行配置初始化管理员。
package com.aievent.aggregation.config;

import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.*;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class CollectionConfiguration {
    @Bean
    CommandLineRunner initializeCollection(NewsSourceRepository sources, CollectionRunRepository runs, UserRepository users, PasswordEncoder encoder,
                                          ClusteringRunRepository clusteringRuns, ExtractionRunRepository extractionRuns,EventRepository events, com.aievent.aggregation.service.EventAggregationService aggregation,
                                          @Value("${app.admin.email:}") String email, @Value("${app.admin.password:}") String password) {
        return args -> {
            for (var definition : SourceCatalog.all()) {
                if (!sources.existsById(definition.id())) {
                    sources.save(new NewsSource(definition.id(), definition.name(), definition.feedUrl()));
                }
            }
            for (CollectionRun run : runs.findAll()) {
                if ("QUEUED".equals(run.getStatus()) || "RUNNING".equals(run.getStatus())) {
                    run.add(0,0,0,1,"服务重启，上一轮采集未完成"); run.finish("FAILED"); runs.save(run);
                }
            }
            for (ClusteringRun run : clusteringRuns.findAll()) {
                if ("QUEUED".equals(run.getStatus()) || "RUNNING".equals(run.getStatus())) {
                    run.finish("FAILED","服务重启，上一轮语义任务未完成，未自动恢复旧计划"); clusteringRuns.save(run);
                }
            }
            for (ExtractionRun run:extractionRuns.findAll()) {
                if("QUEUED".equals(run.getStatus())||"RUNNING".equals(run.getStatus())) {run.finish("FAILED","服务重启，上一轮结构化提取未完成，未写入半批结果");extractionRuns.save(run);}
            }
            for (Event event : events.findAll()) if (event.getMergedIntoId()==null) aggregation.refresh(event);
            if (!email.isBlank() && !password.isBlank()) {
                String normalized = email.strip().toLowerCase(java.util.Locale.ROOT);
                if (password.length() < 12 || !normalized.contains("@")) throw new IllegalStateException("管理员需有效邮箱和至少12位密码");
                if (users.findByEmailIgnoreCase(normalized).isEmpty()) {
                    User admin = new User(); admin.setEmail(normalized); admin.setPassword(encoder.encode(password)); admin.setRole(User.Role.ADMIN); users.save(admin);
                }
            } else if (!email.isBlank() || !password.isBlank()) throw new IllegalStateException("需同时配置 ADMIN_EMAIL 与 ADMIN_PASSWORD");
        };
    }
}

// 决定何时开始采集。
// 常规模式安装首次延迟和固定间隔，低内存补采模式只执行一轮再关闭应用。
package com.aievent.aggregation.config;

import com.aievent.aggregation.entity.CollectionRun;
import com.aievent.aggregation.service.CollectionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.collector.schedule-enabled", havingValue = "true", matchIfMissing = true)
class CollectionSchedulingConfiguration {
    @Bean
    ThreadPoolTaskScheduler collectionTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("collection-schedule-");
        return scheduler;
    }

    @Bean
    CollectionSchedule collectionSchedule(CollectionService service,
                                          @Qualifier("collectionTaskScheduler") ThreadPoolTaskScheduler scheduler,
                                          ConfigurableApplicationContext context,
                                          @Value("${app.collector.initial-delay-ms:60000}") long initialDelay,
                                          @Value("${app.collector.interval-ms:3600000}") long interval,
                                          @Value("${app.collector.default-limit:4}") int limit,
                                          @Value("${app.collector.run-once-and-exit:false}") boolean runOnceAndExit,
                                          @Value("${app.collector.exit-jvm:true}") boolean exitJvm) {
        return new CollectionSchedule(service, scheduler, context, initialDelay, interval, limit, runOnceAndExit, exitJvm);
    }

    static final class CollectionSchedule {
        private static final Logger log = LoggerFactory.getLogger(CollectionSchedule.class);
        private final CollectionService service;
        private final ThreadPoolTaskScheduler scheduler;
        private final ConfigurableApplicationContext context;
        private final Duration initialDelay;
        private final Duration interval;
        private final int limit;
        private final boolean runOnceAndExit;
        private final boolean exitJvm;
        private boolean started;

        CollectionSchedule(CollectionService service, ThreadPoolTaskScheduler scheduler,
                           ConfigurableApplicationContext context,
                           long initialDelay, long interval, int limit,
                           boolean runOnceAndExit, boolean exitJvm) {
            if (initialDelay < 0 || interval <= 0 || limit < 1 || limit > 20) {
                throw new IllegalArgumentException("自动采集要求首次延迟 ≥ 0、间隔 > 0、每来源条数 1–20");
            }
            this.service = service;
            this.scheduler = scheduler;
            this.context = context;
            this.initialDelay = Duration.ofMillis(initialDelay);
            this.interval = Duration.ofMillis(interval);
            this.limit = limit;
            this.runOnceAndExit = runOnceAndExit;
            this.exitJvm = exitJvm;
        }

        @EventListener(ApplicationReadyEvent.class)
        // Spring 要等应用就绪才调度，保证数据库和采集服务已准备好。
        // started 防止同一个实例收到重复事件时安装两次任务。
        public synchronized void start() {
            if (started) return;
            started = true;
            // 补采模式开一个独立线程执行并等待整轮工作，结束后统一关应用。
            if (runOnceAndExit) {
                Thread worker = new Thread(this::runOnceAndShutdown, "collection-catchup-once");
                worker.setDaemon(false);
                worker.start();
                log.info("One-shot catch-up collection started: limitPerSource={}", limit);
                return;
            }
            // 常规模式按配置先等一段时间，再定期尝试启动采集任务。
            // 实际采集由 CollectionService 的工作线程执行。
            scheduler.scheduleWithFixedDelay(this::collect, scheduler.getClock().instant().plus(initialDelay), interval);
            log.info("Automatic collection scheduled: initialDelay={}, interval={}, limitPerSource={}",
                initialDelay, interval, limit);
        }

        private void collect() {
            try {
                service.startScheduled(limit);
            } catch (RuntimeException ex) {
                log.error("Could not record or start scheduled collection", ex);
            }
        }

        private void runOnceAndShutdown() {
            // 默认按失败处理。
            // 完整执行后根据任务状态设置退出码，供启动脚本或系统任务读取。
            int statusCode = 1;
            try {
                CollectionRun result = service.runOnce(limit);
                statusCode = "FAILED".equals(result.getStatus()) ? 1 : 0;
                log.info("One-shot catch-up finished: runId={}, status={}, fetched={}, inserted={}, skipped={}, errors={}",
                    result.getId(), result.getStatus(), result.getFetchedCount(),
                    result.getInsertedCount(), result.getSkippedCount(), result.getErrorCount());
            } catch (RuntimeException ex) {
                log.error("One-shot catch-up collection failed", ex);
            } finally {
                int finalCode = statusCode;
                // 先关闭 Spring 容器，让连接池和 H2 有机会正常收尾，再根据配置决定是否退出 JVM。
                int exitCode = SpringApplication.exit(context, () -> finalCode);
                if (exitJvm) {
                    System.exit(exitCode);
                }
            }
        }
    }
}

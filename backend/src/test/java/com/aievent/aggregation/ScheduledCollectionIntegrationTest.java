package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.CollectionRun;
import com.aievent.aggregation.entity.CollectionRun.TriggerType;
import com.aievent.aggregation.repository.ArticleRepository;
import com.aievent.aggregation.repository.CollectionRunRepository;
import com.aievent.aggregation.repository.NewsSourceRepository;
import com.aievent.aggregation.service.BackgroundTaskGate;
import com.aievent.aggregation.service.CollectorProcess;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:scheduled_collection;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
    "app.collector.schedule-enabled=true",
    "app.collector.initial-delay-ms=0",
    "app.collector.interval-ms=250",
    "app.collector.default-limit=2"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
class ScheduledCollectionIntegrationTest {
    @Autowired CollectionRunRepository runs;
    @Autowired ArticleRepository articles;
    @Autowired NewsSourceRepository sources;
    @Autowired BackgroundTaskGate gate;
    @Autowired MockMvc mvc;

    @Test
    void recurringScheduleUsesInitializedSourcesAndRecordsSkippedRounds() throws Exception {
        CollectionRun first = awaitRun(run -> "SUCCESS".equals(run.getStatus()) && run.getInsertedCount() == 6);
        assertThat(first.getTriggerType()).isEqualTo(TriggerType.SCHEDULED);
        assertThat(first.getFetchedCount()).isEqualTo(6);
        assertThat(first.getMessages()).contains("qbitai", "arxiv", "huggingface", "ithome", "openai", "deepmind");

        CollectionRun repeated = awaitRun(run -> run.getId() > first.getId() && "SUCCESS".equals(run.getStatus()));
        assertThat(repeated.getInsertedCount()).isZero();
        assertThat(repeated.getSkippedCount()).isEqualTo(6);
        assertThat(articles.count()).isEqualTo(6);

        long waitUntil = System.nanoTime() + java.time.Duration.ofSeconds(8).toNanos();
        while (!gate.tryAcquire()) {
            assertThat(System.nanoTime()).isLessThan(waitUntil);
            Thread.sleep(20);
        }
        CollectionRun busy;
        try {
            busy = awaitRun(run -> run.getId() > repeated.getId() && "SKIPPED".equals(run.getStatus()));
            assertThat(busy.getMessages()).contains("已有后台任务");
            assertThat(busy.getErrorCount()).isZero();
            for (var source : sources.findAll()) {
                source.configure(source.getName(), source.getFeedUrl(), false);
                sources.saveAndFlush(source);
            }
        } finally {
            gate.release();
        }

        CollectionRun noSources = awaitRun(run -> run.getId() > busy.getId()
            && "SKIPPED".equals(run.getStatus()) && run.getMessages().contains("没有启用的数据源"));
        mvc.perform(get("/api/admin/collection-runs/{id}", noSources.getId()).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.triggerType").value("SCHEDULED"))
            .andExpect(jsonPath("$.status").value("SKIPPED"));
    }

    private CollectionRun awaitRun(Predicate<CollectionRun> matches) throws InterruptedException {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(8).toNanos();
        do {
            var result = runs.findAll().stream().filter(matches).findFirst();
            if (result.isPresent()) return result.get();
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("未在限时内写入预期的自动采集记录");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureCollectorConfiguration {
        @Bean
        @Primary
        CollectorProcess scheduledFixtureCollector() throws Exception {
            CollectorProcess collector = mock(CollectorProcess.class);
            when(collector.collect(anyString(), anyInt())).thenAnswer(call -> {
                String sourceId = call.getArgument(0);
                int limit = call.getArgument(1);
                assertThat(limit).isEqualTo(2);
                var article = new CollectorResult.CollectedArticle("Fixture " + sourceId,
                    "https://example.com/" + sourceId, Instant.parse("2026-11-25T03:00:00Z"),
                    "", "Schedule fixture", null, "summary_only", "paper", null);
                return new CollectorResult(sourceId, "", "", Instant.now(), "success", List.of(article), List.of());
            });
            return collector;
        }
    }
}

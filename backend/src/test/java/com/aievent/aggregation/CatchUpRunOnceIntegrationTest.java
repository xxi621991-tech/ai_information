package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.service.CollectorProcess;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CatchUpRunOnceIntegrationTest {
    private static final String JDBC_URL = "jdbc:h2:mem:catchup_once_test;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
    private static final AtomicInteger CALLS = new AtomicInteger();

    @Test
    void runOnceAndExitExecutesSingleHighLimitCatchUpAndClosesContextCleanly() throws Exception {
        CALLS.set(0);
        ConfigurableApplicationContext context = new SpringApplicationBuilder(
            AiEventAggregationApplication.class, FixtureCollectorConfig.class)
            .profiles("test")
            .run(
                "--server.port=0",
                "--spring.datasource.url=" + JDBC_URL,
                "--spring.jpa.hibernate.ddl-auto=update",
                "--app.collector.schedule-enabled=true",
                "--app.collector.run-once-and-exit=true",
                "--app.collector.exit-jvm=false",
                "--app.collector.default-limit=12",
                "--app.semantic.auto-enabled=false",
                "--app.extraction.auto-enabled=false"
            );

        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (context.isActive() && System.nanoTime() < deadline) {
                Thread.sleep(30);
            }
            assertThat(context.isActive()).isFalse();
            assertThat(CALLS.get()).isEqualTo(6);

            try (Connection conn = DriverManager.getConnection(JDBC_URL, "sa", "");
                 Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT trigger_type, status, fetched_count, inserted_count, skipped_count, error_count FROM collection_runs")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString("trigger_type")).isEqualTo("SCHEDULED");
                    assertThat(rs.getString("status")).isEqualTo("SUCCESS");
                    assertThat(rs.getInt("fetched_count")).isEqualTo(6);
                    assertThat(rs.getInt("inserted_count")).isEqualTo(6);
                    assertThat(rs.getInt("skipped_count")).isZero();
                    assertThat(rs.getInt("error_count")).isZero();
                    assertThat(rs.next()).isFalse();
                }
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM articles")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isEqualTo(6);
                }
            }
        } finally {
            if (context.isActive()) {
                context.close();
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureCollectorConfig {
        @Bean
        @Primary
        CollectorProcess catchUpFixtureCollector() throws Exception {
            CollectorProcess collector = mock(CollectorProcess.class);
            when(collector.collect(anyString(), anyInt())).thenAnswer(call -> {
                String sourceId = call.getArgument(0);
                int limit = call.getArgument(1);
                assertThat(limit).isEqualTo(12);
                CALLS.incrementAndGet();
                var article = new CollectorResult.CollectedArticle(
                    "Catch-up " + sourceId,
                    "https://example.com/catchup/" + sourceId,
                    Instant.parse("2026-12-07T16:00:00Z"),
                    "",
                    "Catch-up fixture summary",
                    null,
                    "summary_only",
                    "industry",
                    null
                );
                return new CollectorResult(sourceId, "", "", Instant.now(), "success", List.of(article), List.of());
            });
            return collector;
        }
    }
}

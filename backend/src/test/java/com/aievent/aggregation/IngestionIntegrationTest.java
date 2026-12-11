package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:ingestion_tests;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IngestionIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired IngestionService ingestion;
    @Autowired CollectionService collections;
    @Autowired ArticleRepository articles;
    @Autowired EventRepository events;
    @Autowired ObjectMapper mapper;
    @MockBean CollectorProcess collector;

    CollectorResult fixture() throws Exception {
        try (var input=getClass().getResourceAsStream("/fixtures/qbitai.json")) {
            return mapper.readValue(input,CollectorResult.class);
        }
    }
    @BeforeEach void clear() { articles.deleteAll(); events.deleteAll(); reset(collector); }

    @Test void actualPublicFeedSnapshotImportsOnceAndShowsArticleDetail() throws Exception {
        CollectorResult result=fixture();
        var first=ingestion.ingest("qbitai",result);
        var second=ingestion.ingest("qbitai",result);
        assertThat(first.inserted()).isEqualTo(result.articles().size());
        assertThat(second.inserted()).isZero();
        assertThat(second.skipped()).isEqualTo(result.articles().size());
        assertThat(articles.count()).isEqualTo(result.articles().size());
        var article=articles.findAll().get(0);
        var source=result.articles().stream().filter(a->a.title().equals(article.getTitle())).findFirst().orElseThrow();
        mvc.perform(get("/api/events/"+article.getEvent().getId()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sources").value(1))
            .andExpect(jsonPath("$.articles[0].sourceName").value("量子位"))
            .andExpect(jsonPath("$.articles[0].content").value(source.content()))
            .andExpect(jsonPath("$.articles[0].url").value(article.getUrl()))
            .andExpect(jsonPath("$.articles[0].publishedAt").value(source.publishedAt().toString()));
    }

    @Test void unknownPublicationRemainsNullAndDateFiltersExcludeIt() throws Exception {
        var row=new CollectorResult.CollectedArticle("Missing publication fixture","https://huggingface.co/blog/fixture?utm_source=test",null,"","真实测试摘要",null,"summary_only","paper",null);
        var result=new CollectorResult("huggingface","Hugging Face Blog","",Instant.now(),"partial",List.of(row),List.of());
        ingestion.ingest("huggingface",result);
        assertThat(articles.findAll().get(0).getPublishedAt()).isNull();
        mvc.perform(get("/api/events")).andExpect(status().isOk()).andExpect(jsonPath("$[0].publishedAt").doesNotExist())
            .andExpect(jsonPath("$[0].time").value("发布时间未知"));
        mvc.perform(get("/api/events").param("date","month")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test void canonicalUrlTrackingParametersDoNotCreateDuplicates() {
        assertThat(IngestionService.canonicalUrl("https://EXAMPLE.com:443/news/?utm_source=rss&b=2&a=1#section"))
            .isEqualTo("https://example.com/news?a=1&b=2");
    }

    @Test void dateRangeIncludesWholeShanghaiDayAndValidatesInput() throws Exception {
        Instant time=LocalDate.of(2026,11,25).atTime(23,59,59).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
        var row=new CollectorResult.CollectedArticle("Date boundary fixture","https://huggingface.co/blog/boundary",time,"正文","摘要",null,"full","paper",null);
        ingestion.ingest("huggingface",new CollectorResult("huggingface","","",Instant.now(),"success",List.of(row),List.of()));
        mvc.perform(get("/api/events").param("dateFrom","2026-11-25").param("dateTo","2026-11-25"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/events").param("dateFrom","2026-11-26").param("dateTo","2026-11-26"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/events").param("dateFrom","2026-11-26").param("dateTo","2026-11-25")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/events").param("dateFrom","bad-date")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/events/999999")).andExpect(status().isNotFound());
    }

    @Test void adminEndpointsRejectAnonymousAndUser() throws Exception {
        mvc.perform(get("/api/admin/collection-runs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/collection-runs").with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/collection-runs").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(post("/api/admin/collection-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content("{\"sourceId\":\"unknown\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/collection-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content("{\"limit\":100}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/events").contentType(APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/sources")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(6));
    }

    @Test void sourceFailureIsRecordedAndOtherSourcesStillImport() throws Exception {
        when(collector.collect(eq("qbitai"),anyInt())).thenReturn(fixture());
        when(collector.collect(eq("huggingface"),anyInt())).thenThrow(new java.io.IOException("fixture timeout"));
        when(collector.collect(eq("arxiv"),anyInt())).thenReturn(new CollectorResult("arxiv","","",Instant.now(),"failed",List.of(),List.of(new CollectorResult.CollectionError("","fixture error"))));
        for (String source : List.of("ithome", "openai", "deepmind")) {
            when(collector.collect(eq(source), anyInt()))
                .thenReturn(new CollectorResult(source, "", "", Instant.now(), "success", List.of(), List.of()));
        }
        var started=collections.start(null,2);
        CollectionRun finished=awaitTerminal(started.getId());
        assertThat(finished.getStatus()).isEqualTo("PARTIAL");
        assertThat(finished.getInsertedCount()).isEqualTo(2);
        assertThat(finished.getErrorCount()).isGreaterThanOrEqualTo(2);
        assertThat(finished.getMessages()).contains("fixture timeout","qbitai");
    }

    @Test void overlappingRunsAreRejected() throws Exception {
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        when(collector.collect(eq("qbitai"),anyInt())).thenAnswer(invocation->{ entered.countDown(); release.await(3,TimeUnit.SECONDS); return fixture(); });
        var started=collections.start("qbitai",2);
        try {
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            mvc.perform(post("/api/admin/collection-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content("{\"sourceId\":\"qbitai\"}")).andExpect(status().isConflict());
        } finally { release.countDown(); awaitTerminal(started.getId()); }
    }

    @Test void repeatedUrlUpgradesSummaryToFullAndNeverRegresses() throws Exception {
        String url = "https://huggingface.co/blog/enrichment-fixture";
        var teaser = new CollectorResult.CollectedArticle("Enrichment fixture", url + "?utm_source=first",
            null, "", "初次摘要", null, "summary_only", "paper", null);
        var first = ingestion.ingest("huggingface", new CollectorResult("huggingface", "", "", Instant.now(),
            "partial", List.of(teaser), List.of()));
        Article original = articles.findAll().get(0);
        Long articleId = original.getId(), eventId = original.getEvent().getId();
        Instant collectedAt = original.getCollectedAt();
        Instant publishedAt = Instant.parse("2026-11-24T03:00:00Z");
        var full = new CollectorResult.CollectedArticle("Enrichment fixture", url, publishedAt,
            "这是后续抓取成功后取得的完整正文，测试验证同一篇文章可以补全。", "完整正文对应摘要",
            "https://huggingface.co/front/assets/cover.png", "full", "paper", "Fixture Author");
        var second = ingestion.ingest("huggingface", new CollectorResult("huggingface", "", "", Instant.now(),
            "success", List.of(full), List.of()));
        assertThat(first.inserted()).isEqualTo(1);
        assertThat(second.inserted()).isZero();
        assertThat(second.skipped()).isEqualTo(1);
        assertThat(second.messages()).contains("已补全文章: " + articleId);
        var third = ingestion.ingest("huggingface", new CollectorResult("huggingface", "", "", Instant.now(),
            "partial", List.of(teaser), List.of()));
        assertThat(third.inserted()).isZero();
        assertThat(articles.count()).isEqualTo(1);
        assertThat(events.count()).isEqualTo(1);
        Article stored = articles.findById(articleId).orElseThrow();
        assertThat(stored.getContent()).isEqualTo(full.content());
        assertThat(stored.getContentStatus()).isEqualTo("full");
        assertThat(stored.getSummary()).isEqualTo(full.summary());
        assertThat(stored.getCollectedAt()).isEqualTo(collectedAt);
        assertThat(stored.getAuthor()).isEqualTo(full.author());
        assertThat(stored.getPublishedAt()).isEqualTo(publishedAt);
        mvc.perform(get("/api/events/" + eventId)).andExpect(status().isOk())
            .andExpect(jsonPath("$.coverImageUrl").value(full.coverImageUrl()))
            .andExpect(jsonPath("$.summary").value(full.summary()))
            .andExpect(jsonPath("$.publishedAt").value(publishedAt.toString()))
            .andExpect(jsonPath("$.sources").value(1))
            .andExpect(jsonPath("$.articles[0].id").value(articleId))
            .andExpect(jsonPath("$.articles[0].contentStatus").value("full"));
    }

    private CollectionRun awaitTerminal(Long id) throws Exception {
        for(int i=0;i<100;i++) {
            CollectionRun run=collections.get(id);
            if(List.of("SUCCESS","PARTIAL","FAILED").contains(run.getStatus())) return run;
            Thread.sleep(50);
        }
        throw new AssertionError("采集测试任务未及时结束");
    }
}



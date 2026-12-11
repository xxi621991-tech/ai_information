package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.dto.SemanticDtos;
import com.aievent.aggregation.entity.Article;
import com.aievent.aggregation.repository.ArticleRepository;
import com.aievent.aggregation.repository.EventRepository;
import com.aievent.aggregation.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Synthetic acceptance fixtures only: no real news or formal database is modified.
 * The semantic Python process, pinned ONNX model and merge transaction are real.
 * Only external image transport/DNS are mocked to keep this test entirely offline.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:real_semantic_acceptance;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
    "app.semantic.auto-enabled=false",
    "app.collector.schedule-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named = "SEMANTIC_REAL_TEST", matches = "true")
class RealSemanticIntegrationTest {
    @TempDir static Path coverCache;

    @DynamicPropertySource
    static void localPaths(DynamicPropertyRegistry properties) {
        properties.add("app.semantic.python", () -> setting("APP_SEMANTIC_PYTHON", "../collector/.venv/Scripts/python.exe"));
        properties.add("app.semantic.script", () -> setting("APP_SEMANTIC_SCRIPT", "../collector/semantic_cluster.py"));
        properties.add("app.semantic.model-dir", () -> setting("APP_SEMANTIC_MODEL_DIR", "./data/semantic-model"));
        properties.add("app.covers.directory", () -> coverCache.toString());
    }

    static String setting(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired IngestionService ingestion;
    @Autowired ArticleRepository articles;
    @Autowired EventRepository events;
    @Autowired BackgroundTaskGate gate;
    @MockBean CoverTransport coverTransport;
    @MockBean CoverDnsResolver dns;

    @Test
    void realOnnxPreviewThenApplyMergesParaphrasesPreservesVersionsAliasesAndRecrawl() throws Exception {
        articles.deleteAll();
        events.deleteAll();
        Instant firstTime = Instant.parse("2026-11-25T01:00:00Z");
        var first = fixture(
            "OpenAI launches GPT-4o with real-time voice and vision",
            "https://huggingface.co/blog/synthetic-semantic-release-a",
            "OpenAI has released GPT-4o, combining real-time text, audio and image interaction in a single multimodal model.",
            "SYNTHETIC ACCEPTANCE FIXTURE A. This short body is not a real news report.",
            firstTime, null);
        var second = fixture(
            "GPT-4o released by OpenAI for real-time voice and vision",
            "https://www.qbitai.com/2026/11/99000001.html",
            "GPT-4o is now available from OpenAI. The multimodal model combines real-time text, audio and image interaction.",
            "SYNTHETIC ACCEPTANCE FIXTURE B. This distinct short body deliberately avoids exact-content deduplication.",
            firstTime.plusSeconds(3600),
            "https://i.qbitai.com/wp-content/uploads/2026/11/synthetic-semantic-cover.png");
        var otherVersion = fixture(
            "OpenAI launches GPT-4.5 with real-time voice and vision",
            "https://huggingface.co/blog/synthetic-semantic-other-version",
            "OpenAI has released GPT-4.5, combining text, audio and image interaction in a newer multimodal model.",
            "SYNTHETIC ACCEPTANCE FIXTURE C. Another model version must remain a separate event.",
            firstTime.plusSeconds(7200), null);
        var hf = result("huggingface", List.of(first, otherVersion));
        var qbit = result("qbitai", List.of(second));

        ingestion.ingest("huggingface", hf);
        ingestion.ingest("qbitai", qbit);
        List<Long> originalArticleIds = articles.findAll().stream().map(Article::getId).toList();
        Map<String, Long> oldEvents = new HashMap<>();
        articles.findAll().forEach(article -> oldEvents.put(article.getUrl(), article.getEvent().getId()));
        Long firstEvent = oldEvents.get(first.url());
        Long secondEvent = oldEvents.get(second.url());
        Long separateEvent = oldEvents.get(otherVersion.url());
        assertThat(firstEvent).isNotEqualTo(secondEvent);
        assertThat(articles.count()).isEqualTo(3);
        mvc.perform(get("/api/events")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));

        JsonNode started = postAdmin(Map.of("dryRun", true, "threshold", 0.84, "windowHours", 168));
        JsonNode preview = await(started.path("id").asLong());
        assertThat(preview.path("status").asText()).withFailMessage("Real model preview failed: %s", preview).isEqualTo("SUCCESS");
        assertThat(preview.path("modelId").asText()).isEqualTo(SemanticDtos.MODEL_ID);
        assertThat(preview.path("modelRevision").asText()).isEqualTo(SemanticDtos.MODEL_REVISION);
        assertThat(preview.path("algorithmVersion").asText()).isEqualTo(SemanticDtos.ALGORITHM);
        assertThat(preview.path("articleCount").asInt()).isEqualTo(3);
        assertThat(preview.path("currentEventCount").asInt()).isEqualTo(3);
        assertThat(preview.path("projectedEventCount").asInt()).isEqualTo(2);
        assertThat(preview.path("mergeCount").asInt()).isEqualTo(1);
        assertThat(StreamSupport.stream(preview.path("decisions").spliterator(), false)
            .anyMatch(decision -> "semantic".equals(decision.path("method").asText())
                && decision.path("score").asDouble() >= 0.84)).isTrue();
        // A preview must not mutate the currently visible event memberships.
        mvc.perform(get("/api/events")).andExpect(jsonPath("$.length()").value(3));
        assertThat(articles.findAll().stream().map(article -> article.getEvent().getId()).distinct().count()).isEqualTo(3);

        JsonNode applying = postAdmin(Map.of("dryRun", false, "previewRunId", preview.path("id").asLong()));
        JsonNode applied = await(applying.path("id").asLong());
        assertThat(applied.path("status").asText()).withFailMessage("Real model apply failed: %s", applied).isEqualTo("SUCCESS");
        Long canonical = Math.min(firstEvent, secondEvent);
        mvc.perform(get("/api/events")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        for (Long oldId : List.of(firstEvent, secondEvent)) {
            mvc.perform(get("/api/events/" + oldId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(canonical))
                .andExpect(jsonPath("$.articleCount").value(2))
                .andExpect(jsonPath("$.sources").value(2))
                .andExpect(jsonPath("$.articles.length()").value(2));
        }
        mvc.perform(get("/api/events/" + separateEvent)).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(separateEvent))
            .andExpect(jsonPath("$.articleCount").value(1));
        assertThat(articles.findAll()).extracting(Article::getId).containsExactlyInAnyOrderElementsOf(originalArticleIds);
        assertThat(events.count()).isEqualTo(3); // The alias event row is retained, not deleted.
        assertThat(events.findById(Math.max(firstEvent, secondEvent)).orElseThrow().getMergedIntoId()).isEqualTo(canonical);

        when(dns.resolve(anyString())).thenReturn(new InetAddress[] {InetAddress.getByAddress(new byte[] {8, 8, 8, 8})});
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", image);
        byte[] png = image.toByteArray();
        when(coverTransport.fetch(any(), any())).thenAnswer(call ->
            new CoverTransport.Response(200, "image/png", png.length, new ByteArrayInputStream(png)));
        mvc.perform(get("/api/events/" + secondEvent + "/cover")).andExpect(status().isOk())
            .andExpect(content().contentType("image/png")).andExpect(content().bytes(png));
        mvc.perform(get("/api/events/" + canonical + "/cover")).andExpect(status().isOk())
            .andExpect(content().bytes(png));

        var hfAgain = ingestion.ingest("huggingface", hf);
        var qbitAgain = ingestion.ingest("qbitai", qbit);
        assertThat(hfAgain.inserted() + qbitAgain.inserted()).isZero();
        assertThat(hfAgain.skipped() + qbitAgain.skipped()).isEqualTo(3);
        assertThat(articles.findAll()).extracting(Article::getId).containsExactlyInAnyOrderElementsOf(originalArticleIds);
        mvc.perform(get("/api/events")).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/events/" + secondEvent)).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(canonical)).andExpect(jsonPath("$.articles.length()").value(2));

        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("notice", "Synthetic functional acceptance only; not news or a production accuracy measurement.");
        evidence.put("modelId", preview.path("modelId").asText());
        evidence.put("modelRevision", preview.path("modelRevision").asText());
        evidence.put("previewStatus", preview.path("status").asText());
        evidence.put("applyStatus", applied.path("status").asText());
        evidence.put("articlesRetained", articles.count());
        evidence.put("visibleEvents", 2);
        evidence.put("oldAliasReadable", true);
        evidence.put("oldAliasCoverReadable", true);
        evidence.put("recrawlInserted", hfAgain.inserted() + qbitAgain.inserted());
        evidence.put("decisions", preview.path("decisions"));
        System.out.println("REAL_SEMANTIC_ACCEPTANCE " + mapper.writeValueAsString(evidence));
    }

    private CollectorResult.CollectedArticle fixture(String title, String url, String summary, String content,
                                                       Instant published, String cover) {
        return new CollectorResult.CollectedArticle(title, url, published, content, summary, cover, "full", "model", "Synthetic acceptance fixture");
    }

    private CollectorResult result(String sourceId, List<CollectorResult.CollectedArticle> rows) {
        return new CollectorResult(sourceId, "", "", Instant.now(), "success", rows, List.of());
    }

    private JsonNode postAdmin(Map<String, Object> request) throws Exception {
        String json = mvc.perform(post("/api/admin/clustering-runs").with(user("acceptance-admin").roles("ADMIN"))
                .contentType(APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return mapper.readTree(json);
    }

    private JsonNode await(Long id) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(150);
        while (System.nanoTime() < deadline) {
            String json = mvc.perform(get("/api/admin/clustering-runs/" + id).with(user("acceptance-admin").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            JsonNode state = mapper.readTree(json);
            if (List.of("SUCCESS", "FAILED").contains(state.path("status").asText()) && !gate.isBusy()) return state;
            Thread.sleep(50);
        }
        throw new AssertionError("Real semantic acceptance task timed out.");
    }
}



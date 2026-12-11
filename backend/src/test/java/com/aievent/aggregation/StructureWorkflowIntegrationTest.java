package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Independent synthetic workflows: real JWT, real stdlib extraction Python, real
 * EXACT process, separate in-memory H2, and no external collection or formal DB.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:structure_workflow_acceptance;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
    "app.extraction.auto-enabled=false",
    "app.semantic.auto-enabled=false",
    "app.collector.schedule-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StructureWorkflowIntegrationTest {
    @TempDir static Path localFiles;
    static final String PASSWORD = "StructurePassword123!";
    static final Instant PUBLISHED = Instant.parse("2026-11-25T01:00:00Z");
    static final List<String> GROUPS = List.of("organizations", "products", "eventTypes", "eventTimes", "keyFacts");

    @DynamicPropertySource
    static void localPaths(DynamicPropertyRegistry properties) {
        properties.add("app.extraction.python", () -> setting("APP_EXTRACTION_PYTHON", "../collector/.venv/Scripts/python.exe"));
        properties.add("app.extraction.script", () -> setting("APP_EXTRACTION_SCRIPT", "../collector/extract_structure.py"));
        properties.add("app.semantic.python", () -> setting("APP_SEMANTIC_PYTHON", "../collector/.venv/Scripts/python.exe"));
        properties.add("app.semantic.script", () -> setting("APP_SEMANTIC_SCRIPT", "../collector/semantic_cluster.py"));
        properties.add("app.semantic.model-dir", () -> localFiles.resolve("no-model-weights").toString());
        properties.add("app.covers.directory", () -> localFiles.resolve("covers").toString());
    }

    private static String setting(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired PasswordEncoder passwords;
    @Autowired UserRepository users;
    @Autowired ArticleRepository articles;
    @Autowired EventRepository events;
    @Autowired SubscriptionRepository subscriptions;
    @Autowired AdminAuditRepository audit;
    @Autowired NewsSourceRepository sources;
    @Autowired ClusteringRunRepository clusteringRuns;
    @Autowired ExtractionRunRepository extractionRuns;
    @Autowired ArticleExtractionRepository extractions;
    @Autowired IngestionService ingestion;
    @Autowired BackgroundTaskGate gate;
    @MockBean CollectorProcess collector;
    String adminToken, readerToken;

    @BeforeEach
    void isolatedDataAndRealHttpAuthentication() throws Exception {
        assertThat(gate.isBusy()).isFalse();
        subscriptions.deleteAll();
        audit.deleteAll();
        extractionRuns.deleteAll();
        extractions.deleteAll();
        clusteringRuns.deleteAll();
        articles.deleteAll();
        events.deleteAll();
        users.deleteAll();
        for (NewsSource source : sources.findAll()) {
            source.configure("Structure DB " + source.getId(), source.getFeedUrl(), true);
            sources.saveAndFlush(source);
        }
        User admin = new User();
        admin.setEmail("structure-admin@example.test");
        admin.setRole(User.Role.ADMIN);
        admin.setPassword(passwords.encode(PASSWORD));
        users.saveAndFlush(admin);
        adminToken = login(admin.getEmail());
        mvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("email", "structure-reader@example.test", "password", PASSWORD))))
            .andExpect(status().isCreated());
        readerToken = login("structure-reader@example.test");
    }

    @Test
    void realRulesKeepCodePointEvidencePlansAndDenialsWithoutInventedPublicationDates() throws Exception {
        String plannedTitle = "🤖OpenAI计划于2027年1月14日发布GPT-4o mini。";
        Article planned = add("huggingface", "https://huggingface.co/blog/structure-planned", plannedTitle,
            "独立合成验收样本。OpenAI计划于2027年1月14日发布GPT-4o mini。");
        Article negative = add("qbitai", "https://www.qbitai.com/2026/11/99001001.html", "OpenAI否认发布GPT-4.5。",
            "OpenAI未发布GPT-4.5。相比GPT-4o，GPT-4.5仅作为旧版本对比。");
        mvc.perform(post("/api/admin/extraction-runs").contentType(APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(auth(post("/api/admin/extraction-runs"), readerToken).contentType(APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/extraction-runs")).andExpect(status().isUnauthorized());
        mvc.perform(auth(get("/api/admin/extraction-runs"), readerToken)).andExpect(status().isForbidden());

        JsonNode run = extract(null, false);
        assertThat(run.path("articleCount").asInt()).isEqualTo(2);
        assertThat(run.path("processedCount").asInt()).isEqualTo(2);
        assertThat(run.path("extractedCount").asInt()).isEqualTo(2);
        assertThat(items(getJson("/api/admin/extraction-runs", adminToken)).stream()
            .anyMatch(r -> r.path("id").asLong() == run.path("id").asLong())).isTrue();
        JsonNode detail = detail(planned.getEvent().getId());
        JsonNode structure = detail.path("structure");
        assertThat(structure.path("status").asText()).isEqualTo("READY");
        assertThat(structure.path("method").asText()).isEqualTo("RULES");
        assertThat(structure.path("extractorVersion").asText()).isEqualTo("rules-v1");
        assertThat(structure.path("offsetUnit").asText()).isEqualTo("UNICODE_CODE_POINT");
        assertThat(items(structure.path("organizations")).stream().anyMatch(f -> "OpenAI".equals(f.path("value").asText()))).isTrue();
        assertThat(items(structure.path("organizations")).stream().flatMap(f -> items(f.path("evidence")).stream())
            .anyMatch(e -> "title".equals(e.path("field").asText()) && e.path("start").asInt() == 1
                && e.path("end").asInt() == 7 && "OpenAI".equals(e.path("quote").asText()))).isTrue();
        JsonNode product = items(structure.path("products")).stream()
            .filter(f -> "GPT-4o mini".equals(f.path("value").asText())).findFirst().orElseThrow();
        assertThat(product.path("attributes").path("version").asText()).isEqualTo("4o");
        assertThat(product.path("attributes").path("variant").asText()).isEqualTo("mini");
        assertThat(items(structure.path("eventTypes")).stream().anyMatch(f ->
            "MODEL_RELEASE".equals(f.path("value").asText()) && "PLANNED".equals(f.path("modality").asText()))).isTrue();
        assertThat(items(structure.path("eventTimes")).stream().anyMatch(f ->
            "2027-01-14".equals(f.path("normalizedValue").asText()) && "PLANNED".equals(f.path("modality").asText()))).isTrue();
        assertThat(items(structure.path("eventTimes")).stream().anyMatch(f -> "2026-11-25".equals(f.path("normalizedValue").asText()))).isFalse();
        assertThat(items(structure.path("keyFacts"))).isNotEmpty();
        int evidenceChecked = validateEveryEvidence(detail);
        JsonNode denied = detail(negative.getEvent().getId());
        assertThat(items(denied.path("structure").path("eventTypes")).stream()
            .anyMatch(f -> "REPORTED".equals(f.path("modality").asText()))).isFalse();
        assertThat(items(denied.path("structure").path("articleResults")).stream()
            .flatMap(a -> items(a.path("eventTypes")).stream())
            .anyMatch(f -> "NEGATED".equals(f.path("modality").asText()))).isTrue();
        assertThat(items(denied.path("structure").path("eventTimes"))).isEmpty();
        evidenceChecked += validateEveryEvidence(denied);
        assertThat(articles.count()).isEqualTo(2);
        assertThat(events.count()).isEqualTo(2);
        String auditJson = getJson("/api/admin/audit-logs?action=EXTRACTION_START", adminToken).toString();
        assertThat(auditJson).contains("structure-admin@example.test").doesNotContain(PASSWORD, adminToken, readerToken);
        verifyNoInteractions(collector);
        evidence("real-rules-plans-and-denials", Map.of("realJwt", true, "realPython", true,
            "evidenceSlicesChecked", evidenceChecked, "emojiOffsetsVerified", true,
            "plannedDate", "2027-01-14", "publicationDateFallback", false, "denialReportedAsOccurred", false));
    }

    @Test
    void changedArticleHidesStaleFieldsAndFiltersUntilFreshReextraction() throws Exception {
        String url = "https://huggingface.co/blog/structure-content-update";
        String title = "🤖独立合成验收：未来产品计划";
        Article article = add("huggingface", url, title, "OpenAI计划于2027年1月14日发布GPT-4o mini。");
        long eventId = article.getEvent().getId();
        extract(eventId, false);
        assertThat(filteredProducts("GPT-4o mini")).hasSize(1);
        assertThat(detail(eventId).path("structure").path("status").asText()).isEqualTo("READY");
        String replacement = "OpenAI计划于2027年2月20日发布GPT-4.5。" + "本段是更新后的独立合成验收说明，用于验证原文内容变化后的旧证据失效。".repeat(4);
        var stats = ingestion.ingest("huggingface", result("huggingface", List.of(fixture(title, url, replacement))));
        assertThat(stats.inserted()).isZero();
        assertThat(stats.skipped()).isEqualTo(1);
        JsonNode stale = detail(eventId).path("structure");
        assertThat(stale.path("status").asText()).isEqualTo("STALE");
        assertThat(stale.path("staleArticles").asInt()).isEqualTo(1);
        for (String group : GROUPS) assertThat(items(stale.path(group))).isEmpty();
        assertThat(filteredProducts("GPT-4o mini")).isEmpty();
        JsonNode refreshed = extract(eventId, false);
        assertThat(refreshed.path("processedCount").asInt()).isEqualTo(1);
        JsonNode current = detail(eventId);
        assertThat(current.path("structure").path("status").asText()).isEqualTo("READY");
        assertThat(filteredProducts("GPT-4.5")).hasSize(1);
        assertThat(filteredProducts("GPT-4o mini")).isEmpty();
        assertThat(items(current.path("structure").path("eventTimes")).stream().anyMatch(f ->
            "2027-02-20".equals(f.path("normalizedValue").asText()))).isTrue();
        int checked = validateEveryEvidence(current);
        JsonNode skipped = extract(eventId, false);
        assertThat(skipped.path("processedCount").asInt()).isZero();
        assertThat(skipped.path("skippedCount").asInt()).isEqualTo(1);
        assertThat(extractions.count()).isEqualTo(1);
        assertThat(articles.count()).isEqualTo(1);
        verifyNoInteractions(collector);
        evidence("stale-hide-refresh", Map.of("oldFieldsHidden", true, "oldProductFilterMatches", 0,
            "freshProductFilterMatches", 1, "evidenceSlicesChecked", checked, "repeatProcessed", 0, "articlesRetained", 1));
    }

    @Test
    void realExactMergeAndSourceRenameRetainCurrentEvidenceAliasesAndSubscriptions() throws Exception {
        String body = "OpenAI计划于2027年1月14日发布GPT-4o mini。" +
            "这仅是独立集成验收使用的合成内容，用来检查合并后证据仍属于原始文章。".repeat(9);
        Article first = add("huggingface", "https://huggingface.co/blog/structure-merge-a", "合成样本甲：OpenAI计划发布GPT-4o mini", body);
        Article second = add("qbitai", "https://www.qbitai.com/2026/11/99001002.html", "合成样本乙：GPT-4o mini发布计划来自OpenAI", body);
        List<Long> oldIds = List.of(first.getEvent().getId(), second.getEvent().getId()).stream().sorted().toList();
        long canonical = oldIds.get(0), alias = oldIds.get(1);
        for (Long old : oldIds) mvc.perform(auth(put("/api/subscriptions/events/" + old), readerToken)).andExpect(status().isOk());
        extract(null, false);
        JsonNode preview = cluster(Map.of("dryRun", true, "mode", "EXACT"));
        assertThat(preview.path("mergeCount").asInt()).isEqualTo(1);
        cluster(Map.of("dryRun", false, "mode", "EXACT", "previewRunId", preview.path("id").asLong()));
        for (Long old : oldIds) {
            JsonNode merged = detail(old);
            assertThat(merged.path("id").asLong()).isEqualTo(canonical);
            assertThat(merged.path("articles").size()).isEqualTo(2);
            assertThat(merged.path("structure").path("status").asText()).isEqualTo("READY");
            assertThat(merged.path("structure").path("extractedArticles").asInt()).isEqualTo(2);
            validateEveryEvidence(merged);
        }
        String renamed = "Structure Qbit Renamed";
        mvc.perform(auth(put("/api/admin/sources/qbitai"), adminToken).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("name", renamed, "feedUrl", "https://www.qbitai.com/feed/", "enabled", true))))
            .andExpect(status().isOk());
        JsonNode renamedDetail = detail(alias);
        assertThat(renamedDetail.path("structure").path("status").asText()).isEqualTo("READY");
        int checked = validateEveryEvidence(renamedDetail);
        List<JsonNode> renamedEvidence = items(renamedDetail.path("structure").path("organizations")).stream()
            .flatMap(f -> items(f.path("evidence")).stream()).filter(e -> e.path("articleId").asLong() == second.getId()).toList();
        assertThat(renamedEvidence).isNotEmpty();
        assertThat(renamedEvidence.stream().allMatch(e -> renamed.equals(e.path("sourceName").asText()))).isTrue();
        assertThat(items(renamedDetail.path("structure").path("articleResults")).stream().map(a -> a.path("articleId").asLong()).toList())
            .containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(articles.count()).isEqualTo(2);
        assertThat(events.count()).isEqualTo(2);
        assertThat(extractions.count()).isEqualTo(2);
        assertThat(subscriptions.count()).isEqualTo(2);
        assertThat(items(getJson("/api/subscriptions/event-ids", readerToken)).stream().map(JsonNode::asLong).toList()).containsExactly(canonical);
        mvc.perform(auth(delete("/api/subscriptions/events/" + alias), readerToken)).andExpect(status().isNoContent());
        mvc.perform(auth(put("/api/subscriptions/events/" + alias), readerToken)).andExpect(status().isOk());
        assertThat(subscriptions.count()).isEqualTo(2);
        assertThat(items(getJson("/api/subscriptions/event-ids", readerToken))).hasSize(1);
        verifyNoInteractions(collector);
        evidence("merge-alias-source-rename", Map.of("realExactPython", true, "articlesRetained", 2,
            "extractionRowsRetained", 2, "subscriptionHistoryRowsRetained", 2, "activeCanonicalSubscriptions", 1,
            "currentArticleEvidenceChecked", checked, "oldAliasReadable", true, "renamedSourceEvidenceCurrent", true));
    }

    private int validateEveryEvidence(JsonNode detail) {
        Map<Long, JsonNode> members = new HashMap<>();
        items(detail.path("articles")).forEach(a -> members.put(a.path("id").asLong(), a));
        JsonNode structure = detail.path("structure");
        List<JsonNode> owners = new ArrayList<>();
        owners.add(structure);
        owners.addAll(items(structure.path("articleResults")));
        int checked = 0;
        for (JsonNode owner : owners) for (String group : GROUPS) for (JsonNode field : items(owner.path(group))) {
            assertThat(items(field.path("evidence"))).isNotEmpty();
            for (JsonNode evidence : items(field.path("evidence"))) {
                JsonNode article = members.get(evidence.path("articleId").asLong());
                assertThat(article).withFailMessage("Evidence article is outside current event: %s", evidence).isNotNull();
                String sourceField = evidence.path("field").asText();
                assertThat(List.of("title", "summary", "content")).contains(sourceField);
                String raw = article.path(sourceField).asText("");
                int start = evidence.path("start").asInt(-1), end = evidence.path("end").asInt(-1);
                assertThat(start).isGreaterThanOrEqualTo(0);
                assertThat(end).isGreaterThan(start).isLessThanOrEqualTo(raw.codePointCount(0, raw.length()));
                String originalSlice = raw.substring(raw.offsetByCodePoints(0, start), raw.offsetByCodePoints(0, end));
                assertThat(evidence.path("quote").asText()).isEqualTo(originalSlice);
                assertThat(evidence.path("articleTitle").asText()).isEqualTo(article.path("title").asText());
                assertThat(evidence.path("sourceName").asText()).isEqualTo(article.path("sourceName").asText());
                assertThat(evidence.path("url").asText()).isEqualTo(article.path("url").asText());
                assertThat(evidence.path("modality").asText()).isEqualTo(field.path("modality").asText());
                if ("keyFacts".equals(group)) assertThat(field.path("value").asText()).isEqualTo(originalSlice);
                else if (!"eventTypes".equals(group)) assertThat(originalSlice).contains(field.path("value").asText());
                checked++;
            }
        }
        assertThat(checked).isGreaterThan(0);
        return checked;
    }

    private Article add(String source, String url, String title, String content) {
        var stats = ingestion.ingest(source, result(source, List.of(fixture(title, url, content))));
        assertThat(stats.errors()).isZero();
        return articles.findAll().stream().filter(a -> url.equals(a.getUrl())).findFirst().orElseThrow();
    }
    private CollectorResult.CollectedArticle fixture(String title, String url, String content) {
        return new CollectorResult.CollectedArticle(title, url, PUBLISHED, content, "Synthetic independent fixture.",
            null, "full", "model", "Independent synthetic acceptance");
    }
    private CollectorResult result(String source, List<CollectorResult.CollectedArticle> rows) {
        return new CollectorResult(source, "", "", Instant.now(), "success", rows, List.of());
    }
    private String login(String email) throws Exception {
        return read(mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("token").asText();
    }
    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }
    private JsonNode detail(long id) throws Exception {
        return read(mvc.perform(get("/api/events/" + id)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
    private JsonNode getJson(String path, String token) throws Exception {
        return read(mvc.perform(auth(get(path), token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
    private List<JsonNode> filteredProducts(String product) throws Exception {
        return items(read(mvc.perform(get("/api/events").param("product", product)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)));
    }
    private JsonNode extract(Long eventId, boolean force) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("force", force);
        if (eventId != null) request.put("eventId", eventId);
        return startAndAwait("/api/admin/extraction-runs", request);
    }
    private JsonNode cluster(Map<String, Object> request) throws Exception {
        return startAndAwait("/api/admin/clustering-runs", request);
    }
    private JsonNode startAndAwait(String endpoint, Map<String, Object> request) throws Exception {
        JsonNode started = read(mvc.perform(auth(post(endpoint), adminToken).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(request))).andExpect(status().isAccepted())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        long id = started.path("id").asLong(), deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            JsonNode state = getJson(endpoint + "/" + id, adminToken);
            if (List.of("SUCCESS", "FAILED").contains(state.path("status").asText()) && !gate.isBusy()) {
                assertThat(state.path("status").asText()).withFailMessage("Real process task failed: %s", state).isEqualTo("SUCCESS");
                return state;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Real extraction/EXACT workflow task timed out.");
    }
    private List<JsonNode> items(JsonNode array) {
        assertThat(array.isArray()).withFailMessage("Expected JSON array: %s", array).isTrue();
        return StreamSupport.stream(array.spliterator(), false).toList();
    }
    private JsonNode read(String json) throws Exception { return mapper.readTree(json); }
    private void evidence(String workflow, Map<String, Object> result) throws Exception {
        System.out.println("STRUCTURE_WORKFLOW_ACCEPTANCE " + mapper.writeValueAsString(Map.of("workflow", workflow,
            "notice", "Synthetic functional acceptance only; no production database or public network.", "result", result)));
    }
}

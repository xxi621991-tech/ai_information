package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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

/** Independent acceptance uses real JWTs and a separate in-memory database.
 * Only the external collector is mocked. EXACT invokes the real Python process,
 * deliberately without model weights; no public network or formal DB is used.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:admin_workflow_acceptance;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
    "app.semantic.auto-enabled=false",
    "app.collector.schedule-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminWorkflowIntegrationTest {
    @TempDir static Path localFiles;
    static final String PASSWORD = "WorkflowPassword123!";
    static final String SECRET_SENTINEL = "DO-NOT-AUDIT-THIS-SECRET";

    @DynamicPropertySource
    static void localPaths(DynamicPropertyRegistry properties) {
        properties.add("app.semantic.python", () -> setting("APP_SEMANTIC_PYTHON", "../collector/.venv/Scripts/python.exe"));
        properties.add("app.semantic.script", () -> setting("APP_SEMANTIC_SCRIPT", "../collector/semantic_cluster.py"));
        properties.add("app.semantic.model-dir", () -> localFiles.resolve("intentionally-no-model").toString());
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
    @Autowired ClusteringRunRepository runs;
    @Autowired NewsSourceRepository sources;
    @Autowired IngestionService ingestion;
    @Autowired BackgroundTaskGate gate;
    @MockBean CollectorProcess collector;

    User administrator, reader;
    String adminToken, readerToken, otherToken;

    @BeforeEach
    void prepareIsolatedAccountsWithRealHttpLogin() throws Exception {
        assertThat(gate.isBusy()).isFalse();
        subscriptions.deleteAll();
        audit.deleteAll();
        runs.deleteAll();
        articles.deleteAll();
        events.deleteAll();
        users.deleteAll();
        for (NewsSource source : sources.findAll()) {
            String name = switch (source.getId()) {
                case "qbitai" -> "Qbit Workflow Original";
                case "huggingface" -> "Hugging Face Blog";
                case "arxiv" -> "arXiv cs.AI";
                default -> source.getName();
            };
            source.configure(name, source.getFeedUrl(), true);
            sources.saveAndFlush(source);
        }
        administrator = new User();
        administrator.setEmail("workflow-admin@example.test");
        administrator.setRole(User.Role.ADMIN);
        administrator.setPassword(passwords.encode(PASSWORD));
        administrator = users.saveAndFlush(administrator);
        adminToken = login(administrator.getEmail());
        register("workflow-reader@example.test");
        register("workflow-other@example.test");
        reader = users.findByEmailIgnoreCase("workflow-reader@example.test").orElseThrow();
        readerToken = login(reader.getEmail());
        otherToken = login("workflow-other@example.test");
    }

    @Test
    void realLoginSubscriptionAdministrationAndOwnershipStayConsistent() throws Exception {
        Long eventId = event("Owned workflow article", "https://huggingface.co/blog/workflow-owned", "huggingface");
        JsonNode mine = subscribe(eventId, readerToken);
        long subscriptionId = mine.path("id").asLong();
        assertThat(mine.path("userId").isNull()).isTrue();
        assertThat(mine.path("userEmail").isNull()).isTrue();
        assertThat(subscribe(eventId, readerToken).path("id").asLong()).isEqualTo(subscriptionId);
        assertThat(subscriptions.count()).isEqualTo(1);

        JsonNode other = getJson("/api/subscriptions", otherToken);
        assertThat(other.path("total").asInt()).isZero();
        mvc.perform(auth(delete("/api/subscriptions/events/" + eventId), otherToken))
            .andExpect(status().isNoContent());
        assertThat(getJson("/api/subscriptions", readerToken).path("total").asInt()).isEqualTo(1);
        mvc.perform(auth(patch("/api/admin/subscriptions/" + subscriptionId), otherToken)
            .contentType(APPLICATION_JSON).content("{\"active\":false}")).andExpect(status().isForbidden());

        JsonNode adminView = getJson("/api/admin/subscriptions?email=workflow-reader&active=true", adminToken);
        assertThat(adminView.path("total").asInt()).isEqualTo(1);
        assertThat(adminView.path("items").get(0).path("userEmail").asText()).isEqualTo(reader.getEmail());
        mvc.perform(auth(delete("/api/admin/subscriptions/" + subscriptionId), adminToken))
            .andExpect(status().isNoContent());
        assertThat(getJson("/api/subscriptions", readerToken).path("total").asInt()).isZero();
        mvc.perform(auth(patch("/api/admin/subscriptions/" + subscriptionId), adminToken)
            .contentType(APPLICATION_JSON).content("{\"active\":true,\"password\":\"" + SECRET_SENTINEL + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        assertThat(getJson("/api/subscriptions/event-ids", readerToken).get(0).asLong()).isEqualTo(eventId);
        assertThat(subscriptions.count()).isEqualTo(1);
        assertThat(getJson("/api/admin/overview", adminToken).path("subscriptions").asInt()).isEqualTo(1);

        String userDtos = getJson("/api/admin/users?email=workflow-&size=2", adminToken).toString();
        assertThat(userDtos).doesNotContain("password", "$2a$", "$2b$", "authorities", PASSWORD, adminToken);
        JsonNode logs = getJson("/api/admin/audit-logs?action=SUBSCRIPTION_STATUS", adminToken);
        assertThat(logs.path("total").asInt()).isEqualTo(2);
        assertThat(logs.toString()).doesNotContain("password", "token", PASSWORD, SECRET_SENTINEL, adminToken, readerToken);
        assertThat(getJson("/api/auth/me", readerToken).path("id").asLong()).isEqualTo(reader.getId());
        verifyNoInteractions(collector);
    }

    @Test
    void disablingRevokesRealJwtImmediatelyAndProtectsSoleAdministrator() throws Exception {
        User second = new User();
        second.setEmail("workflow-second-admin@example.test");
        second.setRole(User.Role.ADMIN);
        second.setPassword(passwords.encode(PASSWORD));
        second = users.saveAndFlush(second);
        String secondToken = login(second.getEmail());
        setEnabled(second.getId(), false, adminToken, 200);
        mvc.perform(auth(get("/api/admin/overview"), secondToken)).andExpect(status().isUnauthorized());
        setEnabled(administrator.getId(), false, secondToken, 401);
        setEnabled(administrator.getId(), false, adminToken, 409);
        assertThat(users.findAll().stream().filter(u -> u.getRole() == User.Role.ADMIN && u.isEnabled()).count()).isEqualTo(1);

        setEnabled(reader.getId(), false, adminToken, 200);
        mvc.perform(auth(get("/api/auth/me"), readerToken)).andExpect(status().isUnauthorized());
        mvc.perform(auth(put("/api/subscriptions/events/999999"), readerToken)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("email", reader.getEmail(), "password", PASSWORD))))
            .andExpect(status().isUnauthorized());
        setEnabled(reader.getId(), true, adminToken, 200);
        mvc.perform(auth(get("/api/auth/me"), login(reader.getEmail()))).andExpect(status().isOk());
        assertThat(getJson("/api/admin/users?enabled=false", adminToken).path("total").asInt()).isEqualTo(1);
    }

    @Test
    void adminEndpointsEnforceRealJwtRolesAndRejectInvalidPagination() throws Exception {
        for (String path : List.of("/api/admin/overview", "/api/admin/users", "/api/admin/sources",
                "/api/admin/subscriptions", "/api/admin/audit-logs", "/api/admin/collection-runs", "/api/admin/clustering-runs")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(auth(get(path), readerToken)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/subscriptions")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/clustering-runs").contentType(APPLICATION_JSON).content("{\"dryRun\":true,\"mode\":\"EXACT\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(auth(post("/api/admin/clustering-runs"), readerToken).contentType(APPLICATION_JSON)
            .content("{\"dryRun\":true,\"mode\":\"EXACT\"}")).andExpect(status().isForbidden());
        mvc.perform(auth(put("/api/admin/sources/qbitai"), readerToken).contentType(APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        for (String suffix : List.of("?page=-1", "?size=0", "?size=101", "?page=2147483647&size=100")) {
            mvc.perform(auth(get("/api/admin/users" + suffix), adminToken)).andExpect(status().isBadRequest());
            mvc.perform(auth(get("/api/admin/subscriptions" + suffix), adminToken)).andExpect(status().isBadRequest());
            mvc.perform(auth(get("/api/admin/audit-logs" + suffix), adminToken)).andExpect(status().isBadRequest());
            mvc.perform(auth(get("/api/subscriptions" + suffix), readerToken)).andExpect(status().isBadRequest());
        }
        mvc.perform(auth(patch("/api/admin/users/" + reader.getId()), adminToken)
            .contentType(APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        assertThat(gate.isBusy()).isFalse();
        verifyNoInteractions(collector);
    }

    @Test
    void sourceRenameKeepsHistoricalArticlesFilteringAndSafeAuditInSync() throws Exception {
        Long eventId = event("Historical source rename fixture", "https://www.qbitai.com/2026/11/99000002.html", "qbitai");
        String renamed = "Qbit Workflow Renamed";
        Map<String, Object> update = Map.of("name", renamed, "feedUrl", "https://www.qbitai.com/feed/",
            "enabled", false, "password", SECRET_SENTINEL, "token", readerToken);
        mvc.perform(auth(put("/api/admin/sources/qbitai"), adminToken).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(update))).andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value(renamed)).andExpect(jsonPath("$.enabled").value(false));
        assertThat(articles.findAll().get(0).getSourceName()).isEqualTo(renamed);
        mvc.perform(get("/api/events/" + eventId)).andExpect(status().isOk()).andExpect(jsonPath("$.sourceNames[0]").value(renamed));
        mvc.perform(get("/api/events").param("source", renamed)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/events").param("source", "Qbit Workflow Original")).andExpect(jsonPath("$.length()").value(0));
        JsonNode publicSources = read(mvc.perform(get("/api/sources")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode qbit = StreamSupport.stream(publicSources.spliterator(), false).filter(s -> "qbitai".equals(s.path("id").asText())).findFirst().orElseThrow();
        assertThat(qbit.path("name").asText()).isEqualTo(renamed);
        assertThat(qbit.path("enabled").asBoolean()).isFalse();
        Map<String, Object> unsafe = Map.of("name", renamed, "feedUrl", "https://127.0.0.1/feed/", "enabled", true);
        mvc.perform(auth(put("/api/admin/sources/qbitai"), adminToken).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(unsafe))).andExpect(status().isBadRequest());
        assertThat(sources.findById("qbitai").orElseThrow().isEnabled()).isFalse();
        JsonNode logs = getJson("/api/admin/audit-logs?action=SOURCE_UPDATE", adminToken);
        assertThat(logs.path("total").asInt()).isEqualTo(1);
        assertThat(logs.path("items").get(0).path("actorEmail").asText()).isEqualTo(administrator.getEmail());
        assertThat(logs.toString()).doesNotContain("password", "token", SECRET_SENTINEL, PASSWORD, readerToken);
        assertThat(gate.isBusy()).isFalse();
        verifyNoInteractions(collector);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SEMANTIC_REAL_TEST", matches = "true")
    void realPythonExactWithoutWeightsMergesDurableSubscriptionsAndPreservesAliases() throws Exception {
        assertThat(Files.exists(localFiles.resolve("intentionally-no-model"))).isFalse();
        String body = ("SYNTHETIC WORKFLOW FIXTURE. OpenAI has released GPT-4o with live audio and image conversations. "
            + "This content is only a deterministic acceptance fixture and is not a real news report. ").repeat(3);
        Instant time = Instant.now().minusSeconds(7200);
        var first = fixture("OpenAI launches GPT-4o for live audio and image conversations",
            "https://huggingface.co/blog/workflow-exact-a", body, time);
        var second = fixture("OpenAI GPT-4o release brings live audio and image conversations",
            "https://www.qbitai.com/2026/11/99000003.html", body, time.plusSeconds(600));
        var hf = result("huggingface", List.of(first));
        var qbit = result("qbitai", List.of(second));
        ingestion.ingest("huggingface", hf);
        ingestion.ingest("qbitai", qbit);
        List<Article> originals = articles.findAll();
        assertThat(originals).hasSize(2);
        assertThat(originals.stream().map(a -> a.getEvent().getId()).distinct().count()).isEqualTo(2);
        List<Long> oldIds = originals.stream().map(a -> a.getEvent().getId()).sorted().toList();
        long canonical = oldIds.get(0), alias = oldIds.get(1);
        long firstSubscription = subscribe(canonical, readerToken).path("id").asLong();
        long duplicateSubscription = subscribe(alias, readerToken).path("id").asLong();

        JsonNode preview = await(postRun(Map.of("dryRun", true, "mode", "EXACT")).path("id").asLong());
        assertThat(preview.path("status").asText()).withFailMessage("EXACT preview failed: %s", preview).isEqualTo("SUCCESS");
        assertThat(preview.path("mode").asText()).isEqualTo("EXACT");
        assertThat(preview.path("modelId").asText()).isEqualTo("builtin-exact-rules");
        assertThat(preview.path("algorithmVersion").asText()).isEqualTo("exact-v1");
        assertThat(preview.path("articleCount").asInt()).isEqualTo(2);
        assertThat(preview.path("projectedEventCount").asInt()).isEqualTo(1);
        assertThat(preview.path("mergeCount").asInt()).isEqualTo(1);
        assertThat(StreamSupport.stream(preview.path("decisions").spliterator(), false)
            .anyMatch(d -> "exact_content".equals(d.path("method").asText()))).isTrue();
        assertThat(getJson("/api/subscriptions/event-ids", readerToken)).hasSize(2);
        assertThat(events.findAll().stream().filter(e -> e.getMergedIntoId() == null).count()).isEqualTo(2);

        JsonNode applied = await(postRun(Map.of("dryRun", false, "mode", "EXACT", "previewRunId", preview.path("id").asLong())).path("id").asLong());
        assertThat(applied.path("status").asText()).withFailMessage("EXACT apply failed: %s", applied).isEqualTo("SUCCESS");
        assertThat(articles.count()).isEqualTo(2);
        assertThat(events.count()).isEqualTo(2);
        assertThat(subscriptions.count()).isEqualTo(2);
        assertThat(getJson("/api/subscriptions/event-ids", readerToken)).hasSize(1);
        assertThat(getJson("/api/subscriptions/event-ids", readerToken).get(0).asLong()).isEqualTo(canonical);
        assertThat(getJson("/api/subscriptions", readerToken).path("total").asInt()).isEqualTo(1);
        assertThat(subscriptions.findById(duplicateSubscription).orElseThrow().isActive()).isFalse();
        assertThat(subscriptions.findById(duplicateSubscription).orElseThrow().getMergedIntoSubscriptionId()).isEqualTo(firstSubscription);
        for (Long old : oldIds) {
            mvc.perform(get("/api/events/" + old)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(canonical)).andExpect(jsonPath("$.articles.length()").value(2));
        }
        mvc.perform(auth(delete("/api/subscriptions/events/" + alias), readerToken)).andExpect(status().isNoContent());
        assertThat(getJson("/api/subscriptions/event-ids", readerToken)).isEmpty();
        assertThat(subscribe(alias, readerToken).path("id").asLong()).isEqualTo(firstSubscription);
        assertThat(subscribe(canonical, readerToken).path("id").asLong()).isEqualTo(firstSubscription);
        assertThat(subscriptions.count()).isEqualTo(2);
        mvc.perform(auth(delete("/api/admin/subscriptions/" + duplicateSubscription), adminToken)).andExpect(status().isNoContent());
        assertThat(getJson("/api/subscriptions", readerToken).path("total").asInt()).isZero();
        mvc.perform(auth(patch("/api/admin/subscriptions/" + duplicateSubscription), adminToken)
            .contentType(APPLICATION_JSON).content("{\"active\":true}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstSubscription)).andExpect(jsonPath("$.eventId").value(canonical));
        assertThat(getJson("/api/subscriptions/event-ids", readerToken)).hasSize(1);
        assertThat(ingestion.ingest("huggingface", hf).inserted()).isZero();
        assertThat(ingestion.ingest("qbitai", qbit).inserted()).isZero();
        assertThat(articles.count()).isEqualTo(2);
        assertThat(subscriptions.count()).isEqualTo(2);
        assertThat(Files.exists(localFiles.resolve("intentionally-no-model"))).isFalse();
        assertThat(getJson("/api/admin/audit-logs", adminToken).path("total").asInt()).isGreaterThanOrEqualTo(4);
        verifyNoInteractions(collector);
        System.out.println("ADMIN_EXACT_ACCEPTANCE " + mapper.writeValueAsString(Map.of(
            "realJwt", true, "realPython", true, "modelWeightsPresent", false, "articlesRetained", 2,
            "eventRowsRetained", 2, "visibleCanonicalEvents", 1, "activeCanonicalSubscriptions", 1,
            "historicalSubscriptionRowsRetained", 2, "oldEventLinksReadable", true)));
    }

    private void register(String email) throws Exception {
        mvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isCreated());
    }

    private String login(String email) throws Exception {
        JsonNode response = read(mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(response.path("tokenType").asText()).isEqualTo("Bearer");
        assertThat(response.path("token").asText()).isNotBlank();
        return response.path("token").asText();
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private JsonNode getJson(String path, String token) throws Exception {
        return read(mvc.perform(auth(get(path), token)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode subscribe(long eventId, String token) throws Exception {
        return read(mvc.perform(auth(put("/api/subscriptions/events/" + eventId), token)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void setEnabled(long id, boolean enabled, String token, int expected) throws Exception {
        mvc.perform(auth(patch("/api/admin/users/" + id), token).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("enabled", enabled)))).andExpect(status().is(expected));
    }

    private JsonNode postRun(Map<String, Object> request) throws Exception {
        return read(mvc.perform(auth(post("/api/admin/clustering-runs"), adminToken).contentType(APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(request))).andExpect(status().isAccepted())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode await(long id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            JsonNode state = getJson("/api/admin/clustering-runs/" + id, adminToken);
            if (List.of("SUCCESS", "FAILED").contains(state.path("status").asText()) && !gate.isBusy()) return state;
            Thread.sleep(50);
        }
        throw new AssertionError("EXACT workflow task timed out.");
    }

    private Long event(String title, String url, String sourceId) {
        ingestion.ingest(sourceId, result(sourceId, List.of(fixture(title, url,
            "Synthetic short article body for the admin workflow.", Instant.now().minusSeconds(3600)))));
        return articles.findAll().stream().filter(a -> url.equals(a.getUrl())).findFirst().orElseThrow().getEvent().getId();
    }

    private CollectorResult.CollectedArticle fixture(String title, String url, String content, Instant time) {
        return new CollectorResult.CollectedArticle(title, url, time, content, "Synthetic independent workflow fixture",
            null, "full", "model", "Synthetic acceptance fixture");
    }

    private CollectorResult result(String sourceId, List<CollectorResult.CollectedArticle> rows) {
        return new CollectorResult(sourceId, "", "", Instant.now(), "success", rows, List.of());
    }

    private JsonNode read(String value) throws Exception {
        return mapper.readTree(value);
    }
}

package com.aievent.aggregation;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import com.aievent.aggregation.config.JwtService;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:admin_core_tests;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc @ActiveProfiles("test")
class AdminCoreIntegrationTest {
    @Autowired MockMvc mvc;@Autowired ObjectMapper mapper;@Autowired UserRepository users;@Autowired EventRepository events;
    @Autowired SubscriptionRepository subscriptions;@Autowired AdminAuditRepository audit;@Autowired JwtService jwt;
    @Autowired PasswordEncoder passwords;@Autowired SubscriptionService service;@Autowired AdminUserService administration;
    @Autowired SubscriptionMergeService merges;@Autowired PlatformTransactionManager transactions;
    User admin,reader,other;String adminToken,readerToken,otherToken;
    @BeforeEach void setup(){subscriptions.deleteAll();audit.deleteAll();users.deleteAll();admin=user("core-admin@example.test",User.Role.ADMIN);reader=user("core-reader@example.test",User.Role.USER);other=user("core-other@example.test",User.Role.USER);adminToken=jwt.generateToken(admin);readerToken=jwt.generateToken(reader);otherToken=jwt.generateToken(other);}
    User user(String email,User.Role role){User u=new User();u.setEmail(email);u.setRole(role);u.setPassword(passwords.encode("Password123"));return users.saveAndFlush(u);}
    Event event(String title){Event e=new Event("model","模型发布",title,"synthetic admin test",1,"测试来源",Instant.parse("2026-11-25T01:00:00Z"),"tile-model");e.setArticleCount(1);e.setTitleKey(UUID.randomUUID().toString());return events.saveAndFlush(e);}
    JsonNode json(String value)throws Exception{return mapper.readTree(value);}
    String getAs(String url,String token)throws Exception{return mvc.perform(get(url).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);}
    long subscribe(Event e,String token)throws Exception{return json(mvc.perform(put("/api/subscriptions/events/"+e.getId()).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).get("id").asLong();}

    @Test void authenticationAndAdminDtosNeverExposePassword()throws Exception{
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/users").header("Authorization","Bearer "+readerToken)).andExpect(status().isForbidden());
        JsonNode me=json(getAs("/api/auth/me",readerToken));assertThat(me.get("id").asLong()).isEqualTo(reader.getId());assertThat(me.has("password")).isFalse();
        String data=getAs("/api/admin/users?email=core-&size=2",adminToken);JsonNode page=json(data);assertThat(page.get("total").asInt()).isEqualTo(3);assertThat(page.get("items").size()).isEqualTo(2);assertThat(data).doesNotContain("password","authorities","$2a$");
        mvc.perform(get("/api/admin/users").header("Authorization","Bearer "+adminToken).param("page","-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").header("Authorization","Bearer "+adminToken).param("page","2147483647").param("size","100")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/subscriptions").header("Authorization","Bearer "+adminToken).param("size","101")).andExpect(status().isBadRequest());
    }
    @Test void disabledUserCannotLoginOrUseExistingJwtAndCanBeReenabled()throws Exception{
        mvc.perform(patch("/api/admin/users/"+reader.getId()).header("Authorization","Bearer "+adminToken).contentType(APPLICATION_JSON).content("{\"enabled\":false,\"password\":\"must-not-be-audited\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(get("/api/auth/me").header("Authorization","Bearer "+readerToken)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON).content("{\"email\":\"core-reader@example.test\",\"password\":\"Password123\"}")).andExpect(status().isUnauthorized());
        String logs=getAs("/api/admin/audit-logs",adminToken);assertThat(logs).contains("USER_STATUS").doesNotContain("must-not-be-audited","Password123","$2a$");
        mvc.perform(patch("/api/admin/users/"+reader.getId()).header("Authorization","Bearer "+adminToken).contentType(APPLICATION_JSON).content("{\"enabled\":true}")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").header("Authorization","Bearer "+readerToken)).andExpect(status().isOk());
    }
    @Test void selfDisablingIsRejected()throws Exception{
        mvc.perform(patch("/api/admin/users/"+admin.getId()).header("Authorization","Bearer "+adminToken).contentType(APPLICATION_JSON).content("{\"enabled\":false}")).andExpect(status().isConflict());assertThat(users.findById(admin.getId()).orElseThrow().isEnabled()).isTrue();
    }
    @Test void concurrentAdministratorsCannotDisableEachOtherToZero()throws Exception{
        User second=user("core-second-admin@example.test",User.Role.ADMIN);CountDownLatch start=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Callable<Boolean> first=()->{start.await();try{administration.setEnabled(admin.getEmail(),second.getId(),false);return true;}catch(RuntimeException ex){return false;}};
            Callable<Boolean> next=()->{start.await();try{administration.setEnabled(second.getEmail(),admin.getId(),false);return true;}catch(RuntimeException ex){return false;}};
            Future<Boolean> a=pool.submit(first),b=pool.submit(next);start.countDown();assertThat(List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
            assertThat(users.findAll().stream().filter(u->u.getRole()==User.Role.ADMIN&&u.isEnabled()).count()).isEqualTo(1);
        }finally{pool.shutdownNow();}
    }
    @Test void subscriptionOwnershipIdempotencyAndSoftCancellation()throws Exception{
        Event e=event("Owned subscription fixture");long id=subscribe(e,readerToken);assertThat(subscribe(e,readerToken)).isEqualTo(id);assertThat(subscriptions.count()).isEqualTo(1);
        assertThat(json(getAs("/api/subscriptions/event-ids",readerToken)).get(0).asLong()).isEqualTo(e.getId());assertThat(json(getAs("/api/subscriptions",otherToken)).get("total").asInt()).isZero();
        mvc.perform(delete("/api/subscriptions/events/"+e.getId()).header("Authorization","Bearer "+otherToken)).andExpect(status().isNoContent());assertThat(json(getAs("/api/subscriptions",readerToken)).get("total").asInt()).isEqualTo(1);
        mvc.perform(delete("/api/subscriptions/events/"+e.getId()).header("Authorization","Bearer "+readerToken)).andExpect(status().isNoContent());mvc.perform(delete("/api/subscriptions/events/"+e.getId()).header("Authorization","Bearer "+readerToken)).andExpect(status().isNoContent());assertThat(subscriptions.count()).isEqualTo(1);assertThat(subscriptions.findById(id).orElseThrow().isActive()).isFalse();
        assertThat(subscribe(e,readerToken)).isEqualTo(id);
    }
    @Test void adminCanFilterCancelAndRestoreSubscriptionWithAudit()throws Exception{
        Event e=event("Admin subscription fixture");long id=subscribe(e,readerToken);subscribe(e,otherToken);
        JsonNode result=json(getAs("/api/admin/subscriptions?email=core-reader&active=true",adminToken));assertThat(result.get("total").asInt()).isEqualTo(1);assertThat(result.get("items").get(0).get("userEmail").asText()).isEqualTo(reader.getEmail());
        mvc.perform(delete("/api/admin/subscriptions/"+id).header("Authorization","Bearer "+adminToken)).andExpect(status().isNoContent());assertThat(subscriptions.findById(id).orElseThrow().isActive()).isFalse();
        mvc.perform(patch("/api/admin/subscriptions/"+id).header("Authorization","Bearer "+adminToken).contentType(APPLICATION_JSON).content("{\"active\":true}")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        assertThat(audit.findAll()).hasSize(2);assertThat(json(getAs("/api/admin/overview",adminToken)).get("subscriptions").asInt()).isEqualTo(2);
    }
    @Test void mergedSubscriptionsKeepEarliestTimestampAndHistory()throws Exception{
        Event canonical=event("Canonical fixture"),old=event("Old duplicate fixture");long keep=subscribe(canonical,readerToken),duplicate=subscribe(old,readerToken);
        Subscription inactiveCanonical=subscriptions.findById(keep).orElseThrow();inactiveCanonical.setActive(false);subscriptions.saveAndFlush(inactiveCanonical);
        Instant first=Instant.parse("2025-01-01T00:00:00Z");Subscription older=subscriptions.findById(duplicate).orElseThrow();older.setCreatedAt(first);subscriptions.saveAndFlush(older);
        new TransactionTemplate(transactions).executeWithoutResult(status->{merges.lockForMerge();merges.mergeInto(canonical.getId(),List.of(canonical.getId(),old.getId()));Event alias=events.findById(old.getId()).orElseThrow();alias.setMergedIntoId(canonical.getId());events.save(alias);});
        assertThat(subscriptions.count()).isEqualTo(2);Subscription survivor=subscriptions.findById(keep).orElseThrow();assertThat(survivor.getCreatedAt()).isEqualTo(first);assertThat(survivor.isActive()).isTrue();assertThat(subscriptions.findById(duplicate).orElseThrow().getMergedIntoSubscriptionId()).isEqualTo(keep);
        assertThat(subscribe(old,readerToken)).isEqualTo(keep);assertThat(json(getAs("/api/subscriptions/event-ids",readerToken)).size()).isEqualTo(1);
        mvc.perform(delete("/api/admin/subscriptions/"+duplicate).header("Authorization","Bearer "+adminToken)).andExpect(status().isNoContent());assertThat(subscriptions.findById(keep).orElseThrow().isActive()).isFalse();
    }
    @Test void concurrentDuplicateSubscriptionsCreateOneDurableRelation()throws Exception{
        Event e=event("Concurrent subscription fixture");ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try{Callable<Long> put=()->{start.await();return service.subscribe(reader.getEmail(),e.getId()).id();};Future<Long>a=pool.submit(put),b=pool.submit(put);start.countDown();assertThat(a.get(10,TimeUnit.SECONDS)).isEqualTo(b.get(10,TimeUnit.SECONDS));assertThat(subscriptions.count()).isEqualTo(1);}finally{pool.shutdownNow();}
    }
}

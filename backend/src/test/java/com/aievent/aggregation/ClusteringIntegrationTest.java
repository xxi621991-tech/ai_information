package com.aievent.aggregation;

import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.dto.SemanticDtos.*;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import java.io.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:clustering_tests;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE","app.semantic.auto-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ClusteringIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired IngestionService ingestion;
    @Autowired ArticleRepository articles;
    @Autowired EventRepository events;
    @Autowired ClusteringRunRepository runs;
    @Autowired ClusteringService clustering;
    @Autowired ClusteringApplyService apply;
    @Autowired SemanticSnapshotService snapshots;
    @Autowired SemanticPlanValidator validator;
    @Autowired BackgroundTaskGate gate;
    @Autowired CollectionService collection;
    @Autowired ObjectMapper mapper;
    @MockBean SemanticProcess semantic;
    @MockBean CollectorProcess collector;
    @MockBean CoverTransport coverTransport;
    @MockBean CoverDnsResolver dns;
    @SpyBean EventAggregationService aggregation;

    @BeforeEach void clear() {
        reset(semantic,collector,aggregation,coverTransport,dns);
        articles.deleteAll();events.deleteAll();runs.deleteAll();
    }
    Article add(String source,String title,String slug,Instant published) {
        String url=source.equals("qbitai")?"https://www.qbitai.com/2026/11/"+slug+".html":"https://huggingface.co/blog/"+slug;
        String cover=source.equals("qbitai")?"https://i.qbitai.com/wp-content/uploads/2026/11/"+slug+".png":null;
        var row=new CollectorResult.CollectedArticle(title,url,published,"这是确定性离线测试正文。".repeat(30),"离线测试摘要",cover,"full","model",null);
        ingestion.ingest(source,new CollectorResult(source,"","",Instant.now(),"success",List.of(row),List.of()));
        return articles.findAll().stream().filter(a->a.getUrl().equals(url)).findFirst().orElseThrow();
    }
    Plan mergedPlan(List<Document> docs) {
        Long first=docs.get(0).id(),second=docs.get(1).id();
        List<Group> groups=new ArrayList<>();groups.add(new Group(List.of(first,second),first,false,List.of()));
        List<Decision> decisions=new ArrayList<>();decisions.add(new Decision(first,null,"singleton",0.0,"首个事件"));
        decisions.add(new Decision(second,first,"semantic",0.94,"同一发布事件的不同来源报道"));
        for(int i=2;i<docs.size();i++){Long id=docs.get(i).id();groups.add(new Group(List.of(id),id,false,List.of()));decisions.add(new Decision(id,null,"singleton",0.0,"不同事件独立保留"));}
        return new Plan(1,new Model(SemanticDtos.MODEL_ID,SemanticDtos.MODEL_REVISION,384),SemanticDtos.ALGORITHM,groups,decisions,null);
    }
    ClusteringService.RunResponse await(Long id) throws Exception {
        for(int i=0;i<200;i++){
            var run=clustering.get(id);
            if(List.of("SUCCESS","FAILED").contains(run.status())&&!gate.isBusy())return run;
            Thread.sleep(25);
        }
        throw new AssertionError("聚类任务未及时结束");
    }

    @Test void previewDoesNotMutateAndApplyRetainsOriginalRowsAndUrls() throws Exception {
        Article first=add("huggingface","Model release English title","semantic-first",Instant.parse("2026-11-25T01:00:00Z"));
        Article second=add("qbitai","同一模型发布中文标题","900001",Instant.parse("2026-11-25T02:00:00Z"));
        Long firstId=first.getEvent().getId(),secondId=second.getEvent().getId();
        when(semantic.execute(anyString())).thenAnswer(call->mergedPlan(mapper.readValue(call.getArgument(0,String.class),Request.class).documents()));
        var preview=await(clustering.start(true,null,0.84,168).id());
        assertThat(preview.status()).isEqualTo("SUCCESS");
        assertThat(preview.mergeCount()).isEqualTo(1);
        assertThat(preview.currentEventCount()).isEqualTo(2);
        assertThat(preview.projectedEventCount()).isEqualTo(1);
        assertThat(events.findAll().stream().filter(e->e.getMergedIntoId()==null).count()).isEqualTo(2);
        var applied=await(clustering.start(false,preview.id(),0.84,168).id());
        assertThat(applied.status()).isEqualTo("SUCCESS");
        assertThat(articles.count()).isEqualTo(2);
        assertThat(events.count()).isEqualTo(2);
        assertThat(events.findById(secondId).orElseThrow().getMergedIntoId()).isEqualTo(firstId);
        assertThat(articles.findById(second.getId()).orElseThrow().getEvent().getId()).isEqualTo(firstId);
        mvc.perform(get("/api/events")).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].sources").value(2)).andExpect(jsonPath("$[0].articleCount").value(2));
        mvc.perform(get("/api/events/"+secondId)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(firstId))
            .andExpect(jsonPath("$.articles.length()").value(2)).andExpect(jsonPath("$.articles[1].clusteringMethod").value("semantic"));
        // Both old and canonical event cover requests resolve the retained qbit article; no network is touched here.
        when(dns.resolve(anyString())).thenReturn(new java.net.InetAddress[]{java.net.InetAddress.getByAddress(new byte[]{8,8,8,8})});
        when(coverTransport.fetch(any(),any())).thenAnswer(call->{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",bytes);
            return new CoverTransport.Response(200,"image/png",bytes.size(),new ByteArrayInputStream(bytes.toByteArray()));
        });
        mvc.perform(get("/api/events/"+secondId+"/cover")).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(get("/api/events/"+firstId+"/cover")).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        assertThatThrownBy(()->clustering.start(false,preview.id(),0.84,168)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("已经应用");
    }

    @Test void sameSourceStillRetainsTwoArticlesButCountsOneSource() throws Exception {
        add("huggingface","First wording","same-source-one",Instant.now());
        add("huggingface","Second wording","same-source-two",Instant.now());
        when(semantic.execute(anyString())).thenAnswer(call->mergedPlan(mapper.readValue(call.getArgument(0,String.class),Request.class).documents()));
        var preview=await(clustering.start(true,null,0.84,168).id());
        var result=await(clustering.start(false,preview.id(),0.84,168).id());
        assertThat(result.status()).isEqualTo("SUCCESS");
        mvc.perform(get("/api/events")).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].articleCount").value(2)).andExpect(jsonPath("$[0].sources").value(1));
    }

    @Test void sameTitleAcrossWeeksDoesNotPremergeAndUrlsStayIdempotent() {
        Article first=add("huggingface","相同标题","old-title",Instant.parse("2026-10-01T00:00:00Z"));
        Article second=add("huggingface","相同标题","new-title",Instant.parse("2026-11-25T00:00:00Z"));
        add("huggingface","相同标题","new-title",Instant.parse("2026-11-25T00:00:00Z"));
        assertThat(first.getEvent().getId()).isNotEqualTo(second.getEvent().getId());
        assertThat(events.count()).isEqualTo(2);
        assertThat(articles.count()).isEqualTo(2);
    }

    @Test void stalePreviewReturnsConflictAndNeverMutatesMembership() throws Exception {
        add("huggingface","First","stale-one",Instant.now());add("huggingface","Second","stale-two",Instant.now());
        when(semantic.execute(anyString())).thenAnswer(call->mergedPlan(mapper.readValue(call.getArgument(0,String.class),Request.class).documents()));
        var preview=await(clustering.start(true,null,0.84,168).id());
        add("huggingface","New article","stale-three",Instant.now());
        mvc.perform(post("/api/admin/clustering-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON)
            .content("{\"dryRun\":false,\"previewRunId\":"+preview.id()+"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("预览已过期，请重新预览"));
        assertThat(events.findAll().stream().filter(e->e.getMergedIntoId()!=null).count()).isZero();
    }

    @Test void failedTransactionalApplyRollsBackAllMembershipAndAliasChanges() throws Exception {
        Article first=add("huggingface","First","rollback-one",Instant.now());Article second=add("qbitai","Second","900002",Instant.now());
        var snapshot=snapshots.capture(168,0.84);Plan plan=mergedPlan(snapshot.request().documents());
        doThrow(new IllegalStateException("forced aggregation rollback")).when(aggregation).refresh(any());
        assertThatThrownBy(()->apply.apply(snapshot,plan)).hasMessageContaining("forced aggregation rollback");
        assertThat(articles.findById(second.getId()).orElseThrow().getEvent().getId()).isEqualTo(second.getEvent().getId());
        assertThat(events.findById(second.getEvent().getId()).orElseThrow().getMergedIntoId()).isNull();
        assertThat(events.findById(first.getEvent().getId()).orElseThrow().getArticleCount()).isEqualTo(1);
    }

    @Test void invalidPartitionsScoresModelRevisionAndUnknownIdsAreRejected() {
        add("huggingface","First","bad-one",Instant.now());add("huggingface","Second","bad-two",Instant.now());
        Request request=snapshots.capture(168,0.84).request();Plan good=mergedPlan(request.documents());
        Long first=request.documents().get(0).id(),second=request.documents().get(1).id();
        assertThatThrownBy(()->validator.validate(request,new Plan(1,good.model(),good.algorithmVersion(),List.of(new Group(List.of(first),first,false,List.of())),good.decisions(),null))).hasMessageContaining("完整覆盖");
        assertThatThrownBy(()->validator.validate(request,new Plan(1,good.model(),good.algorithmVersion(),List.of(new Group(List.of(first,first),first,false,List.of())),good.decisions(),null))).hasMessageContaining("重复");
        assertThatThrownBy(()->validator.validate(request,new Plan(1,good.model(),good.algorithmVersion(),List.of(new Group(List.of(first,999999L),first,false,List.of())),good.decisions(),null))).hasMessageContaining("未知");
        assertThatThrownBy(()->validator.validate(request,new Plan(1,new Model(SemanticDtos.MODEL_ID,"bad-revision",384),good.algorithmVersion(),good.groups(),good.decisions(),null))).hasMessageContaining("版本");
        assertThatThrownBy(()->validator.validate(request,new Plan(1,good.model(),good.algorithmVersion(),good.groups(),List.of(new Decision(first,null,"singleton",0.0,"首条"),new Decision(second,first,"semantic",Double.NaN,"错误分数")),null))).hasMessageContaining("有限数");
        assertThatThrownBy(()->validator.validate(request,new Plan(1,good.model(),good.algorithmVersion(),good.groups(),List.of(new Decision(first,null,"singleton",0.0,"首条"),new Decision(second,first,"semantic",0.2,"低分")),null))).hasMessageContaining("低于");
    }

    @Test void existingEventAtomsCannotBeSplitByNewPlan() {
        Article first=add("huggingface","First","atom-one",Instant.now());Article second=add("huggingface","Second","atom-two",Instant.now());
        second.setEvent(events.findById(first.getEvent().getId()).orElseThrow());articles.saveAndFlush(second);
        Request request=snapshots.capture(168,0.84).request();
        var groups=request.documents().stream().map(d->new Group(List.of(d.id()),d.id(),false,List.of())).toList();
        var decisions=request.documents().stream().map(d->new Decision(d.id(),null,"singleton",0.0,"独立")).toList();
        assertThatThrownBy(()->validator.validate(request,new Plan(1,new Model(SemanticDtos.MODEL_ID,SemanticDtos.MODEL_REVISION,384),SemanticDtos.ALGORITHM,groups,decisions,null))).hasMessageContaining("不可被自动拆分");
    }

    @Test void modelFailureCreatesFailedPreviewAndNoPretendMerge() throws Exception {
        add("huggingface","First","missing-model-one",Instant.now());
        when(semantic.execute(anyString())).thenThrow(new IOException("语义模型未准备"));
        var run=await(clustering.start(true,null,0.84,168).id());
        assertThat(run.status()).isEqualTo("FAILED");
        assertThat(run.message()).contains("模型未准备");
        assertThat(events.count()).isEqualTo(1);
        assertThat(events.findAll().get(0).getMergedIntoId()).isNull();
    }

    @Test void sharedGateBlocksCollectionDuringClusteringAndClusteringDuringCollection() throws Exception {
        add("huggingface","First","gate-one",Instant.now());add("huggingface","Second","gate-two",Instant.now());
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(semantic.execute(anyString())).thenAnswer(call->{entered.countDown();release.await(3,TimeUnit.SECONDS);return mergedPlan(mapper.readValue(call.getArgument(0,String.class),Request.class).documents());});
        var preview=clustering.start(true,null,0.84,168);
        try {
            assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
            mvc.perform(post("/api/admin/collection-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content("{\"sourceId\":\"qbitai\"}")).andExpect(status().isConflict());
        } finally {release.countDown();await(preview.id());}
        gate.acquire();
        try {assertThatThrownBy(()->clustering.start(true,null,0.84,168)).isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,error->assertThat(error.getStatusCode().value()).isEqualTo(409));}
        finally {gate.release();}
    }


    @Test void collectionKeepsArticlesAndReportsPartialWhenAutomaticSemanticFails() throws Exception {
        var row=new CollectorResult.CollectedArticle("自动流程测试","https://huggingface.co/blog/auto-failure",Instant.now(),"正文","摘要",null,"full","paper",null);
        when(collector.collect(eq("huggingface"),anyInt())).thenReturn(new CollectorResult("huggingface","","",Instant.now(),"success",List.of(row),List.of()));
        when(semantic.execute(anyString())).thenThrow(new IOException("语义模型未准备"));
        var started=collection.start("huggingface",1);
        com.aievent.aggregation.entity.CollectionRun result=null;
        for(int i=0;i<200;i++){
            result=collection.get(started.getId());
            if(List.of("SUCCESS","PARTIAL","FAILED").contains(result.getStatus())&&!gate.isBusy())break;
            Thread.sleep(25);
        }
        assertThat(result.getStatus()).isEqualTo("PARTIAL");
        assertThat(result.getInsertedCount()).isEqualTo(1);
        assertThat(result.getMessages()).contains("语义模型未准备","采集原文已保留");
        assertThat(articles.count()).isEqualTo(1);
        assertThat(events.findAll().stream().filter(e->e.getMergedIntoId()==null).count()).isEqualTo(1);
    }

    @Test void over500SnapshotFailsExplicitlyWithoutTruncatingOrDeletingArticles() throws Exception {
        Event event=events.save(new Event("paper","论文","Capacity fixture","摘要",1,"Hugging Face Blog",Instant.now(),"tile-paper"));
        List<Article> rows=new ArrayList<>();
        for(int i=0;i<501;i++)rows.add(new Article(event,String.format("%064x",i),"https://huggingface.co/blog/capacity-"+i,"huggingface","Hugging Face Blog","Capacity "+i,
            "正文","摘要",null,Instant.now(),Instant.now(),"full",null));
        articles.saveAllAndFlush(rows);
        var result=await(clustering.start(true,null,0.84,168).id());
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.message()).contains("500");
        assertThat(articles.count()).isEqualTo(501);
        assertThat(events.count()).isEqualTo(1);
        verifyNoInteractions(semantic);
    }

    @Test void adminOnlyAndThresholdOneIsRejected() throws Exception {
        mvc.perform(get("/api/admin/clustering-runs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/clustering-runs").with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/clustering-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON)
            .content("{\"dryRun\":true,\"threshold\":1}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/clustering-runs").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON)
            .content("{\"dryRun\":false}")).andExpect(status().isBadRequest());
    }
}



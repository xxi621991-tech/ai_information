package com.aievent.aggregation;
import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.dto.ExtractionDtos.*;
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
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:structure_tests;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE","app.extraction.auto-enabled=true","app.semantic.auto-enabled=true"})
@ActiveProfiles("test") @AutoConfigureMockMvc
class ExtractionIntegrationTest {
    @Autowired IngestionService ingestion;@Autowired ExtractionService extraction;@Autowired ExtractionSnapshotService snapshots;@Autowired ExtractionApplyService apply;
    @Autowired ArticleRepository articles;@Autowired EventRepository events;@SpyBean ArticleExtractionRepository records;@Autowired ExtractionRunRepository runs;
    @Autowired EventStructureService structures;@Autowired CollectionService collections;@Autowired ObjectMapper mapper;@Autowired MockMvc mvc;@Autowired BackgroundTaskGate gate;
    @MockBean ExtractionProcess process;@MockBean CollectorProcess collector;@MockBean SemanticProcess semantic;
    @BeforeEach void clear(){reset(process,collector,semantic,records);records.deleteAll();articles.deleteAll();events.deleteAll();runs.deleteAll();}
    Article insert(String suffix,String title,String content){
        var row=new CollectorResult.CollectedArticle(title,"https://huggingface.co/blog/structure-"+suffix,Instant.parse("2026-11-25T00:00:00Z"),content,"中性摘要",null,"full","industry",null);
        ingestion.ingest("huggingface",new CollectorResult("huggingface","Hugging Face Blog","",Instant.now(),"success",List.of(row),List.of()));return articles.findByUrlHash(hashUrl(row.url())).orElseThrow();
    }
    String hashUrl(String url){try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(Exception e){throw new RuntimeException(e);}}
    Result result(Document d){
        String field=d.title().contains("OpenAI")?"title":"content",text=field.equals("title")?d.title():d.content();int at=text.indexOf("OpenAI");
        List<Claim> org=at<0?List.of():List.of(new Claim("OpenAI","OpenAI","REPORTED",new Evidence(field,text.codePointCount(0,at),text.codePointCount(0,at)+6,"OpenAI"),null));
        List<Claim> facts=text.isBlank()?List.of():List.of(new Claim(text,null,"REPORTED",new Evidence(field,0,text.codePointCount(0,text.length()),text),null));
        return new Result(d.articleId(),d.inputHash(),org.isEmpty()&&facts.isEmpty()?"EMPTY":"EXTRACTED",d.truncated(),org,List.of(),List.of(),List.of(),facts,List.of());
    }
    void successfulProcess()throws Exception{when(process.execute(any())).thenAnswer(inv->{Request q=inv.getArgument(0);return new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",q.documents().stream().map(this::result).toList());});}
    ExtractionRun await(Long id)throws Exception{for(int n=0;n<400;n++){var r=extraction.get(id);if(Set.of("SUCCESS","FAILED").contains(r.getStatus()))return r;Thread.sleep(20);}throw new AssertionError("extraction not finished");}
    CollectionRun awaitCollection(Long id)throws Exception{for(int n=0;n<400;n++){var r=collections.get(id);if(Set.of("SUCCESS","PARTIAL","FAILED").contains(r.getStatus()))return r;Thread.sleep(20);}throw new AssertionError("collection not finished");}
    @Test void taskPersistsEvidenceAndSkipsFreshResults()throws Exception{
        Article a=insert("fresh","🤖OpenAI发布模型","这是一段功能验收正文。");successfulProcess();
        assertThat(await(extraction.start(null,false).getId()).getStatus()).isEqualTo("SUCCESS");
        mvc.perform(get("/api/events/"+a.getEvent().getId())).andExpect(status().isOk()).andExpect(jsonPath("$.structure.status").value("READY")).andExpect(jsonPath("$.structure.organizations[0].evidence[0].start").value(1));
        mvc.perform(get("/api/events").param("organization","OpenAI")).andExpect(jsonPath("$.length()").value(1));
        var skipped=await(extraction.start(null,false).getId());assertThat(skipped.getSkippedCount()).isEqualTo(1);assertThat(skipped.getProcessedCount()).isZero();verify(process,times(1)).execute(any());
    }
    @Test void bodyUpgradeImmediatelyHidesStaleClaimsAndSearch()throws Exception{
        Article a=insert("upgrade","结构化验收记录","OpenAI发布模型。");successfulProcess();await(extraction.start(null,false).getId());
        insert("upgrade","结构化验收记录","OpenAI发布新版模型。这是更长的新正文，需要重新提取，不应继续显示旧结构化字段。");
        mvc.perform(get("/api/events/"+a.getEvent().getId())).andExpect(jsonPath("$.structure.status").value("STALE")).andExpect(jsonPath("$.structure.organizations.length()").value(0));
        mvc.perform(get("/api/events").param("organization","OpenAI")).andExpect(jsonPath("$.length()").value(0));
        await(extraction.start(null,false).getId());mvc.perform(get("/api/events").param("organization","OpenAI")).andExpect(jsonPath("$.length()").value(1));
    }
    @Test void failedForceKeepsPreviouslyValidResultAndTimestamp()throws Exception{
        Article a=insert("force","OpenAI发布模型","正文");successfulProcess();await(extraction.start(null,false).getId());Instant old=records.findById(a.getId()).orElseThrow().getExtractedAt();
        doThrow(new java.io.IOException("fixture extraction failure")).when(process).execute(any());var r=await(extraction.start(null,true).getId());assertThat(r.getStatus()).isEqualTo("FAILED");
        assertThat(records.findById(a.getId()).orElseThrow().getExtractedAt()).isEqualTo(old);mvc.perform(get("/api/events/"+a.getEvent().getId())).andExpect(jsonPath("$.structure.status").value("READY"));assertThat(gate.isBusy()).isFalse();
    }
    @Test void badBatchCannotPartiallyPersist()throws Exception{
        insert("a","OpenAI发布模型A","正文A");insert("b","OpenAI发布模型B","正文B");when(process.execute(any())).thenAnswer(inv->{Request q=inv.getArgument(0);Result one=result(q.documents().get(0)),two=result(q.documents().get(1));Claim fake=new Claim("假的摘要",null,"REPORTED",new Evidence("content",0,1,"假"),null);return new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(one,new Result(two.articleId(),two.inputHash(),two.status(),two.truncated(),two.organizations(),two.products(),two.eventTypes(),two.eventTimes(),List.of(fake),List.of())));});
        assertThat(await(extraction.start(null,false).getId()).getStatus()).isEqualTo("FAILED");assertThat(records.count()).isZero();assertThat(articles.count()).isEqualTo(2);assertThat(gate.isBusy()).isFalse();
    }
    @Test void transactionalApplyRollsBackFlushFailure()throws Exception{
        insert("rollback","OpenAI发布模型","正文");var snapshot=snapshots.capture(null);List<Result> results=snapshot.documents().stream().map(this::result).toList();
        doThrow(new IllegalStateException("forced flush failure")).when(records).flush();assertThatThrownBy(()->apply.apply(snapshot,snapshot.documents(),results)).hasMessageContaining("forced flush");reset(records);assertThat(records.count()).isZero();
    }
    @Test void staleSnapshotRejectsWrite()throws Exception{
        insert("stale","OpenAI发布模型","初始正文");var old=snapshots.capture(null);insert("stale","OpenAI发布模型","更长正文已经更新，旧快照不能覆盖新的提取版本。");assertThatThrownBy(()->apply.apply(old,old.documents(),old.documents().stream().map(this::result).toList())).hasMessageContaining("过期");assertThat(records.count()).isZero();
    }
    @Test void endpointsEnforceAdminAndAudit()throws Exception{
        mvc.perform(get("/api/admin/extraction-runs")).andExpect(status().isUnauthorized());mvc.perform(get("/api/admin/extraction-runs").with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/extraction-runs").with(user("admin").roles("ADMIN")).contentType("application/json").content("{}")).andExpect(status().isAccepted());
        for(int n=0;n<100&&gate.isBusy();n++)Thread.sleep(20);mvc.perform(get("/api/admin/audit-logs").with(user("admin").roles("ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("EXTRACTION_START"));
    }
    @Test void normalizedAliasesKeepEachRawValueAndCurrentSourceEvidence()throws Exception{
        Article first=insert("alias-cn","谷歌发布新模型","来源正文A"),second=insert("alias-en","Google releases a model","来源正文B");
        when(process.execute(any())).thenAnswer(inv->{Request q=inv.getArgument(0);List<Result> values=q.documents().stream().map(d->{String raw=d.title().startsWith("谷歌")?"谷歌":"Google";Claim org=new Claim(raw,"Google","REPORTED",new Evidence("title",0,raw.length(),raw),null);return new Result(d.articleId(),d.inputHash(),"EXTRACTED",false,List.of(org),List.of(),List.of(),List.of(),List.of(),List.of());}).toList();return new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",values);});
        assertThat(await(extraction.start(null,false).getId()).getStatus()).isEqualTo("SUCCESS");
        Article renamed=articles.findById(second.getId()).orElseThrow();renamed.setSourceName("新的来源名");articles.saveAndFlush(renamed);
        var structure=structures.summarize(articles.findAll());assertThat(structure.organizations()).hasSize(2);
        for(var field:structure.organizations())for(var evidence:field.evidence())assertThat(evidence.quote()).contains(field.value());
        assertThat(structure.organizations().stream().flatMap(f->f.evidence().stream()).anyMatch(e->e.sourceName().equals("新的来源名"))).isTrue();
    }
    @Test void automaticExtractionStillRunsAfterSemanticFailure()throws Exception{
        var row=new CollectorResult.CollectedArticle("OpenAI发布模型","https://huggingface.co/blog/structure-auto",Instant.now(),"正文","摘要",null,"full","industry",null);
        when(collector.collect(eq("huggingface"),anyInt())).thenReturn(new CollectorResult("huggingface","Hugging Face Blog","",Instant.now(),"success",List.of(row),List.of()));
        when(semantic.execute(anyString())).thenThrow(new java.io.IOException("semantic fixture failure"));successfulProcess();
        var run=awaitCollection(collections.start("huggingface",1).getId());assertThat(run.getStatus()).isEqualTo("PARTIAL");assertThat(records.count()).isEqualTo(1);assertThat(run.getMessages()).contains("结构化提取任务");
    }
}

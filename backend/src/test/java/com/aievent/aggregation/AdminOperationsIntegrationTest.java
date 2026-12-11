package com.aievent.aggregation;

import com.aievent.aggregation.dto.*;
import com.aievent.aggregation.dto.SemanticDtos.*;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:admin_operations;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc @ActiveProfiles("test")
class AdminOperationsIntegrationTest {
    @Autowired MockMvc mvc; @Autowired IngestionService ingestion; @Autowired ArticleRepository articles; @Autowired EventRepository events;
    @Autowired NewsSourceRepository sources; @Autowired ClusteringRunRepository runs; @Autowired SemanticSnapshotService snapshots;
    @Autowired ClusteringService clustering; @Autowired CollectionService collection; @Autowired SemanticPlanValidator validator; @SpyBean BackgroundTaskGate gate; @Autowired ObjectMapper mapper;
    @MockBean SemanticProcess process;
    @MockBean CollectorProcess collector;
    @BeforeEach void resetData(){
        articles.deleteAll();events.deleteAll();runs.deleteAll();reset(process,collector,gate);
        for(NewsSource s:sources.findAll()){
            var spec=com.aievent.aggregation.config.SourceCatalog.find(s.getId()).orElseThrow();
            s.configure(spec.name(),spec.feedUrl(),true);sources.save(s);
        }
    }
    Article add(String id,String title,String slug){
        String url=id.equals("qbitai")?"https://www.qbitai.com/2026/11/"+slug+".html":"https://huggingface.co/blog/"+slug;
        var row=new CollectorResult.CollectedArticle(title,url,Instant.parse("2026-11-25T00:00:00Z"),"合成精确去重测试正文".repeat(30),"合成摘要",id.equals("qbitai")?"https://i.qbitai.com/wp-content/uploads/2026/11/fixture.png":null,"full","model",null);
        ingestion.ingest(id,new CollectorResult(id,"","",Instant.now(),"success",List.of(row),List.of()));
        return articles.findAll().stream().filter(a->a.getUrl().equals(url)).findFirst().orElseThrow();
    }
    Plan exactPlan(List<Document> docs){
        Long a=docs.get(0).id(),b=docs.get(1).id();
        return new Plan(1,new Model(SemanticDtos.EXACT_MODEL_ID,SemanticDtos.EXACT_ALGORITHM,0),SemanticDtos.EXACT_ALGORITHM,
            List.of(new Group(List.of(a,b),a,false,List.of())),
            List.of(new Decision(a,null,"singleton",0.0,"独立保留"),new Decision(b,a,"exact_content",1.0,"完整正文相同")),null);
    }
    ClusteringService.RunResponse await(Long id)throws Exception{
        for(int i=0;i<160;i++){var run=clustering.get(id);if(Set.of("SUCCESS","FAILED").contains(run.status())&&!gate.isBusy())return run;Thread.sleep(25);}
        throw new AssertionError("task timeout");
    }
    @Test void sourceRenameUpdatesOldArticleEventFilterAndQbitCover()throws Exception{
        Article article=add("qbitai","量子位改名合成样本","991001");
        mvc.perform(put("/api/admin/sources/qbitai").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON)
            .content("{\"name\":\"量子位AI\",\"feedUrl\":\"https://www.qbitai.com/feed/\",\"enabled\":false}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("量子位AI")).andExpect(jsonPath("$.enabled").value(false));
        assertThat(articles.findById(article.getId()).orElseThrow().getSourceName()).isEqualTo("量子位AI");
        mvc.perform(get("/api/events").param("source","量子位AI")).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].coverImageUrl").value("/api/events/"+article.getEvent().getId()+"/cover"));
        mvc.perform(get("/api/sources")).andExpect(jsonPath("$.length()").value(6));
    }
    @Test void newSourcesUseOfficialEndpointsAndCanBeDisabled() throws Exception {
        String body = mapper.writeValueAsString(Map.of("name", "OpenAI News", "feedUrl", "https://openai.com/news/rss.xml", "enabled", false));
        mvc.perform(put("/api/admin/sources/openai").with(user("admin").roles("ADMIN"))
            .contentType(APPLICATION_JSON).content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        assertThatThrownBy(() -> collection.start("openai", 1))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("停用");
        verifyNoInteractions(collector);
        for (String url : List.of("https://openai.com/", "https://deepmind.google/blog/rss.xml", "https://openai.com.example/news/rss.xml")) {
            assertThatThrownBy(() -> SourceConfigurationService.validateFeed("openai", url))
                .isInstanceOf(ResponseStatusException.class);
        }
        assertThat(SourceConfigurationService.validateFeed("ithome", "https://www.ithome.com/rss/")).endsWith("/rss/");
        assertThat(SourceConfigurationService.validateFeed("deepmind", "https://deepmind.google/blog/rss.xml")).endsWith("/blog/rss.xml");
        assertThat(sources.findAll()).extracting(NewsSource::getId, NewsSource::getName)
            .contains(tuple("ithome", "IT之家 AI"), tuple("openai", "OpenAI News"), tuple("deepmind", "Google DeepMind"));
    }

    @Test void sourceValidationAndTaskGateAreEnforced()throws Exception{
        mvc.perform(get("/api/admin/sources")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/sources").with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        for(String name:List.of("bad,name","bad\nname","Hugging Face Blog")){
            String body=mapper.writeValueAsString(Map.of("name",name,"feedUrl","https://www.qbitai.com/feed","enabled",true));
            mvc.perform(put("/api/admin/sources/qbitai").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        for(String feed:List.of("http://www.qbitai.com/feed","https://127.0.0.1/feed","https://www.qbitai.com/wp-admin","https://x@www.qbitai.com/feed","https://huggingface.co/blog/feed.xml"))
            mvc.perform(put("/api/admin/sources/qbitai").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("name","安全名称","feedUrl",feed,"enabled",true)))).andExpect(status().isBadRequest());
        gate.acquire();try{
            mvc.perform(put("/api/admin/sources/qbitai").with(user("admin").roles("ADMIN")).contentType(APPLICATION_JSON).content("{\"name\":\"量子位\",\"feedUrl\":\"https://www.qbitai.com/feed\",\"enabled\":false}")).andExpect(status().isConflict());
        }finally{gate.release();}
        assertThat(sources.findById("qbitai").orElseThrow().isEnabled()).isTrue();
    }
    @Test void collectorUsesPersistedConfigurationForItsActualCommand(@TempDir Path temp)throws Exception{
        NewsSource source=sources.findById("qbitai").orElseThrow();source.configure("配置后的量子位","https://www.qbitai.com/feed/",true);sources.save(source);
        Path script=temp.resolve("args_fixture.py");
        Files.writeString(script,"import argparse,json\np=argparse.ArgumentParser()\nfor key in ('source','limit','feed-url','source-name'):p.add_argument('--'+key)\na=p.parse_args()\nprint(json.dumps({'sourceId':a.source,'sourceName':a.source_name,'feedUrl':a.feed_url,'status':'failed','articles':[],'errors':[]}))\n",StandardCharsets.UTF_8);
        String python=Path.of("../collector/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString();
        var result=new CollectorProcess(mapper,sources,python,script.toString(),10).collect("qbitai",1);
        assertThat(result.feedUrl()).isEqualTo(source.getFeedUrl());assertThat(result.sourceName()).isEqualTo(source.getName());
    }
    @Test void sourceSelectionHappensAfterGateAcquisitionSoCommittedDisableIsObserved(){
        doAnswer(call->{
            NewsSource source=sources.findById("qbitai").orElseThrow();source.configure(source.getName(),source.getFeedUrl(),false);sources.saveAndFlush(source);
            return call.callRealMethod();
        }).when(gate).acquire();
        assertThatThrownBy(()->collection.start("qbitai",1)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("停用");
        assertThat(gate.isBusy()).isFalse();verifyNoInteractions(collector);
    }

    @Test void exactModeHasItsOwnMetadataAndCannotBeAppliedAsSemantic()throws Exception{
        add("qbitai","精确正文转载样本甲","991002");add("huggingface","精确正文转载样本乙","exact-b");
        when(process.execute(anyString())).thenAnswer(call->{Request request=mapper.readValue(call.getArgument(0,String.class),Request.class);assertThat(request.mode()).isEqualTo("EXACT");return exactPlan(request.documents());});
        var preview=await(clustering.start(true,null,.84,168,"EXACT").id());
        assertThat(preview.status()).isEqualTo("SUCCESS");assertThat(preview.mode()).isEqualTo("EXACT");assertThat(preview.modelId()).isEqualTo(SemanticDtos.EXACT_MODEL_ID);
        assertThatThrownBy(()->clustering.start(false,preview.id(),.84,168,"SEMANTIC")).isInstanceOf(ResponseStatusException.class).hasMessageContaining("任务模式");
        assertThat(gate.isBusy()).isFalse();
        assertThat(await(clustering.start(false,preview.id(),.84,168).id()).status()).isEqualTo("SUCCESS");
        assertThat(articles.count()).isEqualTo(2);assertThat(events.findAll().stream().filter(e->e.getMergedIntoId()==null).count()).isEqualTo(1);
    }
    @Test void exactValidatorRejectsSemanticEvidenceAndLegacyDefaultsRemainSemantic()throws Exception{
        add("qbitai","精确模式验证样本甲","991003");add("huggingface","精确模式验证样本乙","exact-c");
        Request request=snapshots.capture(168,.84,"EXACT").request();Plan good=exactPlan(request.documents());validator.validate(request,good);
        var edge=good.decisions().get(1);
        Plan wrong=new Plan(1,good.model(),good.algorithmVersion(),good.groups(),List.of(good.decisions().get(0),new Decision(edge.articleId(),edge.matchedArticleId(),"semantic",.95,"混入语义证据")),null);
        assertThatThrownBy(()->validator.validate(request,wrong)).isInstanceOf(IllegalArgumentException.class);
        ClusteringRun legacy=new ClusteringRun();var mode=ClusteringRun.class.getDeclaredField("mode");mode.setAccessible(true);mode.set(legacy,null);assertThat(legacy.getMode()).isEqualTo("SEMANTIC");
        assertThat(mapper.readValue("{\"schemaVersion\":1,\"algorithmVersion\":\"semantic-v1\",\"windowHours\":168,\"threshold\":0.84,\"documents\":[]}",Request.class).mode()).isEqualTo("SEMANTIC");
    }
}

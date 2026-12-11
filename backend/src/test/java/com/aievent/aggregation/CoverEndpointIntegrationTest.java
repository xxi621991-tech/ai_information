package com.aievent.aggregation;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.Article;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:cover_tests;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CoverEndpointIntegrationTest {
    @TempDir static Path cache;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) { registry.add("app.covers.directory",()->cache.toString()); }
    @Autowired MockMvc mvc;
    @Autowired IngestionService ingestion;
    @Autowired ArticleRepository articles;
    @Autowired EventRepository events;
    @MockBean CoverTransport transport;
    @MockBean CoverDnsResolver dns;
    Article article;
    byte[] png;
    @BeforeEach void seed() throws Exception {
        articles.deleteAll();events.deleteAll();reset(transport,dns);
        when(dns.resolve(anyString())).thenReturn(new InetAddress[]{InetAddress.getByAddress(new byte[]{8,8,8,8})});
        var row=new CollectorResult.CollectedArticle("Qbit cover fixture","https://www.qbitai.com/2026/11/512370.html",Instant.now(),"正文","摘要",
            "https://i.qbitai.com/wp-content/uploads/2026/11/example.png","full","industry",null);
        ingestion.ingest("qbitai",new CollectorResult("qbitai","","",Instant.now(),"success",List.of(row),List.of()));
        article=articles.findAll().get(0);
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",output);png=output.toByteArray();
        when(transport.fetch(any(),any())).thenAnswer(call->new CoverTransport.Response(200,"image/png",png.length,new ByteArrayInputStream(png)));
    }
    @Test void dtoMapsQbitCoverWithoutChangingStoredSourceUrl() throws Exception {
        Long eventId=article.getEvent().getId();
        mvc.perform(get("/api/events")).andExpect(status().isOk()).andExpect(jsonPath("$[0].coverImageUrl").value("/api/events/"+eventId+"/cover"));
        mvc.perform(get("/api/events/"+eventId)).andExpect(status().isOk())
            .andExpect(jsonPath("$.coverImageUrl").value("/api/events/"+eventId+"/cover"))
            .andExpect(jsonPath("$.articles[0].coverImageUrl").value("/api/articles/"+article.getId()+"/cover"));
        org.assertj.core.api.Assertions.assertThat(articles.findById(article.getId()).orElseThrow().getCoverImageUrl()).startsWith("https://i.qbitai.com/");
    }
    @Test void publicGetStreamsOnlyValidatedImageWithSafeHeaders() throws Exception {
        mvc.perform(get("/api/articles/"+article.getId()+"/cover")).andExpect(status().isOk())
            .andExpect(content().contentType("image/png")).andExpect(content().bytes(png))
            .andExpect(header().string("X-Content-Type-Options","nosniff")).andExpect(header().string("Cache-Control","max-age=3600, public"));
        mvc.perform(get("/api/events/"+article.getEvent().getId()+"/cover")).andExpect(status().isOk()).andExpect(content().bytes(png));
        mvc.perform(get("/api/articles/999999/cover")).andExpect(status().isNotFound());
        mvc.perform(post("/api/articles/"+article.getId()+"/cover")).andExpect(status().isUnauthorized());
    }
}


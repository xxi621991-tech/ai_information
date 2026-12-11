package com.aievent.aggregation.service;

import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.ArticleRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoverServiceTest {
    @TempDir Path cache;
    ArticleRepository articles;
    CoverTransport transport;
    CoverDnsResolver dns;
    Article article;
    CoverService service;
    byte[] png;
    static final String IMAGE="https://i.qbitai.com/wp-content/uploads/2026/11/example.png";
    static final String PAGE="https://www.qbitai.com/2026/11/512370.html";

    @BeforeEach void setup() throws Exception {
        articles=mock(ArticleRepository.class); transport=mock(CoverTransport.class); dns=mock(CoverDnsResolver.class);
        when(dns.resolve(anyString())).thenReturn(new InetAddress[]{InetAddress.getByAddress(new byte[]{8,8,8,8})});
        article=new Article(new Event(),"hash",PAGE,"qbitai","量子位","Title","Content","Summary",IMAGE,null,java.time.Instant.now(),"full","");
        ReflectionTestUtils.setField(article,"id",3L);
        when(articles.findById(3L)).thenReturn(Optional.of(article));
        service=new CoverService(articles,transport,dns,mock(EventCanonicalService.class),cache.toString(),5242880,104857600,256);
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",output);
        png=output.toByteArray();
    }
    CoverTransport.Response response(int status,String type,byte[] bytes,long declared) {
        return new CoverTransport.Response(status,type,declared,new ByteArrayInputStream(bytes));
    }
    @Test void storedPairSetsRefererAndUsesValidatedCache() throws Exception {
        when(transport.fetch(URI.create(IMAGE),URI.create(PAGE))).thenAnswer(call->response(200,"image/png",png,png.length));
        var first=service.forArticle(3L); var second=service.forArticle(3L);
        assertThat(first.contentType()).isEqualTo("image/png");
        assertThat(Files.readAllBytes(first.path())).isEqualTo(png);
        assertThat(second.path()).isEqualTo(first.path());
        assertThat(second.bytes()).isEqualTo(png);
        verify(transport,times(1)).fetch(URI.create(IMAGE),URI.create(PAGE));
    }
    @Test void unknownArticleAndUntrustedStoredUrlsAreRejected() {
        assertThatThrownBy(()->service.forArticle(999L)).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(404));
        for(String bad:List.of("http://i.qbitai.com/wp-content/uploads/x.png","https://i.qbitai.com.evil.example/wp-content/uploads/x.png",
            "https://i.qbitai.com:444/wp-content/uploads/x.png","https://user@i.qbitai.com/wp-content/uploads/x.png",
            "https://i.qbitai.com/wp-content/uploads/../x.png","https://i.qbitai.com/wp-content/uploads/%2e%2e/x.png",
            "https://i.qbitai.com/wp-content/uploads/x.svg","https://i.qbitai.com/wp-content/uploads/x.png?url=http://127.0.0.1")) {
            assertThat(CoverPolicy.isQbitImage(bad)).isFalse();
        }
        assertThatThrownBy(()->CoverPolicy.article("https://www.qbitai.com/wp-admin/admin.php")).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(transport);
    }
    @Test void mixedPublicAndPrivateDnsIsRejectedBeforeNetwork() throws Exception {
        when(dns.resolve("i.qbitai.com")).thenReturn(new InetAddress[]{InetAddress.getByAddress(new byte[]{8,8,8,8}),InetAddress.getByAddress(new byte[]{127,0,0,1})});
        assertThatThrownBy(()->service.forArticle(3L)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(transport);
        for(String address:List.of("127.0.0.1","10.0.0.1","192.168.1.2","169.254.169.254","100.64.1.1","::1","fc00::1","fe80::1","2001:db8::1")) {
            assertThat(CoverPolicy.isPublicAddress(InetAddress.getByName(address))).as(address).isFalse();
        }
    }
    @Test void redirectsXmlAndMimeSignatureMismatchAreNeverCached() throws Exception {
        when(transport.fetch(any(),any()))
            .thenAnswer(call->response(302,"image/png",png,png.length))
            .thenAnswer(call->response(200,"application/xml","<Error>denied</Error>".getBytes(),20))
            .thenAnswer(call->response(200,"image/jpeg",png,png.length))
            .thenAnswer(call->response(200,"image/png","<html>not image</html>".getBytes(),22));
        for(int i=0;i<4;i++) assertThatThrownBy(()->service.forArticle(3L)).isInstanceOf(ResponseStatusException.class);
        try(var paths=Files.list(cache)){assertThat(paths.toList()).isEmpty();}
    }
    @Test void unknownLengthStillHasStreamingSizeLimit() throws Exception {
        CoverService tiny=new CoverService(articles,transport,dns,mock(EventCanonicalService.class),cache.toString(),32,1000,10);
        when(transport.fetch(any(),any())).thenAnswer(call->response(200,"image/png",new byte[33],-1));
        assertThatThrownBy(()->tiny.forArticle(3L)).isInstanceOf(ResponseStatusException.class);
        try(var paths=Files.list(cache)){assertThat(paths.toList()).isEmpty();}
    }
    @Test void cacheFileLimitEvictsOlderImages() throws Exception {
        CoverService one=new CoverService(articles,transport,dns,mock(EventCanonicalService.class),cache.toString(),5242880,104857600,1);
        when(transport.fetch(any(),any())).thenAnswer(call->response(200,"image/png",png,png.length));
        CoverService.CoverFile responseOne=one.forArticle(3L);
        Path first=responseOne.path();
        ReflectionTestUtils.setField(article,"coverImageUrl","https://i.qbitai.com/wp-content/uploads/2026/11/second.png");
        Path second=one.forArticle(3L).path();
        assertThat(Files.exists(first)).isFalse();
        assertThat(Files.exists(second)).isTrue();
        assertThat(responseOne.bytes()).isEqualTo(png); // The HTTP body remains available after the cache path was evicted.
    }

    @Test void realWebpIsDecodedAndCachedThroughTheCoverService() throws Exception {
        // Synthetic 3 x 2 lossless WebP, not a remote asset.
        byte[] webp = Base64.getDecoder().decode("UklGRh4AAABXRUJQVlA4TBEAAAAvAkAAAAdQv1p0uv+BiOh/AAA=");
        String url = "https://i.qbitai.com/wp-content/uploads/2026/11/example.webp";
        ReflectionTestUtils.setField(article, "coverImageUrl", url);
        when(transport.fetch(URI.create(url), URI.create(PAGE)))
            .thenAnswer(call -> response(200, "image/webp", webp, webp.length));

        var first = service.forArticle(3L);
        var cached = service.forArticle(3L);
        assertThat(first.contentType()).isEqualTo("image/webp");
        assertThat(first.bytes()).isEqualTo(webp);
        assertThat(cached.bytes()).isEqualTo(webp);
        verify(transport, times(1)).fetch(URI.create(url), URI.create(PAGE));
    }

    @Test void fakeWebpAndExcessiveDimensionsAreRejectedWithoutCache() throws Exception {
        byte[] fakeWebp=new byte[30];
        System.arraycopy("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,fakeWebp,0,4);
        java.nio.ByteBuffer.wrap(fakeWebp,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(22);
        System.arraycopy("WEBPVP8 ".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,fakeWebp,8,8);
        byte[] hugePng=png.clone();
        java.nio.ByteBuffer.wrap(hugePng,16,8).putInt(100000).putInt(100000);
        java.util.zip.CRC32 crc=new java.util.zip.CRC32();
        crc.update(hugePng,12,17);
        java.nio.ByteBuffer.wrap(hugePng,29,4).putInt((int)crc.getValue());
        when(transport.fetch(any(),any()))
            .thenAnswer(call->response(200,"image/webp",fakeWebp,fakeWebp.length))
            .thenAnswer(call->response(200,"image/png",hugePng,hugePng.length));
        assertThatThrownBy(()->service.forArticle(3L)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->service.forArticle(3L)).isInstanceOf(ResponseStatusException.class);
        try(var paths=Files.list(cache)){assertThat(paths.toList()).isEmpty();}
    }

    @Test void concurrentRequestsShareOneDownload() throws Exception {
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        when(transport.fetch(any(),any())).thenAnswer(call->{entered.countDown();release.await(2,TimeUnit.SECONDS);return response(200,"image/png",png,png.length);});
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Future<CoverService.CoverFile> first=pool.submit(()->service.forArticle(3L));
            assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
            Future<CoverService.CoverFile> second=pool.submit(()->service.forArticle(3L));
            release.countDown();
            assertThat(first.get(3,TimeUnit.SECONDS)).isEqualTo(second.get(3,TimeUnit.SECONDS));
            verify(transport,times(1)).fetch(any(),any());
        } finally {release.countDown();pool.shutdownNow();}
    }
}





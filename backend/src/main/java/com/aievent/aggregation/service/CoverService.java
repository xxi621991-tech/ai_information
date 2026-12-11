// 按已入库文章读取封面，负责校验、共享下载和缓存。
// 没有可用封面时让前端按无图处理。
package com.aievent.aggregation.service;

import com.aievent.aggregation.entity.Article;
import com.aievent.aggregation.repository.ArticleRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Service
public class CoverService {
    public record CoverFile(Path path, String contentType, byte[] bytes) {}
    private final ArticleRepository articles;
    private final EventCanonicalService canonical;
    private final CoverTransport transport;
    private final CoverDnsResolver resolver;
    private final Path directory;
    private final int maxBytes;
    private final long maxCacheBytes;
    private final int maxCacheFiles;
    private final ConcurrentMap<String, CompletableFuture<CoverFile>> inFlight = new ConcurrentHashMap<>();
    private final Semaphore downloads = new Semaphore(4);
    private static final long CACHE_AGE_MS = Duration.ofDays(1).toMillis();
    private static final Set<String> TYPES = Set.of("image/png", "image/jpeg", "image/webp", "image/gif");

    public CoverService(ArticleRepository articles, CoverTransport transport, CoverDnsResolver resolver, EventCanonicalService canonical,
                        @Value("${app.covers.directory:./data/covers}") String directory,
                        @Value("${app.covers.max-bytes:5242880}") int maxBytes,
                        @Value("${app.covers.cache-max-bytes:104857600}") long maxCacheBytes,
                        @Value("${app.covers.cache-max-files:256}") int maxCacheFiles) {
        this.articles=articles; this.transport=transport; this.resolver=resolver; this.canonical=canonical;
        this.directory=Path.of(directory).toAbsolutePath().normalize();
        this.maxBytes=Math.min(Math.max(maxBytes, 32), 5*1024*1024);
        this.maxCacheBytes=Math.max(this.maxBytes, Math.min(maxCacheBytes, 100*1024*1024));
        this.maxCacheFiles=Math.max(1, Math.min(maxCacheFiles, 256));
    }
    public CoverFile forArticle(Long id) {
        Article article=articles.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"文章不存在"));
        return cover(article);
    }
    public CoverFile forEvent(Long id) {
        Long activeId=canonical.resolve(id).getId();
        Article article=articles.findAllByEventIdOrderByCollectedAtAsc(activeId).stream()
            .filter(a->"qbitai".equals(a.getSourceId()) && CoverPolicy.isQbitImage(a.getCoverImageUrl())).findFirst()
            .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"事件封面不存在"));
        return cover(article);
    }
    // 先按已保存的文章数据确定封面地址。
    // 缓存可用时直接返回，同一图片同时被请求时复用正在下载的结果。
    private CoverFile cover(Article article) {
        if (!"qbitai".equals(article.getSourceId())) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有可用的量子位封面");
        URI image=CoverPolicy.image(article.getCoverImageUrl());
        URI referer=CoverPolicy.article(article.getUrl());
        String key=hash(article.getId()+"\n"+image+"\n"+referer);
        Path target=directory.resolve(key+".image");
        CoverFile cached=cached(target);
        if (cached!=null) return cached;
        CompletableFuture<CoverFile> future=new CompletableFuture<>();
        CompletableFuture<CoverFile> other=inFlight.putIfAbsent(key,future);
        if (other!=null) {
            try { return other.get(25,TimeUnit.SECONDS); }
            catch(Exception ex) { throw unavailable("封面暂时不可用"); }
        }
        boolean permitted=downloads.tryAcquire();
        try {
            if (!permitted) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"封面读取繁忙");
            validateDns(image.getHost());
            validateDns(referer.getHost());
            Files.createDirectories(directory);
            CoverFile result=download(image,referer,target);
            prune(target);
            future.complete(result);
            return result;
        } catch (ResponseStatusException ex) {
            future.completeExceptionally(ex); throw ex;
        } catch (Exception ex) {
            future.completeExceptionally(ex); throw unavailable("封面暂时不可用");
        } finally {
            if(permitted) downloads.release();
            inFlight.remove(key,future);
        }
    }
    private void validateDns(String host) throws IOException {
        InetAddress[] addresses=resolver.resolve(host);
        if(addresses==null || addresses.length==0 || Arrays.stream(addresses).anyMatch(a->!CoverPolicy.isPublicAddress(a)))
            throw unavailable("封面地址不可用");
    }
    private synchronized CoverFile cached(Path path) {
        try {
            if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)>maxBytes
                || System.currentTimeMillis()-Files.getLastModifiedTime(path).toMillis()>CACHE_AGE_MS) return null;
            byte[] bytes=Files.readAllBytes(path);
            String type=detectType(bytes);
            return new CoverFile(path,type,bytes);
        } catch(Exception ex) { return null; }
    }
    // 读取封面时检查响应及图片本身，并在下载完整后写入缓存，避免留下半张图片。
    private CoverFile download(URI image, URI referer, Path target) throws IOException {
        Path temporary=Files.createTempFile(directory,"cover-",".tmp");
        try (CoverTransport.Response response=transport.fetch(image,referer)) {
            // Never follow redirections: the destination was not the stored, validated image.
            if(response.status()!=200) throw unavailable("来源未返回可用封面");
            String mime=response.contentType()==null?"":response.contentType().split(";",2)[0].strip().toLowerCase(Locale.ROOT);
            if(!TYPES.contains(mime) || response.contentLength()>maxBytes) throw unavailable("来源未返回可用图片");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] buffer=new byte[8192]; int read,total=0;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
            while((read=response.body().read(buffer))!=-1) {
                total+=read;
                if(total>maxBytes || System.nanoTime()>deadline) throw unavailable("封面超过读取限制");
                bytes.write(buffer,0,read);
            }
            byte[] imageBytes=bytes.toByteArray();
            String actual=detectType(imageBytes);
            if(!actual.equals(mime)) throw unavailable("封面类型与内容不一致");
            Files.write(temporary,imageBytes);
            try { Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ex) { Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING); }
            return new CoverFile(target,actual,imageBytes);
        } finally { Files.deleteIfExists(temporary); }
    }
    // 按文件字节中的图片特征判断格式，让响应类型反映实际内容。
    static String detectType(byte[] bytes) throws IOException {
        if(bytes.length<12) throw new IOException("Invalid image");
        String type;
        if(bytes[0]==(byte)0x89 && bytes[1]=='P' && bytes[2]=='N' && bytes[3]=='G'
            && bytes[4]==13 && bytes[5]==10 && bytes[6]==26 && bytes[7]==10) type="image/png";
        else if(bytes[0]==(byte)0xff && bytes[1]==(byte)0xd8 && bytes[2]==(byte)0xff
            && bytes[bytes.length-2]==(byte)0xff && bytes[bytes.length-1]==(byte)0xd9) type="image/jpeg";
        else if(new String(bytes,0,6,StandardCharsets.US_ASCII).matches("GIF8[79]a") && bytes[bytes.length-1]==0x3b) type="image/gif";
        else if(new String(bytes,0,4,StandardCharsets.US_ASCII).equals("RIFF")
            && new String(bytes,8,4,StandardCharsets.US_ASCII).equals("WEBP")) {
            long size=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(bytes,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
            if(bytes.length<30 || size+8!=bytes.length) throw new IOException("Invalid WebP");
            String chunk=new String(bytes,12,4,StandardCharsets.US_ASCII);
            if(!Set.of("VP8 ","VP8L","VP8X").contains(chunk)) throw new IOException("Invalid WebP");
            type="image/webp";
        } else throw new IOException("Invalid image signature");
        // Parse actual image headers rather than caching arbitrary bytes with a forged MIME or signature.
        try (ImageInputStream input=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext()) throw new IOException("Invalid image header");
            ImageReader reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<1 || height<1 || (long)width*height>16000000) throw new IOException("Image dimensions exceed limit");
                if(reader.read(0)==null) throw new IOException("Invalid image data");
            } finally { reader.dispose(); }
        }
        return type;
    }
    private synchronized void prune(Path retained) throws IOException {
        List<Path> files;
        try(var paths=Files.list(directory)) {
            files=paths.filter(p->p.getFileName().toString().matches("[a-f0-9]{64}\\.image"))
                .filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)).toList();
        }
        List<Path> sorted=new ArrayList<>(files);
        sorted.sort(Comparator.comparingLong(CoverService::modified));
        long total=0; for(Path path:sorted) total+=Files.size(path);
        int count=sorted.size();
        for(Path path:sorted) {
            if(total<=maxCacheBytes && count<=maxCacheFiles) break;
            if(path.equals(retained)) continue;
            long size=Files.size(path); Files.deleteIfExists(path); total-=size; count--;
        }
    }
    private static long modified(Path path) { try{return Files.getLastModifiedTime(path).toMillis();}catch(IOException ex){return 0;} }
    private static ResponseStatusException unavailable(String message) { return new ResponseStatusException(HttpStatus.BAD_GATEWAY,message); }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception ex) { throw new IllegalStateException(ex); }
    }
}




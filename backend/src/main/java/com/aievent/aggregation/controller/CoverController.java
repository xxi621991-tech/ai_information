// 把已入库事件或文章的封面返回给浏览器，图片数据由 CoverService 准备。
package com.aievent.aggregation.controller;

import com.aievent.aggregation.service.CoverService;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.time.Duration;

@RestController
public class CoverController {
    private final CoverService covers;
    public CoverController(CoverService covers) { this.covers=covers; }
    @GetMapping("/api/articles/{id}/cover")
    public ResponseEntity<byte[]> article(@PathVariable Long id) throws IOException { return image(covers.forArticle(id)); }
    @GetMapping("/api/events/{id}/cover")
    public ResponseEntity<byte[]> event(@PathVariable Long id) throws IOException { return image(covers.forEvent(id)); }
    private ResponseEntity<byte[]> image(CoverService.CoverFile cover) throws IOException {

        return ResponseEntity.ok().contentType(MediaType.parseMediaType(cover.contentType()))
            .contentLength(cover.bytes().length).cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
            .header("X-Content-Type-Options","nosniff").body(cover.bytes());
    }
}



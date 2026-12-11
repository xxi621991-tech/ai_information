// Java 与 Python 采集脚本之间的桥接层。
// 向脚本传入来源和条数，读取并解析 JSON 返回值。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.CollectorResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.*;

@Component
public class CollectorProcess {
    private final ObjectMapper mapper;
    private final String python;
    private final Path script;
    private final long timeoutSeconds;
    private final com.aievent.aggregation.repository.NewsSourceRepository sources;
    public CollectorProcess(ObjectMapper mapper,com.aievent.aggregation.repository.NewsSourceRepository sources,
                            @Value("${app.collector.python}") String python,
                            @Value("${app.collector.script}") String script,
                            @Value("${app.collector.timeout-seconds:240}") long timeoutSeconds) {
        this.sources=sources; this.mapper = mapper; this.python = python; this.script = Path.of(script).toAbsolutePath().normalize();
        this.timeoutSeconds = timeoutSeconds;
    }
    // 重新读取当前来源配置，把来源编号、采集条数、名称和 RSS 地址传给 Python。
    // Java 等待脚本结束再解析结果。
    public CollectorResult collect(String sourceId, int limit) throws Exception {
        var source=sources.findById(sourceId).orElseThrow(()->new IOException("未知数据源"));
        if(!source.isEnabled())throw new IOException("数据源已停用");
        ProcessBuilder builder = new ProcessBuilder(python, script.toString(), "--source", sourceId, "--limit", String.valueOf(limit),"--feed-url",source.getFeedUrl(),"--source-name",source.getName());
        builder.environment().put("PYTHONIOENCODING", "utf-8");
        builder.environment().put("PYTHONUTF8", "1");
        Process process = builder.start();
        ExecutorService readers = Executors.newFixedThreadPool(2, task -> { Thread thread = new Thread(task, "collector-output"); thread.setDaemon(true); return thread; });
        try {
            Future<String> stdout = readers.submit(() -> readBounded(process.getInputStream(), 12 * 1024 * 1024));
            Future<String> stderr = readers.submit(() -> readBounded(process.getErrorStream(), 256 * 1024));
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly(); throw new IOException("采集进程超时");
            }
            String json = stdout.get(5, TimeUnit.SECONDS);
            String diagnostic = stderr.get(5, TimeUnit.SECONDS);
            if (json.isBlank()) throw new IOException("采集器未返回JSON（退出码 " + process.exitValue() + "）");
            CollectorResult result = mapper.readValue(json, CollectorResult.class);
            if (process.exitValue() != 0 && !"failed".equals(result.status())) throw new IOException("采集进程异常退出");
            return result;
        } finally {
            process.destroyForcibly(); readers.shutdownNow();
        }
    }
    // 读取子进程数据时限定大小，避免异常输出大量内容把后端内存占满。
    private static String readBounded(InputStream input, int maxBytes) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192]; int total = 0, read;
            while ((read = input.read(chunk)) != -1) {
                total += read;
                if (total <= maxBytes) output.write(chunk, 0, read);
            }
            if (total > maxBytes) throw new IOException("采集输出超过大小上限");
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}


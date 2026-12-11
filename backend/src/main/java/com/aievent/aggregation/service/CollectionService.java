// 串起来源选择、采集器调用、入库和后续处理。
// 用户看到的任务进度来自这里累计的统计。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.CollectorResult;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.entity.CollectionRun.TriggerType;
import com.aievent.aggregation.repository.*;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.*;

@Service
public class CollectionService {
    private final CollectionRunRepository runs;
    private final NewsSourceRepository sources;
    private final IngestionService ingestion;
    private final CollectorProcess collector;
    private final BackgroundTaskGate gate;
    private final ClusteringService clustering;
    private final boolean semanticAutoEnabled;
    private final ExtractionService extraction;private final boolean extractionAutoEnabled;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> { Thread thread = new Thread(task, "news-collection"); thread.setDaemon(true); return thread; });

    public CollectionService(CollectionRunRepository runs, NewsSourceRepository sources, IngestionService ingestion, CollectorProcess collector, BackgroundTaskGate gate, ClusteringService clustering,
        @org.springframework.beans.factory.annotation.Value("${app.semantic.auto-enabled:true}") boolean semanticAutoEnabled,ExtractionService extraction,
        @org.springframework.beans.factory.annotation.Value("${app.extraction.auto-enabled:true}") boolean extractionAutoEnabled) {
        this.runs = runs; this.sources = sources; this.ingestion = ingestion; this.collector = collector; this.gate=gate; this.clustering=clustering; this.semanticAutoEnabled=semanticAutoEnabled;this.extraction=extraction;this.extractionAutoEnabled=extractionAutoEnabled;
    }
    public CollectionRun start(String sourceId, int limit) {
        return start(sourceId, limit, TriggerType.MANUAL);
    }

    public CollectionRun startScheduled(int limit) {
        return start(null, limit, TriggerType.SCHEDULED);
    }

    /** Executes one full catch-up collection synchronously for low-memory run-once-and-exit mode. */
    // 单次补采直接等待所有来源和后处理结束，因此启动器读到退出码时任务已经有终态。
    public CollectionRun runOnce(int limit) {
        if (limit < 1 || limit > 20) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit需在1至20之间");
        if (!gate.tryAcquire()) {
            return recordSkipped("已有后台任务执行，本轮补采已跳过");
        }
        boolean executed = false;
        try {
            List<NewsSource> selected = sources.findAll().stream().filter(NewsSource::isEnabled).toList();
            if (selected.isEmpty()) {
                return recordSkipped("没有启用的数据源，本轮补采已跳过");
            }
            CollectionRun run = runs.saveAndFlush(new CollectionRun(null, TriggerType.SCHEDULED));
            executed = true;
            execute(run.getId(), selected, limit);
            return runs.findById(run.getId()).orElse(run);
        } finally {
            if (!executed) gate.release();
        }
    }

    // 常规采集先占用后台任务名额。
    // 手动和自动入口共享这一层，自动遇到已有任务时记录跳过。
    private CollectionRun start(String sourceId, int limit, TriggerType trigger) {
        if (limit < 1 || limit > 20) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit需在1至20之间");
        if (trigger == TriggerType.MANUAL) {
            gate.acquire();
        } else if (!gate.tryAcquire()) {
            return recordSkipped("已有后台任务执行，本轮自动采集已跳过");
        }

        boolean submitted = false;
        try {
            // Select enabled sources while holding the same gate used by source configuration.
            // 来源为空时扫过当前启用的全部来源，指定来源时先检查它存在并已启用。
            // 持锁期间读配置可避免判断与改配置交叉。
            String requestedSource = sourceId == null || sourceId.isBlank() ? null : sourceId;
            List<NewsSource> selected;
            if (requestedSource == null) {
                selected = sources.findAll().stream().filter(NewsSource::isEnabled).toList();
            } else {
                NewsSource source = sources.findById(requestedSource)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知数据源"));
                if (!source.isEnabled()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据源已停用");
                selected = List.of(source);
            }
            if (selected.isEmpty()) {
                if (trigger == TriggerType.SCHEDULED) return recordSkipped("没有启用的数据源，本轮自动采集已跳过");
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有启用的数据源");
            }
            CollectionRun run = runs.saveAndFlush(new CollectionRun(requestedSource, trigger));
            // 先把任务编号写入数据库，再交由后台线程执行。
            // 请求可以很快返回，页面可用编号查进度。
            executor.submit(() -> execute(run.getId(), selected, limit));
            submitted = true;
            return run;
        } finally {
            if (!submitted) gate.release();
        }
    }

    private CollectionRun recordSkipped(String message) {
        CollectionRun run = new CollectionRun(null, TriggerType.SCHEDULED);
        run.add(0, 0, 0, 0, message);
        run.finish("SKIPPED");
        return runs.saveAndFlush(run);
    }

    private void execute(Long id, List<NewsSource> selected, int limit) {
        CollectionRun run = null;
        int successfulSources = 0;
        try {
            run = runs.findById(id).orElseThrow(); run.start(); runs.saveAndFlush(run);
            // 逐源获取并尝试入库。
            // 每个来源单独记录成功、跳过或失败，所以其中一个网站出错时其他网站仍可继续。
            for (NewsSource source : selected) {
                try {
                    CollectorResult result = collector.collect(source.getId(), limit);
                    var stats = ingestion.ingest(source.getId(), result);
                    int sourceErrors = result.errors() == null ? 0 : result.errors().size();
                    String sourceMessages = result.errors() == null ? "" : result.errors().stream()
                        .map(error -> error.message() == null ? "采集失败" : error.message()).reduce((a,b) -> a + "; " + b).orElse("");
                    int errorCount = stats.errors() + sourceErrors;
                    if ("failed".equals(result.status()) && errorCount == 0) errorCount = 1;
                    if (!"failed".equals(result.status())) successfulSources++;
                    run.add(stats.fetched(), stats.inserted(), stats.skipped(), errorCount,
                        source.getId() + ": " + result.status() + (sourceMessages.isBlank() ? "" : " " + sourceMessages) + " " + String.join("; ", stats.messages()));
                } catch (Exception ex) {
                    source.record("failed"); sources.save(source);
                    run.add(0, 0, 0, 1, source.getId() + ": " + ex.getClass().getSimpleName() + " " + safeMessage(ex));
                }
                runs.saveAndFlush(run);
            }
            // 有来源成功且启用了语义处理时，再尝试把这些报道归到对应事件。
            // 聚类失败只计入后处理错误，已入库文章仍在。
            if (successfulSources > 0 && semanticAutoEnabled) {
                try {
                    var semanticRun=clustering.automatic();
                    if (!"SUCCESS".equals(semanticRun.getStatus())) run.add(0,0,0,1,"语义合并失败，采集原文已保留: " + semanticRun.getMessage());
                    else run.add(0,0,0,0,"语义聚类任务 " + semanticRun.getId() + " 已完成，减少事件 " + semanticRun.getMergeCount() + " 个");
                } catch(Exception ex) {run.add(0,0,0,1,"语义合并失败: "+safeMessage(ex));}
            }
            // 归组后再按文章提取可追溯的信息。
            // 即使上一阶段失败，只要来源成功且该功能开启，这一步仍会尝试执行。
            if (successfulSources > 0 && extractionAutoEnabled) {
                try {
                    var extractionRun=extraction.automatic();
                    if(!"SUCCESS".equals(extractionRun.getStatus()))run.add(0,0,0,1,"结构化提取失败，原文已保留: "+extractionRun.getMessage());
                    else run.add(0,0,0,0,"结构化提取任务 "+extractionRun.getId()+" 已完成，处理 "+extractionRun.getProcessedCount()+" 篇，跳过 "+extractionRun.getSkippedCount()+" 篇");
                } catch(Exception ex) {run.add(0,0,0,1,"结构化提取失败: "+safeMessage(ex));}
            }
            // 用成功来源数和错误数确定整轮状态。
            // 完全没有成功来源是失败，有成功来源又有错误就是部分成功。
            run.finish(successfulSources == 0 ? "FAILED" : run.getErrorCount() > 0 ? "PARTIAL" : "SUCCESS");
        } catch (Exception ex) {
            if (run != null) { run.add(0, 0, 0, 1, "采集任务终止: " + safeMessage(ex)); run.finish("FAILED"); }
        } finally {
            // 最后保存终态，并保证释放任务门闩。
            // 这样失败也不会一直挡住下一轮。
            try { if (run != null) runs.saveAndFlush(run); } finally { gate.release(); }
        }
    }
    private static String safeMessage(Exception ex) {
        String message = ex.getMessage() == null ? "未知错误" : ex.getMessage();
        return message.substring(0, Math.min(1000, message.length()));
    }
    public List<CollectionRun> list() { return runs.findTop50ByOrderByStartedAtDesc(); }
    public CollectionRun get(Long id) { return runs.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在")); }
    @PreDestroy void shutdown() { executor.shutdownNow(); }
}

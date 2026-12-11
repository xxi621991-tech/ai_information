// 启动结构化提取任务、筛选要处理的文章、分批调用 Python，并把状态与统计写回任务表。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.dto.ExtractionDtos;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.*;
@Service
public class ExtractionService {
    private final ExtractionRunRepository runs;private final ArticleExtractionRepository records;private final BackgroundTaskGate gate;
    private final ExtractionSnapshotService snapshots;private final ExtractionProcess process;private final ExtractionValidator validator;private final ExtractionApplyService apply;
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"event-structure-extraction");t.setDaemon(true);return t;});
    public ExtractionService(ExtractionRunRepository runs,ArticleExtractionRepository records,BackgroundTaskGate gate,ExtractionSnapshotService snapshots,ExtractionProcess process,ExtractionValidator validator,ExtractionApplyService apply){this.runs=runs;this.records=records;this.gate=gate;this.snapshots=snapshots;this.process=process;this.validator=validator;this.apply=apply;}
    // 管理员可提取某个事件或整批文章，force 用来决定是否绕过已有结果重新生成。
    public ExtractionRun start(Long eventId,boolean force){
        if(eventId!=null&&eventId<1)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"事件ID必须为正整数");
        gate.acquire();try{ExtractionRun run=runs.saveAndFlush(new ExtractionRun(eventId,force));executor.submit(()->{try{execute(run.getId());}finally{gate.release();}});return run;}
        catch(RuntimeException ex){gate.release();throw ex;}
    }
    /** The collection pipeline already owns the shared task gate. */
    public ExtractionRun automatic(){ExtractionRun run=runs.saveAndFlush(new ExtractionRun(null,false));execute(run.getId());return runs.findById(run.getId()).orElseThrow();}
    private void execute(Long id){
        ExtractionRun run=null;
        try{
            run=runs.findById(id).orElseThrow();var snapshot=snapshots.capture(run.getEventId());
            Map<Long,ArticleExtraction> existing=new HashMap<>();records.findAllById(snapshot.documents().stream().map(Document::articleId).toList()).forEach(r->existing.put(r.getArticleId(),r));
            boolean force=run.isForce();List<Document> selected=snapshot.documents().stream().filter(d->force||!ExtractionSnapshotService.current(existing.get(d.articleId()),d)).toList();
            run.start(snapshot.documents().size(),snapshot.documents().size()-selected.size());runs.saveAndFlush(run);
            // 按批执行并累积验证后的结果，全部批次完成后才把结果交给写入层。
            List<Result> all=new ArrayList<>();
            for(int start=0;start<selected.size();start+=ExtractionSnapshotService.BATCH_SIZE){
                Request request=new Request(1,ExtractionDtos.VERSION,ExtractionDtos.METHOD,ExtractionDtos.OFFSET,selected.subList(start,Math.min(selected.size(),start+ExtractionSnapshotService.BATCH_SIZE)));
                Response response=process.execute(request);validator.validate(request,response);all.addAll(response.results());
            }
            if(!selected.isEmpty())apply.apply(snapshot,selected,all);
            run.completed(all.size(),(int)all.stream().filter(r->"EXTRACTED".equals(r.status())).count(),(int)all.stream().filter(r->"EMPTY".equals(r.status())).count(),(int)all.stream().filter(Result::truncated).count());
            run.finish("SUCCESS",selected.isEmpty()?"全部文章已有当前版本结果，无需重复提取":"结构化信息已保存；所有字段保留原文证据，不改变文章和事件归属");
        }catch(Exception ex){if(run!=null)run.finish("FAILED",ex.getMessage()==null?"结构化提取失败，原文及已有有效结果保留":ex.getMessage());}
        finally{if(run!=null)runs.saveAndFlush(run);}
    }
    public List<ExtractionRun> list(){return runs.findTop50ByOrderByStartedAtDesc();}
    public ExtractionRun get(Long id){return runs.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"结构化提取任务不存在"));}
    @PreDestroy void close(){executor.shutdownNow();}
}

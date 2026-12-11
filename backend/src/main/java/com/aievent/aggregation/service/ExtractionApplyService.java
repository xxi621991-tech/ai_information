// 验证原文快照和提取结果后，在事务内写入文章的结构化记录。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.dto.ExtractionDtos;
import com.aievent.aggregation.entity.ArticleExtraction;
import com.aievent.aggregation.repository.ArticleExtractionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
@Service
public class ExtractionApplyService {
    private final ExtractionSnapshotService snapshots;private final ExtractionValidator validator;private final ArticleExtractionRepository records;private final ObjectMapper mapper;
    public ExtractionApplyService(ExtractionSnapshotService snapshots,ExtractionValidator validator,ArticleExtractionRepository records,ObjectMapper mapper){this.snapshots=snapshots;this.validator=validator;this.records=records;this.mapper=mapper;}
    @Transactional(rollbackFor=Exception.class)
    public void apply(ExtractionSnapshotService.Snapshot expected,List<Document> processed,List<Result> results) throws Exception {
        // 写入前再次确认正文没变，避免把旧文章的证据位置套到已经更新的正文上。
        if(!snapshots.capture(expected.eventId()).hash().equals(expected.hash()))throw new IllegalStateException("原文已变化，结构化快照过期，未写入结果");
        validator.validate(new Request(1,ExtractionDtos.VERSION,ExtractionDtos.METHOD,ExtractionDtos.OFFSET,processed),new Response(1,ExtractionDtos.VERSION,ExtractionDtos.METHOD,ExtractionDtos.OFFSET,results));
        List<ArticleExtraction> saved=new ArrayList<>();for(Result result:results)saved.add(new ArticleExtraction(result.articleId(),result.inputHash(),ExtractionDtos.VERSION,ExtractionDtos.METHOD,result.status(),mapper.writeValueAsString(result)));
        // 和前面的校验放在同一个事务中，写入失败时整批回滚。
        records.saveAll(saved);records.flush();
    }
}

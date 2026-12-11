// 读写后台的 RSS 来源设置，验证官方地址，来源改名时同步历史报道显示和事件汇总。
package com.aievent.aggregation.service;

import com.aievent.aggregation.config.SourceCatalog;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.net.URI;
import java.util.*;

@Service
public class SourceConfigurationService {
    private final NewsSourceRepository sources;
    private final ArticleRepository articles;
    private final EventAggregationService aggregation;
    private final BackgroundTaskGate gate;
    private final AdminAuditService audit;
    private final TransactionTemplate transaction;
    public SourceConfigurationService(NewsSourceRepository sources,ArticleRepository articles,EventAggregationService aggregation,
        BackgroundTaskGate gate,AdminAuditService audit,PlatformTransactionManager manager){
        this.sources=sources;this.articles=articles;this.aggregation=aggregation;this.gate=gate;this.audit=audit;this.transaction=new TransactionTemplate(manager);
    }
    public List<NewsSource> list(){return sources.findAll().stream().sorted(Comparator.comparing(NewsSource::getId)).toList();}
    public NewsSource update(String id,String rawName,String rawFeed,Boolean enabled,User actor){
        if(SourceCatalog.find(id).isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"不支持的数据源");
        if(rawName==null||rawName.isBlank()||rawName.strip().length()>100||rawName.indexOf(',')>=0||rawName.chars().anyMatch(c->c<32||c==127))
            throw bad("来源名称需为1至100字，不能包含逗号、换行或控制字符");
        if(enabled==null)throw bad("必须明确数据源是否启用");
        String name=rawName.strip(),feed=validateFeed(id,rawFeed);
        gate.acquire();
        try {
            // Keep the task gate until the transaction has committed, so collection cannot observe stale configuration.
            // 在同一事务中保存来源配置。
            // 改名涉及文章和事件展示，相关更新一起提交。
            return transaction.execute(status->{
                NewsSource source=sources.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"数据源不存在"));
                if(sources.findAll().stream().anyMatch(other->!other.getId().equals(id)&&other.getName().equalsIgnoreCase(name)))throw bad("来源名称不能与其它数据源重复");
                source.configure(name,feed,enabled);sources.saveAndFlush(source);
                Map<Long,Event> affected=new LinkedHashMap<>();
                for(Article article:articles.findAll())if(id.equals(article.getSourceId())){
                    article.setSourceName(name);affected.put(article.getEvent().getId(),article.getEvent());
                }
                articles.flush();affected.values().forEach(aggregation::refresh);
                if(actor!=null)audit.record(actor,"SOURCE_UPDATE","SOURCE",id,"更新名称、RSS地址与启停配置");
                return source;
            });
        } finally {gate.release();}
    }
    // 对照来源目录验证 HTTPS 地址、官方主机和允许的订阅路径，防止后台任意指定抓取目标。
    public static String validateFeed(String id,String raw){
        if(raw==null||raw.isBlank()||raw.length()>2048||raw.chars().anyMatch(c->c<32||c==127))throw bad("RSS地址无效");
        try{
            URI uri=URI.create(raw.strip());String host=uri.getHost();
            var source = SourceCatalog.find(id).orElseThrow(IllegalArgumentException::new);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || !source.feedHosts().contains(host.toLowerCase(Locale.ROOT))
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawPath() == null || !source.feedPath().matcher(uri.getRawPath()).matches()) {
                throw new IllegalArgumentException();
            }
            return raw.strip();
        }catch(IllegalArgumentException ex){throw bad("RSS地址必须使用该已支持来源的HTTPS官方域名和Feed路径");}
    }
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}

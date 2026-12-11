// 用一把进程内的门闩协调采集、去重和结构化任务，前一个任务释放后下一个任务才能开始。
package com.aievent.aggregation.service;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.concurrent.atomic.AtomicBoolean;

/** One JVM owns the local database: collection and semantic plans cannot run over each other. */
@Component
public class BackgroundTaskGate {
    private final AtomicBoolean active = new AtomicBoolean();
    public void acquire() {
        if(!tryAcquire()) throw new ResponseStatusException(HttpStatus.CONFLICT,"后台任务正在执行，请稍后再试");
    }
    // 比较并修改在一个原子操作中完成，两条线程同时抢也只有一条能成功。
    // 调用方结束时负责释放。
    public boolean tryAcquire() { return active.compareAndSet(false, true); }
    public boolean isBusy() { return active.get(); }
    public void release() { active.set(false); }
}

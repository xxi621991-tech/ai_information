// 把旧事件编号解析到当前有效事件，合并后收藏过的详情链接仍可定位。
package com.aievent.aggregation.service;
import com.aievent.aggregation.entity.Event;
import com.aievent.aggregation.repository.EventRepository;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
public class EventCanonicalService {
    private final EventRepository events;
    public EventCanonicalService(EventRepository events) { this.events=events; }
    // 从请求中的编号出发，沿着合并指向查到最终事件，同时限制查找深度防止异常链条。
    public Event resolve(Long id) {
        Set<Long> seen=new HashSet<>();
        for(int depth=0;depth<64;depth++) {
            if(id==null || !seen.add(id)) throw new IllegalStateException("事件别名异常");
            Event event=events.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"事件不存在"));
            if(event.getMergedIntoId()==null) return event;
            id=event.getMergedIntoId();
        }
        throw new IllegalStateException("事件别名链过长");
    }
}


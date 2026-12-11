// 后端入口。
// 启动 Spring Boot 后，框架会发现接口、业务服务和数据库访问组件，并在应用就绪后触发已启用的采集调度。
package com.aievent.aggregation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AiEventAggregationApplication {
    public static void main(String[] args) {
        SpringApplication.run(AiEventAggregationApplication.class, args);
    }
}

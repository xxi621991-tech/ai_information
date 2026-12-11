// 仅在测试和演示配置中准备示例事件。
// 有数据时跳过，正常运行时不会插入这些示例。
package com.aievent.aggregation.service;

import com.aievent.aggregation.entity.Event;
import com.aievent.aggregation.repository.EventRepository;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Configuration
@Profile({"test", "demo"})
public class SeedDataConfig {
    @Bean
    CommandLineRunner seedEvents(EventRepository repository) {
        return args -> {
            if (repository.count() > 0) return;
            Instant now = Instant.now();
            repository.saveAll(List.of(
                    new Event("model", "模型发布", "OpenAI 发布新一代模型 GPT-4.5", "OpenAI 正式发布 GPT-4.5，在多项能力上进一步提升，包括更强的推理、更低的幻觉率和更好的长上下文处理能力。", 6, "OpenAI,Hacker News,量子位", now.minus(2, ChronoUnit.HOURS), "tile-model"),
                    new Event("paper", "论文", "新研究提出高效长上下文建模方法", "一篇最新论文提出了一种高效的长上下文建模方法，在保持模型性能的同时，显著降低了计算和显存开销。", 4, "arXiv,Hugging Face", now.minus(5, ChronoUnit.HOURS), "tile-paper"),
                    new Event("industry", "行业动态", "多家科技公司加大 AI 基础设施投入", "近期，微软、谷歌、亚马逊等多家科技公司宣布将进一步加大 AI 基础设施投入，以应对快速增长的模型推理需求。", 8, "Hacker News,量子位,行业媒体", now.minus(1, ChronoUnit.DAYS), "tile-industry"),
                    new Event("open-source", "开源项目", "热门开源项目 LLaMA-Factory 发布新版本", "大模型训练与微调框架发布新版本，新增多模态训练支持、更灵活的推理部署选项，并优化训练性能。", 5, "GitHub,Hugging Face", now.minus(1, ChronoUnit.DAYS), "tile-code"),
                    new Event("paper", "论文", "多模态模型评测基准 MM-Bench v2 发布", "新的多模态大模型评测基准覆盖更丰富的任务类型，为模型在图文、视频等场景下的能力比较提供参考。", 3, "arXiv,Hugging Face", now.minus(2, ChronoUnit.DAYS), "tile-benchmark")
            ));
        };
    }
}


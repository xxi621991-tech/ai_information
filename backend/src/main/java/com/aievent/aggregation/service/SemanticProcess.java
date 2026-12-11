// 运行 Python 聚类脚本，控制输入输出大小和等待时间，把模型产生的计划解析回 Java 对象。
package com.aievent.aggregation.service;

import com.aievent.aggregation.dto.SemanticDtos.Plan;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;

@Component
public class SemanticProcess {
    private final ObjectMapper mapper;
    private final String python;
    private final Path script,modelDirectory;
    private final long timeoutSeconds;
    public SemanticProcess(ObjectMapper mapper,@Value("${app.semantic.python:${app.collector.python}}") String python,
        @Value("${app.semantic.script:../collector/semantic_cluster.py}") String script,
        @Value("${app.semantic.model-dir:./data/semantic-model}") String modelDirectory,
        @Value("${app.semantic.timeout-seconds:120}") long timeoutSeconds) {
        this.mapper=mapper;this.python=python;this.script=Path.of(script).toAbsolutePath().normalize();
        this.modelDirectory=Path.of(modelDirectory).toAbsolutePath().normalize();this.timeoutSeconds=Math.min(120,Math.max(1,timeoutSeconds));
    }
    // 通过本地子进程把输入交给 Python，读取有限长度的输出，成功结束后再把 JSON 转回计划对象。
    public Plan execute(String json) throws Exception {
        byte[] input=json.getBytes(StandardCharsets.UTF_8);
        if(input.length>4*1024*1024)throw new IOException("语义输入超过4MiB限制");
        boolean exact="EXACT".equals(mapper.readTree(json).path("mode").asText("SEMANTIC"));
        if(!exact && (!Files.isRegularFile(modelDirectory.resolve("model.onnx")) || !Files.isRegularFile(modelDirectory.resolve("tokenizer.json")) || !Files.isRegularFile(modelDirectory.resolve("manifest.json"))))
            throw new IOException("语义模型未准备，请先准备固定版本的模型文件");
        if(!Files.isRegularFile(script))throw new IOException("语义聚类脚本不存在");
        ProcessBuilder builder=new ProcessBuilder(python,script.toString(),"--model-dir",modelDirectory.toString());
        builder.environment().put("PYTHONUTF8","1");builder.environment().put("PYTHONIOENCODING","utf-8");
        Process process=builder.start();
        ExecutorService io=Executors.newFixedThreadPool(3,task->{Thread t=new Thread(task,"semantic-process-io");t.setDaemon(true);return t;});
        try {
            Future<String> stdout=io.submit(()->read(process.getInputStream(),16*1024*1024));
            Future<String> stderr=io.submit(()->read(process.getErrorStream(),256*1024));
            Future<?> writer=io.submit(()->{try(OutputStream stream=process.getOutputStream()){stream.write(input);}return null;});
            if(!process.waitFor(timeoutSeconds,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("语义聚类超时，未应用任何合并");}
            String output=stdout.get(5,TimeUnit.SECONDS),diagnostic=stderr.get(5,TimeUnit.SECONDS);
            if(process.exitValue()!=0 || output.isBlank())throw new IOException("语义模型处理失败: "+shortText(diagnostic));
            writer.get(5,TimeUnit.SECONDS);
            return mapper.readValue(output,Plan.class);
        } finally {
            process.destroyForcibly();io.shutdownNow();
            try{process.getInputStream().close();}catch(IOException ignored){}
            try{process.getErrorStream().close();}catch(IOException ignored){}
            try{process.getOutputStream().close();}catch(IOException ignored){}
        }
    }
    private static String read(InputStream input,int maximum) throws IOException {
        try(input;ByteArrayOutputStream output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];int read,total=0;
            while((read=input.read(buffer))!=-1){total+=read;if(total<=maximum)output.write(buffer,0,read);}
            if(total>maximum)throw new IOException("语义进程输出超过大小上限");
            return output.toString(StandardCharsets.UTF_8);
        }
    }
    private static String shortText(String value){value=value.strip();return value.substring(0,Math.min(1000,value.length()));}
}


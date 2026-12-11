// 通过本地进程执行 Python 结构化提取。
// JSON 是两端共同约定的数据格式。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.*;

@Component
public class ExtractionProcess {
    private final ObjectMapper mapper;private final String python;private final Path script;private final int timeout;
    public ExtractionProcess(ObjectMapper mapper,@Value("${app.extraction.python:${app.collector.python}}") String python,
        @Value("${app.extraction.script:../collector/extract_structure.py}") String script,@Value("${app.extraction.timeout-seconds:120}") int timeout){
        this.mapper=mapper;this.python=python;this.script=Path.of(script).toAbsolutePath().normalize();this.timeout=Math.max(1,Math.min(120,timeout));
    }
    public Response execute(Request request) throws Exception {
        byte[] input=mapper.writeValueAsBytes(request);if(input.length>4*1024*1024)throw new IOException("结构化提取输入超过4MiB");
        ProcessBuilder builder=new ProcessBuilder(python,script.toString());builder.environment().put("PYTHONIOENCODING","utf-8");builder.environment().put("PYTHONUTF8","1");
        Process process=builder.start();ExecutorService io=Executors.newFixedThreadPool(3,r->{Thread t=new Thread(r,"structure-process-io");t.setDaemon(true);return t;});
        try {
            Future<String> out=io.submit(()->readBounded(process.getInputStream(),16*1024*1024));
            Future<String> err=io.submit(()->readBounded(process.getErrorStream(),64*1024));
            Future<?> writer=io.submit(()->{try(var stream=process.getOutputStream()){stream.write(input);}catch(IOException ex){throw new UncheckedIOException(ex);}});
            if(!process.waitFor(timeout,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("结构化提取进程超时，未写入结果");}
            writer.get(5,TimeUnit.SECONDS);String json=out.get(5,TimeUnit.SECONDS),diagnostic=err.get(5,TimeUnit.SECONDS);
            if(process.exitValue()!=0||json.isBlank())throw new IOException("结构化提取进程失败："+diagnostic.substring(0,Math.min(1000,diagnostic.length())));
            return mapper.readValue(json,Response.class);
        } finally {process.destroyForcibly();io.shutdownNow();}
    }
    private static String readBounded(InputStream stream,int limit)throws IOException {
        try(stream;ByteArrayOutputStream output=new ByteArrayOutputStream()) {byte[] buffer=new byte[8192];int n,total=0;
            while((n=stream.read(buffer))!=-1){total+=n;if(total>limit)throw new IOException("结构化进程输出超限");output.write(buffer,0,n);}return output.toString(StandardCharsets.UTF_8);}
    }
}

// 为封面代理提供连接和解析依赖。
// 这里配置网络基础设施，选图和缓存策略在 CoverService。
package com.aievent.aggregation.config;

import com.aievent.aggregation.service.*;
import org.springframework.context.annotation.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;

@Configuration
public class CoverNetworkConfiguration {
    @Bean CoverDnsResolver coverDnsResolver() { return InetAddress::getAllByName; }
    @Bean(destroyMethod="shutdownNow")
    ScheduledExecutorService coverTimeouts() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread=new Thread(task,"cover-total-timeout"); thread.setDaemon(true); return thread;
        });
    }
    @Bean CoverTransport coverTransport(ScheduledExecutorService coverTimeouts) {
        return (image, article) -> {
            HttpURLConnection connection=(HttpURLConnection)image.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent","AIEventAggregation/0.2 (+public-news-cover)");
            connection.setRequestProperty("Accept","image/png,image/jpeg,image/webp,image/gif");
            connection.setRequestProperty("Referer",article.toString());
            // Also close the whole connection on a total deadline: slow byte-by-byte bodies must not reset it.
            ScheduledFuture<?> deadline=coverTimeouts.schedule(connection::disconnect,25,TimeUnit.SECONDS);
            try {
                int status=connection.getResponseCode();
                InputStream stream=status==200?connection.getInputStream():connection.getErrorStream();
                if(stream==null) stream=InputStream.nullInputStream();
                return new CoverTransport.Response(status,connection.getContentType(),connection.getContentLengthLong(),
                    new FilterInputStream(stream) {
                        @Override public void close() throws IOException {
                            try { super.close(); } finally { deadline.cancel(false); connection.disconnect(); }
                        }
                    });
            } catch(IOException | RuntimeException ex) {
                deadline.cancel(false); connection.disconnect(); throw ex;
            }
        };
    }
}


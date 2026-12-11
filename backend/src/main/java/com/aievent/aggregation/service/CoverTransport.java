// 封面代理的请求接口。
// 把底层下载从缓存和 URL 规则中拆出来，也便于在测试中替换。
package com.aievent.aggregation.service;

import java.io.*;
import java.net.URI;

public interface CoverTransport {
    Response fetch(URI image, URI article) throws IOException;
    record Response(int status, String contentType, long contentLength, InputStream body) implements AutoCloseable {
        @Override public void close() throws IOException { body.close(); }
    }
}


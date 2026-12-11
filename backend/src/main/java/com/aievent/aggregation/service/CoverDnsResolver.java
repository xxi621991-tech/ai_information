// 封面地址的域名解析接口，代理读取图片前会用解析结果检查网络地址。
package com.aievent.aggregation.service;
import java.net.*;
import java.io.IOException;
public interface CoverDnsResolver {
    InetAddress[] resolve(String host) throws IOException;
}


// 集中检查封面和来源链接是否符合代理支持的范围，供控制器、业务和响应转换复用。
package com.aievent.aggregation.service;

import java.net.*;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Only already-ingested qbit image/article pairs may be fetched. */
public final class CoverPolicy {
    private static final Pattern ARTICLE_PATH = Pattern.compile("/[0-9]{4}/[0-9]{2}/[0-9]+\\.html");
    private static final Pattern IMAGE_PATH = Pattern.compile("/wp-content/uploads/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9][A-Za-z0-9_.-]*\\.(?i:png|jpe?g|webp|gif)");
    private CoverPolicy() {}

    public static URI image(String value) { return validate(value, "i.qbitai.com", IMAGE_PATH); }
    public static URI article(String value) { return validate(value, "www.qbitai.com", ARTICLE_PATH); }
    public static boolean isQbitImage(String value) {
        try { image(value); return true; } catch (ResponseStatusException ex) { return false; }
    }
    private static URI validate(String value, String host, Pattern path) {
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !host.equalsIgnoreCase(uri.getHost())
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getRawQuery() != null || !path.matcher(uri.getRawPath()).matches()
                || !uri.equals(uri.normalize())) throw new IllegalArgumentException();
            return uri;
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可用的量子位封面");
        }
    }
    public static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
            || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int a=bytes[0]&255, b=bytes[1]&255, c=bytes[2]&255;
            return a!=0 && a!=10 && a!=127 && a<224 && !(a==100 && b>=64 && b<=127)
                && !(a==169 && b==254) && !(a==172 && b>=16 && b<=31)
                && !(a==192 && (b==168 || (b==0 && (c==0 || c==2))))
                && !(a==198 && (b==18 || b==19 || (b==51 && c==100)))
                && !(a==203 && b==0 && c==113);
        }
        // Global unicast only; reject ULA, link-local, IPv4 mapping and documentation ranges.
        return bytes.length==16 && (bytes[0]&0xe0)==0x20
            && !((bytes[0]&255)==0x20 && (bytes[1]&255)==1 && (bytes[2]&255)==0x0d && (bytes[3]&255)==0xb8);
    }
}


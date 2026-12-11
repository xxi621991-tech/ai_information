# 采集流程从 collect() 开始。
# 读取 RSS，清洗条目，按来源规则补充正文或封面，最后把文章作为 JSON 交回 Java。
# 数据库写入由后端负责。
"""Public RSS and article collector. stdout is a single JSON result; logs go to stderr."""
from __future__ import annotations

import argparse
import calendar
from dataclasses import dataclass
from datetime import datetime, timezone
import email.utils
import ipaddress
import json
import logging
import re
import socket
import sys
import time
from typing import Any
from urllib.parse import parse_qsl, urlencode, urljoin, urlsplit, urlunsplit
from urllib.robotparser import RobotFileParser

import feedparser
import requests
from bs4 import BeautifulSoup
from defusedxml import ElementTree
import trafilatura

LOG = logging.getLogger("ai-event-collector")
USER_AGENT = "AIEventCollector/0.1 (+research RSS reader)"
MAX_RESPONSE_BYTES = 4 * 1024 * 1024
MAX_CONTENT_CHARS = 120_000
REQUEST_TIMEOUT = (5, 12)
REQUEST_ATTEMPTS = 3
RETRYABLE_STATUS = {408, 429, 500, 502, 503, 504}
REDIRECT_STATUS = {301, 302, 303, 307, 308}
TRACKING_KEYS = {"fbclid", "gclid", "mc_cid", "mc_eid"}
AI_HEADLINE = re.compile(
    r"(?<![A-Za-z0-9])(?:AI|AGI|LLM|GPT|ChatGPT|OpenAI|DeepSeek|Gemini|Claude|Qwen|MiniCPM)(?![A-Za-z])"
    r"|大模型|语言模型|生成式人工智能|人工智能|具身智能|智能体|机器学习|深度学习|通义千问",
    re.IGNORECASE,
)
RSS_EXCERPT_LENGTH = 500
SOURCES = {
    "huggingface": {"name": "Hugging Face Blog", "feed": "https://huggingface.co/blog/feed.xml", "hosts": ("huggingface.co",), "category": "open-source"},
    "qbitai": {"name": "量子位", "feed": "https://www.qbitai.com/feed", "hosts": ("qbitai.com",), "category": "industry"},
    "arxiv": {"name": "arXiv cs.AI", "feed": "https://rss.arxiv.org/rss/cs.AI", "hosts": ("arxiv.org",), "category": "paper"},
    "ithome": {"name": "IT之家 AI", "feed": "https://www.ithome.com/rss/", "hosts": ("ithome.com",),
               "category": "industry", "excerpt_only": True, "headline_filter": AI_HEADLINE},
    "openai": {"name": "OpenAI News", "feed": "https://openai.com/news/rss.xml", "hosts": ("openai.com",),
               "category": "industry", "excerpt_only": True},
    "deepmind": {"name": "Google DeepMind", "feed": "https://deepmind.google/blog/rss.xml", "hosts": ("deepmind.google",),
                 "category": "industry", "excerpt_only": True},
}


class RetrievalError(RuntimeError):
    pass


class TemporaryDnsError(RetrievalError):
    pass


# 每个来源对应自己允许的官方地址。
# 配置中的 URL 先通过这一步检查，再由采集器发起请求。
def configured_feed_url(source_id: str, value: str) -> str:
    """Only registered public feed endpoints may be overridden by administrators."""
    if source_id not in SOURCES or not isinstance(value, str) or len(value)>2048:
        raise RetrievalError("Unsupported source or feed URL")
    try:
        parts=urlsplit(value.strip())
        if parts.scheme.lower()!='https' or parts.username or parts.password or parts.fragment or parts.port not in (None,443):
            raise ValueError()
        hosts = {
            "huggingface": {"huggingface.co"}, "qbitai": {"www.qbitai.com", "qbitai.com"},
            "arxiv": {"rss.arxiv.org", "export.arxiv.org", "arxiv.org", "www.arxiv.org"},
            "ithome": {"www.ithome.com", "ithome.com"}, "openai": {"openai.com"},
            "deepmind": {"deepmind.google"},
        }
        paths = {
            "huggingface": r"/blog/feed[.]xml", "qbitai": r"/feed(?:/|/atom/?)?",
            "arxiv": r"/rss/[A-Za-z0-9.+_-]+", "ithome": r"/rss/?",
            "openai": r"/news/rss[.]xml", "deepmind": r"/blog/rss[.]xml",
        }
        if (parts.hostname or '').lower() not in hosts[source_id] or not re.fullmatch(paths[source_id],parts.path):
            raise ValueError()
        if any(ord(c)<32 or ord(c)==127 for c in value):raise ValueError()
        return value.strip()
    except ValueError:
        raise RetrievalError("Feed must use the registered source HTTPS host and feed path") from None


@dataclass
class Document:
    url: str
    body: bytes
    status: int = 200


# 把相对链接转为绝对链接，去掉常见追踪参数和片段，并检查协议、主机与端口。
def normalize_url(value: str, base: str = "") -> str:
    """Remove only known tracking parameters; keep meaningful query parameters."""
    value = urljoin(base, value.strip())
    parts = urlsplit(value)
    if parts.scheme.lower() not in ("http", "https") or not parts.hostname:
        raise RetrievalError("Only public http(s) URLs are supported")
    if parts.username or parts.password:
        raise RetrievalError("Credentials in URLs are not allowed")
    host = parts.hostname.rstrip(".").lower().encode("idna").decode("ascii")
    try:
        port = parts.port
    except ValueError as error:
        raise RetrievalError("Invalid URL port") from error
    if port and port not in (80, 443):
        raise RetrievalError("Only HTTP/HTTPS ports are allowed")
    if ":" in host:
        host = "[" + host + "]"
    if port and port != (443 if parts.scheme.lower() == "https" else 80):
        host += ":" + str(port)
    query = [(key, item) for key, item in parse_qsl(parts.query, keep_blank_values=True)
             if not key.lower().startswith("utm_") and key.lower() not in TRACKING_KEYS]
    return urlunsplit((parts.scheme.lower(), host, parts.path or "/", urlencode(query), ""))


# 在建立连接之前确认域名属于允许的来源，解析结果也必须是可公开访问的地址。
def validate_public_url(value: str, allowed_hosts: tuple[str, ...] | None = None) -> str:
    value = normalize_url(value)
    parts = urlsplit(value)
    host = parts.hostname or ""
    if allowed_hosts and not any(host == allowed or host.endswith("." + allowed) for allowed in allowed_hosts):
        raise RetrievalError("URL host is outside the configured source")
    if host in ("localhost", "localhost.localdomain") or host.endswith((".localhost", ".local", ".internal")):
        raise RetrievalError("Private or local addresses are not allowed")
    try:
        addresses = socket.getaddrinfo(host, parts.port or (443 if parts.scheme == "https" else 80), type=socket.SOCK_STREAM)
    except OSError as error:
        message = "DNS lookup failed for " + host
        if isinstance(error, socket.gaierror) and error.errno in (socket.EAI_AGAIN, 11002):
            raise TemporaryDnsError(message) from error
        raise RetrievalError(message) from error
    if not addresses or any(not ipaddress.ip_address(item[4][0]).is_global for item in addresses):
        raise RetrievalError("DNS resolved to a non-public address for " + host)
    return value


class PublicClient:
    """Bounded requests, redirects, robots checks, and per-origin rate limiting."""

    def __init__(self, allowed_hosts: tuple[str, ...], session: requests.Session | None = None):
        self.allowed_hosts = allowed_hosts
        self.session = session or requests.Session()
        self.session.headers.update({"User-Agent": USER_AGENT, "Accept": "application/rss+xml, application/atom+xml, text/html, application/xml;q=0.9, */*;q=0.5"})
        self.last_request: dict[str, float] = {}
        self.robots: dict[str, RobotFileParser] = {}
        self.delays: dict[str, float] = {}

    # 手动跟踪每一跳重定向，新地址同样经过校验。
    # 请求文章时还会检查新目标的 robots 规则。
    def _request(self, url: str, check_redirect_policy: bool = False) -> Document:
        current = normalize_url(url)
        for _ in range(5):
            document, location = self._fetch(current)
            if document.status not in REDIRECT_STATUS:
                return document
            if not location:
                raise RetrievalError("Redirect has no Location")
            current = normalize_url(location, current)
            if check_redirect_policy:
                self._check_robots(current)
        raise RetrievalError("Too many redirects")

    # 临时网络故障或可重试状态按有限次数等待后再发请求。
    # 每次尝试都重新检查目标，不因一次小故障拖住全站。
    def _fetch(self, url: str) -> tuple[Document, str | None]:
        parts = urlsplit(url)
        origin = f"{parts.scheme}://{parts.netloc}"
        for attempt in range(REQUEST_ATTEMPTS):
            try:
                # Check each fresh resolution before any attempt touches the network.
                current = validate_public_url(url, self.allowed_hosts)
                delay = self.delays.get(origin, 1.0)
                wait = delay - (time.monotonic() - self.last_request.get(origin, 0))
                if wait > 0:
                    time.sleep(wait)
                self.last_request[origin] = time.monotonic()
                with self.session.get(current, timeout=REQUEST_TIMEOUT, allow_redirects=False, stream=True) as response:
                    status = response.status_code
                    if status in REDIRECT_STATUS:
                        return Document(current, b"", status), response.headers.get("Location")
                    if status in RETRYABLE_STATUS and attempt + 1 < REQUEST_ATTEMPTS:
                        pause = self._retry_delay(response.headers.get("Retry-After"), attempt)
                        if pause > 5:
                            raise RetrievalError(f"{parts.hostname}: HTTP {status}; server requested a longer retry delay")
                    elif status >= 400:
                        return Document(current, b"", status), None
                    else:
                        # Read inside the retry boundary: headers can arrive before a body timeout.
                        return Document(current, self._body(response), status), None
            except (TemporaryDnsError, requests.RequestException) as error:
                if attempt + 1 == REQUEST_ATTEMPTS:
                    if isinstance(error, TemporaryDnsError):
                        raise
                    raise RetrievalError(f"{parts.hostname}: {type(error).__name__} after {REQUEST_ATTEMPTS} attempts") from error
                pause = 1 + attempt
            time.sleep(pause)
        raise AssertionError("Unreachable after bounded retries")

    @staticmethod
    def _retry_delay(value: str | None, attempt: int) -> float:
        if value:
            value = value.strip()
            if re.fullmatch(r"[0-9]+", value):
                return float(min(6, int(value[:9]))) if len(value) <= 9 else 6
            try:
                until = email.utils.parsedate_to_datetime(value)
                if until.tzinfo:
                    return max(0.0, (until - datetime.now(timezone.utc)).total_seconds())
            except (TypeError, ValueError, OverflowError):
                pass
        return 1 + attempt

    @staticmethod
    # 先看响应声明的大小，再在实际读取时累计字节。
    # 未声明大小的响应仍受上限约束。
    def _body(response: requests.Response) -> bytes:
        length = response.headers.get("Content-Length")
        if length and length.isdigit() and int(length) > MAX_RESPONSE_BYTES:
            raise RetrievalError("Response exceeds 4 MiB")
        chunks, size = [], 0
        for chunk in response.iter_content(64 * 1024):
            size += len(chunk)
            if size > MAX_RESPONSE_BYTES:
                raise RetrievalError("Response exceeds 4 MiB")
            chunks.append(chunk)
        return b"".join(chunks)

    # 每个站点的 robots 规则在本轮复用。
    # 允许采集才继续获取文章。
    def _check_robots(self, url: str) -> None:
        parts = urlsplit(url)
        origin = parts.scheme + "://" + parts.netloc
        if origin not in self.robots:
            robots_url = origin + "/robots.txt"
            document = self._request(robots_url)
            if document.status == 404:
                lines = []
            elif document.status >= 400:
                raise RetrievalError("robots.txt unavailable: HTTP " + str(document.status))
            else:
                lines = document.body.decode("utf-8", errors="replace").splitlines()
            parser = RobotFileParser()
            parser.set_url(robots_url)
            parser.parse(lines)
            self.robots[origin] = parser
            delay = parser.crawl_delay(USER_AGENT) or parser.crawl_delay("*") or 1
            self.delays[origin] = max(1.0, float(delay))
        if not self.robots[origin].can_fetch(USER_AGENT, url):
            raise RetrievalError("robots.txt does not permit this path")

    def get(self, url: str) -> Document:
        url = normalize_url(url)
        self._check_robots(url)
        result = self._request(url, check_redirect_policy=True)
        if result.status >= 400:
            raise RetrievalError("HTTP " + str(result.status))
        return result


def plain_text(value: str) -> str:
    soup = BeautifulSoup(value or "", "html.parser")
    for item in soup(["script", "style", "noscript"]):
        item.decompose()
    text = soup.get_text(" ", strip=True)
    return re.sub(r"\s+", " ", text).strip()


# 先安全检查返回值确实是可读 XML，再交给 feedparser 解析为条目。
def parse_feed(body: bytes, feed_url: str) -> list[dict[str, Any]]:
    # Validate before feedparser so XML entities, DTDs, and external references cannot resolve.
    ElementTree.fromstring(body, forbid_dtd=True, forbid_entities=True, forbid_external=True)
    parsed = feedparser.parse(body, response_headers={"content-location": feed_url})
    if not parsed.entries:
        raise RetrievalError("Feed contains no usable entries")
    return list(parsed.entries)


# 尝试读取订阅源给出的发布时间或更新时间，统一可确认的时区。
# 无法确定时交给后端按缺失处理。
def published_at(entry: dict[str, Any]) -> str | None:
    for key in ("published_parsed", "updated_parsed"):
        parsed = entry.get(key)
        if parsed:
            try:
                return datetime.fromtimestamp(calendar.timegm(parsed), timezone.utc).isoformat().replace("+00:00", "Z")
            except (ValueError, TypeError, OverflowError):
                pass
    for key in ("published", "updated"):
        text = entry.get(key)
        if not text:
            continue
        try:
            parsed = email.utils.parsedate_to_datetime(text)
        except (ValueError, TypeError):
            try:
                parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
            except (ValueError, TypeError):
                continue
        if parsed.tzinfo is not None:
            return parsed.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
    return None


def safe_image(value: str | None, base: str) -> str | None:
    if not value:
        return None
    try:
        normalized = normalize_url(value, base)
        parts = urlsplit(normalized)
        host = parts.hostname or ""
        if host in ("localhost", "localhost.localdomain") or host.endswith((".local", ".internal", ".localhost")):
            return None
        try:
            if not ipaddress.ip_address(host).is_global:
                return None
        except ValueError:
            pass
        return normalized
    except (RetrievalError, ValueError):
        return None


# 从候选图片里排除站点标志、头像和过小的图，只保留可用作文章封面的链接。
def article_image(value: str | None, base: str) -> str | None:
    image = safe_image(value, base)
    if not image:
        return None
    # Site logos, author avatars, loading pixels and QR codes are not article covers.
    path = urlsplit(image).path.lower()
    if re.search(r"(?:logo|avatar|qrcode|qr[-_]?code|loading|spacer|blank|pixel|/head\.)", path):
        return None
    thumbnail = re.search(r"[-_](\d{1,3})x(\d{1,3})\.", path)
    if thumbnail and (int(thumbnail.group(1)) < 150 or int(thumbnail.group(2)) < 80):
        return None
    return image


def image_from_tag(image: Any, base: str) -> str | None:
    """Try lazy-loading attributes after a rejected placeholder src."""
    for attribute in ("src", "data-src", "data-original", "data-lazy-src", "data-original-src"):
        candidate = image.get(attribute)
        if isinstance(candidate, str) and (resolved := article_image(candidate, base)):
            return resolved
    for attribute in ("srcset", "data-srcset"):
        value = image.get(attribute)
        if not isinstance(value, str) or value.lstrip().lower().startswith("data:"):
            continue
        # Common srcset entries are URL + width/density descriptor. Prefer the
        # largest entry; every candidate still goes through the same URL filter.
        for item in reversed(value.split(",")):
            parts = item.strip().split()
            if parts and (resolved := article_image(parts[0], base)):
                return resolved
    return None


def feed_image(entry: dict[str, Any], base: str) -> str | None:
    candidates = []
    for item in entry.get("media_content", []) + entry.get("media_thumbnail", []):
        if item.get("url") and (not item.get("type") or item["type"].startswith("image/")):
            candidates.append(item["url"])
    candidates += [item.get("href") for item in entry.get("links", []) if item.get("rel") == "enclosure" and item.get("type", "").startswith("image/")]
    for fragment in [entry.get("summary", "")] + [item.get("value", "") for item in entry.get("content", [])]:
        for image in BeautifulSoup(fragment, "html.parser").find_all("img"):
            candidates.append(image_from_tag(image, base))
    return next((image for item in candidates if (image := article_image(item, base))), None)


# 从详情页元数据或文章容器找封面，并尝试抽取正文。
# 如果页面布局不同，调用方可以回退到 RSS 摘要。
def extract_page(body: bytes, page_url: str) -> dict[str, str | None]:
    soup = BeautifulSoup(body, "html.parser")
    cover = None
    for attributes in ({"property": "og:image"}, {"name": "twitter:image"}, {"property": "twitter:image"}):
        meta = soup.find("meta", attrs=attributes)
        if meta and (cover := article_image(meta.get("content"), page_url)):
            break
    if not cover:
        container = soup.select_one(".article-content, .entry-content, .post-content") or soup.find("article") or soup.select_one("div.article") or soup.find("main")
        if container:
            for image in container.find_all("img"):
                cover = image_from_tag(image, page_url)
                if cover:
                    break
    content = trafilatura.extract(body, url=page_url, include_comments=False, include_tables=True, favor_precision=True, output_format="txt") or ""
    content = content.strip()[:MAX_CONTENT_CHARS]
    return {"content": content, "coverImageUrl": cover}


# 根据标题里的论文、模型发布和开源提示分配展示类别。
# 没有明确匹配时用来源默认分类。
def category_for(title: str, fallback: str) -> str:
    text = title.lower()
    if re.search(r"\b(paper|arxiv|benchmark)\b|论文|研究|评测|基准", text):
        return "paper"
    if re.search(r"\b(release|launch|model)\b|模型发布|新模型|发布模型", text):
        return "model"
    if re.search(r"\b(open.source|github|library|framework)\b|开源|框架", text):
        return "open-source"
    return fallback


def collect(source_id: str, limit: int, client: Any = None, feed_url: str | None = None, source_name: str | None = None) -> dict[str, Any]:
    source = dict(SOURCES[source_id])
    if feed_url is not None:
        source["feed"] = configured_feed_url(source_id, feed_url)
    if source_name is not None:
        if not source_name.strip() or len(source_name.strip()) > 100 or any(c in source_name for c in ",\r\n"):
            raise RetrievalError("Invalid configured source name")
        source["name"] = source_name.strip()
    result: dict[str, Any] = {
        "sourceId": source_id, "sourceName": source["name"], "feedUrl": source["feed"],
        "fetchedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "status": "failed", "articles": [], "errors": [],
    }
    client = client or PublicClient(source["hosts"])
    try:
        document = client.get(source["feed"])
        entries = parse_feed(document.body, document.url)
    except Exception as error:
        result["errors"].append({"url": source["feed"], "message": str(error)[:500]})
        return result
    headline_filter = source.get("headline_filter")
    # 综合资讯源先过滤标题再按条数取样，AI 新闻不会被前面无关的条目挤出本轮限额。
    if headline_filter:
        entries = [entry for entry in entries if headline_filter.search(plain_text(entry.get("title", "")))]
        if not entries:
            # A healthy general feed can have no AI items in a particular round.
            result["status"] = "success"
            return result

    seen: set[str] = set()
    for entry in entries[:limit]:
        title = plain_text(entry.get("title", ""))
        raw_url = entry.get("link", "")
        try:
            url = normalize_url(raw_url, source["feed"])
            host = urlsplit(url).hostname or ""
            if not any(host == allowed or host.endswith("." + allowed) for allowed in source["hosts"]):
                raise RetrievalError("Article URL is outside the configured source")
            if not title or not raw_url:
                raise RetrievalError("Missing article title or URL")
            # 此处的集合只记录本轮 RSS 中已读的条目，跨轮的重复记录由 Java 根据规范化 URL 处理。
            if url in seen:
                continue
            seen.add(url)
        except (RetrievalError, ValueError) as error:
            result["errors"].append({"url": raw_url, "message": str(error)})
            continue
        feed_content = plain_text(entry.get("summary", ""))
        summary = feed_content[:1000]
        cover = feed_image(entry, url)
        content, content_status = feed_content, "summary_only"
        # 只提供摘要的来源保留有限的 RSS 文本和原文链接，其他支持的来源可继续尝试提取正文。
        if source.get("excerpt_only"):
            summary = content = feed_content[:RSS_EXCERPT_LENGTH]
        elif source_id != "arxiv":
            try:
                page = client.get(url)
                extracted = extract_page(page.body, page.url)
                if extracted["content"] and len(extracted["content"]) >= 120:
                    content, content_status = extracted["content"], "full"
                else:
                    result["errors"].append({"url": url, "message": "Article body could not be extracted; retained feed summary"})
                cover = cover or extracted["coverImageUrl"]
            except Exception as error:
                result["errors"].append({"url": url, "message": str(error)[:500] + "; retained feed summary"})
        else:
            # arXiv RSS supplies a paper abstract, never the full scientific paper.
            content_status = "summary_only"
        if not summary:
            summary = content[:1000]
        result["articles"].append({
            "title": title[:500], "url": url, "publishedAt": published_at(entry),
            "content": content[:MAX_CONTENT_CHARS], "summary": summary,
            "coverImageUrl": cover, "contentStatus": content_status,
            "category": category_for(title, source["category"]),
            "author": plain_text(entry.get("author", ""))[:240] or None,
        })
        LOG.info("%s %s: %s", source_id, content_status, title[:80])
    # 根据本轮是否有可用文章与错误决定状态，Java 根据状态和统计记采集日志。
    if result["articles"]:
        result["status"] = "partial" if result["errors"] else "success"
    return result


# 命令行参数来自后端。
# 脚本用标准输出返回 JSON，由退出码区分是否能按协议交付结果。
def main() -> int:
    parser = argparse.ArgumentParser(description="Collect configured public AI RSS sources")
    parser.add_argument("--source", required=True, choices=tuple(SOURCES))
    parser.add_argument("--limit", type=int, default=4)
    parser.add_argument("--feed-url")
    parser.add_argument("--source-name")
    args = parser.parse_args()
    if not 1 <= args.limit <= 20:
        parser.error("--limit must be between 1 and 20")
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s", stream=sys.stderr)
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    try:
        result = collect(args.source, args.limit, feed_url=args.feed_url, source_name=args.source_name)
    except RetrievalError as error:
        parser.error(str(error))
    print(json.dumps(result, ensure_ascii=False))
    return 1 if result["status"] == "failed" else 0


if __name__ == "__main__":
    raise SystemExit(main())


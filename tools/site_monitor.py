# 对本机前端和后端做定期采样，记录响应、事件、来源以及抽测到的封面状态，最后写成监测报告。
"""Read-only, bounded HTTP monitoring for the local AI news site (stdlib only)."""
import argparse
import concurrent.futures
import http.client
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import re
import time
import urllib.error
import urllib.parse
import urllib.request

COVER_ROUTE = re.compile(r"/api/(?:articles|events)/[1-9]\d*/cover\Z")
LIMIT = 8 * 1024 * 1024


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def origin(value):
    parts = urllib.parse.urlsplit(value)
    if (parts.scheme != "http" or parts.hostname not in {"127.0.0.1", "localhost", "::1"}
            or parts.username or parts.password or parts.path not in {"", "/"}
            or parts.query or parts.fragment):
        raise argparse.ArgumentTypeError("只支持不含路径或凭据的本机 HTTP 地址")
    return value.rstrip("/")


def now():
    return datetime.now(timezone.utc)


def show(instant):
    return instant.astimezone().isoformat(timespec="seconds")


def parse_time(value):
    if isinstance(value, str):
        try:
            instant = datetime.fromisoformat(value)
            return instant if instant.tzinfo else None
        except ValueError:
            pass
    return None


# 给单个检查项设定时间范围，记录响应信息，需要时解析 JSON 以检查接口返回的数据。
def fetch(base, path, deadline, as_json=False):
    start = time.monotonic()
    if start >= deadline:
        return {"error": "监测窗口已结束", "status": None, "ms": 0,
                "type": "", "bytes": 0, "validJson": False}, None
    response = None
    data = b""
    status, error, mime = None, None, ""
    try:
        request = urllib.request.Request(base + path, headers={"User-Agent": "ai-event-site-monitor/1"})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
        try:
            response = opener.open(request, timeout=max(.1, min(6, deadline - start)))
        except urllib.error.HTTPError as exc:
            response = exc
        with response:
            status = response.status
            mime = response.headers.get_content_type()
            chunks, size = [], 0
            while time.monotonic() < deadline:
                chunk = response.read1(min(65536, LIMIT + 1 - size))
                if not chunk:
                    break
                chunks.append(chunk)
                size += len(chunk)
                if size > LIMIT:
                    error = "响应超过 8 MiB"
                    break
            else:
                error = "读取超过监测窗口"
            data = b"".join(chunks)
    except (OSError, ValueError, http.client.HTTPException) as exc:
        error = type(exc.reason if isinstance(exc, urllib.error.URLError) else exc).__name__
    value = None
    valid_json = False
    if status == 200 and as_json and not error:
        try:
            value = json.loads(data)
            valid_json = True
        except (UnicodeError, ValueError):
            error = "响应不是有效 JSON"
    result = {"status": status, "ms": round((time.monotonic() - start) * 1000),
              "type": mime, "bytes": len(data), "validJson": valid_json, "error": error}
    return result, value if as_json else data


def items(value):
    if isinstance(value, dict):
        value = value.get("data")
    return value if isinstance(value, list) else None


def healthy(probe):
    return not probe["error"] and probe["status"] == 200


def describe(probe):
    return f"HTTP {probe['status'] or '无响应'}" + (f" / {probe['error']}" if probe["error"] else "")


class Monitor:
    def __init__(self, args):
        self.args = args
        self.start = now()
        self.end = self.start + timedelta(minutes=args.duration_minutes)
        self.deadline = time.monotonic() + args.duration_minutes * 60
        self.incidents = {}
        self.active = {}
        self.sample_count = 0
        self.last_event_count = None
        self.sources = {}
        self.source_attempts = {}
        self.cover_checks = 0
        self.crashes = set()
        self.finish = None
        self.stop_reason = None

    def flag(self, key, message, effect, observed):
        self.active[key] = (message, effect, observed)

    # 完成这一轮健康检查，把异常和对应影响记录下来，供最终报告归纳。
    def sample(self, pool):
        self.active = {}
        frontend, backend = self.args.frontend, self.args.backend
        specs = {
            "home": (frontend, "/", False),
            "frontendEvents": (frontend, "/api/events", True),
            "backendEvents": (backend, "/api/events", True),
            "sources": (backend, "/api/sources", True),
        }
        pending = {key: pool.submit(fetch, base, path, self.deadline, parse_json)
                   for key, (base, path, parse_json) in specs.items()}
        responses = {key: job.result() for key, job in pending.items()}
        probes = {key: response[0] for key, response in responses.items()}
        home, shell = responses["home"]
        if not (healthy(home) and b'id="root"' in shell):
            self.flag("home", "首页未返回预期 HTML", "访客可能无法打开网站。", describe(home))
        back, body = responses["backendEvents"]
        back_items = items(body)
        if not healthy(back) or back_items is None:
            self.flag("backend", "后端事件接口异常", "事件流与详情不可用；如伴随后端进程中止，定时采集也会停止。", describe(back))
        elif not back_items:
            self.flag("empty", "事件列表为空", "首页没有可展示的资讯，应核对采集结果或数据目录。", "0 条事件")
        if back_items is not None:
            self.last_event_count = len(back_items)

        api, proxy_body = responses["frontendEvents"]
        if not healthy(api) or items(proxy_body) is None:
            effect = ("后端可用，故障可能出在前端代理，页面会显示加载失败。" if healthy(back)
                      else "浏览器无法加载事件流。")
            self.flag("proxy", "前端同源事件接口异常", effect, describe(api))
        for key in ("home", "frontendEvents", "backendEvents"):
            probe = probes[key]
            if healthy(probe) and probe["ms"] >= 1500:
                self.flag("slow-" + key, "页面或事件接口耗时 ≥ 1.5 秒",
                          "筛选和刷新可能变慢；若长期重复，关注响应体大小和数据库查询。", f"{key} / {probe['ms']} ms")

        sources, source_body = responses["sources"]
        if not healthy(sources) or items(source_body) is None:
            self.flag("sources", "来源状态接口异常", "来源筛选或采集状态可能无法更新。", describe(sources))
        else:
            self.sources = {}
            for row in items(source_body):
                if not isinstance(row, dict) or not row.get("enabled"):
                    continue
                key = str(row.get("id") or "unknown")
                state = str(row.get("lastStatus") or "未采集").lower()
                attempt = row.get("lastAttemptAt")
                success = row.get("lastSuccessAt")
                self.sources[key] = (state, attempt, success)
                seen = self.source_attempts.setdefault(key, set())
                if attempt:
                    seen.add(attempt)
                if state in {"failed", "partial"}:
                    self.flag("source-" + key, f"来源 {key} 上次采集{('失败' if state == 'failed' else '部分成功')}",
                              "该来源的新文章或正文可能缺失，首页覆盖面会下降。", f"{state} / {attempt or '无时间记录'}")
                instant = parse_time(attempt)
                anchor = max(self.start, instant) if instant else self.start
                if now() - anchor >= timedelta(minutes=self.args.stale_minutes):
                    self.flag("stale-" + key, f"来源 {key} 的采集时间长时间未更新",
                              "可能是定时任务关闭、来源异常或多轮被跳过；资讯会变旧。",
                              f"上次尝试 {attempt or '无记录'}，阈值 {self.args.stale_minutes:g} 分钟")

        if back_items and (self.sample_count - 1) % self.args.detail_every == 0:
            records = [r for r in back_items if isinstance(r, dict) and type(r.get("id")) is int and r["id"] > 0]
            if records:
                cover_candidates = [(r["id"], r.get("coverImageUrl")) for r in records
                                    if isinstance(r.get("coverImageUrl"), str) and COVER_ROUTE.fullmatch(r["coverImageUrl"])]
                ordinal = (self.sample_count - 1) // self.args.detail_every
                event_id = records[ordinal % len(records)]["id"]
                if cover_candidates:
                    event_id, cover = cover_candidates[ordinal % len(cover_candidates)]
                    self.cover_checks += 1
                    cover_job = pool.submit(fetch, frontend, cover, self.deadline)
                else:
                    cover_job = None
                detail_path = f"/api/events/{event_id}"
                detail_probe, detail = fetch(frontend, detail_path, self.deadline, True)
                probes[detail_path] = detail_probe
                if (not healthy(detail_probe) or not isinstance(detail, dict)
                        or not isinstance(detail.get("articles"), list)):
                    self.flag(f"detail-{event_id}", "事件详情抽测失败",
                              "点击相应事件时可能无法阅读正文或来源。", f"{detail_path} / {describe(detail_probe)}")
                if cover_job:
                    image, image_body = cover_job.result()
                    probes[cover] = image
                    if not (healthy(image) and image["type"].startswith("image/") and image_body):
                        self.flag("cover-" + cover, "封面接口抽测失败",
                                  "卡片会退回纯文字显示。如持续出现，封面覆盖率会下降。", f"{cover} / {describe(image)}")

        for path in self.args.crash_dir.glob("hs_err_pid*.log"):
            try:
                if path.stat().st_mtime >= self.start.timestamp():
                    self.crashes.add(path.name)
            except OSError:
                continue
        for name in self.crashes:
            self.flag("vm-" + name, "监测期间发现新的 JVM 崩溃报告",
                      "Java 进程可能退出，页面 API 和自动采集可能中断。需结合该报告核对。", name)

        timestamp = show(now())
        for key, (message, effect, observed) in self.active.items():
            item = self.incidents.setdefault(key, {"finding": message, "effect": effect,
                                                 "first": timestamp, "count": 0})
            item.update(last=timestamp, observed=observed, count=item["count"] + 1)
        with (self.args.out / "samples.jsonl").open("a", encoding="utf-8") as output:
            output.write(json.dumps({"at": timestamp, "probes": probes, "eventCount": self.last_event_count,
                                     "sources": self.sources, "flags": sorted(self.active)},
                                    ensure_ascii=False) + "\n")

    # 把已有样本数、来源状态和诊断结果汇总为 Markdown，采样不中断时也可持续读取报告。
    def report(self):
        state = self.stop_reason or ("已完成" if self.finish else "监测中")
        lines = [
            "# 网站运行监测", "",
            f"- 状态：{state}",
            f"- 起止：{show(self.start)} 至 {show(self.finish or self.end)}",
            f"- 已取样：{self.sample_count} 轮，封面抽测 {self.cover_checks} 次",
            f"- 最近事件数：{self.last_event_count if self.last_event_count is not None else '未取得'}",
            f"- 站点：{self.args.frontend} / 后端 {self.args.backend}", "",
            "## 异常与可能影响", "",
        ]
        if not self.incidents:
            lines.append("本窗口当前未观测到异常。")
        else:
            for issue in sorted(self.incidents.values(), key=lambda row: (-row["count"], row["first"])):
                lines += [f"- **{issue['finding']}** · 命中 {issue['count']} 次",
                          f"  - 首次 {issue['first']}，最近 {issue['last']}",
                          f"  - 观测：{issue['observed']}",
                          f"  - 可能影响：{issue['effect']}"]
        lines += ["", "## 最近来源状态", ""]
        if not self.sources:
            lines.append("没有可展示的来源状态。")
        for key, (status, attempt, success) in sorted(self.sources.items()):
            lines.append(f"- {key}：{status}，最近尝试 {attempt or '无'}，最近成功 {success or '无'}。本窗口观测到 {len(self.source_attempts.get(key, []))} 个不同的尝试时间。")
        lines += ["", "来源状态来自公开接口，旧失败可能早于本次监测。耗时仅代表本机探针。"
                        "未执行登录、订阅、管理员操作或上游直连。"]
        tmp = self.args.out / "report.tmp"
        tmp.write_text("\n".join(lines) + "\n", encoding="utf-8")
        tmp.replace(self.args.out / "report.md")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--frontend", type=origin, default="http://127.0.0.1:5173")
    parser.add_argument("--backend", type=origin, default="http://127.0.0.1:8080")
    parser.add_argument("--duration-minutes", type=float, default=240)
    parser.add_argument("--interval", type=float, default=60, help="秒；默认每分钟检查一次")
    parser.add_argument("--detail-every", type=int, default=5, help="每几轮抽测详情及封面")
    parser.add_argument("--stale-minutes", type=float, default=95)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--crash-dir", type=Path, default=Path(__file__).resolve().parents[1] / "backend")
    args = parser.parse_args()
    if not (0 < args.duration_minutes <= 240 and args.interval >= 5 and args.detail_every >= 1
            and args.stale_minutes >= 5):
        parser.error("时长须在 0 到 240 分钟之间，检查间隔至少 5 秒")
    if args.out is None:
        args.out = args.crash_dir / "data" / "site-monitor" / now().strftime("%Y%m%dT%H%M%SZ")
    args.out.mkdir(parents=True, exist_ok=True)
    if (args.out / "report.md").exists() or (args.out / "samples.jsonl").exists():
        parser.error("请选择空的输出目录，避免覆盖已有监测记录")

    monitor = Monitor(args)
    monitor.report()
    print(str(args.out), flush=True)
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            while time.monotonic() < monitor.deadline:
                next_tick = time.monotonic() + args.interval
                monitor.sample_count += 1
                monitor.sample(pool)
                monitor.report()
                time.sleep(max(0, min(monitor.deadline, next_tick) - time.monotonic()))
    except KeyboardInterrupt:
        monitor.stop_reason = '已提前停止'
    except Exception as exc:
        monitor.stop_reason = '监测异常中止：' + type(exc).__name__
        raise
    finally:
        monitor.finish = now()
        monitor.report()


if __name__ == "__main__":
    main()

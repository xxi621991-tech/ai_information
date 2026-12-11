# AI 资讯采集器

Python 3.13 CLI，负责公共 RSS/Atom 索引、文章正文及封面提取。Java 后端调用本程序后通过 JPA 入库；本模块不直接连接 H2/MySQL，也不持有数据库密码。

## 安装与运行

Windows PowerShell：

~~~powershell
cd collector
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-lock.txt
.\.venv\Scripts\python.exe collect.py --source huggingface --limit 4
~~~

requirements.txt 固定直接依赖；requirements-lock.txt 锁定本次实际安装的全部依赖。Linux/macOS 的解释器路径改为 .venv/bin/python。

固定来源：

| source ID | 名称 | Feed |
| --- | --- | --- |
| huggingface | Hugging Face Blog | https://huggingface.co/blog/feed.xml |
| qbitai | 量子位 | https://www.qbitai.com/feed |
| arxiv | arXiv cs.AI | https://rss.arxiv.org/rss/cs.AI |
| ithome | IT之家 AI | https://www.ithome.com/rss/ |
| openai | OpenAI News | https://openai.com/news/rss.xml |
| deepmind | Google DeepMind | https://deepmind.google/blog/rss.xml |

IT之家是综合科技源，先按 AI 相关标题过滤，再应用抓取条数。某轮没有匹配条目也是正常刷新。三个新增来源仅保存 Feed 提供的摘录（最多 500 字符）与原文链接。Feed 缺少摘录时保留标题与原文链接。

--limit 必须是 1–20。只跟随来源自身及子域名的公开文章，不采集登录页面、付费内容，也不绕过访问限制。RSS 和详情页均检查 robots.txt。没有找到 robots.txt（404）时按无规则处理；被拒绝、服务异常或解析失败会记录错误。

## 输出契约

标准输出只有一个 UTF-8 JSON 对象；日志写入标准错误。stdout 即使部分失败也会保留可用文章：

~~~json
{
  "sourceId": "huggingface",
  "sourceName": "Hugging Face Blog",
  "feedUrl": "https://huggingface.co/blog/feed.xml",
  "fetchedAt": "2026-11-25T00:00:00Z",
  "status": "success",
  "articles": [
    {
      "title": "原始文章标题",
      "url": "https://huggingface.co/blog/example",
      "publishedAt": null,
      "content": "提取到的纯文本",
      "summary": "来自 feed 或正文前 1000 字的摘录",
      "coverImageUrl": null,
      "contentStatus": "full",
      "category": "open-source",
      "author": null
    }
  ],
  "errors": []
}
~~~

上面的对象只解释格式，示例 URL 和时间不是采集证据。evidence/*.json 是本次实际联网输出。

- status：success、partial 或 failed。
- 采集成功或部分成功退出码为 0；失败时为 1，但仍输出 JSON 及错误原因。综合 Feed 正常、没有 AI 条目时为成功。
- publishedAt 使用源数据里的发布时间；缺失或无法确定时为 null，不以抓取时间代替发布时间。
- contentStatus=full 表示提取到了文章正文；summary_only 表示只保留摘要，不代表全文。
- arXiv RSS 提供的是论文摘要，始终标记为 summary_only，不宣称取得论文全文。
- summary 是原始摘要或纯文本截断，不是模型生成的摘要。
- 封面优先读取 RSS media/enclosure，其次文章 og:image / twitter:image，最后正文首张图片。过滤明显的网站 Logo、作者头像、二维码和加载图片；没有则为 null。
- 图片只保存原站公开 URL，不下载或伪造图片，不保证原站允许长期外链。
- 每条正文限制 120000 字符；单响应限制 4 MiB，HTTP 超时 5 秒连接/12 秒读取，最多 4 次重定向。临时 DNS 查询错误、HTTP 408/429/5xx 中可恢复的状态，以及读取头部或正文时的网络失败最多尝试 3 次；遵守 Retry-After，提示等待超过 5 秒时留给下轮调度。若 DNS 返回非公网地址，会安全停止并记录主机名；代理的 Fake-IP 或本机 DNS 异常需在网络侧排查。每来源至少 1 秒间隔，遇到更长 robots crawl-delay 则尊重该间隔。
- URL 去掉已知 utm_*、fbclid、gclid 等跟踪参数与 fragment，保留可能影响内容的查询参数，以便后端按 URL 幂等入库。
- 本模块不实现跨来源语义聚类，不把标题相同、封面相同直接解释为同一事件。分类为简单关键词启发式，后续可以单独评测、替换。

## 验证

~~~powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe collect.py --source qbitai --limit 2 | Set-Content evidence\qbitai.json -Encoding utf8
~~~

离线测试覆盖 RSS、Atom、日期解析、正文与相对图片、源失败降级、实体注入拒绝、私网地址和 URL 归一化。联网结果独立保留，可能受源站超时、网络连接和源内容更新影响，不能用离线测试代替联网成功。


## 管理员保存的来源配置

0.4.0由Java将已保存的来源name/feedUrl通过 `--source-name`、`--feed-url` 传入本脚本。Python仍只接受SOURCES 中登记的来源，各Feed必须使用对应官方HTTPS主机及Feed路径，原有robots、DNS/私网、重定向和响应限额继续生效。示例：

```powershell
.\.venv\Scripts\python.exe collect.py --source arxiv --limit 2 --feed-url https://rss.arxiv.org/rss/cs.LG --source-name "arXiv机器学习"
```

未提供覆盖参数时保留默认配置。参数中的来源展示名不会改变sourceId、文章来源边界或分类适配器。后台来源停用由Java调度与进程桥接共同校验，Python不是独立用户管理入口。

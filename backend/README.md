# AI 事件聚合后端

Spring Boot 3 + JPA + Spring Security/BCrypt/JWT。默认使用持久化 H2 文件库 `data/ai_events.mv.db`，重启保留用户、真实文章、来源与采集日志。正式库没有演示种子；`test` 和 `demo` profile 才创建演示事件。

## VS Code 本地运行

使用 VS Code 打开项目根目录，在“运行和调试”中选择 **AI事件聚合后端（本地）**，按 F5。`.vscode/launch.json` 显式读取 `backend/.env`，并固定工作目录为 `backend`，避免数据库误写到 `项目根目录下的 data`、采集脚本相对路径失效。

本地应生成独立随机 `APP_JWT_SECRET` 并保存在被Git忽略的 `backend/.env`，重启复用。不要把真实密钥复制到 `launch.json` 或共享的 `application.yml`。新签出没有此文件时，可在项目根目录运行以下一次性初始化；已有文件会拒绝覆盖：

```powershell
$localEnv = Join-Path (Get-Location) 'backend\.env'
if (Test-Path -LiteralPath $localEnv) { throw '本地配置已存在，请保留原密钥' }
$randomBytes = New-Object byte[] 32
$generator = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $generator.GetBytes($randomBytes) } finally { $generator.Dispose() }
[IO.File]::WriteAllText($localEnv, 'APP_JWT_SECRET=' + [Convert]::ToBase64String($randomBytes) + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))
```

`backend/.env.example` 只列变量，未提供可共用密钥。需要管理员时，在本地 `.env` 中自行加入 `ADMIN_EMAIL` 和 `ADMIN_PASSWORD`；不配置则不会创建管理员。环境文件由VS Code加载；直接运行Java或Maven仍需按下节显式设置环境变量。

若日志出现 `Could not resolve placeholder 'APP_JWT_SECRET'`，说明启动进程没拿到此变量。Java 17符合当前项目要求，不需要为这次错误更换JDK。`cwd`、`envFile`行为依据[VS Code Java调试官方文档](https://code.visualstudio.com/docs/java/java-debugging)。

## 终端启动

在 backend 目录运行。先按 ../collector/README.md 建立 Python 虚拟环境，再设置环境变量：

```powershell
$env:APP_COLLECTOR_PYTHON = (Resolve-Path '..\collector\.venv\Scripts\python.exe').Path
$env:APP_COLLECTOR_SCRIPT = (Resolve-Path '..\collector\collect.py').Path
$env:ADMIN_EMAIL = '你的管理员邮箱'
$env:ADMIN_PASSWORD = '自行设置至少12位密码'
$env:APP_JWT_SECRET = '自行设置至少32字节的随机密钥'
mvn -B -ntp package
java -jar target\ai-event-aggregation-backend-0.5.0-SNAPSHOT.jar
```

APP_JWT_SECRET 是必填项，缺失或少于32字节将拒绝启动。不要把实际密码或密钥写入源码/版本库。首次配置时只在邮箱不存在的情况下创建 ADMIN，已有普通用户不会自动提权、已有管理员密码不会被静默重置。不要把测试 profile 或 H2 控制台用于公开部署。中文路径下 Maven spring-boot:run 若有类路径编码问题，直接用上面的可执行 JAR。

MySQL：创建 ai_events 库，设置 DB_URL、DB_USERNAME、DB_PASSWORD，启动 JAR 时加 `--spring.profiles.active=mysql`。MySQL 驱动已经包含，实际 MySQL 环境需另行联调。

## 接口

- POST /api/auth/register、POST /api/auth/login：邮箱密码，返回 JWT。
- GET /api/events：兼容数组；category/source/search/date/dateFrom/dateTo 筛选，真实 publishedAt/collectedAt/coverImageUrl。
- GET /api/events/{id}：追加 articles 数组，包含正文、原文 URL、来源、封面、作者、真实发布时间及内容状态。
- GET /api/sources：当前可采集源及最近采集状态。
- POST /api/admin/collection-runs：Bearer ADMIN JWT，JSON 可省略或传 `{"sourceId":"huggingface","limit":4}`。202 返回任务对象。sourceId 只能是 huggingface、qbitai、arxiv、ithome、openai、deepmind；省略则依次采集已启用源。limit 1–20。
- GET /api/admin/collection-runs：最近50条任务，数组。
- GET /api/admin/collection-runs/{id}：单任务。
- 匿名访问管理接口 401；普通用户 403；重复触发正在运行的任务 409。

采集任务返回 id、sourceId、triggerType、status、startedAt、finishedAt，以及读取、新增、重复和错误统计与 messages。新的记录用 MANUAL 或 SCHEDULED 区分手动和自动触发。升级前的历史记录会保留，触发方式为空。采集状态包括 QUEUED、RUNNING、SUCCESS、PARTIAL、FAILED 和 SKIPPED。一个来源失败时仍继续处理其他来源，子进程继续使用总超时和输出大小限制。

### 每小时自动采集

默认在应用完成初始化后等待 60 秒，尝试采集所有已启用来源，每来源最多 4 条。之后每隔约 60 分钟尝试一轮。后台有采集、去重、聚类或提取任务在运行，或没有启用的来源时，本轮记录为「已跳过」，不排入积压队列。可在「管理后台 → 任务与日志」刷新查看触发方式、处理结果和跳过原因。手动入口仍然可用。

通过 APP_COLLECTOR_SCHEDULE_ENABLED=false 关闭自动采集。APP_COLLECTOR_INITIAL_DELAY_MS 和 APP_COLLECTOR_INTERVAL_MS 分别配置首次延迟和周期间隔，单位为毫秒。APP_COLLECTOR_LIMIT 配置每来源 1–20 条。设置 APP_COLLECTOR_RUN_ONCE_AND_EXIT=true 时进入单次补采退出模式：启动就绪后执行一轮完整采集（含自动聚类与结构化提取），完成后优雅关闭 Spring 与 H2 并退出进程（供 `../tools/start_low_mem.ps1 -CatchUpOnly` 使用）。服务停机期间不会采集，重启后重新计时。现有任务互斥机制适用于单后端实例。


## 数据真实性与限制

文章的 publishedAt 缺失时保持 null，不能把采集时间冒充发布时间；时间筛选排除发布时间未知的文章。正文抽取失败保留摘要并标记 summary_only；详情页应据此提示。封面可能为空，页面使用中性占位。重复 URL 只做保守补全：允许摘要补为全文、补空的封面/作者/发布时间，保留文章与事件 ID；采集失败或摘要降级不能覆盖已有全文。数据按规范化 URL 的 SHA-256 去重，去除跟踪参数与片段。不同 URL 先保留为独立文章和事件，再执行下面的有时间窗口约束的精确去重与语义聚类；同标题不再跨时期直接合并。

## 验证

```powershell
mvn -B -ntp test
mvn -B -ntp package
```

集成测试使用独立内存 H2 和模拟采集进程，不请求公网，不写入实际资讯数据库。设置 SEMANTIC_REAL_TEST=true 后，RealSemanticIntegrationTest 另使用本机已准备并通过校验的 ONNX 模型做真实推断；启用该测试后模型缺失会失败，未启用时跳过，不能把跳过视作真实模型已验收。默认文件数据库运行时不要同时启动第二个后端占用同一文件。





## 量子位封面读取

量子位图片 CDN 对没有对应原文 Referer 的浏览器请求返回 403。为此仅为已入库的量子位文章提供同源封面：

- GET /api/articles/{id}/cover
- GET /api/events/{id}/cover

首页和详情的 coverImageUrl 自动使用上述相对地址，数据库保留原始图片 URL。其它来源的图片地址不变。服务端只请求 HTTPS i.qbitai.com/wp-content/uploads 下的 PNG/JPEG/GIF/WebP 文件路径，Referer 必须是同一条已入库文章的 HTTPS www.qbitai.com/年/月/数字.html。接口不接受任意 URL 参数，不使用 Cookie 或登录信息；重定向一律拒绝，DNS 所有地址必须是公网地址。

返回前校验 MIME、文件签名、真实图片解码和最多1600万像素。PNG/JPEG/GIF 使用 JDK 解码，WebP 使用 Maven 随服务打包的 TwelveMonkeys ImageIO 解码。解码失败的封面不会写入缓存。单张最多5MiB；连接5秒、读取10秒，并有25秒整次请求断开时限及读取循环总时限。校验后的图片写入 data/covers 原子缓存，缓存TTL一天，总量最多100MiB且最多256文件，最多4个并发下载，相同封面请求合并。

响应包括正确的 Content-Type、X-Content-Type-Options: nosniff 和一小时公开缓存。HTTP 响应持有已校验且大小有界的字节，缓存淘汰不会使正在返回的响应因文件消失失败。图片不存在返回404；来源拒绝、内容非图或超过限制返回502，由前端展示中性占位。


## 事件去重与语义聚类（0.3.0）

采集任务保留各来源的原始文章，然后自动运行语义阶段。该阶段使用本地 ONNX `sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2`（384 维，固定 revision `e8f8c211226b894fcb81acc59f3b34ba3efd5f42`），结合标题精确匹配、足够长的全文指纹和语义相似度，按时间、版本和动作约束保守合并事件。每篇原文及来源仍独立保存；详情暴露聚类方法、分数、理由和匹配文章 ID，不暴露高维向量。分数是匹配证据，不能用作人工标注准确率。

模型必须按 `../collector/README-semantic.md` 显式准备到 `backend/data/semantic-model`。运行时不会下载模型；文件缺失或校验不通过时任务失败，不使用伪语义降级结果。默认设置如下，均可由环境变量覆盖：

```powershell
$env:APP_SEMANTIC_PYTHON = (Resolve-Path '..\collector\.venv\Scripts\python.exe').Path
$env:APP_SEMANTIC_SCRIPT = (Resolve-Path '..\collector\semantic_cluster.py').Path
$env:APP_SEMANTIC_MODEL_DIR = (Resolve-Path '.\data\semantic-model').Path
$env:APP_SEMANTIC_TIMEOUT_SECONDS = '120'
$env:APP_SEMANTIC_AUTO_ENABLED = 'true'
```

不设置 APP_SEMANTIC_PYTHON 时复用 APP_COLLECTOR_PYTHON。自动语义阶段失败会将采集任务标为 PARTIAL 并记录原因，已经入库的文章保留；相关语义任务另有 FAILED 日志。关闭 APP_SEMANTIC_AUTO_ENABLED 只停止采集后的自动语义阶段，管理员仍可预览与应用。采集与聚类使用同一进程内全局任务锁，重叠触发返回409；当前设计部署单个后端实例，不提供多实例分布式锁。重启会把未完成任务标为 FAILED。

管理员接口（均需 ADMIN JWT）：

- POST `/api/admin/clustering-runs`，`{"dryRun":true,"threshold":0.84,"windowHours":168}`：202 返回任务对象。请求体省略时默认预览。threshold 范围0.5–0.99，windowHours 范围1–720。
- GET `/api/admin/clustering-runs`：最近50条任务的数组，不含完整成员列表。
- GET `/api/admin/clustering-runs/{id}`：完整任务、groups、decisions；轮询至 SUCCESS 或 FAILED。
- POST `/api/admin/clustering-runs`，`{"dryRun":false,"previewRunId":123}`：应用已成功预览的计划，不重新调用模型。过期或已经应用的预览返回409，要求重新预览。

任务包含 id/status/dryRun/previewRunId/snapshotHash/modelId/modelRevision/algorithmVersion/startedAt/finishedAt/message。状态为 QUEUED/RUNNING/SUCCESS/FAILED。统计 articleCount 与 articlesScanned 为快照文章数，currentEventCount 为当前活跃事件数，projectedEventCount 与 groupCount 为计划分组数，mergeCount 为将减少的事件数，mergeGroups 为涉及多个旧事件的分组数。预览成功并不表示数据已变更；只有应用任务 SUCCESS 才完成变更。groups 包含 articleIds、representativeArticleId、canonicalEventId、articles（articleId/currentEventId/title/sourceName）及 reviewRequired/reviewReasons。已有事件成员发生冲突时保留原分组并提示复核，不据此继续扩大合并。

应用前在共享锁内检查快照 SHA-256，事务内再次检查；文章、成员、来源或内容变化会使旧预览失效。计划必须完整覆盖快照、每篇恰好出现一次、代表与匹配 ID 合法、分数有限且模型版本完全一致，否则整体失败。合并保留最小活跃事件 ID；其它事件保留为 mergedIntoId 别名，旧详情和量子位封面链接仍解析到规范事件。列表只展示活跃事件，articleCount 为成员文章数，sources 为不同来源数，未知发布时间保持 null。

当前每次对全库生成快照，上限500篇。超过上限明确 FAILED；自动采集标 PARTIAL 并保留全部原文，不截断快照后声称全库成功。子进程输入最多4MiB、输出最多16MiB、总时限最多120秒。后续扩大容量需要实现窗口候选批次和相应验收，不能仅移除边界。


## 管理员运营接口（0.4.0）

独立管理界面位于前端 `/admin`，管理员使用现有邮箱、密码和JWT登录；后端所有 `/api/admin/**` 继续要求ADMIN。账号启停、事件订阅、订阅恢复及审计详情见 [账号与订阅说明](README-admin-accounts.md)。

### 数据源配置

- GET `/api/admin/sources`：按ID排序的已支持来源数组；字段为id/name/feedUrl/enabled/lastAttemptAt/lastSuccessAt/lastStatus。
- PUT `/api/admin/sources/{id}`：完整JSON `{"name":"量子位","feedUrl":"https://www.qbitai.com/feed","enabled":true}`，成功返回保存后的来源。未知适配器404，无效字段400，后台已有任务409。
- 仅配置已支持的 6 个来源（`huggingface`、`qbitai`、`arxiv`、`ithome`、`openai`、`deepmind`），不假装支持任意新站点；新增其他站点需先实现采集适配器与安全测试。名称为 1 至 100 字，禁止逗号/控制字符及与其他来源同名。
- Feed 仅允许对应官方 HTTPS 主机、默认 443 端口与固定 Feed 路径（定义见 `SourceCatalog.java`）：Hugging Face `/blog/feed.xml`；量子位 `/feed`、`/feed/` 或 `/feed/atom`；arXiv `/rss/<分类>`；IT之家 `/rss` 或 `/rss/`；OpenAI `/news/rss.xml`；Google DeepMind `/blog/rss.xml`。拒绝私网、其他站点、URL 用户信息、片段和非 Feed 路径；采集仍执行原有 robots、DNS、重定向、响应大小与超时检查。
- 配置直接传入Python `--feed-url` 和 `--source-name`，不会修改后仍偷偷使用硬编码旧配置。启停/改名/改Feed与采集共用任务锁，事务提交后才释放；采集拿锁后才读取启用状态。停用不删除既有新闻。
- 改名会同步对应sourceId文章和事件的来源名称，历史筛选继续命中，量子位封面代理不依赖可编辑的名称。公开 `/api/sources` 保留停用项，以便筛选历史新闻。启动时仅初始化缺失来源，不覆盖已保存配置。

### 精确去重与语义聚类分开运行

POST `/api/admin/clustering-runs` 的请求新增 `mode`：`EXACT` 或 `SEMANTIC`，省略时默认SEMANTIC。返回任务增加mode；0.3历史记录中缺失mode按SEMANTIC读取。

```json
{"dryRun":true,"mode":"EXACT","windowHours":168,"threshold":0.84}
```

EXACT只使用规范化但保留数字标点的具体标题/摘要精确一致，或足够长的全文指纹相同，再通过时间、产品版本和动作保护；不会使用语义余弦或加载ONNX模型。元数据明确为modelId=builtin-exact-rules、modelRevision=exact-v1、dimension=0、algorithmVersion=exact-v1。阈值对EXACT不产生语义匹配作用，只保留共同请求协议。Python脚本/解释器仍需已准备。

SEMANTIC继续使用前一节真实本地模型。两种模式均先预览再应用，使用同一完整分区校验、快照、共享锁、事务与事件别名逻辑。应用请求可省mode沿用预览；明确传入不同mode返回400，不能偷换计划。EXACT计划混入semantic证据或错误模型元数据会整体拒绝。

```json
{"dryRun":false,"previewRunId":123,"mode":"EXACT"}
```

事件合并同事务迁移订阅到保留事件，重复关系软折叠并保留最早时间和历史记录；原文章与原文不删除。所有手动采集、精确预览/应用、语义预览/应用和来源修改记录管理员审计，不保存密码、JWT、原文正文或Feed查询凭据。

### 任务日志

GET `/api/admin/collection-runs` 与 `/api/admin/clustering-runs` 提供各自最近50条任务，GET对应`/{id}`提供详情。采集日志含来源、运行状态/时间、fetchedCount/insertedCount/skippedCount/errorCount和messages；分组日志含模式、预览/应用、统计、message、模型版本，详情另含完整分组与判定证据。前端按类型和状态筛选这两类最近任务，不把前端筛选称为全库日志分页。

后台每小时调度仍尊重来源enabled配置；自动采集后的分组保持SEMANTIC。EXACT未完成状态与SEMANTIC一样在服务重启时标记FAILED，不隐式重放旧计划。单JVM任务锁及500篇快照限制保持，尚未实现多实例分布式调度。


## 事件结构化提取（0.5.0）

采用本地规则与原文证据提取，协议标记为 `RULES / rules-v1`，不调用外部API、不生成摘要，不声称通用NER或大模型推理。支持有限机构别名、模型/产品及原位版本变体、事件类型、明确完整日期和关键原句。未明确的字段留空；否认、计划、推测、比较与来源报道分别标注，不把发布时间当事件发生时间。

模型/权重不是本模块的运行要求；复用已有Python解释器执行 `../collector/extract_structure.py`。配置如下：

```powershell
$env:APP_EXTRACTION_PYTHON = (Resolve-Path '..\collector\.venv\Scripts\python.exe').Path
$env:APP_EXTRACTION_SCRIPT = (Resolve-Path '..\collector\extract_structure.py').Path
$env:APP_EXTRACTION_TIMEOUT_SECONDS = '120'
$env:APP_EXTRACTION_AUTO_ENABLED = 'true'
```

未设置解释器时复用APP_COLLECTOR_PYTHON。采集成功入库后默认运行结构化阶段，即使本轮语义聚类失败也会尝试；提取失败使采集PARTIAL，原文不丢。关闭自动提取不影响管理员手动重建。已有数据可从后台任务页手动提取，或等待下次采集自动补齐。重启把QUEUED/RUNNING提取任务标FAILED，不自动应用未完成的旧批次。

### 管理接口

均需ADMIN JWT，与采集、来源配置和聚类共用BackgroundTaskGate，重叠任务409。

- POST `/api/admin/extraction-runs`，`{"eventId":123,"force":true}`：202返回任务。eventId可省略表示全库，旧别名解析到当前事件；force默认false，仅处理缺失/失效结果，true重建全部选中文章。
- GET `/api/admin/extraction-runs`：最近50条数组。
- GET `/api/admin/extraction-runs/{id}`：任务状态与计数。

任务字段：id/status/eventId/force/articleCount/processedCount/skippedCount/extractedCount/emptyCount/truncatedCount/message/startedAt/finishedAt/extractorVersion/method。状态QUEUED/RUNNING/SUCCESS/FAILED。发起记入EXTRACTION_START审计。提取仅重建元数据，不改变文章或事件归属，因此不增加合并预览批准流程。

每轮最多500篇，全库超限明确失败，不悄悄截断文章。每批50篇，每篇仅输入正文前12000个Unicode code points，truncated明确标记；全文仍保留在文章表。单批UTF-8输入4MiB、输出16MiB、stderr64KiB、进程最长120秒。所有批次结果收集并校验后，一次独立事务重新比较快照再保存；坏字段、过期正文或数据库异常不会留下半批新结果。force重建失败保留旧同哈希/同版本的有效结果及其原extractedAt，不伪称本次成功。

### 原文证据与新鲜度

ArticleExtraction按articleId保存inputHash、提取版本/方法、结果JSON、状态和时间。inputHash覆盖原始标题/摘要/完整正文/contentStatus及选择策略版本；正文补全或规则版本变化时，详情即时把旧结果标STALE并隐藏，后续任务补提。来源名称/URL从当前Article读取，源改名不需要重抽；合并事件后按当前成员动态汇总，旧eventId也显示当前文章的结构信息。

每条证据有field/start/end/quote。offsetUnit严格为UNICODE_CODE_POINT，Java通过offsetByCodePoints转换UTF-16位置再比对原句，支持emoji而不混用索引。机构规范名仅接受有限字典，产品版本/变体只能来自同一产品原位提及，日期必须与原文完整年月日一致且同句有事件线索，keyFacts值必须等于quote原句。字段集合、状态、输入ID完整覆盖、哈希、版本、方法和边界均校验；不接受凭空改写的事实。

### 公开详情与查询

GET `/api/events/{id}`增加structure：status/method/extractorVersion/offsetUnit/totalArticles/extractedArticles/pendingArticles/staleArticles/failedArticles/truncated，以及organizations/products/eventTypes/eventTimes/keyFacts/warnings/articleResults。

字段Field包含value（原始提及或类型代码）、normalizedValue、attributes（产品family/version/variant）、modality、evidence数组。来源证据包含articleId/articleTitle/sourceName/url/field/start/end/quote/modality。模态REPORTED/PLANNED/NEGATED/UNCERTAIN/COMPARISON。顶层eventTypes只列REPORTED/PLANNED，逐来源articleResults保留否认、推测及比较，方便核对。机构/产品表示“文中提及”，不能直接推断发布机构或产品归属。

同一原始值、模态和产品属性跨来源合并证据；“谷歌”和“Google”等不同原文surface保留为不同Field但提供同规范名，确保每条证据都包含显示的原始值。日期中文与英文surface同理，不强行用一个原始值代表别的原句。前端可按规范日期与模态合并显示，但每条原始claim仍独立校验证据并保留原词及来源。多来源不同表述保留，不仅因出现多个模型就宣布事实冲突。

结构状态：READY全部结果新鲜且有字段；EMPTY全部新鲜但无可提取字段；PENDING尚未提取；STALE仅有失效结果；PARTIAL部分来源新鲜；FAILED现存结果不可解析/校验时隐藏。单次重建任务失败不等于旧有效提取失效，两者状态分别表达。截断和摘要来源有提示，不冒充全文覆盖。

GET `/api/events`增加organization/product/eventType过滤；前两者对新鲜Field.value/normalizedValue不区分大小写包含匹配，eventType使用受控代码（MODEL_RELEASE等）。既有search也覆盖新鲜结构字段，失效结果不参与结构检索；原分类、日期、来源及标题/摘要搜索不变。不对陈旧结构构建搜索索引。

### 验证与限制

ExtractionValidatorTest（含受SEMANTIC_REAL_TEST开关控制的真实Python→Java跨层规则兼容回归）及ExtractionIntegrationTest覆盖emoji证据、字段与日期/版本造假拒绝、500容量、STALE搜索隐藏、增量跳过、force失败保旧结果、坏批无部分写、事务flush回滚、过期快照、鉴权审计、语义失败后仍提取、别名surface与来源实时读取。测试profile默认关闭自动提取以避免旧业务测试隐式运行子进程；独立真实Python工作流与整套回归由Tester统一执行。

规则覆盖有限，可能遗漏或误识别；原文证据可核对不等于已独立事实核验，不使用固定分数冒充模型置信度。只处理正文前12000个code points，句子超过证据长度限制时可能跳过。MySQL实际环境及大规模语料性能仍需另行验收。Python规则说明见 `../collector/README-structure.md`。

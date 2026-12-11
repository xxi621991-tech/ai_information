# AI 事件聚合系统实现

- frontend/：Vue 3 首页、站内文章详情、筛选、结构化字段与原文证据、我的订阅，以及独立 /admin 管理后台。
- backend/：Spring Boot/JPA、邮箱注册登录、JWT、事件/文章/订阅数据库、管理员账号/来源/任务/审计接口。
- collector/：Python RSS/Atom 与正文/封面采集器。

## 低内存运行与开机补采（推荐低配个人电脑）

无需打开 VS Code 调试器，直接在 `项目根目录` 运行 [start_low_mem.ps1](tools/start_low_mem.ps1)（自动从本机 `backend/.env` 加载环境变量到子进程，不输出密钥，并限制 JVM 堆上限为 256MB + SerialGC）：

- **只补采过夜资讯，采完自动退出（平时 0 内存占用）**：
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\tools\start_low_mem.ps1 -CatchUpOnly
  ```
  默认每来源抓 12 条（可通过 `-Limit 15` 调整，上限 20），完成采集、语义聚类与结构化提取后自动优雅关闭 Spring 与 H2 数据库。
- **低内存启动后端浏览网站**：
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\tools\start_low_mem.ps1
  ```
  前端在 `frontend` 目录运行 `npm run preview`（比 `npm run dev` 更省内存，已配置 `/api` 代理到 `8080`）。

## VS Code 快速启动

用VS Code打开本目录，在“运行和调试”选择 **AI事件聚合后端（本地）**，按F5。该配置自动读取本机 `backend/.env` 的随机JWT密钥，并将工作目录固定到 `backend`。无需在每个新终端重复设置密钥，已有密钥应保留。前端仍在 `frontend` 中运行 `npm run dev`。

本地 `.env` 已被Git忽略，不含预设管理员。新签出初始化及终端启动方式见[后端启动说明](backend/README.md)。

## 启动顺序

1. 按 collector/README.md 建立 Python 虚拟环境并安装采集依赖；再按 [语义模块说明](collector/README-semantic.md) 安装 requirements-semantic-lock.txt，显式运行 semantic_download.py 准备本地模型。
2. 按 backend/README.md 配置必填 APP_JWT_SECRET（至少32字节）；如需手动采集，配置 ADMIN_EMAIL / ADMIN_PASSWORD。默认数据文件位于 backend/data/，不要删除。
3. 在 backend 目录构建并启动 `target/ai-event-aggregation-backend-0.5.0-SNAPSHOT.jar`。默认本地后端 8080。
4. 在 frontend 目录执行 `npm install` 和 `npm run dev`。开发服务器将 /api 代理到 8080。
5. 管理员登录后从首页进入“管理后台”（/admin），在“任务与日志”手动采集、精确去重或语义聚类；也可调用受 ADMIN 保护的 POST /api/admin/collection-runs。全新数据库初始为空，需要先执行采集。默认在应用初始化后等待 60 秒自动采集，之后约每小时尝试一轮。已有后台任务或没有启用来源时记录为「已跳过」。任务页可区分自动与手动采集。通过 APP_COLLECTOR_SCHEDULE_ENABLED 控制自动采集。

运行配置、完整接口与来源限制分别见三个目录的 README。

当前已接入 6 个公开来源（Hugging Face Blog、量子位、arXiv cs.AI、IT之家 AI、OpenAI News、Google DeepMind）、URL 幂等去重与有约束的本地多语言语义事件聚合；精确标题不再绕过时间和版本保护直接合并。事件订阅与既定范围的管理员后台已实现；前端已接入 Ant Design SVG 图标（`AppIcon.vue`）及中英文语言切换，并新增本地只读监控脚本 `tools/site_monitor.py` 与消融评测脚本 `collector/evaluate_ablation.py`。个性化推荐和公开部署尚未完成；封面无法获取时显示中性占位。


量子位封面通过已入库文章对应的后端同源接口读取并缓存，首页和详情共用真实图片；数据库保留原始图片地址。

## 事件去重与语义聚类

采集完成后默认执行本地语义聚合。管理员登录后可进入“管理后台 → 任务与日志 → 语义聚类”，先预览跨事件分组，再点击“应用聚合”；仅预览不会改变数据。不同来源原文保留，合并事件保留最小事件ID，旧详情与封面链接通过别名继续可用。

模型在backend/data/semantic-model，首次需显式下载，此后推理离线运行。未准备模型时会明确失败，采集已入库内容保留且任务标记部分失败。默认阈值0.84、7天候选窗口，快照上限500篇；超限明确失败，不截断后假称全库完成。本轮只保守合并，不能自动拆分既有错误事件。

[语义聚类的配置与限制](collector/README-semantic.md)。

## 管理后台与事件订阅（0.4.0）

后台入口 `/admin`，独立登录入口 `/admin/login`。页面包括概览、数据源、任务与日志、用户管理、订阅管理、操作记录。管理员账号仍通过自己的 ADMIN_EMAIL / ADMIN_PASSWORD 启动环境配置，没有预置通用密码。

- 数据源可修改当前 6 个支持来源的名称、官方HTTPS RSS地址与启停，保存后实际用于采集；改名同步历史来源名、筛选和封面代理。新增其它站点需另行接入。
- 任务支持手动采集、EXACT精确去重与SEMANTIC语义聚类；整理任务先预览后应用，日志各显示最近50条。
- 用户支持邮箱/状态分页查询与启停，角色只读；禁止停用自己或清空有效管理员。停用账号的旧JWT下次受保护请求立即失效。
- 首页订阅与“我的订阅”使用当前账号的数据库记录，支持订阅/取消及刷新恢复。管理员可筛选、软取消和恢复；合并事件会迁移并折叠同用户重复订阅，保留历史。当前订阅不发送邮件或推送。
- 管理操作留审计记录，不保存密码或JWT。用户、订阅及审计分页，普通用户无后台权限。

[账号与订阅API](backend/README-admin-accounts.md)。

## 事件结构化提取（0.5.0）

详情页新增文中提及机构、模型/产品版本、事件类型、原文明示日期和关键原句。每条字段可展开原文证据并切换对应来源；计划、否认、推测、对比与原文陈述分别标记，不拿发布时间代替发生日期，不由产品反推机构。

第一版使用本地规则，未识别的字段留空，不是通用NER、生成式摘要或事实真实性核验。无需新增模型权重或API密钥，复用现有Python环境。正文更新后旧结构标为STALE并隐藏；采集后自动提取，历史数据可从“管理后台 → 任务与日志 → 结构化提取”生成或重建。

GET /api/events支持organization/product/eventType筛选，原关键词搜索也覆盖新鲜结构字段。只处理每篇正文前12000个Unicode code points，每轮最多500篇，截断有提示；原文全文仍保留。

[规则与覆盖范围](collector/README-structure.md)。


## 安卓手机适配

首页在1100px及以下改为单列信息流，分类横向滑动，日期和来源筛选可展开收起并显示已选条件；详情、登录注册、我的订阅及管理员六页已适配窄屏与44px主要触控区域。长文和证据可断行，后台表格在各自容器内横滑，短视口弹窗内部滚动，返回首页待列表渲染后恢复阅读位置。桌面三列保留。

2026-12-07 复验：34 项前端回归和生产构建通过（`frontend/package.json` 已固化依赖版本），已接入 Ant Design SVG 图标与中英文筛选；浏览器已验 360/393/412 手机宽度、平板、桌面与横屏；安卓真机和真实软键盘仍待设备验收。

[前端适配说明](frontend/README.md)。

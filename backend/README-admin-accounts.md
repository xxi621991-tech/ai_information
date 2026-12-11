# 管理员账号、订阅、审计与概览

本轮只提供账号列表/搜索/分页与启停，角色只读；不开放提权、改密码或硬删除。接口只返回DTO，不返回密码散列、JWT或UserDetails内部字段。公开注册仍只能创建普通用户，管理员仍由受控启动环境配置。

## 认证与停用

- GET /api/auth/me：认证后返回id/email/role/enabled/createdAt。前端应以此服务器结果核对身份。
- User.enabled默认true，数据库列带boolean default true以兼容已有行。
- 停用用户后，已有JWT在下次受保护请求立即失效；密码登录返回401。启用后账号可以再次正常登录。
- PATCH用户状态时锁定管理员集合，重新读取操作者状态，并锁目标用户；拒绝停用自身，并始终保留至少一名启用管理员。并发管理员互停经过集成验证只允许一方成功。

## 用户管理

- GET /api/admin/users?email=&enabled=&page=0&size=20
- PATCH /api/admin/users/{id}，JSON {"enabled":false}或true。

统一分页为{items,total,page,size}，page从0开始，size为1–100；超过JPA可表示offset的页码返回400。邮箱为不区分大小写的包含查询，最多160字符。

## 真实事件订阅

- GET /api/subscriptions/event-ids：当前账号有效订阅的canonical事件ID数组，用于首页恢复订阅按钮。
- GET /api/subscriptions?page=0&size=20：当前账号有效订阅分页，条目含id/eventId/active/createdAt/updatedAt/event。event为事件摘要DTO。
- PUT /api/subscriptions/events/{eventId}：幂等订阅/恢复，返回条目；旧事件ID先解析至canonical。
- DELETE /api/subscriptions/events/{eventId}：幂等软取消，204；关系仍保留。所有用户归属都来自服务器Principal，客户端不能指定其他userId。

订阅当前仅表示关注一个事件，不发送邮件、短信或推送，也不表示关键词/来源规则或个性化推荐。

## 管理订阅

- GET /api/admin/subscriptions?email=&eventId=&active=&page=0&size=20：邮箱、事件、状态筛选；条目另含userId/userEmail/mergedIntoSubscriptionId。
- DELETE /api/admin/subscriptions/{id}：软取消，204。
- PATCH /api/admin/subscriptions/{id}，JSON {"active":true}或false：恢复或取消，返回当前有效关系；停用用户的订阅不能被管理员恢复。

合并事件在原聚类事务内迁移订阅。单用户多条关系折叠到canonical事件，保留最早createdAt且active取任一为true。重复旧关系不删除，而是inactive并带mergedIntoSubscriptionId作为历史；管理员操作这些历史ID时会解析至保留关系。所有订阅修改与事件合并共用一个数据库锁行，先锁后解析canonical，避免订阅插入落到已合并旧事件。

## 审计与概览

- GET /api/admin/audit-logs?action=&page=0&size=20：条目含id/actorUserId/actorEmail/action/targetType/targetId/detail/createdAt。
- GET /api/admin/overview：users/enabledUsers/disabledUsers/articles/events/subscriptions/sources/enabledSources。events只计有效事件，subscriptions只计有效未merged关系。

AdminAuditService提供事务内record接口，记录用户启停和管理员订阅取消/恢复；采集、来源与聚类操作由对应管理模块调用同一服务。说明只记录受控操作参数，不记录密码、JWT和文章正文。系统操作可无actorUserId并以system作为来源，真实JWT操作记录用户。

## 验证

AdminCoreIntegrationTest使用独立内存H2，覆盖DTO/权限/分页极值、停用登录与旧JWT、禁止自身停用、并发管理员互停、订阅owner隔离/幂等/软取消恢复、管理员筛选与审计、合并后的时间/历史关系、并发同事件订阅唯一性。首轮8/8通过；整体回归和文件库/浏览器验收由主Agent统一执行。

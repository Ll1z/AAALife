# 半亩

「轻量私密相册 & 短视频分享」Web 应用：图片/视频上传、在线预览与播放、原文件下载、三档可见范围（公开 / 仅好友 / 仅自己）、个人主页、**好友体系（主页加好友、申请/同意/拒绝/撤销、好友管理页、删除好友）**、**只读管理员后台（用户/全部素材含私密/好友关系/申请记录/预览下载）**、邮箱验证码注册与找回密码、JWT 双 Token 登录态。  
全栈：**Spring Boot 3.4 + MyBatis-Plus + MySQL 8 + JWT + 本地文件存储** ｜ **Vue 3 + Vite + TypeScript + Element Plus**。

[![GitHub](https://img.shields.io/badge/GitHub-Ll1z%2FAAALife-181717?logo=github)](https://github.com/Ll1z/AAALife) [![Gitee](https://img.shields.io/badge/Gitee-li--longzhou%2FAAALife-C71D23?logo=gitee)](https://gitee.com/li-longzhou/AAALife) [![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

**开源地址**：[GitHub → Ll1z/AAALife](https://github.com/Ll1z/AAALife) ｜ [Gitee → li-longzhou/AAALife](https://gitee.com/li-longzhou/AAALife) ｜ 许可证：[MIT](LICENSE)

```bash
git clone https://github.com/Ll1z/AAALife.git
# 国内可走 Gitee
git clone https://gitee.com/li-longzhou/AAALife.git
```

> **当前进度（2026-12-23）：第 1–4 期 + 4b 播放体验优化 + 4c 应用内后台上传已交付并上线到华为云 `http://124.71.236.56`（原生 Nginx + MySQL 8 + JDK17 + systemd；HTTP 临时验证，强烈建议尽快绑定域名启用 HTTPS）。第 4 期：媒体异步压缩/转码、SMTP 真实发信 + 注册欢迎邮件、管理员服务器资源/告警；4b：新视频默认 720p≈1.5Mbps 流畅版 + 1080p 下载、封面、`.mov`/HEVC、小视频不重编码（现有 id17/id18 不重处理）；4c：上传后可关闭弹窗/切页在后台继续，全局进度 Dock。**  
> 项目最终名 **半亩**（无副标；原 AAALife；Java 包名、DB 名与仓库 URL 沿用旧标识以保兼容）；线上部署/更名见 [`docs/17`](docs/17-线上部署与半亩更名.md)、资源策略/安全待办见 [`docs/18`](docs/18-资源策略与上线待办.md)、**第 4 期实现契约见 [`docs/19`](docs/19-第4期-媒体处理与资源监控.md)、测试报告见 [`docs/20`](docs/20-第4期-测试报告.md)、4b 播放体验优化见 [`docs/21`](docs/21-第4期b-播放体验优化（720p流畅版·封面·MOV）.md)、4c 后台上传见 [`docs/22`](docs/22-第4期c-应用内后台上传.md)**。  
> 分期：第 1 期 = 数据库全量设计 + 基础鉴权 + 上传预览播放下载 + 三档权限；第 2 期 = 好友体系；第 3 期 = 管理员后台 + 可迁移部署/备份/迁移层；**已上线（原生部署）**。

## 开源仓库说明

- 许可证：**MIT**（见 [`LICENSE`](LICENSE)）。
- 仓库只包含源码、文档、测试脚本/测试素材和精选截图；**不包含**本机私有配置与生成物：`.env`、`deploy/.env.production`、`deploy/data/`、`deploy/backups/`、`backend/.mvn/maven.config`、`frontend/.npmrc`、`backend/logs/`、`backend/uploads/`、`frontend/node_modules/`、`frontend/dist/`、`test-results/`，以及任何真实管理员/数据库口令、JWT 密钥或测试账号密码。克隆后按 [`docs/06-启动部署文档.md`](docs/06-启动部署文档.md) 复制 `.env.example` 为 `.env` 并填写自己的值；生产部署按 [`docs/14-部署与迁移.md`](docs/14-部署与迁移.md) 复制 `deploy/.env.production.example` 为 `deploy/.env.production`。Maven/npm 使用默认缓存即可（本机开发可用 `-Dmaven.repo.local` / `npm_config_cache` 指向空间充足的分区）。
- 文档中出现的 `F:` 盘路径、`127.0.0.1:3307` 隔离 MySQL 等，均为本次开发机器的实测环境示例；换机请按实际环境调整。
- 已交付范围：第 1 期（基础鉴权 + 上传预览播放下载 + 三档权限）、第 2 期（好友体系）、第 3 期（只读管理员后台 + 可迁移部署/备份/迁移层）。安全审查报告见 [`docs/09`](docs/09-独立安全审查报告-第1期.md)、[`docs/12`](docs/12-独立安全审查报告-第2期.md)、[`docs/16`](docs/16-独立安全审查报告-第3期.md)；测试报告见 [`docs/07`](docs/07-测试报告-第1期.md)、[`docs/11`](docs/11-第2期-测试报告.md)、[`docs/15`](docs/15-第3期-测试报告.md)。

## 交付文档（按约定顺序）

| # | 文档 | 内容 |
|---|---|---|
| 1 | [`docs/01-数据库设计.md`](docs/01-数据库设计.md) | 6 张表（需求 4 张 + Refresh Token / 邮箱验证码 2 张）、字段/注释/索引/约束、安全整改说明；可执行脚本 [`sql/01_schema.sql`](sql/01_schema.sql)、重置 [`sql/00_drop_all.sql`](sql/00_drop_all.sql)、旧库迁移 [`sql/02_security_hardening_migration.sql`](sql/02_security_hardening_migration.sql) |
| 2 | [`docs/02-接口文档-第1期.md`](docs/02-接口文档-第1期.md) | 第 1 期 RESTful 接口（方法/路径/入参/返回/错误码 + 每个接口的权限校验逻辑）与三档访问矩阵 |
| 3 | [`docs/03-后端核心代码说明-第1期.md`](docs/03-后端核心代码说明-第1期.md) | 分层与请求链、核心类索引、Controller / Service / JWT 过滤器 / 鉴权拦截器 / 权限工具类关键代码；实际代码在 [`backend/`](backend/)（另见 [`backend/README.md`](backend/README.md)） |
| 4 | [`docs/04-前端页面结构-第1期.md`](docs/04-前端页面结构-第1期.md) | 路由、页面/组件结构、状态与数据流、响应式与可访问性；实际代码在 [`frontend/`](frontend/)（另见 [`frontend/README.md`](frontend/README.md)） |
| 5 | [`docs/05-页面交互逻辑说明-第1期.md`](docs/05-页面交互逻辑说明-第1期.md) | 各页面操作流程、401 单飞刷新、上传/编辑/删除/预览/下载/游客与好友视角、权限边界注释 |
| 6 | [`docs/06-启动部署文档.md`](docs/06-启动部署文档.md) | 环境要求、数据库初始化、超级管理员初始化、本地启动、测试流程、Nginx/HTTPS 生产部署参考、排障 |
| 7 | [`docs/07-测试报告-第1期.md`](docs/07-测试报告-第1期.md) | 验收结果、覆盖矩阵、安全整改回归、已知限制、复现命令 |
| 8 | [`docs/08-前端E2E验收报告-第1期.md`](docs/08-前端E2E验收报告-第1期.md) | 前端开发阶段 9 组 Playwright E2E 报告与 61 张截图索引（归档） |
| 9 | [`docs/09-独立安全审查报告-第1期.md`](docs/09-独立安全审查报告-第1期.md) | 独立安全审查全文（HIGH/MEDIUM 已修复 + LOW 记录） |
| 10 | [`docs/10-第2期-好友体系.md`](docs/10-第2期-好友体系.md) | 第 2 期好友体系：状态机/数据库复用、8 个接口与错误码、后端/前端结构、交互、验收约定 |
| 11 | [`docs/11-第2期-测试报告.md`](docs/11-第2期-测试报告.md) | 第 2 期验收结果、覆盖矩阵、第 1 期回归、安全审查结论、已知限制、复现命令 |
| 12 | [`docs/12-独立安全审查报告-第2期.md`](docs/12-独立安全审查报告-第2期.md) | 第 2 期独立安全/权限审查全文（无 Critical/High/Medium；3 LOW 已知限制 + 1 LOW 已修复） |
| 13 | [`docs/13-第3期-管理员后台.md`](docs/13-第3期-管理员后台.md) | 第 3 期管理员后台契约：独立 Cookie/登录/限流、9 个只读数据接口、错误码、`/admin/**` 页面与验收要求 |
| 14 | [`docs/14-部署与迁移.md`](docs/14-部署与迁移.md) | 可迁移部署 runbook：Docker Compose + Caddy + MySQL、数据目录、首次部署、HTTPS、日常备份、整站迁移导出/新机恢复/回滚/恢复演练/排障 |
| 15 | [`docs/15-第3期-测试报告.md`](docs/15-第3期-测试报告.md) | 第 3 期验收结果（管理员 208/59、后端 396、回归、HIGH 修复、部署静态验证）、已知限制、复现命令 |
| 16 | [`docs/16-独立安全审查报告-第3期.md`](docs/16-独立安全审查报告-第3期.md) | 第 3 期独立安全/部署审查全文（HIGH-01 修复关闭；残余 LOW/INFO 清单） |
| 17 | [`docs/17-线上部署与半亩更名.md`](docs/17-线上部署与半亩更名.md) | 更名半亩、华为云原生上线记录、管理员登录、磁盘/流量策略、COS 评估、Docker vs 原生、原生备份/迁移工具与验证边界 |
| 18 | [`docs/18-资源策略与上线待办.md`](docs/18-资源策略与上线待办.md) | 命名/月度流量/COS 暂缓等决策；压缩与缩略图讨论；SMTP 授权码步骤；自动备份状态；安全待办清单 |
| 19 | [`docs/19-第4期-媒体处理与资源监控.md`](docs/19-第4期-媒体处理与资源监控.md) | 第 4 期契约：媒体处理状态/数据库/worker、图片 1920/视频 1GiB+1080p/30fps/CRF25/H.264/AAC128、欢迎邮件、`/api/admin/system` 资源监控、存储/流量告警、配置 |
| 20 | [`docs/20-第4期-测试报告.md`](docs/20-第4期-测试报告.md) | 第 4 期生产实测：QQ SMTP/IMAP 验证码+欢迎邮件、图片压缩、视频转码/失败/处理中、系统资源/告警、旧回归、已知限制 |
| 21 | [`docs/21-第4期b-播放体验优化（720p流畅版·封面·MOV）.md`](docs/21-第4期b-播放体验优化（720p流畅版·封面·MOV）.md) | 4b：2Mbps 下的 720p≈1.5Mbps 流畅版 + 1080p 下载、封面、视频卡不预载/不悬停、MOV/HEVC、小视频 remux/复用、生产实测与旧视频未重处理说明 |
| 22 | [`docs/22-第4期c-应用内后台上传.md`](docs/22-第4期c-应用内后台上传.md) | 4c：上传开始后关闭/最小化弹窗、切页继续；全局后台上传 Dock（上传中/处理中/完成/失败重试）、重开不重置、主页自动刷新、beforeunload、处理状态轮询、生产实测与限制 |
| — | [`docs/screenshots/`](docs/screenshots/) | 71 张界面截图（第 1–3 期 + 第 4 期 6 张 + 4b 6 张 + 4c 后台 Dock/重开/自动刷新/移动端/失败 mock 6 张；部分历史截图保留旧品牌） |

## 线上访问（当前）

- **线上地址**：**http://124.71.236.56/**（华为云 · Ubuntu 24.04，2 核 2G / 40GB；HTTP 80 临时，域名暂缓、等名称定后申请；见 docs/17 §9）。
- **管理员后台**：**http://124.71.236.56/admin/login**，用户名 `admin`；密码只保存在服务器 `/opt/banmu/.env` 的 `ADMIN_PASSWORD`（root 可读，不写入仓库/文档）；首次登录后请按 [`docs/17 §5`](docs/17-线上部署与半亩更名.md#5-管理员登录与改密) 改密。
- **部署方式**：**原生部署**（Nginx 1.24 + MySQL 8.0.46 + OpenJDK 17 + systemd；`/opt/banmu`）——本次未用 Docker（2G 内存/40GB 盘的权衡见 docs/17 §4）；Docker Compose/Caddy 方案保留为长期备用。
- **生产上限与播放（第 4 期 + 4b）**：图片 20MiB（长边 1920 压缩；新图另生成 640 封面）/ **视频 1GiB**（1080p 主文件上限、30fps、CRF25、H.264/AAC128、不限时长、异步处理中）/ 单批 20；**新视频默认 720p≈1.5Mbps 流畅播放版 + 1080p 主文件供下载；视频卡只加载封面、不预载/不悬停播放；支持 `.mov`（含 HEVC 10bit）**；合规 H.264/AAC≤1080p≤30fps 源仅 remux 不重编码；≤720p 且≤1.5Mbps 时播放版复用 main。EIP 仍 **2Mbps**（未升级）；**现有 id17/id18 未重处理**（无播放版/封面、占位显示、点开仍走 main）。Nginx body 1100m；`/uploads` 不暴露；CSP/安全头/缓存/gzip；**SMTP 已启用**。**4c：上传开始后可关闭弹窗、切页后台继续；右下/移动端底部 Dock 显示进度/处理中/完成/失败重试；不刷新/不关标签页有效（刷新会先 beforeunload 提示，无断点续传）**。详见 docs/19–22。
- **原生运维**：`sudo banmu-ops status|backup|export-migration|verify|restore`（[deploy/native/README.md](deploy/native/README.md)）；**每日 03:30 自动备份**（`banmu-backup.timer`，7 份/14 天）；**每分钟流量计量**（`banmu-traffic.timer` → `/opt/banmu/state/traffic.json`）；线上冒烟 23/23 + 第 4 期生产实测（docs/20）；完整生产恢复演练未做。记录：[docs/17](docs/17-线上部署与半亩更名.md)、[docs/18](docs/18-资源策略与上线待办.md)、[docs/19](docs/19-第4期-媒体处理与资源监控.md)、[docs/20](docs/20-第4期-测试报告.md)。

## 快速启动（本机当前环境）

本机已就绪：MySQL 隔离 dev 实例（127.0.0.1:3307，`scripts/dev-mysql.ps1`）、后端 8080、Vite dev 5173。  
直接打开 **http://localhost:5173** 即可；邮箱验证码在 `SMTP_ENABLED=false` 时打印在后端日志（不会真发邮件）：

```powershell
Select-String -Path backend\logs\aaalife-backend.log -Pattern '\[AAALIFE_EMAIL_CODE\]' -Encoding UTF8 | Select-Object -Last 3
# 或直接看最新验证码：
powershell -ExecutionPolicy Bypass -File scripts\latest-email-code.ps1 -Email 你的邮箱 -Purpose REGISTER
```

### 第一次使用：注册 / 登录 / 验证码

> 本地开发默认 `SMTP_ENABLED=false`：点「获取验证码」**不会真的发邮件**，验证码只写进后端日志；这是正常现象，不是发送失败。

1. 打开 **http://localhost:5173** → 点「注册」Tab（或直接打开 `/login?tab=register`）。
2. 填写：用户名（3–20 位字母/数字/下划线，保留大小写；`admin`/`me`/`root` 等保留词不可用）、昵称、邮箱、密码、确认密码。
3. 点一次「获取验证码」，然后运行下面命令查看你邮箱的最新验证码（也可直接看日志里的 `[AAALIFE_EMAIL_CODE]` 行）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\latest-email-code.ps1 -Email 你的邮箱 -Purpose REGISTER
```

4. 把 6 位验证码填入 → 「注册并进入半亩」→ 成功自动登录并进入 `/u/{用户名}`。
5. **登录**：打开 `/login` 的「登录」Tab，输入 **用户名 + 密码**（不是邮箱）→「进入我的半亩」。用户名大小写不敏感；管理员账号不走普通登录（40310），请走独立入口 `/admin/login`；普通用户请用刚注册的账号。
6. 验证码规则：60 秒内不能重复发；每次重新发送都会让旧码作废；10 分钟内有效；连续错 5 次作废。收不到邮件或提示频繁时，等倒计时结束再点一次，再查看最新日志。
7. 想真实收邮件：在 `.env` 配 `SMTP_ENABLED=true` 和 `MAIL_*`（QQ 邮箱示例：`MAIL_HOST=smtp.qq.com`、`MAIL_PORT=465`、`MAIL_USERNAME=你的QQ邮箱`、`MAIL_PASSWORD=QQ邮箱SMTP授权码`、`MAIL_FROM=同邮箱`、`MAIL_SSL=true`），然后 `backend\scripts\stop.ps1` → `start.ps1` 重启后端。授权码不是 QQ 登录密码，需在 QQ 邮箱「设置 → 账户」开启 SMTP 服务生成。
8. **好友功能（第 2 期）**：登录后顶部「好友」/ 用户菜单「好友管理」→ `/friends`；加好友只能在对方主页（`/u/用户名`）点「加好友」发送申请（没有搜索）；对方在「好友申请」同意后互为好友、互见「仅好友」素材；删除好友后立即收回。

从零启动：

```powershell
# 1) MySQL（本机隔离实例 3307；或用你自己的 MySQL 并按 docs/06 改 .env）
powershell -ExecutionPolicy Bypass -File scripts\dev-mysql.ps1 -Action status
powershell -ExecutionPolicy Bypass -File scripts\dev-mysql.ps1 -Action start

# 2) 后端（首次会构建；运行中重新 build 前先 stop）
cd backend
powershell -ExecutionPolicy Bypass -File scripts\build.ps1
powershell -ExecutionPolicy Bypass -File scripts\start.ps1
powershell -ExecutionPolicy Bypass -File scripts\status.ps1

# 3) 前端
cd ..\frontend
$env:npm_config_cache = 'F:/AAALife-dev/npm-cache'
npm install
npm run dev        # http://localhost:5173，/api 代理到 127.0.0.1:8080
```

- 全部配置见根目录 [`.env`](.env)（本地、不提交）与 [`.env.example`](.env.example)；管理员由启动时的 `ADMIN_*` 环境变量首次创建（本地 `.env` 里是随机占位口令，正式使用前请换成你的账号密码）。
- **管理员后台**：本地访问 `http://localhost:5173/admin/login`（用户前台不提供任何入口链接）；使用 `.env` 的 `ADMIN_USERNAME`/`ADMIN_PASSWORD` 登录。管理员与普通用户是**独立 Cookie/Token 会话**；后台全部只读（不改/不删用户、素材、好友），可看全部用户、全部素材（含 PRIVATE）、好友关系、好友申请与预览/下载。
- **本次线上实际部署（原生）**：`http://124.71.236.56`，目录 `/opt/banmu`（systemd `banmu` + Nginx + MySQL 8 + JDK17）；原生备份/迁移工具 `deploy/native/banmu_ops.py`；完整的线上记录、管理员登录、资源策略、COS 评估与安全提醒见 [`docs/17-线上部署与半亩更名.md`](docs/17-线上部署与半亩更名.md)。
- **Docker 部署 / 迁移（备用/长远方案）**：完整方案见 [`docs/14-部署与迁移.md`](docs/14-部署与迁移.md)（`deploy/`：Docker Compose + Caddy 2 + MySQL 8；`only web` 暴露 80/443；数据在 `deploy/data/*`；`backup.sh` / `export-migration.sh` / `import-migration.sh` / `verify.sh`）。**本机无 Docker，Compose 未在开发机实跑**；首次在 Linux 云服务器上线须按 runbook 完成实机验收 + 恢复演练。
- 数据库初始化（新库）：执行 `sql/01_schema.sql`；旧库升级：`sql/02_security_hardening_migration.sql`；详细步骤、Nginx 参考、生产安全项见 [`docs/06-启动部署文档.md`](docs/06-启动部署文档.md)。
- 本机 C 盘空间很小：Maven repo、npm cache、上传目录、multipart 临时目录均指向 F 盘（`.mvn/maven.config` / `.npmrc` / `.env`）。

## 验收结果（第 1 期 + 第 2 期 + 第 3 期摘要）

| 测试 | 结果 |
|---|---|
| **第 3 期 · 管理员 API 验收**（`scripts/admin_smoke_test.py`） | **208 / 208 通过** |
| **第 3 期 · 管理员浏览器 E2E**（`scripts/e2e_admin_phase3.py`，Playwright） | **59 / 59 通过**，18 张现场截图，0 未捕获 JS 异常 |
| **第 3 期 · 后端管理员端到端自测**（`backend/scripts/admin-smoke.mjs`） | **396 / 396 通过**；限流专项 37/37、配置化限流 10/10 |
| **第 3 期 · 独立安全审查** | **HIGH-01 已修复并独立复核关闭**；无 Medium/Critical；残余 LOW/INFO 见 docs/16 |
| **第 3 期 · 部署/迁移层静态验证** | `validate_deploy` **261/0**、`selftest` **93/0**、独立部署工具 **30/30**、`bash -n` 11 脚本通过；**本机无 Docker，未实机运行** |
| **线上 · 生产冒烟（部署后真实浏览器 + 上传）** | **23 / 23 通过**（品牌、管理员登录/四页、注册、上传、stream/download sha256、20MiB 超限拒绝、管理员预览、安全头、无 JS/CSP 错误）；原生 `backup`/`export-migration`/`verify` + 沙箱恢复通过；**完整生产恢复演练未做** |
| **线上 · 第二轮（去掉副标 + 自动备份）** | 前端重建并上线：标题/品牌为 **半亩**、页面与 dist 无「拾光集」、0 未捕获 JS 错误；`banmu-backup.timer` 已启用并手动触发成功（03:30 每日，7 份/14 天）；去掉副标后的本地回归：E2E 89/89、45/45、管理员 59/59；详情见 docs/18 |
| **第 4 期 · 生产实测（SMTP/媒体/系统）** | **70 / 71**（唯一失败=测试脚本自身的 guest session 被注册 cookie 污染；独立无邮件复核 **17/17**）；浏览器 E2E **25/25**；JUnit **62/62**；phase4-smoke **72/72**；旧后端 477/94/268/396、旧 lead API 293/231/39/208 全过；详见 docs/20 |
| **4b · 流畅播放/封面/MOV** | 生产 API **87/87**、生产 UI E2E **37/37**；JUnit **104/104**；phase4b-smoke **72/72**；旧后端 477/94/268/396、旧 lead API 293/231/39/208、旧前端 E2E 89/45/59；新视频 720p 实测 **1.385–1.426Mbps**；旧 id17/id18 哈希/时间未变；详见 docs/21 |
| **4c · 应用内后台上传** | 后台上传专项 mock **74/74**；生产 E2E **17/17**（真实 57.5MB 视频：开始→后台运行→切 `/friends` 上传继续→回主页 READY；停留主页第二次上传自动刷新；Dock processing→done）；旧 E2E 89/45/59、4b mock 92/43/45；后端无改动；详见 docs/22 |
| **第 2 期 · 独立好友 API 验收**（`scripts/friend_smoke_test.py`） | **231 / 231 通过** |
| **第 2 期 · 独立好友浏览器 E2E**（`scripts/e2e_friends_phase2.py`，Playwright） | **45 / 45 通过**，无未捕获 JS 异常，19 张现场截图 |
| **第 2 期 · 后端好友端到端自测**（`backend/scripts/friend-smoke.mjs`） | **268 / 268 通过**（并发/IDOR/权限/边界） |
| **第 2 期 · 独立安全/权限审查** | 无 Critical / High / Medium；3 LOW 已知限制 + 1 LOW 已修复（L2-04） |
| 第 1 期 · 独立 API 验收（`scripts/api_smoke_test.py`） | **293 / 293 通过** |
| 第 1 期 · 独立浏览器 E2E（`scripts/e2e_browser_phase1.py`，Playwright） | **89 / 89 通过**，无未捕获 JS 异常，24 张现场截图 |
| 第 1 期 · 独立安全整改回归（`scripts/security_regression_test.py`） | **39 / 39 通过** |
| 第 1 期 · 后端自测（整改后 `smoke-test.mjs` 等） | 477 + 94 + 16 + 29 + 7 全部通过 |
| 第 1 期 · 独立安全审查 | 1 HIGH + 2 MEDIUM 已修复并回归；7 LOW 记录为已知限制 |

第 1 期的三档权限矩阵、上传/预览/视频播放、下载、筛选排序、编辑/删除、退出/改密/重置、响应式、404 等证据见 [`docs/07-测试报告-第1期.md`](docs/07-测试报告-第1期.md)；第 2 期好友申请/好友列表/主页加好友/FRIENDS 实时权限/删除/409 冲突/守卫回跳/移动端等证据见 [`docs/11-第2期-测试报告.md`](docs/11-第2期-测试报告.md)；第 3 期管理员登录/限流/只读数据/预览下载/守卫与部署静态验证见 [`docs/15-第3期-测试报告.md`](docs/15-第3期-测试报告.md) 与 [`docs/screenshots/`](docs/screenshots/)。

## 已实现范围（第 1 期 + 第 2 期 + 第 3 期）

### 第 1 期

- **账号与鉴权**：用户名支持大小写字母（**保留注册时的大小写**；登录/查重/主页路径匹配不区分大小写，`Alice` 与 `alice` 视为同一用户名）；邮箱验证码注册（必填邮箱、注册也验证）、登录、退出、修改密码、邮箱验证码重置密码；JWT Access 30 分钟 + Refresh 7 天（HttpOnly Cookie、轮换、退出/改密/重置撤销）；`token_version` 让旧 Access 立即失效；登录态持久化与 401 自动刷新；个人资料（昵称/简介/头像）。
- **多媒体资源**：图片 `jpg/jpeg/png/gif/webp` ≤50MiB；视频 `mp4/webm`（默认 2GiB，可配）；批量选择最多 20 个、逐条选可见范围、并发 2；在线图片预览、视频网页播放（Range 206）、下载原文件；按类型筛选、上传时间排序、分页；标题/描述/可见范围编辑；删除（二次确认）。
- **三档权限**：`PUBLIC` / `FRIENDS` / `PRIVATE` 绑定单条素材；`MediaPermissionService` 统一判定列表/详情/stream/download/PATCH/DELETE；游客 401 / 登录越权 403 / 非本人管理 40302；下载与预览均鉴权、不暴露静态直链；`FRIENDS` 读 `friend_relation`，解除好友立即失效。
- **管理员（仅基础）**：环境变量初始化唯一管理员（`admin_slot` DB 唯一约束）；管理员不能从普通登录入口进入（40310）；普通用户不可提权；管理员只读旁路在第 3 期后台审计接口中启用。
- **安全**：扩展名 + 声明 MIME + 文件头魔数校验；50MiB+1→413；空文件/字段校验；参数化 SQL；Vue 无 `v-html`；邮箱 `utf8mb4_bin` 精确匹配 + 重置码绑定库中邮箱；匿名 multipart 鉴权前不落盘（延迟解析 + 硬上限）；HttpOnly Cookie；访问级安全响应头在 Nginx 参考中给出。

### 第 2 期 · 好友体系（已交付）

- **好友申请**：在对方主页点「加好友」发送申请；支持发送、撤销（仅发送方）、同意/拒绝（仅接收方）；`/friends` 的「好友申请」Tab 同时展示收到的申请与我发出的申请（仅 PENDING、时间倒序）；状态机与错误码见 [`docs/10-第2期-好友体系.md`](docs/10-第2期-好友体系.md)。
- **好友列表与删除**：`/friends`「我的好友」展示头像、昵称、@username、简介、成为好友时间；可查看主页、删除好友（二次确认，明确提示将失去“仅好友可见”素材）；双方均可删除，双向关系原子清除。
- **关系状态与主页操作**：登录后查看非本人主页，按关系显示「加好友」/「已发送好友申请 + 撤销申请」/「同意申请 + 拒绝申请」/「已是好友 + 删除好友」；动作后以服务端重新拉取 profile + status + 素材列表为准。
- **FRIENDS 实时联动**：同意后双方立即可见对方 FRIENDS 素材；删除好友后立即不可见（列表/详情/stream/download 全部由 `MediaPermissionService` 实时读 `friend_relation`，无缓存）；PRIVATE 始终仅本人可见。
- **入口与移动端**：登录用户顶部「好友」导航 + 用户菜单「好友管理」；`/friends` 需登录（游客 → `/login?redirect=...`，登录后安全回跳），覆盖空态/加载/错误重试/409 冲突刷新；390/360 手机与 820 平板布局均已验证。
- **并发/一致性**：发送申请按 userId 升序锁双方用户行 + `pending_slot` 唯一索引兜底；accept/reject/cancel 申请行 `FOR UPDATE` + 条件更新；accept 同事务 `INSERT IGNORE` 双向两行；删除好友单条 SQL 原子删两行。

### 第 3 期 · 管理员后台 + 可迁移部署层（已交付）

- **独立管理员认证**：`/admin/login` → `POST /api/admin/auth/login`；独立 `admin_access_token`（Path=/api/admin）/`admin_refresh_token`（Path=/api/admin/auth）HttpOnly Cookie，与普通用户 Cookie 完全隔离；普通登录仍拒绝管理员（40310）。支持 refresh 轮换、logout 撤销全部 admin refresh + 递增 token_version。
- **额外防护**：管理员密码错误/非管理员/不存在统一 40120；**两层内存限流**——解析后账号 + 可信 IP 5 次/15min、账号级跨 IP 20 次/15min → 42920（`retryAfterSeconds`/`Retry-After`）；仅 loopback/private remote 采信 XFF 且 Caddy 覆盖 XFF；`no-store`、noindex、用户前台无后台入口；HIGH-01（Unicode 等价用户名/XFF 绕过）修复并独立复核关闭。
- **只读管理台 `/admin/**`**（独立深墨/暖金 AdminLayout + admin store）：`/admin` 数据总览（用户/素材/字节/可见性/好友/申请 + 最近上传）、`/admin/users`（搜索/分页/素材数/好友数/查看素材）、`/admin/media`（全部用户全部可见性含 PRIVATE、上传记录、筛选/搜索/排序/分页、图片/视频预览、下载原文件）、`/admin/friends`（每对去重的好友关系 + 4 状态好友申请记录）；**无改/删/上传操作**；游客/普通用户访问被守卫送 `/admin/login`，后端仍强制 40100/40300；390/360 移动端适配。
- **部署可迁移（Docker Compose + Caddy 2 + MySQL 8）**：`deploy/` 三容器（db/backend/web），仅 web 发布 80/443；Caddy 自动 HTTPS、安全头/CSP/HSTS、SPA fallback、`/uploads/*` 404、`/api` 反代；backend 非 root UID 10001；数据在 `deploy/data/{mysql,uploads,multipart-tmp,logs,caddy}`；镜像从仓库根构建，不依赖本机 F 盘路径/缓存。
- **线上原生部署与更名（2026-12-22）**：品牌 AAALife → **半亩**（最终名，去掉「拾光集」副标）；华为云 Ubuntu 24.04 上线（Nginx + MySQL 8 + OpenJDK 17 + systemd，2GB swap，`/opt/banmu`）；生产上限图 20MiB/视频 100MiB；原生备份/迁移/校验/恢复工具 `deploy/native/banmu_ops.py`（`banmu-ops`），已实测备份、迁移、verify、沙箱恢复；每日 03:30 自动备份已装（同盘，仍需异地）；HTTP 临时、SMTP 关闭、root 密码/8888 风险与压缩/COS/SMTP 方案见 docs/17、docs/18。
- **备份 / 整站迁移 / 新机恢复（Docker 备用方案）**：`backup.sh`（mysqldump 一致快照 + uploads + manifest + sha256，支持 `--with-config`、保留策略、可选 rclone 异地）；`export-migration.sh` 追加 `source.tar.gz`（git archive/源码）构成整站迁移包（默认要求停写、600 + `.sha256`）；`import-migration.sh` 校验/安全解包/默认拒绝覆盖（`--force` 自动 pre-restore 备份）/db 导入/uploads 还原/manifest 行数校验/启动/verify；`restore.sh` 回滚；`verify.sh`、`status.sh`、`logs.sh`、`down.sh`、`up.sh`；`validate_deploy.py` / `selftest.sh` 静态与函数级自检；docs/14 含首次部署、HTTPS、管理员改密、迁移导出/新机恢复/回滚/恢复演练/故障排查与未实测边界。

## 范围边界（按确认不做 / 后续期）

- **第 2 期（已交付）**：好友申请/撤销/同意/拒绝、好友列表、好友申请列表、删除好友、`/friends` 好友管理页、主页「加好友」与四态操作；见上。不包含好友搜索/分组/备注/私信/拉黑/通知/申请历史分页。
- **第 3 期（已交付）**：管理员后台（独立认证/限流、总览、用户、全部素材含 PRIVATE 与上传记录、好友关系、好友申请、预览/下载，仅只读）+ 生产 Docker Compose/Caddy/MySQL 部署与备份/整站迁移/新机恢复；见上。**Docker 部署层未在本机 Docker 实跑**，首次 Linux 上线须按 docs/14 实机验收与恢复演练。
- **第 3 期上线（2026-12-22，已实际部署）**：华为云 2C2G/40GB **原生部署**（不是 Docker）已上线 `http://124.71.236.56`；生产冒烟 23/23、原生备份/迁移校验+沙箱恢复通过；HTTP 临时、SMTP 未启用、完整生产恢复演练未做；见 docs/17。更名「半亩」已完成用户可见界面/文档；仓库名/包名暂沿用 AAALife。
- **不做（第 3 期范围外）**：管理员写操作（改/删用户、素材、好友）、管理员改密 UI/多管理员/审计操作表、高可用/多副本、自动异地备份/监控告警/CI-CD、对象存储直传、MySQL PITR/主从、DNS-01、CDN/WAF；用户侧直播/推流、评论、点赞、收藏、私信、好友搜索/分组/备注/拉黑/通知、付费会员、视频转码、移动 App。
- **第 4 期（已交付上线）**：媒体异步压缩/转码（图片 1920 只存压缩版；视频 1GiB/1080p/30fps/CRF25/H.264/AAC128/不限时长；PENDING/PROCESSING/READY/FAILED；owner/guest/admin 访问规则）；QQ SMTP 真实验证码 + 注册欢迎邮件；管理员 `/admin/system` 服务器资源（1 台/主机/CPU/内存/磁盘/月度流量/阈值）与存储/流量告警（页面告警条 + 邮件告警代码/冷却）；`banmu-traffic.timer` 流量计量。详见 docs/19–20。
- **4b（2026-12-23 已交付上线）**：新视频默认 **720p≈1.5Mbps 流畅播放版 + 1080p 主文件供下载**；**视频/图片封面**（640 JPEG）；**视频卡不自动加载、不悬停播放**（点击预览才请求 stream）；**`.mov`/HEVC 10bit** 支持；合规小视频 **remux 不重编码**、≤720p 且≤1.5Mbps **复用 main**；4K60→1080p30 main + 720p 播放版。**现有 id17/id18 按用户决定不重处理**。详见 docs/21。
- **4c（2026-12-23 已交付上线）**：**应用内后台上传**——开始上传后可关闭/最小化弹窗（「后台运行」/X/Esc/关闭），上传继续；切换任意普通用户页面不中断；全局 **UploadDock**（上传中进度/可收起小 pill、处理中、完成、失败重试、查看/完成/关闭）；重开弹窗不重置；**停留在本人主页时上传完成自动刷新列表**；上传中 `beforeunload` 提示；上传成功后轮询处理状态，Dock 自动 processing→done。**仅 SPA 内后台：不刷新/不关标签页有效；刷新/关页会中断（无分片续传）**；无硬取消/暂停；iOS 未测。详见 docs/22。
- **线上待办（第 5 期候选，详见 docs/22 §3 / docs/21 §3 / docs/20 §5）**：域名 + HTTPS（优先）；每周离机备份/COS/OBS；EIP 仍 2Mbps（若要 1080p 直接流畅需升 5–10Mbps）；现有旧视频不重处理（如要流畅可另行补 720p）；真实 1GiB/长视频压测与转码进度；iOS 选择器“本地准备”体验（用户暂缓）；**后台上传的刷新/关页续传（分片+断点续传）与暂停/取消**；HDR/HLG 色调映射；真实告警邮件演练；管理员改密 UI/审计；root 改密/SSH 密钥/限制 8888 等安全待办。自动备份、流量计量、封面、后台 Dock 已装。
- **已知限制（第 1 期）**：无 IP 级限流/登录锁定；文件魔数校验为浅层；未内置 CSP（部署层补）；真实 SMTP 成功投递未测；2GiB 真实大视频未测；MP4 播放取决于编码；详见 `docs/07 §8` 与 `docs/09`。
- **已知限制（第 2 期好友安全审查）**：L2-01 logout 仅在携带当前有效 Refresh 时递增 `token_version`（M-02 残边）；L2-02 CSRF 依赖 `SameSite=Lax` + CORS 白名单；L2-03 `INSERT IGNORE` 吞错、申请 id 存在性 oracle、好友申请无冷却/限流；L2-04 已修复。
- **已知限制（第 3 期安全审查，详见 docs/16 §四）**：账号级 20 次限流可被 4+ IP 用于 15 分钟 admin 登录 DoS（权衡）；登录输入无长度上限/无限流 map 硬上限清空/无 per-IP 总量、XFF 信任边界依赖 compose/Caddy 拓扑、迁移包非签名、Cookie-only admin 访问 40100 文档说明；均 Low/Info 不阻断。Docker 运行时/真实证书/恢复全链路/监控/HA 等未验证（docs/14 §1.3、§18）。详见 [`docs/12-独立安全审查报告-第2期.md`](docs/12-独立安全审查报告-第2期.md) 与 [`docs/11-第2期-测试报告.md`](docs/11-第2期-测试报告.md) §4。

## 目录速览

```text
半亩/
├─ docs/                  # 01…22 文档 + screenshots/（71 张）
├─ deploy/                # 可迁移部署层：Compose+Caddy+MySQL + native/（备份/迁移/自动备份/流量计量 timer、docs/17–20）
├─ sql/                   # 00_drop_all / 01_schema / 02_security_hardening_migration
├─ backend/               # Spring Boot 后端（README、scripts、src）
├─ frontend/              # Vue 3 前端（README、src、dist）
├─ scripts/               # api_smoke_test.py / e2e_browser_phase1.py / friend_smoke_test.py / e2e_friends_phase2.py / admin_smoke_test.py / e2e_admin_phase3.py / security_regression_test.py / dev-mysql.ps1
├─ test-assets/           # 测试图片/视频/非法文件
├─ test-results/          # 验收报告与截图（gitignored）
├─ .env / .env.example / .gitignore
└─ README.md
```

## 下一步

**已上线**：http://124.71.236.56/ （原生部署；管理员 `/admin/login`；密码在服务器 `/opt/banmu/.env`）。最终名 **半亩**（无副标）。**第 4 期 + 4b + 4c 已交付**：SMTP 验证码+欢迎邮件、图片 1920/视频 1GiB 压缩转码与处理中状态、管理员服务器资源/告警；**新视频 720p≈1.5Mbps 流畅播放版 + 1080p 下载、封面、视频卡不预载/不悬停、MOV/HEVC、小视频不重编码**；**后台上传（关弹窗/切页继续、全局 Dock）**；记录见 [`docs/19`](docs/19-第4期-媒体处理与资源监控.md)、[`docs/20`](docs/20-第4期-测试报告.md)、[`docs/21`](docs/21-第4期b-播放体验优化（720p流畅版·封面·MOV）.md)、[`docs/22`](docs/22-第4期c-应用内后台上传.md)。**现有 id17/id18 未重处理**（无 720p/封面，点开仍走 main）；用户 10:36 新上传的 id39 已带 720p/封面。

**待办 / 待你确认**：域名 + HTTPS（优先）；每周离机备份（仍待办；COS/OBS 暂缓）；EIP 仍 2Mbps（如需 1080p 直接流畅建议升 5–10Mbps）；旧视频是否以后补 720p；真实 1GiB/长视频压测与转码进度；iOS 选择器体验（暂缓）；后台上传的刷新/关页续传（分片/断点续传）与暂停/取消；HDR 色调映射；真实告警邮件演练；安全待办（root 改密/SSH 密钥/限制 8888/管理员改密）；仓库名是否改 `banmu`。另：此前测试发送了多条 QQ 验证码/欢迎邮件（已停止；测试账号已清）。

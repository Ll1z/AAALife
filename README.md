# AAALife · 拾光集

「轻量私密相册 & 短视频分享」Web 应用：图片/视频上传、在线预览与播放、原文件下载、三档可见范围（公开 / 仅好友 / 仅自己）、个人主页、邮箱验证码注册与找回密码、JWT 双 Token 登录态。  
全栈：**Spring Boot 3.4 + MyBatis-Plus + MySQL 8 + JWT + 本地文件存储** ｜ **Vue 3 + Vite + TypeScript + Element Plus**。

[![GitHub](https://img.shields.io/badge/GitHub-Ll1z%2FAAALife-181717?logo=github)](https://github.com/Ll1z/AAALife) [![Gitee](https://img.shields.io/badge/Gitee-li--longzhou%2FAAALife-C71D23?logo=gitee)](https://gitee.com/li-longzhou/AAALife) [![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

**开源地址**：[GitHub → Ll1z/AAALife](https://github.com/Ll1z/AAALife) ｜ [Gitee → li-longzhou/AAALife](https://gitee.com/li-longzhou/AAALife) ｜ 许可证：[MIT](LICENSE)

```bash
git clone https://github.com/Ll1z/AAALife.git
# 国内可走 Gitee
git clone https://gitee.com/li-longzhou/AAALife.git
```

> **当前进度：第 1 期已交付，等待你确认后进入第 2 期（好友体系）和第 3 期（管理员后台 + 正式部署）。**  
> 按约定分期：第 1 期 = 数据库全量设计 + 基础鉴权 + 上传预览播放下载 + 三档权限（含标题/描述编辑与删除）；好友接口/页面、管理员后台尚未开发（相关表已建、权限旁路已预留）。

## 开源仓库说明

- 许可证：**MIT**（见 [`LICENSE`](LICENSE)）。
- 仓库只包含源码、文档、测试脚本/测试素材和精选截图；**不包含**本机私有配置与生成物：`.env`、`backend/.mvn/maven.config`、`frontend/.npmrc`、`backend/logs/`、`backend/uploads/`、`frontend/node_modules/`、`frontend/dist/`、`test-results/`，以及任何真实管理员/数据库口令、JWT 密钥或测试账号密码。克隆后按 [`docs/06-启动部署文档.md`](docs/06-启动部署文档.md) 复制 `.env.example` 为 `.env` 并填写自己的值；Maven/npm 使用默认缓存即可（本机开发可用 `-Dmaven.repo.local` / `npm_config_cache` 指向空间充足的分区）。
- 文档中出现的 `F:` 盘路径、`127.0.0.1:3307` 隔离 MySQL 等，均为本次开发机器的实测环境示例；换机请按实际环境调整。
- 第 1 期交付范围：基础鉴权 + 上传预览播放下载 + 三档权限；第 2 期好友体系、第 3 期管理员后台仍待开发。安全审查发现的问题与修复记录见 [`docs/09-独立安全审查报告-第1期.md`](docs/09-独立安全审查报告-第1期.md) 与 [`docs/07-测试报告-第1期.md`](docs/07-测试报告-第1期.md)。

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
| — | [`docs/screenshots/`](docs/screenshots/) | 35 张界面截图（登录、主页、上传、预览、视频播放、游客/好友视角、移动端、弹窗等） |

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

4. 把 6 位验证码填入 → 「注册并进入拾光集」→ 成功自动登录并进入 `/u/{用户名}`。
5. **登录**：打开 `/login` 的「登录」Tab，输入 **用户名 + 密码**（不是邮箱）→「进入我的拾光集」。用户名大小写不敏感；目前只有内置管理员，管理员不走普通登录（40310，且后台第 3 期才做），请用刚注册的普通用户。
6. 验证码规则：60 秒内不能重复发；每次重新发送都会让旧码作废；10 分钟内有效；连续错 5 次作废。收不到邮件或提示频繁时，等倒计时结束再点一次，再查看最新日志。
7. 想真实收邮件：在 `.env` 配 `SMTP_ENABLED=true` 和 `MAIL_*`（QQ 邮箱示例：`MAIL_HOST=smtp.qq.com`、`MAIL_PORT=465`、`MAIL_USERNAME=你的QQ邮箱`、`MAIL_PASSWORD=QQ邮箱SMTP授权码`、`MAIL_FROM=同邮箱`、`MAIL_SSL=true`），然后 `backend\scripts\stop.ps1` → `start.ps1` 重启后端。授权码不是 QQ 登录密码，需在 QQ 邮箱「设置 → 账户」开启 SMTP 服务生成。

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
- 数据库初始化（新库）：执行 `sql/01_schema.sql`；旧库升级：`sql/02_security_hardening_migration.sql`；详细步骤、Nginx 参考、生产安全项见 [`docs/06-启动部署文档.md`](docs/06-启动部署文档.md)。
- 本机 C 盘空间很小：Maven repo、npm cache、上传目录、multipart 临时目录均指向 F 盘（`.mvn/maven.config` / `.npmrc` / `.env`）。

## 第 1 期验收结果（摘要）

| 测试 | 结果 |
|---|---|
| 独立 API 验收（`scripts/api_smoke_test.py`） | **293 / 293 通过** |
| 独立浏览器 E2E（`scripts/e2e_browser_phase1.py`，Playwright） | **89 / 89 通过**，无未捕获 JS 异常，24 张现场截图 |
| 独立安全整改回归（`scripts/security_regression_test.py`） | **39 / 39 通过** |
| 后端自测（整改后 `smoke-test.mjs` 等） | 477 + 94 + 16 + 29 + 7 全部通过 |
| 独立安全审查 | 1 HIGH + 2 MEDIUM 已修复并回归；7 LOW 记录为已知限制 |

三档权限矩阵、上传/预览/视频播放、图片/视频下载、筛选排序、编辑标题描述与可见范围、删除二次确认、退出/改密/重置、响应式、404 等均有自动化与截图证据，详见 [`docs/07-测试报告-第1期.md`](docs/07-测试报告-第1期.md)。

## 已实现范围（第 1 期）

- **账号与鉴权**：用户名支持大小写字母（**保留注册时的大小写**；登录/查重/主页路径匹配不区分大小写，`Alice` 与 `alice` 视为同一用户名）；邮箱验证码注册（必填邮箱、注册也验证）、登录、退出、修改密码、邮箱验证码重置密码；JWT Access 30 分钟 + Refresh 7 天（HttpOnly Cookie、轮换、退出/改密/重置撤销）；`token_version` 让旧 Access 立即失效；登录态持久化与 401 自动刷新；个人资料（昵称/简介/头像）。
- **多媒体资源**：图片 `jpg/jpeg/png/gif/webp` ≤50MiB；视频 `mp4/webm`（默认 2GiB，可配）；批量选择最多 20 个、逐条选可见范围、并发 2；在线图片预览、视频网页播放（Range 206）、下载原文件；按类型筛选、上传时间排序、分页；标题/描述/可见范围编辑；删除（二次确认）。
- **三档权限**：`PUBLIC` / `FRIENDS` / `PRIVATE` 绑定单条素材；`MediaPermissionService` 统一判定列表/详情/stream/download/PATCH/DELETE；游客 401 / 登录越权 403 / 非本人管理 40302；下载与预览均鉴权、不暴露静态直链；`FRIENDS` 读 `friend_relation`，解除好友立即失效。
- **管理员（仅基础）**：环境变量初始化唯一管理员（`admin_slot` DB 唯一约束）；管理员不能从普通登录入口进入（40310）；普通用户不可提权；管理员只读旁路仅在权限工具类预留，**后台接口与页面在第 3 期**。
- **安全**：扩展名 + 声明 MIME + 文件头魔数校验；50MiB+1→413；空文件/字段校验；参数化 SQL；Vue 无 `v-html`；邮箱 `utf8mb4_bin` 精确匹配 + 重置码绑定库中邮箱；匿名 multipart 鉴权前不落盘（延迟解析 + 硬上限）；HttpOnly Cookie；访问级安全响应头在 Nginx 参考中给出。

## 范围边界（按确认不做 / 后续期）

- **第 2 期（待你确认后开始）**：好友申请/撤销/同意/拒绝、好友列表、删除好友、好友管理页、主页「加好友」入口。第 1 期已完成 `friend_apply` / `friend_relation` 建表并在权限判断中真实读取好友关系（已用 SQL 建/删关系验证）。
- **第 3 期（待你确认后开始）**：`/api/admin/**` 独立路由分组、管理员登录与额外防护、用户总览、任意用户全部素材（含私密）、全部好友关系、上传记录、管理员预览/下载（只读）；正式部署文档/脚本（本阶段已给启动文档与 Nginx 参考）。
- **不做**：直播/推流、评论、点赞、收藏、私信、好友分组、付费会员、视频转码、移动 App。
- **已知限制**：无 IP 级限流/登录锁定；文件魔数校验为浅层；未内置 CSP（部署层补）；真实 SMTP 成功投递未测；2GiB 真实大视频未测；MP4 播放取决于编码；详见 `docs/07 §8` 与 `docs/09`。

## 目录速览

```text
AAALife/
├─ docs/                  # 01…09 文档 + screenshots/
├─ sql/                   # 00_drop_all / 01_schema / 02_security_hardening_migration
├─ backend/               # Spring Boot 后端（README、scripts、src）
├─ frontend/              # Vue 3 前端（README、src、dist）
├─ scripts/               # api_smoke_test.py / e2e_browser_phase1.py / security_regression_test.py / dev-mysql.ps1
├─ test-assets/           # 测试图片/视频/非法文件
├─ test-results/          # 验收报告与截图（gitignored）
├─ .env / .env.example / .gitignore
└─ README.md
```

## 下一步

你确认第 1 期后，我按约定进入 **第 2 期：好友体系**（申请表已有，新增申请/同意/拒绝/撤销/删除好友接口与好友管理页，并把主页「加好友」入口接上）；随后第 3 期做管理员后台与正式部署。如需先调整第 1 期的任何点，直接告诉我。

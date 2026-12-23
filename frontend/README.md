# 半亩 — 前端（第 1 期 + 第 2 期好友体系 + 第 3 期管理员后台 + 第 4 期媒体处理状态 / 服务器资源 + 第 4b 期流畅播放 / 封面 + 第 4c 期应用内后台上传）

> **开源仓库说明**：本仓库不包含 `.npmrc` 的本机缓存配置（原 `cache=F:/AAALife-dev/npm-cache` 已随 `.npmrc` 一起 gitignore）；克隆后 `npm install` 使用默认缓存即可，本机可用 `npm_config_cache` 环境变量覆盖。下文出现的 F 盘路径均为本机实测环境示例。

「轻量私密相册 & 短视频分享」Web 应用前端。Vue 3 + Vite + TypeScript + Vue Router（history）+ Pinia + Axios + Element Plus + @element-plus/icons-vue。

视觉主题为原创的暖纸色 / 陶土橘 / 鼠尾草绿「暖纸手账」：玻璃感胶囊导航、按用户名取色的原创 SVG 风景封面、拍立得拼贴登录画报、拍立得式素材卡片与深色影院感预览舞台。未使用任何外部图片、字体 CDN 或第三方 UI 模板。

第 2 期在既有主页、素材与鉴权之上新增「好友体系」：`/friends` 好友管理页（我的好友 / 好友申请）、主页好友关系操作（加好友 / 同意 / 拒绝 / 撤销 / 删除好友）与登录用户顶部「好友」入口；好友关系决定 FRIENDS 素材是否可见，全部可见性与权限仍以后端为准。

第 3 期新增**独立管理员后台**：`/admin/login` 与 `AdminLayout` 下的 `/admin`（概览）、`/admin/users`、`/admin/media`（含 PRIVATE、图片/视频预览与下载）、`/admin/friends`；深墨 / 暖金 / 纸感视觉、独立 admin store/axios/refresh/守卫，不复用普通用户会话，用户前台不提供任何管理台入口。

第 4 期新增**媒体异步处理状态**与**服务器资源监控**：上传成功后素材进入 `PENDING → PROCESSING → READY / FAILED`；本人主页卡片、上传弹窗与预览按状态展示并静默轮询，非 READY 禁止预览 / 播放 / 下载（40930 / 40931 友好提示）；管理员素材页展示处理状态 chip、失败原因与轮询，非 READY 禁用预览 / 下载；管理台新增 `/admin/system`（服务器数量、基础信息、内存、磁盘、流量估算、阈值、告警）与全局告警条，导航新增「服务器」；上传大小仍由 `/api/meta/upload-rules` 驱动（视频 1 GiB 兜底，上传请求 `timeout: 0`）。

第 4b 期新增**流畅播放 / 封面**：新视频默认提供 720p 流畅播放版（`streamUrl`）与 1080p 高清主文件（`downloadUrl`），`MediaVO`/`AdminMediaVO` 追加 `playbackSize`、`coverUrl`；**卡片彻底移除 `<video>`、首帧 seek 与悬停自动播放**，改用 `coverUrl` 封面（视频 / 图片）或静态占位，列表阶段绝不请求 `stream`；点击打开预览弹窗后才加载视频流。支持 `.mov`（含 H.264 / HEVC）上传（以 `/api/meta/upload-rules` 动态返回为准，默认兜底含 `mov` / `video/quicktime`）。

第 4c 期新增**应用内后台上传**：上传会话 / 队列 / items / 进度 / 并发执行循环提升到模块级单例 `useUploadManager`（`composables/useUploadManager.ts`）；`UploadDialog` 变为纯 UI 视图，新增全局 `UploadDock`（`App.vue` 普通用户前台挂载，`/admin/**` 不显示）。**开始上传后，X / Esc / 关闭 / 「后台运行」只是最小化弹窗，上传在 SPA 内继续**；Dock 显示「正在后台上传 N / M · XX%」/「上传成功，正在处理 N 件（稍后可见）」/「上传完成 · N 件」/失败数 + 重试，可收起为小 pill、切路由保持、点击「查看」或再点「上传作品」重开当前会话（不重置）；上传中仅 `beforeunload` 提示（刷新 / 关闭标签页会中断，不做断点续传 / Service Worker）。

---

## 1. 快速开始

环境：Node ≥ 20.19（本次验证 Node 25.2.1 / npm 11.6.2）。后端默认 `http://127.0.0.1:8080`。

```powershell
# 本机 C 盘空间紧张：npm 缓存放 F 盘（frontend/.npmrc 已默认设置，可用环境变量覆盖）
$env:npm_config_cache = 'F:/AAALife-dev/npm-cache'
cd frontend
npm install               # 生成/校验 package-lock.json，依赖装在 frontend/node_modules
npm run dev               # http://localhost:5173 ，host 0.0.0.0，/api 代理到 127.0.0.1:8080
npm run build             # vue-tsc --noEmit && vite build → frontend/dist
npm run type-check        # 仅类型检查
npm run preview           # 本地预览生产构建（:4173，同样带 /api 代理）
```

- 代理目标可用环境变量覆盖：`VITE_API_TARGET=http://127.0.0.1:8080`（见 `frontend/.env.example`）。
- 必须在**同源**下访问（`http://localhost:5173` 或 `http://127.0.0.1:5173`）：`<img>/<video>` 预览流、下载链接依赖同源 HttpOnly `access_token` Cookie；登录态恢复依赖 HttpOnly `refresh_token` Cookie（`Path=/api/auth`）。不要把前端静态文件与 `/api` 部署到不同源。
- 生产构建为纯静态 SPA（history 模式）：需要后端/网关把非 `/api`、非静态资源的未知路径 fallback 到 `index.html`（例如 `/u/alice`、`/reset-password` 直接刷新）。开发环境由 Vite 自动 fallback。
- `.npmrc` 里的 `cache=F:/AAALife-dev/npm-cache` 是本机路径；换机器时删掉该行或设置自己的 `npm_config_cache`。

---

## 2. 目录结构

```text
frontend/
├─ .env.example              # VITE_API_TARGET 示例
├─ .npmrc                    # npm 缓存指向 F 盘（本机）
├─ index.html                # 中文 lang / viewport / theme-color / SVG favicon / robots meta
├─ vite.config.ts            # Vue 插件、@ 别名、0.0.0.0:5173、/api 代理、分包
├─ tsconfig.json             # strict + noUnusedLocals + Bundler resolution
├─ public/favicon.svg        # 品牌标记 favicon（原创 SVG）
└─ src/
   ├─ main.ts                # 挂载、注入用户/管理员两套 HTTP 鉴权桥；/admin 入口不启动用户 refresh
   ├─ App.vue                # 用户前台壳（氛围/导航/页脚/修改密码弹窗）与独立管理台壳（深墨启动过渡）
   ├─ env.d.ts
   ├─ types/api.ts           # docs/02（第 1 期）与 docs/10（第 2 期好友）契约类型
   ├─ types/admin.ts         # docs/13（第 3 期管理员）契约类型 + 第 4 期 AdminSystemVO（server/memory/storage/traffic/thresholds/alerts）
   ├─ api/
   │  ├─ http.ts             # Axios 实例、ApiError、错误归一化、401 单飞刷新 + 重试、AuthBridge
   │  ├─ auth.ts             # email-code / register / login / refresh(裸 axios) / logout / reset / change
   │  ├─ users.ts            # 资料、头像、主页、主页素材列表
   │  ├─ media.ts            # upload-rules、upload、PATCH、DELETE、详情
   │  ├─ friends.ts          # 第 2 期：好友列表/申请/关系状态、发送/同意/拒绝/撤销/删除好友
   │  └─ admin.ts            # 第 3 期：独立 adminHttp、AdminAuthBridge、admin refresh 裸请求、认证/总览/用户/素材/好友/申请 API；第 4 期 adminSystem()
   ├─ stores/
   │  ├─ index.ts            # 共享 Pinia 实例
   │  ├─ auth.ts             # 用户会话：accessToken 仅内存、initialized、单飞 refreshSession、login/register/logout/changePassword
   │  └─ admin.ts            # 第 3 期管理员会话（独立）：admin accessToken 仅内存、单飞 refreshSession、initialize、login/logout
   ├─ router/
   │  ├─ index.ts            # history 路由；/friends requiresAuth；/admin/** 独立 requiresAdmin 守卫；标题/robots/滚动策略
   │  └─ redirect.ts         # 用户安全 redirect + 管理员安全 redirect（仅 /admin 开头且排除 /admin/login）
   ├─ composables/           # 验证码 60s 倒计时、退出登录、修改密码弹窗单例；第 4 期 useAdminSystem.ts（共享系统数据 + 引用计数 30s 轮询）；第 4c 期 useUploadManager.ts（后台上传会话/队列/进度/执行/beforeunload 单例）
   ├─ utils/                 # 时间/大小/校验/可见范围/剪贴板/下载等 + friends.ts + admin.ts（标签/样式/查询解析）+ adminSystem.ts（第 4 期监控格式化）+ robots.ts
   ├─ styles/                # tokens、base、element、auth、dialogs，以及 admin.css（第 3 期深墨/暖金管理台样式）
   ├─ layouts/
   │  └─ AdminLayout.vue     # 管理台独立布局：侧栏/移动端横向导航（第 4 期新增「服务器」）、管理员、退出、返回用户版、只读标识、全局资源告警条
   ├─ views/
   │  ├─ LoginView.vue       # 登录 / 注册双 Tab（与 ?tab=register 同步；发送验证码倒计时；字段错误）
   │  ├─ ResetPasswordView.vue # 忘记密码（RESET_PASSWORD 验证码；中性提示；成功回登录）
   │  ├─ ProfileView.vue     # 统一主页：本人 / 他人 / 游客；筛选、排序、分页、编辑、删除、预览；第 2 期好友状态与操作
   │  ├─ FriendsView.vue     # 第 2 期好友管理：我的好友 / 好友申请（?tab=requests）；骨架/空/错态、响应式
   │  ├─ admin/
   │  │  ├─ AdminLoginView.vue   # 管理台登录（40120/42920 倒计时/字段错误/安全 redirect/返回用户版；无默认账号）
   │  │  ├─ AdminOverviewView.vue # 总览：全部 overview 字段、最近上传 5、快捷入口、刷新/骨架/错态
   │  │  ├─ AdminUsersView.vue   # 用户总览：搜索/分页/角色徽章/查看素材→/admin/media?userId=
   │  │  ├─ AdminMediaView.vue   # 全部素材：keyword/userId/visibility/type/sort/page URL 同步、PRIVATE、预览/下载
   │  │  ├─ AdminFriendsView.vue # 好友关系 / 好友申请（?tab=applies）、状态筛选、搜索、分页、只读
   │  │  ├─ AdminSystemView.vue  # 第 4 期服务器资源：数量/基础信息/内存/磁盘/流量/阈值/告警 + 刷新/自动刷新/错误重试
   │  │  └─ AdminNotFoundView.vue # 管理台 404（管理员布局内）
   │  ├─ NotFoundView.vue    # 404 页面
   │  └─ RootView.vue        # / 守卫重定向时的过渡
   └─ components/
      ├─ SiteHeader.vue      # 玻璃胶囊导航；游客登录/注册；登录用户「好友」导航；用户菜单（我的主页/好友管理/修改密码/退出）
      ├─ SiteFooter.vue
      ├─ BrandMark.vue / BootSplash.vue
      ├─ AuthShell.vue       # 登录/重置页共用画报布局（拍立得拼贴、响应式收起）
      ├─ ProfileHero.vue     # 主页头部：封面、头像上传、资料、复制主页、退出、游客 CTA；第 2 期好友操作区（4 状态）
      ├─ HeroCover.vue       # 原创 SVG 风景封面（5 套配色按用户名稳定取色）
      ├─ UserAvatar.vue      # 头像 + 加载失败文字头像回退
      ├─ MediaCard.vue       # 素材卡片：第 4b 期封面（视频/图片 coverUrl，旧图 streamUrl；旧视频静态占位，绝不加载 <video>）、三档快捷改权限、编辑/删除/下载
      ├─ VisibilityPicker.vue / VisibilityIcon.vue  # 三档可见范围选择器（PA 键盘方向键、radio 语义）
      ├─ PreviewDialog.vue   # 图片/视频预览：左右分栏、← → 切换、信息、下载、关闭销毁
      ├─ UploadDialog.vue    # 第 4c 期：批量上传的 UI 视图（状态/执行在 useUploadManager）；X/Esc/关闭/后台运行=最小化，上传继续
   ├─ UploadDock.vue      # 第 4c 期：全局「后台上传」Dock（上传中/处理中/完成/失败、收起 pill、查看/重试/完成）；App.vue 全局挂载
      ├─ EditProfileDialog.vue / EditMediaDialog.vue / ChangePasswordDialog.vue
      ├─ PaginationBar.vue   # 自定义分页（桌面页码 / 手机「第 x / y 页」）
      ├─ EmptyState.vue      # 空/筛选无结果/网络错误/404/私密 的原创插画空态
      ├─ MediaGridSkeleton.vue
      └─ admin/
         ├─ AdminPagination.vue # 管理台深墨/暖金分页（桌面页码 + 手机第 x/y 页 + 总数）
         ├─ AdminState.vue      # 管理台深色空态 / 筛选无结果 / 错误态
         └─ AdminMediaPreview.vue # 素材只读预览弹窗（封面 poster、图片/视频 admin streamUrl、播放说明、元信息、下载原文件、失败重试、焦点/滚动/Esc）
```

---

## 3. 已实现功能清单

### 页面与路由（history 模式）

| 路由 | 说明 |
|---|---|
| `/` | 已登录 → `/u/{user.username}`；游客 → `/login`（路由守卫） |
| `/login` | 登录 / 注册双 Tab，`?tab=register` 可直接打开注册；已登录进入则直接跳自己主页（或安全 `redirect`） |
| `/reset-password` | 忘记密码：邮箱 + 验证码 + 新密码 + 确认；成功提示并回 `/login` |
| `/u/:username` | 统一主页；`isSelf` + 登录态决定本人 / 他人 / 游客 UI |
| `/friends` | 第 2 期好友管理页（需登录）：游客被守卫送往 `/login?redirect=/friends`（保留 `?tab=requests` 等 query），登录后安全回跳；「我的好友 / 好友申请」与 URL 同步 |
| `/admin/login` | 第 3 期管理台登录（公开、无用户 SiteHeader）：已登录管理员 → 安全回跳（仅 `/admin` 开头）或 `/admin`；游客/普通用户可打开登录页；不提供注册/找回密码；40120 错误 / 42920 锁定倒计时 |
| `/admin` | `AdminLayout` → `AdminOverviewView`（`requiresAdmin`）：游客/普通用户 → `/admin/login?redirect=/admin`；子路由 `/admin/users`、`/admin/media`、`/admin/friends`、`/admin/system`、管理台 404 |
| `/admin/system` | 第 4 期服务器资源（导航「服务器」）：服务器数量、基础信息、内存、磁盘、流量估算、阈值、告警；30s 自动刷新 + 手动刷新 + 错误重试；全局告警条由 `AdminLayout` 在所有管理页展示（`/admin/login` 不显示） |
| 未匹配 | 原创 404 页：回到首页（/登录页）、返回上一页 |

### 登录 / 注册 / 重置密码

- 登录：`POST /api/auth/login` → 存内存 `accessToken` / `user` → 跳 `/u/{username}`（或安全 `redirect`）；错误密码 `40110` 在密码字段下展示服务端 message。
- 注册字段：username、nickname、email、password、确认密码、邮箱验证码；`POST /api/auth/email-code {email, purpose:"REGISTER"}` 后按钮进入 `cooldownSeconds`（默认 60s）倒计时；注册成功自动登录并跳主页。
- 完整前端校验：用户名 3–20 位字母/数字/下划线（保留输入大小写；登录/唯一性不区分大小写；含保留词 `me/admin/...` 忽略大小写拦截）、昵称 1–30、邮箱格式、密码 8–32、验证码 6 位数字、确认密码一致；`novalidate` 关闭原生校验气泡，统一走 Element Plus 校验，**`data.fieldErrors` 会定位到对应字段**（`40900`→username、`40901`→email、`40010`→emailCode、`40012`→oldPassword、`40110`→password 等）。
- 验证码 429：按 `data.retryAfterSeconds` 继续倒计时并展示「验证码请求过于频繁」；改邮箱后解除旧邮箱本地倒计时。
- 忘记密码：`purpose=RESET_PASSWORD`；中性提示（不暴露邮箱是否注册）；`POST /api/auth/password/reset` 成功后清本地登录态并回登录页。
- 可选：顶部用户菜单「修改密码」弹窗 `POST /api/auth/password/change`（旧密码错误 `40012` 定位字段；成功后清态跳登录；新密码不能与旧密码相同）。
- 已有登录态访问 `/login`、`/` 直接回自己主页。

### 个人主页

- 本人（以后端 `profile.isSelf` + 当前登录用户一致为准，仅控制 UI）：封面、头像（可点击相机图标更换，`POST /api/users/me/avatar`，50 MiB / jpg·jpeg·png·gif·webp 前端预校验 + 上传进度）、昵称、@username、简介、注册时间、主页地址；编辑资料弹窗（昵称/简介/头像，`PATCH /api/users/me` 后同步 Pinia 与顶部栏）、复制主页地址（Clipboard API + `execCommand` 降级）、退出登录（`POST /api/auth/logout`，待在当前公开主页并立即清空旧列表、以游客视角重载）、上传按钮。
- 他人 / 游客：只展示资料与后端返回的素材，不渲染上传/编辑/删除/改权限/可见范围控件；游客顶部与 hero 都有登录/注册入口；预览与下载可用（是否可下载由后端判定）。
- 筛选（全部/图片/视频）、排序（最新上传/最早上传）、分页（`page`/`size=12`）全部同步 URL query，支持直达、刷新保持与浏览器前进后退；切换筛选/排序重置到第 1 页；删除/登录态切换导致空页时自动回退有效页；`?page=99` 这类越界页码自动清理并回第 1 页。
- 素材卡片（第 4b 期）：**卡片内不再出现 `<video>`、不做首帧 seek、不悬停自动播放**。图片 / 视频均优先用 `coverUrl` 做封面（`<img loading="lazy" decoding="async">`）；旧图片无 cover 时回退 `streamUrl` 旧逻辑；旧视频无 cover（如 id17/id18）显示静态占位 + 播放图标，**绝不请求 stream**；封面加载失败有「重新加载」兜底（视频无封面不触发）。点击卡片封面 / 预览按钮打开 `PreviewDialog` 后才创建 `<video>` 并请求 `streamUrl`。
- 每条素材：预览、下载（`downloadUrl` 原生 `<a download>`，同源 Cookie）、本人快速改可见范围（三档下拉，`PATCH` 携带完整 `title/description/visibility`）、编辑弹窗（标题/描述/可见范围，空标题前端拦截）、删除（`ElMessageBox` 二次确认，取消无请求；`DELETE` 后刷新/回退页码）。
- 本人列表不做任何 visibility 二次过滤；游客/非好友看到的集合完全以后端返回为准（E2E 已对照后端 API 验证：本人 12 件 / 游客与他人 9 件）。
- 状态：首屏骨架屏、列表切换骨架、空态（本人无作品 / 筛选无结果 / 他人或游客无公开作品）、40401 404 插画空态、网络错误重试态、列表局部错误态、文档标题随昵称变化。

### 好友体系（第 2 期）

- **路由与入口**：`/friends`（`name: 'friends'`，`meta.requiresAuth`）；游客访问 → `/login?redirect=/friends`（`?tab=requests` 等 query 一并保留），登录成功后安全回跳并保持 Tab。登录用户顶部新增「好友」导航、用户菜单新增「好友管理」；游客不显示。移动端（390/360）顶部仍保留紧凑「好友」入口，不溢出。
- **好友管理页**：标题区说明好友与「仅好友」素材的可见性；「我的好友 / 好友申请」Tab 同步 URL `?tab=requests`，支持直达、刷新保持、浏览器前进后退与左右方向键；Tab 计数与头部概况统计随操作刷新；**不提供搜索/分组**，空态明确提示“打开对方主页，点「加好友」发送申请（无需搜索）”。
- **我的好友**：`GET /api/friends`；卡片展示头像、昵称、@username（保留注册大小写）、简介、成为好友时间、查看主页（`/u/{username}`）与删除好友；桌面双列、≤760 单列。删除好友使用 `ElMessageBox` 二次确认，文案明确提示“双方将看不到对方的仅好友可见素材”；取消不发请求，确认后 `DELETE /api/friends/{userId}`，以服务端结果重拉好友与申请（计数）并更新空态；操作期间全页动作按钮 busy/loading 防重复。
- **好友申请**：`GET /api/friends/requests` 的 `incoming` / `outgoing` 分区展示；收到申请可「同意」/「拒绝」，发出申请可「撤销申请」；动作前校验 `pendingRequestId`，成功后 Toast、本地移除并静默刷新两个列表（`GET /api/friends` + `GET /api/friends/requests`），以服务端最终状态为准；无申请时为空态。全部按钮在动作期间 disabled，当前按钮 loading。409（申请已处理/已撤销/已是好友等）、403、404 等失败展示服务端 `message` 并自动重拉两列表。
- **主页好友操作**（仅登录用户查看他人主页；本人/游客不显示，游客保留登录 / 注册 CTA）：资料加载成功后请求 `GET /api/friends/status/{profile.id}`，严格按返回状态渲染：
  - `NONE`：「加好友」（`POST /api/friends/requests {toUserId}`）
  - `PENDING_OUTGOING`：「已发送好友申请」+「撤销申请」（`POST /api/friends/requests/{pendingRequestId}/cancel`）
  - `PENDING_INCOMING`：「对方已申请加你为好友」+「同意申请」/「拒绝申请」（`POST .../accept|reject`）
  - `FRIEND`：`profile.isFriend` 的「好友」chip +「已是好友」+「删除好友」（二次确认后 `DELETE /api/friends/{userId}`）
  - 每次成功、失败（含 409 冲突、403、404、网络错误）后都会重新拉取 `profile`（好友 chip / isFriend）、`friend status` 与素材列表：同意后 FRIENDS 素材立即出现，删除好友后立即消失；当前页超界沿用 `loadMedia` 的自动回退。前端不做可见性/权限推断或乐观穿透，全部以服务端返回为准；按钮 busy 保持到刷新结束。
  - 好友状态加载失败时显示「好友状态加载失败，重试」（不阻断主页）；游客访问公开主页不请求好友接口。
- **状态 / 可访问性**：好友页/申请区均有骨架、空态、错误重试；Tab 使用 `role=tablist/tab/tabpanel` + `aria-selected/aria-controls`；`aria-live` 播报加载/数量；删除确认文案、操作 Toast 均中文；全部内容 `{{ }}` 插值，无 `v-html`。已在 1440、820、390、360 宽度验证无横向溢出。

### 管理员后台（第 3 期）

- **独立入口与视觉**：`/admin/login` + `AdminLayout`（`/admin` 概览、`/admin/users`、`/admin/media`、`/admin/friends`、管理台 404）。深墨 / 暖金 / 纸感主题（`styles/admin.css`、`--adm-*` 变量，完全独立于用户前台暖纸主题）；桌面左侧栏 + 顶部面包屑/只读徽标，≤960 收为顶部品牌 + 横向可滚导航 + 账户/退出/返回用户版；不显示 SiteHeader / SiteFooter / 用户弹窗 / 用户菜单，**不给用户前台添加任何管理入口**。管理台页面设置 `noindex,nofollow`（离开即恢复 index），`document.title` 统一含「管理台」。
- **独立会话与 HTTP**：`stores/admin.ts` + `api/admin.ts`；`admin accessToken` 只存内存，不写 localStorage/sessionStorage；独立 `adminHttp`（baseURL `/api`、withCredentials、Bearer admin token 注入、401 单飞 admin refresh 重试、失败清 session 并由 bridge 跳 `/admin/login?redirect=...`）；`POST /api/admin/auth/refresh` 使用裸 axios（凭 `admin_refresh_token` Cookie，Path=/api/admin/auth）；`/admin/auth/login|refresh|logout` 不附旧 Bearer、不触发自动刷新/循环；普通用户 `accessToken`/`auth store` 不参与 admin 鉴权。管理员 `admin_access_token` Cookie（Path=/api/admin）仅用于 admin API 与 stream/download；`admin_refresh_token` 仅用于 `/api/admin/auth`。退出：`POST /admin/auth/logout` → 清 admin store → `/admin/login`（后端清 Cookie 并撤销 refresh）。
- **路由与守卫**：`/admin/login` 公开；已登录管理员访问 login → 安全 redirect（只接受 `/admin` 开头站内路径，排除 `/admin/login`、外部地址、反斜杠、控制字符）或 `/admin`；`/admin/**` 要求管理员登录：游客/普通用户 → `/admin/login?redirect=<fullPath>`，登录成功安全回跳；直接进入 `/admin/**` 时 main.ts 不启动普通用户 `auth.initialize()`，进入 `/admin/**` 先 `adminStore.initialize()`（POST `/api/admin/auth/refresh`）；普通路由的第 1/2 期 `auth.initialize()` 与守卫逻辑保持不变。
- **AdminLoginView**：管理员用户名 + 密码（可切换显示）；`40120` 显示统一错误「管理员用户名或密码错误」；`42920` 显示服务端 message + `retryAfterSeconds` 倒计时并禁用提交；`40001 fieldErrors` 定位字段；成功后安全回跳；不显示注册/找回密码，不展示默认管理员账号/密码，无 query 密码；保留「返回用户版」；按钮 busy 防重。
- **AdminOverviewView**：`GET /api/admin/overview` 全部字段（用户总数/普通用户/管理员/7 日新增、素材总数/图片/视频/占用空间、公开/仅好友/私密、好友对数、待处理/总申请数、服务器时间原值与中文格式）；最近上传 5 条（`GET /api/admin/media?page=1&size=5&sort=NEWEST`，缩略/类型/标题/所属用户/时间/可见性，可预览）；快捷入口（用户总览 / 全部素材 / 好友关系）；刷新按钮；首屏骨架、总览失败错误重试、局部刷新失败行内提示 + 重试。**第 4b 期漏网点补改**：最近上传缩略图统一走 `recentThumbSrc/Kind` —— READY 且有 `coverUrl`（图片 + 视频）用 admin `/api/admin/media/{id}/cover`；旧图片无 cover 回退 admin `streamUrl`（原行为）；旧视频无 cover 用图标 fallback；非 READY（PENDING/PROCESSING/FAILED）不请求 cover / stream（图标占位）；`failedThumbs` 保留，封面或旧图缩略图失败后直接图标 fallback、**不回退 stream**（避免二次请求）；行新增 `data-media-id`、`data-process-status`，缩略新增 `.recent-row__thumb[data-thumb="cover|stream|placeholder|processing|failed"]`。
- **AdminUsersView**：`GET /api/admin/users`，搜索（用户名/昵称/邮箱，`keyword`）、分页（`page`，`size=20`）同步 URL；列：头像/昵称/@username/邮箱/角色徽章/素材数/好友数/注册时间/查看素材；点击「查看素材」→ `/admin/media?userId=<id>`；桌面 table + ≤760 移动端卡片；只读（无编辑/禁用/删除）；骨架/空态/筛选空态/错误重试。
- **AdminMediaView**：`GET /api/admin/media`；关键词、所属用户（从用户页带入 `userId`，显示含昵称/ID 的 chip 可清除）、可见性（全部/PUBLIC/FRIENDS/PRIVATE）、类型（全部/图片/视频）、排序（最新/最早）、分页全部同步 URL（`keyword/userId/visibility/type/sort/page`，刷新保持）；**管理员可见全部三档（含 PRIVATE）**；卡片缩略图（第 4b 期：图片 + 视频均优先 `coverUrl` → admin `/api/admin/media/{id}/cover`；旧图片无 cover 回退 admin `streamUrl`；旧视频无 cover 静态占位，列表不预载视频流；`data-thumb="cover|stream|placeholder|processing|failed"`）、标题、类型/大小、可见性 chip、所属用户、上传时间；操作「预览」「下载原文件」；`清空全部筛选` 在任意筛选/排序生效时出现。只读：无上传/编辑/删除按钮。
- **AdminMediaPreview**：只读弹窗（`role=dialog`、`aria-modal`），图片 `<img :src="streamUrl">` / 视频 `<video controls playsinline preload="metadata" :src="streamUrl" :poster="coverUrl || undefined">`（预览才请求 stream；`poster` 用 `coverUrl`），依赖 `admin_access_token` Cookie（Path=/api/admin）访问 `/api/admin/media/{id}/stream`；显示标题、描述、所属用户（头像/昵称/@username/邮箱，可跳该用户素材）、ID、类型/MIME、可见性、文件大小、原始文件名、上传/更新时间；第 4b 期新增「播放说明」（`playbackSize != null` 时「默认流畅播放；下载为高清主文件」+ 流畅版大小）；「下载原文件」用 `downloadUrl`（主文件）；图片/视频加载失败均有「重新加载」；遮罩/关闭按钮/Esc 关闭，打开锁 body 滚动并管理焦点；桌面两栏、移动端上下堆叠。
- **AdminFriendsView**：两个 Tab `好友关系 / 好友申请` 与 `?tab=applies` 同步（默认关系；切回去掉 `tab`；支持刷新保持与左右方向键）；公共搜索（匹配双方用户名/昵称/邮箱）与分页同步 URL。关系：`GET /api/admin/friends`（每对仅一条去重，`userA ↔ userB` 头像/昵称/@username/邮箱 + 成为好友时间 + 关系 ID）；申请：`GET /api/admin/friend-applies`，状态筛选 `PENDING/ACCEPTED/REJECTED/CANCELLED`（全部状态可查）、显示 from → to、状态 chip（待处理/已同意/已拒绝/已撤销）、申请/更新时间；搜索、状态、分页均同步 URL 并支持刷新保持。桌面 table + ≤760 卡片；只读，无同意/拒绝/撤销/删除操作按钮；骨架/空/筛选空/错误重试。
- **可访问性 / 响应式**：管理台全部图标按钮含 `aria-label`/`title`，Tab 使用 `role=tablist/tab/tabpanel` + `aria-selected/aria-controls`，分页按钮「上一页/下一页/第 N 页」，可编辑区域 `focus-visible` 金色描边，`aria-live` 列表状态；`prefers-reduced-motion` 关闭过渡/骨架动画；1440 / 390 / 360 宽度验证无横向溢出，移动端列表为单列卡片、筛选控件自适应；无 `v-html`、无外部资源。

### 媒体处理状态与服务器资源（第 4 期）

- **类型 / 接口**：`MediaVO` 末尾新增 `processStatus`（`PENDING | PROCESSING | READY | FAILED`）、`originalSize`、`width`、`height`、`durationMs`、`processedAt`；`AdminMediaVO` 另加 `processError`；`AdminSystemVO` 覆盖 `generatedAt/serverCount/server/memory/storage/traffic/thresholds/alerts`（`traffic.available=false` 时字段可为 `null/0`）。`utils/media.ts` 统一 `normalizeProcessStatus`：旧后端 / legacy 响应缺少 `processStatus` 时按 `READY` 兼容，旧 READY 行为不变。新 `adminSystem()` 走既有 `adminHttp`（独立 admin token、401 单飞 refresh、错误归一化）。
- **本人主页（Owner）**：`MediaCard` 根节点带 `:data-process-status` 与 `:data-media-id`；仅非 READY 渲染 `.media-process` 覆盖层（`PENDING/PROCESSING` → 转圈 +「处理中…」+「正在压缩 / 正在转码，稍后可见」；`FAILED` →「处理失败」+「可删除后重新上传」）。非 READY 不请求 `stream`（`<img>/<video>` 不渲染），封面点击层、预览、下载按钮 `disabled`；编辑 / 快速改可见范围 / 删除仍可用（契约允许 PENDING/PROCESSING/FAILED 的 PATCH/DELETE）。READY 卡片的旧选择器 / aria-label / 预览行为保持不变；视觉按第 4b 期改为封面或静态占位（不再有卡片内 `<video>` / hover 自动播放）。
- **Owner 轮询**：仅当本人主页（`isSelf`）且当前列表存在 `PENDING/PROCESSING` 时，每 2.5s 静默刷新当前页（`loadMedia({ silent: true })`：不显示骨架、不清空列表、失败静默保留旧数据）；保留当前筛选 / 排序 / 页码 / 编辑弹窗状态；`document.hidden` 时暂停、重新可见立即补拉，离开页面或全部完成 / 失败即停止；定时器单实例 + `listLoading` 让路，避免重复请求与请求序号互抢。静默刷新换新素材对象后，已打开预览按 `media.id` 重新解析；处理完成后卡片自动切 READY 并出现图片 / 视频。
- **预览 / 下载与 40930 / 40931**：`openPreview` / `handleDownload` 对非 READY 直接给友好提示（`素材正在处理中，请稍后再试` / `素材处理失败，请删除后重新上传`）并触发一次静默刷新。`PreviewDialog` 收到非 READY 素材时直接显示 `.preview__process` 友好状态；若列表显示 READY 但 `stream` 加载失败，则用 `GET /api/media/{id}` 详情探测 `40930/40931` → 显示「素材正在处理中 / 素材处理失败」+「重新检查」、禁用下载、`emit('stale')` 让父级静默刷新列表（其它加载失败仍走原「重新加载」兜底）。`40930/40931` 兼容按业务 `code` 判断（并兜底 409 + 文案）。
- **上传（UploadDialog）**：大小上限全部来自 `/api/meta/upload-rules`（视频 1 GiB 自动显示与预校验；仅在规则未返回时以 1 GiB 兜底，不再硬编码 2 GiB）；`uploadMedia` 保持 `timeout: 0`（1 GB 上传不因 20s 默认超时中断）。上传响应 `processStatus` 为 PENDING/PROCESSING 时：条目显示「上传成功」+ `.upload-item__processing`「上传成功，正在压缩/转码，稍后可见」、底部提示与一次性 Toast「上传成功，正在压缩 / 转码，稍后可见（N 件）」；成功计数 / 「完成」/ 失败重试逻辑不变；legacy READY 仍显示「已上传」。`40930/40931` 失败文案同样友好化。
- **管理员素材页（AdminMediaView）**：卡片 `:data-process-status`、`.media-process-chip`（`处理中` / `处理失败` / `已完成`；**READY 也显示「已完成」**，属契约 D 明示的新状态 chip，旧 READY E2E 已回归通过）；第 4b 期缩略图优先 `coverUrl`（图片 + 视频，admin cover），旧图片无 cover 回退 `streamUrl`，旧视频无 cover 静态占位（`data-thumb="placeholder"`，保留 `.media-admin-card__placeholder` 旧选择器；不预载视频流）；非 READY 不加载缩略图 / 视频占位提示（处理中 spinner、失败警告）、预览按钮禁用、下载改为 `button.media-download-btn[disabled]`（READY 仍是 `a.media-download-btn`，旧 E2E 选择器不变）；FAILED 显示 `.media-process-error`（`processError`）与「可通知用户删除后重新上传」提示（管理台仍只读，无删除/上传按钮）；处理中显示 `.media-process-note`，工具栏 `.media-toolbar-processing` 显示「处理中 N 条 · 每 2.5 秒自动刷新」。有未完成项时 2.5s 静默轮询（保留 URL 筛选 / 排序 / 页码；不可见 / 离开页面停止；全部 READY/FAILED 或只剩 FAILED 即停）；轮询不重复请求、不重复加载失败缩略图。
- **管理员预览（AdminMediaPreview）**：仅 READY 可打开（非 READY 点击预览给 40930/40931 友好提示并静默刷新）；顶部与元信息展示 `.media-process-chip`、`处理状态`；有值时新增「原始大小（压缩/转码前）」「尺寸」「时长」「处理完成时间」「处理失败原因」行；第 4b 期视频加 `poster=coverUrl`，`playbackSize != null` 时元信息显示「播放说明：默认流畅播放；下载为高清主文件」；预览 `stream` 加载失败时用 `GET /api/admin/media/{id}` 详情探测状态 → 40930/40931（或列表状态过期）显示 `.apv__process` 友好提示、禁用下载、`emit('stale')` 刷新列表；其余失败仍走原「重新加载」。
- **`/admin/system`（AdminSystemView）**：根 `#admin-system`，`h1.admin-title` 文本「服务器资源」；深墨 / 暖金卡片布局：`.sys-card--count`（服务器数量 1 台 + 数据生成 / 最近刷新）、`.sys-card--server`（主机名/OS/内核/架构/CPU/核心/负载/运行时长/Java/版本）、`.sys-card--memory`（进度条 + 总/已用/可用 + Swap）、`.sys-card--storage`（进度条 + 总量/已用/剩余/上传目录占用/文件数 + 阈值提示）、`.sys-card--traffic`（已用/剩余/配额/周期/统计时间/来源/近似说明；`available=false` 时降级为「流量统计暂不可用」+ `data-traffic-available="false"`，不渲染误导性 0/进度条）、`.sys-card--thresholds`（4 个阈值）、`.sys-card--alerts`（`.sys-alert` 列表含等级/标题/消息/当前%/阈值/剩余，空态「当前资源状态良好」）。标题区「刷新」按钮（loading 时「刷新中…」）、「自动刷新 · 每 30 秒」提示、`.sys-auto` 呼吸点；首次加载骨架、首次失败 `AdminState` 错误重试（「重新加载」）、已有数据刷新失败保留旧数据并显示 `.sys-refresh-error` 内联「重试」；`role=progressbar` + `aria-valuenow`、`aria-live` 状态；≤1180 / ≤900 / ≤760 / ≤420 响应式，390px 无横向溢出。
- **全局告警条 / 共享轮询**：`composables/useAdminSystem.ts` 模块级共享数据 + 引用计数订阅：`AdminLayout` 与 `/admin/system` 共用同一份数据与同一个 30s 定时器、单飞请求（同屏不重复请求）；`document.hidden` 跳过、重新可见立即刷新；管理台卸载（订阅者归零）后停表并清空（避免切换管理员后闪现旧告警）；刷新失败保留旧数据、记录 `error`，告警条静默不展示错误。`AdminLayout` 在 `#admin-main` 顶部渲染 `.admin-alert-banner`（仅 `alerts.length > 0`；`role=status`、`data-alert-count`；项 `data-alert-key` / `data-alert-level`；「查看服务器资源」链接到 `/admin/system`）；`/admin/login` 不使用该布局故不显示；非 admin 页面不请求。导航新增「服务器」`a.admin-nav__link[href="/admin/system"]`，侧栏顺序：总览 / 用户 / 素材 / 好友 / 服务器。
- **第 4 期最终选择器（供 E2E）**：
  - `/admin/system`：`#admin-system`、`h1.admin-title`（服务器资源）、`.sys-card--count`（含「1 台」）、`.sys-card--server` / `--memory` / `--storage` / `--traffic` / `--thresholds` / `--alerts`、`.sys-auto`（自动刷新）、`.sys-refresh-btn`（刷新）、`.sys-refresh-error` + `.sys-inline-retry`（刷新失败重试）、`.sys-alert-empty`（当前资源状态良好）、`[data-traffic-available="false"]`（流量不可用）、`.sys-alert[data-alert-key][data-alert-level]`、`.sys-meter__fill.tone-ok|tone-warn|tone-critical`、`[role="progressbar"]`。
  - 全局告警条：`.admin-alert-banner`、`[data-alert-count]`、`.admin-alert-banner__item`（`data-alert-key` / `data-alert-level`）、`.admin-alert-banner__link`；导航 `.admin-nav__link[href="/admin/system"]`。
  - Owner：`article.media-card[data-process-status="PENDING|PROCESSING|READY|FAILED"][data-media-id]`、`.media-process`（仅非 READY）、`.media-process__title`（处理中… / 处理失败）、`.media-card__hit`、`button[aria-label^="预览 "]` / `button[aria-label^="下载 "]`（非 READY disabled）、`.preview__process`（40930/40931 提示）、`.preview__download`（禁用）。
  - 上传：`.upload-item__processing`（「上传成功，正在压缩/转码，稍后可见」）、`.item-status`（处理中为「上传成功」+ spinner；READY 仍「已上传」）、`.upload-footer__hint`。
  - Admin media：`.media-admin-card[data-process-status][data-media-id]`、`.media-process-chip`（`处理中`/`处理失败`/`已完成`；`data-process-status`）、`.media-preview-btn`、`a.media-download-btn`（READY）、`button.media-download-btn[disabled]`（非 READY）、`.media-process-error`（processError）、`.media-process-note`、`.media-toolbar-processing`；预览 `.apv`、`.apv .media-process-chip`、`.apv__process`、`.apv__download[disabled]`。

### 流畅播放 / 封面（第 4b 期）

- **类型**：`MediaVO` / `AdminMediaVO` 末尾追加 `playbackSize?: number | null`（默认播放流字节数；复用主文件时 = `fileSize`；旧视频 / 图片 / legacy 为 `null`）与 `coverUrl?: string | null`（READY 且有封面：普通 `/api/media/{id}/cover`、Admin `/api/admin/media/{id}/cover`；旧行 / legacy 为 `null`）。`streamUrl` 语义=默认播放流（新视频 720p 流畅版；旧视频 / 图片为主文件），`downloadUrl` 始终=高清主文件。旧字段缺省时按 `null` 处理，旧 READY 行为不变。
- **`MediaCard.vue`（彻底移除卡片内 `<video>` / hover）**：移除 `<video>`、首帧 seek、`loadedmetadata`、`playing`、`hoverToken`、`canHoverPreview`、`onStageEnter/onStageLeave`、鼠标 enter/leave 监听及 `.play-badge.is-playing`；卡片内不再存在任何 `<video>` 元素，**列表阶段绝不请求 `streamUrl`**。
  - READY 且 `coverUrl` 非空（图片 / 视频）：`<img class="media-card__visual" :src="coverUrl" loading="lazy" decoding="async">`；视频额外显示居中播放徽标 `.play-badge`。
  - READY 图片无 `coverUrl`（旧图）：保持旧逻辑用 `streamUrl` 作缩略图。
  - READY 视频无 `coverUrl`（旧视频 id17/id18）：`.media-card__video-placeholder` 静态占位 + `.media-card__video-icon` 播放图标 +「点击预览视频」；不渲染 `<video>`、不请求 stream。
  - 封面失败：`.media-fallback`「封面暂时没有加载出来」+「重新加载」（旧图失败仍「照片预览暂时没有加载出来」）；视频无封面不会触发。
  - 点击 `.media-card__hit` / 预览按钮才 `emit('preview')` 打开 `PreviewDialog`（此时才创建 `<video>` 请求 `streamUrl`）；原有 `button[aria-label^="预览视频："]`、`article.media-card`、下载/编辑/删除选择器均保留。
  - E2E 调试属性：`.media-card__stage[data-card-visual="cover|image-stream|video-placeholder|processing|failed"]`；新视频封面 `<img>` 的 `src` 含 `/cover`。
- **`PreviewDialog.vue`**：视频继续使用 `streamUrl`（后端自动给 720p 流畅版；旧视频为主文件），图片仍用 `streamUrl`；视频加 `:poster="coverUrl || undefined"`；`playbackSize != null` 时信息面板新增 `.preview__playback-note`：「默认流畅播放；下载为高清主文件 · 流畅版 X MB」；下载仍走 `downloadUrl`（高清主文件），URL 不变。
- **`AdminMediaView.vue`**：缩略图用 `coverUrl`（图片 + 视频，`/api/admin/media/{id}/cover`）；旧图片无 cover 回退 `streamUrl`；旧视频无 cover 保持 `.media-admin-card__placeholder` 静态占位（旧 admin E2E 的 `.media-admin-card__placeholder` 断言继续通过）且不预载视频；缩略图 `<img loading="lazy">`；`data-thumb="cover|stream|placeholder|processing|failed"`；`data-process-status`、`.media-process-chip`、`media-preview-btn`、`a.media-download-btn` 等旧选择器不变；列表无 `<video>`。
- **`AdminMediaPreview.vue`**：预览仍用 `streamUrl`（`video.apv__video` 元素与 `src` 断言不变），视频加 `poster=coverUrl`；`playbackSize != null` 时元信息新增「播放说明：默认流畅播放；下载为高清主文件」；下载仍 `downloadUrl` 主文件；图片缩略元信息保留。
- **`UploadDialog.vue`**：默认 `DEFAULT_VIDEO_EXTS` 加 `mov`、`DEFAULT_ACCEPT` 加 `video/quicktime`（正常仍由 `/api/meta/upload-rules` 动态返回驱动；规则缺省时含 MOV）；空态规则区新增「视频默认提供 720p 流畅播放版，高清版可下载」（`PLAYBACK_HINT`），有文件时工具条提示同步；不做 iOS 特殊逻辑 / 分入口；上传 timeout / 大小规则 / 处理中状态逻辑不变。
- **第 4b 期新增选择器**：`.media-card__stage[data-card-visual]`、`.media-card__video-placeholder`、`.media-card__video-icon`、`.media-card__video-text`（「点击预览视频」）、`img.media-card__visual[src*="/cover"]`、`.preview__playback-note`、`.media-admin-card__thumb[data-thumb]`、`.apv__meta` 内「播放说明」行、总览最近上传 `.recent-row[data-media-id][data-process-status]` + `.recent-row__thumb[data-thumb]`（`img[src*="/api/admin/media/{id}/cover"]` 仅新图/新视频；旧图 `src*="/stream"`；无 cover 视频/非 READY/失败 fallback 为 `.recent-row__thumb-fallback`）；旧 `article.media-card`、`button[aria-label^="预览视频："]`、`.media-admin-card__placeholder`、`.apv__video`、`a.media-download-btn`、`.recent-row`、`.recent-row__thumb img` 均保持不变。

### 批量上传弹窗（本人）

- 打开即 `GET /api/meta/upload-rules`；加载中 / 失败+重新加载；规则全部来自接口（扩展名、图片/视频上限、`maxBatchCount`、`accept`），`videoMaxBytes=-1` 视为不限。第 4b 期起后端 `videoExtensions` 含 `mov`、`accept` 含 `video/quicktime`（规则缺省时前端默认同样含 `mp4 / webm / mov`）；上传区提示「视频默认提供 720p 流畅播放版，高清版可下载」。
- 选择/拖拽多文件：空文件、缺失/不支持扩展名、超过大小上限均生成带错误信息的条目并阻止开始上传；单次最多 `maxBatchCount`（20），**超出整批不接受**并提示；重复文件跳过。
- 逐条：文件缩略图/类型/大小/错误、可编辑标题（默认原文件名去扩展名，截断 100）与描述、**必选三档可见范围**（初始均未选；未全部选择时主按钮禁用并提示具体数量）。
- 上传：每文件一次 `POST /api/media`（multipart：`file`、`visibility`、`title`、`description`；标题留空时按契约不传/由后端取原文件名），worker 池并发上限 2；每项进度条 / 百分比、成功 / 失败状态、失败原因；整体进度（正在上传 x / n · %）。
- 一轮全部结束后（即使有失败）：manager `completedSeq +1` → 当前已挂载的本人主页静默刷新列表（`NEWEST` 且不在第 1 页时回到第 1 页）；离开主页后返回由 onMounted 加载拿到新素材。失败项保留并可单项重试或「重试失败项」；服务端 415 等错误原样展示。全部成功后主按钮变「完成」。
- **第 4c 期起：开始上传后不再禁止关闭** —— X / Esc / 「关闭 / 后台运行」只是最小化隐藏弹窗，上传继续；上传中关闭不弹确认、不中断 HTTP；只有「不在上传且有失败项」时沿用失败丢弃确认。`完成`（全部成功/处理中）→ 清理会话并收起 Dock；仅待上传（未开始）关闭 → 丢弃并 revoke objectURL。
- 上传后条目、列表与后端状态一致（E2E 验证 multipart 字段、并发峰值 2、失败重试、fake.jpg 415、20 个上限、空文件/超限预校验；4c 后旧 phase1 89 项仍全过）。

### 应用内后台上传（第 4c 期）

- **架构**：`composables/useUploadManager.ts` 为模块级单例（不依赖组件存活）：`visible / rules / items / uploading / runTargetIds / completedSeq` + 派生（`overallPercent / runDone / uploadState / dockVisible / primaryLabel / …`）+ 动作（`openDialog / minimize / requestClose / closeDock / finishSession / retrySingle / retryFailed / handlePrimary / addFiles / clearAll / …`）。`UploadDialog` 只负责模板 UI（拖拽/文件选择/弹窗本地状态）；`UploadDock` 读同一状态；`App.vue` 在 `ready` 的普通用户 app-shell 内全局挂载 `<UploadDock />` 与 `<UploadDialog />`（`append-to-body`），`/admin/**` 分支不渲染（但 manager 存活，进行中的上传不中断；返回用户区 Dock 恢复显示）。`ProfileView` 不再持有上传会话：`openUpload()` → `uploadManager.openDialog()`，watch `completedSeq` 自动刷新，移除局部 `<UploadDialog>`；离开/返回主页由 onMounted 正常加载。
- **开始上传后**：弹窗保持打开显示进度（主按钮「正在上传…」禁用）；新增 `.upload-minimize-btn`「后台运行」（`title` 说明上传会在后台继续，可关闭窗口继续浏览）。X / Esc / 底栏「关闭」/「后台运行」全部 → `minimize()`（隐藏弹窗，不重置 items、不 revoke 预览 URL、不中断 HTTP、不弹确认）；`:close-on-press-escape="true"`。弹窗头部 / footer 文案改为「上传后可在后台继续，关闭窗口不影响上传（请勿刷新 / 关闭标签页）」。
- **重开当前会话**：Dock「查看」/ 再点「上传作品」→ `openDialog()`：只要会话还有 items（上传中 / 完成 / 处理中 / 失败）就继续显示当前会话（不重置、不重新加载规则）；会话被清理后才新开并 `GET /api/meta/upload-rules`。`requestClose()` 规则：上传中→最小化；不在上传且有失败项→失败丢弃确认（取消留在弹窗）；仅成功/处理中→最小化（Dock 保留完成态，点「完成」/关闭 Dock 才清理）；仅待上传→丢弃会话（revoke）。
- **全局 Dock（`.upload-dock`）**：普通用户前台固定右下（≤760px 底部安全区、左右 10px 全宽），`z-index: 1500`（低于 Element Plus 弹窗/消息），容器 `pointer-events: none`、仅面板可交互，不阻塞点击/滚动；出现时给 `.site-main` 预留底部空间（`body:has(.upload-dock)`），390px 无横向溢出。
  - 上传中：`.upload-dock[data-upload-state="uploading"][data-uploading="true"]`，`.upload-dock__title` 文案 `正在后台上传 N / M · XX%`（N=`runDone`，M=`runTargetIds.length`），`[role="progressbar"]` + `aria-valuenow`，`.upload-dock__open`「查看」、`.upload-dock__collapse`「收起」；**不提供取消**。
  - 上传成功但服务端仍在压缩 / 转码：`data-upload-state="processing"`，文案 `上传成功，正在处理 N 件（稍后可见）`；可「查看」/「完成」。
  - 全部完成：`data-upload-state="done"`，`上传完成 · N 件`；有失败：`data-upload-state="failed"`、`上传完成 · N 件，M 件上传失败`（全失败为 `M 件上传失败`），显示 `.upload-dock__retry`「重试」与 `.upload-dock__close`（失败时文案「关闭」、点击弹失败丢弃确认；成功/处理中为「完成」→ 清理会话）。失败不静默丢；Dock 关闭/完成 → `cleanupSessionData()`（revoke 预览 URL、清空 items/rules、回新会话）。
  - 收起：`.upload-dock__collapse` → 小 pill `.upload-dock__toggle`（仍显示 `上传中 XX%` / `处理中 N 件` / `上传完成 · N 件` / `上传失败 M 件`，上传中有底部细进度条）；点 pill 展开；新一轮上传或出现失败时自动展开。
  - 自动刷新：每轮结束且成功 ≥1 件 → `completedSeq +1` → 当前本人主页 `loadMedia({ silent: true })`（保留筛选 / 页码；`NEWEST` 非第 1 页回第 1 页）；停留主页也无需刷新即可见新素材；全局 Toast（`上传完成 · N 件` / `上传成功，正在压缩 / 转码，稍后可见` / 失败提示）。
- **beforeunload**：仅 `uploading` 时由 manager 注册 `window.beforeunload`（`event.preventDefault(); event.returnValue = ''`），一轮结束 / 清理即移除；未上传或完成后不拦截。刷新 / 关闭标签页会中断 HTTP 上传（浏览器提示文案不可自定义）——不做分片 / 断点续传 / Service Worker Background Fetch。
- **失败 / 重试**：上传中不提供硬取消；失败项保留可 `.upload-dock__retry`（重试全部失败项）或打开弹窗逐项 `.retry-link`；失败时关闭 Dock / 弹窗会沿用 `ElMessageBox` 失败丢弃确认（`还有 N 个文件没有上传成功…`，取消=「继续重试」保留）。登录失效 401 仍按现有文案显示为失败项，不崩、不发邮件。
- **新增选择器**：`.upload-dock[data-upload-state="uploading|processing|done|failed"][data-uploading]`、`.upload-dock__title`、`.upload-dock__progress` / `[role="progressbar"]`、`.upload-dock__collapse`、`.upload-dock__toggle`（折叠 pill）、`.upload-dock__open`（查看）、`.upload-dock__retry`（重试）、`.upload-dock__close`（完成 / 关闭）、`.upload-dock__btn`；弹窗 `.upload-minimize-btn`（上传中「后台运行」）、`.upload-dialog` / `.upload-item` / `.upload-footer__primary` / `.overall-progress` 等旧选择器保留；`article.media-card` 等不变。

### 预览弹窗

- 桌面左右分栏（深色舞台 + 米白信息面板），移动端上下堆叠；关闭即销毁（`destroy-on-close` + `v-if`），视频停止播放。
- 图片大图 / `<video controls playsinline :src="streamUrl" :poster="coverUrl || undefined">` 可实际播放（新视频 `streamUrl` 为 720p 流畅播放版，旧视频为主文件；`poster` 用封面）；支持同一页内上一份 / 下一份按钮与 `←` `→` 键盘切换（焦点在 video/输入框时不拦截）；`Esc` / 遮罩 / 关闭按钮均可关闭。
- 信息：标题、描述（保留换行）、上传者（头像 + 昵称 + @username，可点进主页）、上传时间、**仅本人可见的可见范围**、文件大小、原始文件名；`playbackSize != null` 时新增「播放说明：默认流畅播放；下载为高清主文件」；所有用户都有「下载原文件」按钮（权限由后端判定；始终下载高清主文件）。
- 媒体加载失败有重新加载兜底；关闭后 `<video>` 元素从 DOM 移除。

### 鉴权与 HTTP 层

- Pinia `auth`：`accessToken` 只在内存（绝不写 localStorage/sessionStorage，也不放 URL）；`user`、`initialized`；`isAuthenticated`。
- 应用启动 `POST /api/auth/refresh`（裸 axios，不经拦截器）恢复登录态；失败静默当游客；路由守卫等待 `initialized`，避免 UI 闪烁。
- Axios：`baseURL=/api`、默认 20s timeout、上传 `timeout: 0`、同源 `withCredentials`；请求自动带 `Authorization: Bearer <token>`（认证公开端点不加），并跳过 `/auth/login|register|refresh|email-code|password/reset|logout` 的 401 自动刷新。
- 401 处理：单飞 refresh（store 内共享 Promise；并发 401 只发一次 `/auth/refresh`）→ 成功换新 token 重试原请求一次；失败清空内存登录态：
  - **公开 GET**（主页、主页素材列表、素材详情、upload-rules，以及第 2 期公开主页附带的 `GET /friends/status/{id}`）：去掉 Authorization 以游客身份重试一次，继续浏览并提示「已切换为游客浏览」；
  - **受保护操作**（PATCH/DELETE/POST、`/users/me` 等）：提示「登录状态已过期，请重新登录」并 `router.replace({name:'login', query:{redirect: current.fullPath}})`；登录成功后按安全 `redirect` 回跳。
- 第 2 期好友接口的边界：`/friends` 页面数据（`GET /friends`、`GET /friends/requests`）与全部 POST/DELETE 好友动作属于受保护请求，refresh 失败时跳登录；`GET /friends/status/{id}` 是公开主页的附加信息，列入 `isGuestSafeRequest`（security-review L2-04）。长驻登录用户在公开主页遇到 refresh 失败时：该请求去掉 Authorization 游客重试（随后 401 由 ProfileView 静默忽略），主页资料与公开素材按游客重载，URL 留在 `/u/...`，不跳登录；游客访问公开主页不会发起任何 `/api/friends/**` 请求。
- `redirect` 仅接受站内相对路径（拒绝 `//`、反斜杠、控制字符、`/login`、`/reset-password`、`/`）。
- 退出：`POST /api/auth/logout` 后必清本地态（网络异常也会清）；已在公开主页则留在原页并重载游客视图。登录/注册/刷新响应均写回 store。
- 全局 `ApiError` 归一化：网络/超时错误有中文兜底，优先展示服务端 message；`fieldErrors`、`retryAfterSeconds` 均保留；`42900`、`40001/40010/40012/40110/40310/40900/40901/40401/40402/40302/413/415` 均有针对性处理。
- **第 3 期管理员独立鉴权**（与上述用户鉴权互不混用）：`api/admin.ts` 的 `adminHttp` 只读取 `adminStore.accessToken`；`/admin/auth/login|refresh|logout` 为 auth-free 端点，不附旧 Bearer、不触发自动刷新；其余 admin 请求（`GET /admin/overview`、`/admin/users`、`/admin/media`、`/admin/friends`、`/admin/friend-applies` 等）401 → `adminStore.refreshSession()` 单飞 POST `/admin/auth/refresh` → 成功重试一次；失败清空 admin store 并提示「管理员登录状态已过期，请重新登录」→ `/admin/login?redirect=<当前 admin 路径>`。`main.ts` 对直接进入 `/admin/**` 的启动不调用普通用户 `auth.initialize()`；admin 路由守卫只调用 `adminStore.initialize()`；`App.vue` 管理台分支不渲染 SiteHeader/SiteFooter/用户弹窗/暖纸背景。管理员退出调用 `POST /admin/auth/logout`（清管理员 Cookie、撤销 refresh、递增 admin `token_version`）后清内存并回 `/admin/login`。
- 第 3 期安全约束：admin accessToken 仅在内存；不写 localStorage/sessionStorage；页面不展示/记录管理员密码；限流 42920 仅用不存在用户名测试，不影响真实 admin；`/admin/login` 的 redirect 只允许 `/admin` 开头站内路径（排除 `/admin/login`、`//`、反斜杠、控制字符、外部 origin）。

### 设计 / 响应式 / 可访问性

- 设计语言：暖纸底 + 陶土橘主色 + 鼠尾草/蜜金/暮粉/海盐辅助色；`STKaiti/KaiTi` 中文标题 + Georgia 西文衬线 + 系统无衬线正文；大圆角卡片、暖棕柔和阴影、颗粒与渐变氛围、原创 SVG 插画（封面 5 套按用户名稳定取色、空态 5 种、品牌标记、拍立得拼贴）。
- 响应式断点：素材栅格桌面 4 列（>1100px）→ 平板/中屏 3 列（≤1100px）→ 手机 2 列（≤760px，≤360px 缩间距）；顶部导航收为头像胶囊；hero 操作区 2 列/整行；弹窗 `min(…, 96vw)`、移动端紧凑圆角/内边距并在内部滚动；`el-dialog` 头尾固定、上传列表独立滚动。已在 1440、820、390 宽度验证无横向溢出。
- 可访问性：语义化 `header/main/nav/section/article/dl`、跳过导航链接、表单 label+错误 `aria`、`role=radiogroup/radio` + 方向键、`aria-pressed` 筛选、进度 `role=progressbar`、`aria-live` 状态提示、图标按钮 `aria-label`/`title`、可见 `:focus-visible`、`prefers-reduced-motion` 降级、头像/图片 alt。所有用户内容只用 `{{ }}` 插值，**不使用 `v-html`**。
- 交互细节：按钮 loading、提交防重、关闭忙碌保护、空/错/骨架/Toast 反馈、成功操作 ElMessage、失败有内联或消息提示。

---

## 4. 与契约的对照与特别说明

- 接口字段严格按 [`docs/02-接口文档-第1期.md`](../docs/02-接口文档-第1期.md)、[`docs/10-第2期-好友体系.md`](../docs/10-第2期-好友体系.md) 与 [`docs/13-第3期-管理员后台.md`](../docs/13-第3期-管理员后台.md)：`ApiResponse{code,message,data}`、`AuthResult{accessToken,tokenType,expiresIn,user}`、`UserPrivateVO/UserPublicVO`、`MediaVO`、`PageResult`、`UploadRules` 等；第 2 期 `FriendVO`、`FriendApplyVO{fromUser,toUser,...}`、`FriendUserBriefVO`、`FriendStatusVO{status,pendingRequestId,becameFriendsAt}`、`GET /friends`→`{items,total}`、`GET /friends/requests`→`{incoming,outgoing}`；第 3 期 `AdminProfileVO`、`AdminAuthResult{accessToken,tokenType,expiresIn,admin}`、`AdminOverviewVO`、`AdminUserVO`、`AdminMediaVO{owner,...streamUrl,downloadUrl}`、`AdminFriendVO{userA,userB,createdAt}`、`AdminFriendApplyVO`；无自造字段（仅前端本地状态字段不入接口）。
- 列表接口不传非法枚举；`type/sort/page/size` 与契约一致（`size=12`）；所有请求由 `/api` 开头，经 Vite 代理同源。
- `PATCH /api/media/{id}` 在编辑弹窗与快速改可见范围时始终发送完整三字段。
- 上传：文件表单顺序 `file → visibility → title → description`；标题空白时不传，让后端按原文件名兜底；描述为空串也显式传；不并发超过 2。
- 下载与预览流：不拼 token、不走 fetch/Blob；直接使用后端 `streamUrl/downloadUrl`，依赖同源 HttpOnly `access_token` Cookie。
- 主页地址复制使用 `location.origin + homepagePath`（`homepagePath` 缺失时回退 `/u/{username}`）。
- 第 2 期删除好友路径参数是**对方 userId**（`DELETE /api/friends/{userId}`），不是申请 id / 关系 id；同意/拒绝/撤销均为 `POST /friends/requests/{id}/accept|reject|cancel`；发送申请 `POST /friends/requests {toUserId}`；链接与展示统一使用接口返回的 username（保留大小写）、路径 `/u/{username}` 由后端大小写不敏感匹配。
- 不把 409/403/404 当普通前端校验：服务端 `message` 原样展示后重拉 `profile + friend status + 素材列表` 或两个申请列表，状态机以服务端结果为准；`pendingRequestId` 缺失时不盲发动作，提示「好友申请状态已变化，正在刷新…」并重拉状态。
- 第 3 期管理台只读且字段严格对齐 docs/13：总览 `GET /admin/overview` 全字段；用户 `GET /admin/users`（含管理员自己，keyword 匹配 username/nickname/email）；素材 `GET /admin/media`（全部可见性，含 PRIVATE；keyword 匹配标题/描述/原始文件名/所属用户；`userId/visibility/type/sort/page/size` 合法枚举）；好友 `GET /admin/friends` 每对一条去重；申请 `GET /admin/friend-applies` 支持 status 全部历史状态；全部写操作（除 auth）均未实现。素材预览/视频流直接使用接口返回的 `streamUrl/downloadUrl`，不拼 token，依赖 HttpOnly `admin_access_token` Cookie（Path=/api/admin）；下载原文件建议文件名与字节经 E2E 对照 sha256 一致。
- 未实现（按契约不属于第 1/2 期用户前台范围）：评论、点赞、收藏、私信、好友搜索/分组/拉黑；好友体系只实现 docs/10 的好友列表、申请收发/处理/撤销、关系状态与主页操作；第 3 期管理台只读（不提供用户/素材/好友关系的修改、删除、上传或管理员注册/改密/找回密码）；不做前端伪权限矩阵（用户控件按 `isSelf`/登录态/`status`，管理员页面/数据全部由独立 admin store、守卫与后端 `@AdminApi` 鉴权，全部数据由后端过滤）。
- 头像大小限制（50 MiB、5 种图片格式）来自接口文档固定规则（不包含在 `upload-rules` 中），前端 `utils/avatar.ts` 硬编码预校验，最终以后端为准。
- 第 4b 期对齐 `phase4b_contract.md`：`MediaVO` / `AdminMediaVO` 末尾追加 `playbackSize?: number | null`、`coverUrl?: string | null`（旧行 / legacy 为 `null`，可选兼容缺省）；`streamUrl` 语义=默认播放流（新视频 720p 流畅版；旧视频 / 图片为主文件），`downloadUrl` 始终主文件；`coverUrl` 由后端给出（普通 `/api/media/{id}/cover`、Admin `/api/admin/media/{id}/cover`），前端不拼 key / 路径；卡片只请求 `coverUrl`（无 cover 的旧图回退 `streamUrl`，旧视频静态占位）；`<video>` 只在预览弹窗中创建并请求 `streamUrl`；`playbackSize != null` 时显示「默认流畅播放；下载为高清主文件」，下载 URL 不变；上传规则（含 `mov` / `video/quicktime`）仍完全由 `/api/meta/upload-rules` 动态驱动，默认值同步兜底。`playbackSize` 与 `coverUrl` 为可选字段，旧后端不返回时按 `null` 处理；未做 iOS 专门逻辑 / 分入口（用户确认暂不需要）。

---

## 5. 验证记录

构建：

- `npm run type-check`（`vue-tsc --noEmit`）通过（第 2 期、第 3 期最终改动后均再次通过）。
- `npm run build`（`vue-tsc --noEmit && vite build`）通过；第 3 期最终产物 `frontend/dist`（43 个文件，约 1.93 MB；主 `element` chunk 937 kB / gzip 303 kB，`vendor` 178 kB / gzip 68 kB；`/admin/**` 全部为独立懒加载 chunk：`AdminLoginView` 8.17 kB JS + 10.13 kB CSS、`AdminOverviewView` 15.84 kB + 11.47 kB、`AdminUsersView` 9.40 kB + 2.74 kB、`AdminMediaView` 12.98 kB + 5.52 kB、`AdminFriendsView` 21.47 kB + 6.37 kB、`AdminLayout` 4.65 kB + 9.16 kB、`AdminMediaPreview` 6.35 kB + 6.83 kB、`AdminPagination`/`AdminState`/`AdminNotFoundView` 等；第 1/2 期页面 chunk 保持独立懒加载）。

真实后端联调（后端 `http://127.0.0.1:8080`、MySQL 3307；SMTP 关闭，验证码从 `backend/logs/aaalife-backend.log` 的 `[AAALIFE_EMAIL_CODE]` 行读取）：

- 使用 Playwright（`playwright-core` + 本机缓存 Chromium，headless）在 `F:\AAALife-dev\tmp\fe-e2e` 编写并运行 9 组端到端脚本（临时文件，不随前端交付）：
  - `part1-register-profile.mjs`：注册校验 → 验证码倒计时/日志取码 → 注册自动登录 → Cookie HttpOnly / 无 localStorage → 编辑资料 + 头像上传 → 复制主页 → 刷新恢复登录 → 登录态重定向 —— **通过**
  - `part2-upload.mjs`：上传规则 → 空/不支持/超限预校验 → 21 个超限整批拒绝 → 默认标题 + 未选可见范围禁用 → 逐条可见范围/标题/描述 → 并发峰值 2 / 进度 / 成功 → 失败项重试 → 服务端 415（fake.jpg）→ 列表刷新 → API 预置 13 件 —— **通过**
  - `part3-gallery.mjs`：排序/筛选/分页（13 件 → 12+1）→ 删除二次确认（取消/确认/空页回退）→ 编辑素材（空标题校验 + 完整 PATCH）→ 快速改权限 → 强制 401 → refresh 一次 → 重试成功 → 图片/视频预览 → 键盘/按钮切换 → 下载（sha256 一致）→ 本人数据分布 9/1/2 —— **通过**
  - `part4-guest-mobile.mjs`：游客仅 9 件 PUBLIC、无本人控件、预览无可见范围、游客预览/卡片下载 sha256 一致 → 第二用户登录失败/成功 → 他人视角 9 件、无控件、可预览 → 用户菜单退出停留公开主页 → 移动端游客/本人（2 列、弹窗适配）→ 平板 3 列 —— **通过**
  - `part5-account-errors.mjs`：40900/40901 字段映射、42900 倒计时与错误 → 忘记密码全流程（旧密码失效/新密码登录）；后半因等待登录页过渡时序断言失败，已由 `part5b` 接手验证。
  - `part5b-account-rest.mjs`：旧密码失效 → 新密码登录 → 修改密码（空校验 / 40012 字段错误 / 成功清态跳登录 / 改密后旧密码失效 / 新密码登录）→ 上传规则错误态重试 → 主页/列表网络错误重试 → 40401 与路由 404 —— **通过**
  - `qa-visual.mjs`：登录/注册标题排版、必填星号、编辑弹窗唯一勾选、确认框宽度 420px、预览贴边圆角、上传底栏对齐 —— **通过**
  - `qa-extra.mjs`：hero「退出登录」→ 公开主页游客（9 件）→ 刷新仍游客；URL query 直达/刷新保持；`?page=99` 自动回退 —— **通过**
- `qa-refresh-fail.mjs`：公开 GET 遇 401 + refresh 失败 → 清态 → 游客降级重试（8 张公开图片、无 Authorization）；受保护 PATCH 遇 401 + refresh 失败 → 跳 `/login?redirect=/u/...` → 登录后回跳并恢复本人视图 —— **通过**
- 截图（61 张精选；另有 `shots/_pre-fix` 10 张修复前对照、`shots/_debug` 2 张过程失败截图）与脚本位于 `F:\AAALife-dev\tmp\fe-e2e\shots`、`F:\AAALife-dev\tmp\fe-e2e`；完整结果与截图索引见 `F:\AAALife-dev\tmp\fe-e2e\REPORT.md`。
- **第 2 期补充验证（2026-12-21，真实后端 + 真实浏览器）**：
  - `F:\AAALife-dev\tmp\fe-e2e\p2-e2e.mjs`（配合 `p2-setup.mjs`，临时文件）：16 段端到端 —— 游客守卫与登录回跳、空态/骨架/错误重试、主页加好友→`PENDING_OUTGOING`、`/friends` 收到→同意（busy 防重）、好友列表与 FRIENDS 素材可见性（PUBLIC+FRIENDS，不含 PRIVATE）、主页删除（取消无请求 / 确认后 FRIENDS 立即消失）、好友页删除、主页与列表撤销、拒绝、主页 incoming 同意、40912/40913 冲突自动刷新、40321、401 单飞 refresh 自动恢复、390/360/820 响应式、最终好友/申请清空 —— **全部通过**；截图 32 张在 `F:\AAALife-dev\tmp\fe-e2e\shots-phase2`，详见 `F:\AAALife-dev\tmp\fe-e2e\REPORT-phase2.md`。
  - `F:\AAALife-dev\tmp\fe-e2e\p2-guest-safe-status.mjs`：security-review L2-04 定向回归（长驻公开主页，clearCookies + refresh 401 + `friends/status` 401）→ 提示「已切换为游客浏览」、URL 留在 `/u/B`、游客 CTA、仅 PUBLIC 素材；`friends/status` 先带 Authorization 401、后无 Authorization 重试 —— **通过**；截图 `p2-29-guest-fallback-status-401.png`。
  - 仓库独立脚本 `scripts/e2e_friends_phase2.py`（lead 维护）：**45/45 通过**，报告 `test-results/e2e-friends-report.json`，截图 `test-results/e2e-friends-shots/`（19 张）；无未捕获页面 JS 异常；console 中 401/409 为启动 refresh 与冲突注入的预期响应。
  - 第 1 期回归 `scripts/e2e_browser_phase1.py`：**89/89 通过**（配合 lead 将“好友标识”断言限定到 `.friend-chip`，避免与第 2 期顶部「好友」导航误匹配）；报告 `test-results/e2e-browser-report.json`。
- **第 3 期管理员后台验证（2026-12-21，真实后端 + 真实浏览器）**：
  - `scripts/e2e_admin_phase3.py`（lead 维护，未修改）：**59/59 通过**，报告 `test-results/e2e-admin-report.json`，截图 `test-results/e2e-admin-shots/`；无未捕获页面 JS 异常；console 中 401/429 为错误密码/假用户名限流/会话过期注入的预期响应。
  - `F:\AAALife-dev\tmp\fe-e2e\a3-e2e.mjs`（配合 `a3-setup.py` 建 3 主用户 + 20 填充用户 + 24 素材（含 1 视频、8 PRIVATE）+ 22 对好友 + 25 条申请（4 状态）；临时文件，不随前端交付）：**90 项显式断言全部通过** —— 游客守卫/40120/安全回跳/独立 Cookie 与内存 token、概览 API 对账/最近 5 条/只读、401 单飞 admin refresh（恰 1 次）与刷新失败重试、用户 23→20+3 分页/搜索/查看素材、素材 userId chip/PRIVATE=8/VIDEO 预览真实播放/原文件下载 sha256/OLDEST/20+4 分页/图片错误重试/预览弹窗元信息、好友关系 22→20+2、申请 25→20+5 + 4 状态筛选/搜索/刷新保持、390/360 移动端无溢出与卡片布局、普通用户守卫、假用户名 6 次→42920 倒计时禁用、管理员退出清 Cookie/重新守卫。截图 24 张 `a3-e2e-01..24` + 视觉抓图在 `F:\AAALife-dev\tmp\fe-e2e\shots-admin3\`；详见 `F:\AAALife-dev\tmp\fe-e2e\REPORT-admin3.md`。
  - `F:\AAALife-dev\tmp\fe-e2e\a3-cleanup.py`：E2E 结束清理 23 个 ad3* 用户、24 个 media、25 条申请、44 行好友关系、24 条 refresh token、3 条验证码、27 个上传文件与空目录；清理后剩余用户仅 `admin`、`L1z`，无 `ad3%` 用户（后端/数据库其他数据未触碰）。
  - **第 3 期改动后的第 1/2 期回归**：`scripts/e2e_browser_phase1.py` **89/89 通过**、`scripts/e2e_friends_phase2.py` **45/45 通过**（均重新运行，报告 `test-results/e2e-browser-report.json`、`test-results/e2e-friends-report.json`）；说明 admin 独立路由/守卫/App 外壳改造未破坏用户前台与好友体系。
- **第 4 期前端验证（2026-12-22，本机；后端 8080 已含第 4 期接口，legacy `MEDIA_PROCESSING_ENABLED=false`）**：
  - `npm run type-check` 通过；`npm run build` 通过（`vue-tsc --noEmit && vite build`；`AdminSystemView` 17.61 kB JS + 14.96 kB CSS、`adminSystem` 2.45 kB JS、`AdminMediaView` 16.22 kB、`AdminMediaPreview` 9.80 kB、`AdminLayout` 6.17 kB、`ProfileView` 83.61 kB；其余懒加载 chunk 保持独立）。
  - mock Playwright（`F:\AAALife-dev\tmp\fe-e2e\p4-mock.mjs`，临时文件，不随前端交付）：**85 项断言通过**；覆盖 `/admin/system`（2 条 WARNING+CRITICAL 告警 / 无告警 / 流量不可用 / 刷新失败保留旧数据+内联重试 / 首次失败重试 / 390px 无溢出）、全局告警条、Admin 素材 4 状态 chip / 非 READY 禁用 / `processError` / 2.5s 轮询转 READY 并停止 / READY 预览 / 40930 预览提示、Owner 状态覆盖 / 禁用 / 编辑删除保留 / 2.5s 轮询并停止 / 40930 预览提示 / 390px 无溢出；截图 `F:\AAALife-dev\tmp\fe-e2e\shots-phase4\p4-01..08*.png`（共 8 张）。mock 只覆盖状态与交互路径，不能替代真实转码。
  - 旧 E2E（legacy，本机真实后端 + Vite；`PYTHONIOENCODING=utf-8`）：`scripts/e2e_browser_phase1.py` **89/89**、`scripts/e2e_friends_phase2.py` **45/45**、`scripts/e2e_admin_phase3.py` **59/59**（脚本未改；`test-results/*.json` 已更新；无未捕获页面 JS 异常）。
  - **旧 admin 脚本的已知 flake（非本次改动）**：`e2e_admin_phase3.py` 的 `ov["serverTime"] in ov_text` 存在秒边界问题——页面 `.ov-server__raw` 是首屏快照，测试稍后再 fetch `/api/admin/overview` 拿到的 `serverTime` 常晚 1 秒；本次多轮运行 2 次因此失败、重跑后 59/59（探针 `F:\AAALife-dev\tmp\fe-e2e\p4-overview-time.mjs` 证实）。建议 lead 设置 `$env:PYTHONIOENCODING='utf-8'`（否则 section 5 打印 `↔` 会 GBK 崩溃），并把该断言放宽为同分钟 / 允许 ±2s 或失败重试。
  - **未验证**：`MEDIA_PROCESSING_ENABLED=true` 下真实上传 → 图片压缩 / 视频转码 → 轮询自动变 READY 的完整链路；真实流量计量文件 / 存储告警触发与告警邮件；1 GiB 大文件上传实测（仅确认规则返回 1GiB 且上传 `timeout: 0`）；`document.visibilitychange` 的真实浏览器行为（mock 仅覆盖无溢出与路径）；真实屏幕阅读器 / 跨浏览器矩阵；生产部署后 `/admin/system` 的 SPA fallback（与旧 `/admin/**` 路由一致，依赖 Nginx fallback）。
- **第 4b 期前端验证（2026-12-23，本机；4b 后端 legacy `MEDIA_PROCESSING_ENABLED=false`，`/api/meta/upload-rules` 已含 `mov` / `video/quicktime`）**：
  - `npm run type-check` 通过；`npm run build` 通过（`vue-tsc --noEmit && vite build`；`AdminMediaView` 16.60 kB、`AdminMediaPreview` 10.16 kB、`ProfileView` 83.68 kB；`MediaCard` / `PreviewDialog` / `UploadDialog` 已并入 `ProfileView` 对应 chunk；日志 `F:\AAALife-dev\frontend-phase4b-build.log`）。
  - **Chromium mock（`F:\AAALife-dev\tmp\fe-e2e\p4b-mock.mjs`）：92 项断言通过**。用 `page.on('request')` 统计：Owner 列表阶段 `/api/media/301|302|303/stream` 0 次、只请求 301/303 `/cover`；304 旧图仍 fallback `streamUrl`（1 次）；悬停新/旧视频卡 1.2s 内 0 次 `/stream` 且无 `<video>`；点击预览后才各请求 1 次 301/302 `/stream` 且 `video.src=streamUrl`、`poster=coverUrl`、播放说明仅 `playbackSize!=null` 出现、旧视频无 poster/无说明；关闭预览后 `<video>` 销毁且无重复 stream。Admin 列表阶段 401/402/403 视频或新图 `/stream` 0 次，401/403 请求 `/api/admin/media/{id}/cover`，402 旧视频保留 `.media-admin-card__placeholder` 且 0 img/video，404 旧图 fallback admin stream（1 次）；Admin 预览点击后 401/402 各 1 次 `/stream`、poster/播放说明/下载主文件 `href=.../download` 正确；390px 无溢出。UploadDialog：规则区显示 `MOV`、`视频 ≤ 1 GB`、「视频默认提供 720p 流畅播放版，高清版可下载」，`input[accept]` 含 `video/quicktime`，`.mov` 被识别为视频且无预校验错误。截图 6 张 `F:\AAALife-dev\tmp\fe-e2e\shots-phase4b\*chromium.png`。
  - **Firefox mock（`F:\AAALife-dev\tmp\fe-e2e\p4b_firefox.py`，Python Playwright 1.56 自带 Firefox；Node playwright-core 1.66 与本机 firefox-1495 revision 不匹配，故用 Python）：43 项断言通过**；同样的列表 0 `/stream`、cover、旧视频占位、点击预览后才请求 stream、admin cover 断言；**Firefox 中真实播放 mock webm 视频（`readyState>=1`、`currentTime>0.05s`）**；无 pageerror / console error。截图 `*firefox.png`。
  - **总览「最近上传」漏网点补改 mock（`F:\AAALife-dev\tmp\fe-e2e\p4c-overview-mock.mjs`）：45 项断言通过**。`/admin` 总览 7 条 mock 最近上传：新图 501 / 新视频 503 只请求 `/api/admin/media/{id}/cover`、0 次 `/stream`；旧图 502 无 cover 回退 admin `/stream`（1 次，原行为）；旧视频 504 / PENDING 图 505 / FAILED 视频 507 图标 fallback、0 次 cover / stream；新图 506 的 cover 404 后 `failedThumbs` → `data-thumb="failed"` 图标 fallback、**不回退 stream**、cover 仅请求 1 次；总览阶段全部 `/stream` 请求只有旧图 502；点击新视频 503 预览后才请求 1 次 `/stream`（poster=cover、播放说明、关闭后不重复）；390px 无溢出。截图 `shots-phase4b/p4c-01-admin-overview-thumbs.png`；日志 `F:\AAALife-dev\frontend-phase4b-overview-mock.log`。
  - 旧 E2E（4b legacy 后端；`PYTHONIOENCODING=utf-8`；脚本未改）：`e2e_browser_phase1.py` **89/89**、`e2e_friends_phase2.py` **45/45**、`e2e_admin_phase3.py` **59/59**；删除视频卡 `<video>` / hover 后旧断言无依赖（旧 E2E 只断言预览弹窗里的 `video.preview__video` 与 `video.apv__video`，均保留）。总览缩略图补改后 `e2e_admin_phase3.py` 再次 **59/59**（legacy，旧 `.recent-row` / `.recent-row__thumb img` 选择器保留）。本次一次通过，未触发 `serverTime` 秒边界 flake。
  - **未验证**：真实 H.264/HEVC `.mov` 上传与转码、720p playback 码率、cover 真实图片质量、复用主文件等后端产物（本地仅 legacy；mock 用 webm + 1px PNG 替代）；生产 Firefox 播放真实 H.264 流；真机 `.mov` 选择与上传；`coverUrl` 端点的真实 40402/40930/40931/40404 权限路径（沿用既有前端 40930/40931 处理）；真实图片封面失败重试；iOS 选择器体验（契约明确暂不做）。
- **第 4c 期前端验证（2026-12-23，本机；mock + 4b legacy 8080；完整记录 `F:\AAALife-dev\frontend-phase4c-report.md`）**：
  - `npm run type-check` exit 0；`npm run build` exit 0（9.65s；`ProfileView` 83.68→59.83 kB、入口 `index` 39.46→78.78 kB（上传 manager / 弹窗 / Dock 提升到全局入口）、`AdminOverviewView` 16.38 kB、`AdminMediaView` 16.57 kB 等；日志 `F:\AAALife-dev\frontend-phase4c-build.log`）。
  - **后台上传 mock（`F:\AAALife-dev\tmp\fe-e2e\p4c-bg-mock.mjs`）：74 项断言通过**（日志 `F:\AAALife-dev\frontend-phase4c-bg-mock.log`；截图 `F:\AAALife-dev\prod-shots-phase4c\p4c-01..11*.png`）。Session A（4 文件，route gate 挂起）：开始上传 → `beforeunload` 拦截 → 「后台运行」最小化（无确认、无可见 overlay、body 滚动锁解除、页面可点可滚）→ Dock `正在后台上传 0 / 4 · 0%` + progressbar → Dock 查看 / Esc / 再点「上传作品」/ X 均重开当前会话不重置（4 条仍在）→ 进入 `/admin/login` Dock 不显示但上传不断（beforeunload 仍挂起）→ 返回用户区恢复 → `/friends` Dock 保持 + 收起 pill/展开 → 释放请求 → `done`「上传完成 · 4 件」+ Toast + beforeunload 解除 → 回主页列表 4 件（onMounted）→ Dock 查看/完成清理。Session B（`bg-e.jpg` 成功 + `retry.jpg` 首次 500）：390px Dock / pill 不溢出；失败 `上传完成 · 1 件，1 件上传失败` + 重试；停留主页自动刷新 4→5；失败 Dock 关闭弹确认（取消保留）；Dock 重试 → uploading → done「上传完成 · 2 件」→ 5→6 自动刷新；完成清理 → 新会话 dropzone；仅待上传关闭丢弃且不出现 Dock。Session C（PENDING）：弹窗 `.upload-item__processing`；仅成功/处理中关闭=最小化；Dock `processing` 文案「上传成功，正在处理 1 件（稍后可见）」、无进度条/无重试、有「完成」；6→7 自动刷新；完成清理。未上传 / 完成后 `beforeunload` 不拦截。
  - 回归：4b Chromium mock **92/92**、Firefox mock **43/43**、总览 mock **45/45**（4c 后重跑）；旧 E2E（4b legacy 8080，脚本未改）：`e2e_browser_phase1.py` **89/89**（含完整上传 / 完成流程）、`e2e_friends_phase2.py` **45/45**、`e2e_admin_phase3.py` **59/59**，一次通过。
  - **未验证**：真实慢网 / 大文件 / 视频上传、断网与弱网；浏览器原生 beforeunload 弹窗本身（仅验证事件被 `preventDefault` 且完成/清理后解除；提示文案由浏览器决定）；真实刷新/关标签页中断上传；已登录 admin 页面的 Dock 隐藏（只验证了 `/admin/login` 路径与 App 分支）；多标签页 / 多会话并发（单会话设计、`runUpload` 单飞）；真实后端 PENDING→READY 轮询与 Dock processing 的衔接（mock 中 PENDING 后列表未变 READY）；Safari / iOS；硬取消 / 暂停 / 断点续传 / Service Worker（明确不做）。
- 说明：E2E 在本机真实后端 + 真实浏览器完成，但依赖本机账号/状态文件，未纳入 `frontend/` 交付物；`frontend/src` 中不写死任何测试账号/密码。

---

## 6. 已知限制与风险

1. **生产部署 SPA fallback**：history 路由需要由后端或反向代理把非 `/api`、非静态资源路径回退到 `index.html`；否则直接刷新 `/u/xxx`、`/reset-password` 会 404（开发环境 Vite 已处理）。
2. **媒体流过期**：`<img>/<video>/<a download>` 是浏览器原生请求，无法由 Axios 拦截 401。应用启动与每次 API 调用会自动 refresh；若页面长时间停留（access 30 分钟过期）且期间没有任何 API 调用，之后才懒加载的图片/视频可能失败，此时可点击卡片/预览内的「重新加载」或刷新页面（刷新会先 refresh 再加载）。下载同理，若权限被撤销/素材被删会得到服务端错误响应。
3. **跨标签页 refresh 轮换**：单标签内已做单飞（并发 401 只 refresh 一次）；但多标签页同时 refresh 时，服务端 Refresh Token 轮换可能让后到者 40103 而降级游客（未做 BroadcastChannel 跨页协调，属服务端轮换语义，第 1 期未要求）。
4. **上传中途关闭/取消（第 4c 期更新）**：关闭 / Esc / 后台运行 = 最小化弹窗，上传继续；不提供主动取消 / 暂停 / 限速；刷新或关闭标签页会中断浏览器 HTTP 上传（仅上传中 `beforeunload` 提示，文案由浏览器决定）；仅 SPA 内后台，不做分片 / 断点续传 / Service Worker Background Fetch / 浏览器后台通知；已成功入库的条目仍会存在（列表下次加载可见）。
5. **下载错误反馈**：下载走原生 `<a download>`（契约要求），无法在 JS 中读取响应错误体；权限变更/删除后下载失败可能表现为浏览器错误页/下载失败，需要刷新列表。
6. **包体积**：Element Plus 全量引入 + 图标按需引入；`element` chunk gzip 约 302 kB。第 1 期优先稳定与功能完整，后续可改为 `unplugin-vue-components` 按需引入减小体积。
7. 浏览器兼容目标为现代浏览器（`es2020`；Chrome/Edge/Safari/Firefox 近两年版本），未支持 IE。
8. 自动测试覆盖了正常流程、错误注入（409/429/401/刷新失败/网络中断/404）与移动端视口；未做真实屏幕阅读器审计与跨浏览器矩阵测试（仅 Chromium）。
9. **第 2 期好友体系范围**：不提供好友搜索、分组、备注、私信、拉黑或管理员管理；好友入口只能通过对方主页（`/u/:username`）或已有好友/申请卡片进入；移动端 360–390、平板 820 与桌面 1440 已验证，未做超宽屏/折叠屏专项。好友动作后的可见性刷新以服务端重新请求为准，网络差时以 Toast 与重试入口反馈。
10. **第 3 期管理后台范围与限制**：只读，不提供用户/素材/好友关系的修改、删除、上传、管理员注册/改密/找回密码；管理员账号仅由后端 `ADMIN_*` 环境变量初始化（单一管理员）；admin 登录限流（默认同一用户名+IP 15 分钟内 5 次失败锁定 15 分钟）由后端内存实现，前端仅展示 `retryAfterSeconds` 倒计时；管理员退出会撤销该管理员全部 refresh token 并递增 `token_version`（使其他 admin 浏览器会话失效），属单管理员设计既定语义；管理台图片/视频流同用户前台一样依赖 HttpOnly Cookie，原生媒体请求 401 无法由 Axios 拦截，预览内提供「重新加载」。管理台 `/admin/**` 的 SPA history 同样需要部署 fallback；管理台页面 noindex 不等于访问控制，权限始终由后端 `@AdminApi` 强制。E2E 为 Chromium；未做真实屏幕阅读器与跨浏览器矩阵。
11. **第 4 期媒体处理状态 / 服务器资源范围与限制**：处理状态、压缩 / 转码质量与失败原因均由后端 worker 决定，前端只按 `processStatus` / `processError` 展示并轮询（`PENDING/PROCESSING` 2.5s，`/admin/system` 30s）；`40930/40931` 在预览中通过 `GET /api/media/{id}` / `GET /api/admin/media/{id}` 详情探测（原生 `<img>/<video>` 拿不到业务码）；admin READY 卡新增「已完成」chip（契约 D 要求，旧 READY E2E 已通过）；`/admin/system` 自动刷新仅在管理台内且页面可见时运行，离开即停；流量为本地网卡计数估算，`available=false` 时页面明确降级为「流量统计暂不可用」；真实处理链路、1 GiB 上传、生产流量计量与告警邮件待 lead 在生产验证（本地只跑 legacy 回归 + mock 状态路径）；`/admin/system` 依赖 Nginx 对 `/admin/**` 的 SPA fallback（与旧管理台路由一致）；未做真实屏幕阅读器 / 跨浏览器矩阵 / 多标签页可见性联调。
12. **第 4b 期流畅播放 / 封面范围与限制**：封面、720p 播放版、高清主文件、`playbackSize` / `coverUrl` 均由后端处理与返回，前端只消费；卡片不再自动加载视频（`<video>` 仅在 PreviewDialog / AdminMediaPreview 打开时创建并请求 `streamUrl`），列表只请求 `coverUrl`；旧图片无 cover 仍回退 `streamUrl` 作缩略图（旧行为），旧视频无 cover 静态占位且不请求流；`playbackSize != null` 仅表示后端提供了默认播放流大小（复用主文件时 = `fileSize`），前端据此显示「默认流畅播放；下载为高清主文件」，不解析视频码率/分辨率；`coverUrl` 加载失败显示「封面暂时没有加载出来 / 缩略图加载失败」并支持重试（admin 旧视频占位可打开预览重试）；`cover` 端点权限（40402 / 40930 / 40931 / 40404）未在前端单独映射为专用文案（沿用 40930 / 40931 详情探测；cover 404 走通用加载失败兜底）；真实 H.264 / HEVC / `.mov` 上传转码、720p 码率、封面质量、生产 Firefox 播放真实 H.264 流待 lead 生产验证（本地 mock 使用 webm + 1px PNG，Firefox 43 项仅验证 mock 流真实播放）；Node `playwright-core` Firefox 与本机 Firefox revision 不匹配，Firefox 验证改用 Python Playwright 1.56；未做 iOS 选择器特化（契约明确暂不做）。
13. **第 4c 期应用内后台上传范围与限制**：仅 SPA 内后台（不刷新 / 不关标签页有效；刷新 / 关标签页会中断 HTTP 上传，仅上传中 `beforeunload` 提示、原生文案无法自定义）；不做分片 / 断点续传 / Service Worker Background Fetch / 后台通知；关闭弹窗不取消已发出的 HTTP 请求，硬取消 / 暂停 / 限速后续可做；上传仍占上行带宽（2Mbps 下行浏览可与上传并行，但极端弱网下可能互相影响）；管理后台不显示上传 Dock（`App.vue` admin 分支不渲染；进行中的上传不会因进入 admin 而中断）；同一时刻仅一个上传会话（`runUpload` 单飞；批量并发 2 不变）；Dock 自动展开于新一轮上传 / 出现失败，用户可随时收起为 pill；`beforeunload` 完成后 / 会话清理后移除；未做 `visibilitychange` 自动暂停、多标签同步、Safari/iOS 真机专项。

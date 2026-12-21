# AAALife · 拾光集 — 前端（第 1 期 + 第 2 期好友体系 + 第 3 期管理员后台）

> **开源仓库说明**：本仓库不包含 `.npmrc` 的本机缓存配置（原 `cache=F:/AAALife-dev/npm-cache` 已随 `.npmrc` 一起 gitignore）；克隆后 `npm install` 使用默认缓存即可，本机可用 `npm_config_cache` 环境变量覆盖。下文出现的 F 盘路径均为本机实测环境示例。

「轻量私密相册 & 短视频分享」Web 应用前端。Vue 3 + Vite + TypeScript + Vue Router（history）+ Pinia + Axios + Element Plus + @element-plus/icons-vue。

视觉主题为原创的暖纸色 / 陶土橘 / 鼠尾草绿「手账 · 拾光集」：玻璃感胶囊导航、按用户名取色的原创 SVG 风景封面、拍立得拼贴登录画报、拍立得式素材卡片与深色影院感预览舞台。未使用任何外部图片、字体 CDN 或第三方 UI 模板。

第 2 期在既有主页、素材与鉴权之上新增「好友体系」：`/friends` 好友管理页（我的好友 / 好友申请）、主页好友关系操作（加好友 / 同意 / 拒绝 / 撤销 / 删除好友）与登录用户顶部「好友」入口；好友关系决定 FRIENDS 素材是否可见，全部可见性与权限仍以后端为准。

第 3 期新增**独立管理员后台**：`/admin/login` 与 `AdminLayout` 下的 `/admin`（概览）、`/admin/users`、`/admin/media`（含 PRIVATE、图片/视频预览与下载）、`/admin/friends`；深墨 / 暖金 / 纸感视觉、独立 admin store/axios/refresh/守卫，不复用普通用户会话，用户前台不提供任何管理台入口。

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
   ├─ types/admin.ts         # docs/13（第 3 期管理员）契约类型：AdminProfileVO/AuthResult/Overview/User/Media/Friend/Apply 等
   ├─ api/
   │  ├─ http.ts             # Axios 实例、ApiError、错误归一化、401 单飞刷新 + 重试、AuthBridge
   │  ├─ auth.ts             # email-code / register / login / refresh(裸 axios) / logout / reset / change
   │  ├─ users.ts            # 资料、头像、主页、主页素材列表
   │  ├─ media.ts            # upload-rules、upload、PATCH、DELETE、详情
   │  ├─ friends.ts          # 第 2 期：好友列表/申请/关系状态、发送/同意/拒绝/撤销/删除好友
   │  └─ admin.ts            # 第 3 期：独立 adminHttp、AdminAuthBridge、admin refresh 裸请求、认证/总览/用户/素材/好友/申请 API
   ├─ stores/
   │  ├─ index.ts            # 共享 Pinia 实例
   │  ├─ auth.ts             # 用户会话：accessToken 仅内存、initialized、单飞 refreshSession、login/register/logout/changePassword
   │  └─ admin.ts            # 第 3 期管理员会话（独立）：admin accessToken 仅内存、单飞 refreshSession、initialize、login/logout
   ├─ router/
   │  ├─ index.ts            # history 路由；/friends requiresAuth；/admin/** 独立 requiresAdmin 守卫；标题/robots/滚动策略
   │  └─ redirect.ts         # 用户安全 redirect + 管理员安全 redirect（仅 /admin 开头且排除 /admin/login）
   ├─ composables/           # 验证码 60s 倒计时、退出登录、修改密码弹窗单例
   ├─ utils/                 # 时间/大小/校验/可见范围/剪贴板/下载等 + friends.ts + admin.ts（标签/样式/查询解析）+ robots.ts
   ├─ styles/                # tokens、base、element、auth、dialogs，以及 admin.css（第 3 期深墨/暖金管理台样式）
   ├─ layouts/
   │  └─ AdminLayout.vue     # 第 3 期管理台独立布局：侧栏/移动端横向导航、管理员、退出、返回用户版、只读标识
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
      ├─ MediaCard.vue       # 素材卡片：lazy 图片 / 视频首帧与悬停静音预览、三档快捷改权限、编辑/删除/下载
      ├─ VisibilityPicker.vue / VisibilityIcon.vue  # 三档可见范围选择器（PA 键盘方向键、radio 语义）
      ├─ PreviewDialog.vue   # 图片/视频预览：左右分栏、← → 切换、信息、下载、关闭销毁
      ├─ UploadDialog.vue    # 批量上传：规则、预校验、逐条可见范围、并发 2、进度、失败重试
      ├─ EditProfileDialog.vue / EditMediaDialog.vue / ChangePasswordDialog.vue
      ├─ PaginationBar.vue   # 自定义分页（桌面页码 / 手机「第 x / y 页」）
      ├─ EmptyState.vue      # 空/筛选无结果/网络错误/404/私密 的原创插画空态
      ├─ MediaGridSkeleton.vue
      └─ admin/
         ├─ AdminPagination.vue # 管理台深墨/暖金分页（桌面页码 + 手机第 x/y 页 + 总数）
         ├─ AdminState.vue      # 管理台深色空态 / 筛选无结果 / 错误态
         └─ AdminMediaPreview.vue # 素材只读预览弹窗（图片/视频 admin streamUrl、元信息、下载原文件、失败重试、焦点/滚动/Esc）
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
| `/admin` | `AdminLayout` → `AdminOverviewView`（`requiresAdmin`）：游客/普通用户 → `/admin/login?redirect=/admin`；子路由 `/admin/users`、`/admin/media`、`/admin/friends`、管理台 404 |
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
- 素材卡片：图片 `<img loading="lazy" :src="streamUrl">`；视频 `<video preload="metadata" muted playsinline :src="streamUrl">` 展示首帧 + 播放标识，桌面端悬停静音预览（`prefers-reduced-motion` 下不自动播放），点击打开预览；首帧加载失败有「重新加载」兜底。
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
- **AdminOverviewView**：`GET /api/admin/overview` 全部字段（用户总数/普通用户/管理员/7 日新增、素材总数/图片/视频/占用空间、公开/仅好友/私密、好友对数、待处理/总申请数、服务器时间原值与中文格式）；最近上传 5 条（`GET /api/admin/media?page=1&size=5&sort=NEWEST`，缩略/类型/标题/所属用户/时间/可见性，可预览）；快捷入口（用户总览 / 全部素材 / 好友关系）；刷新按钮；首屏骨架、总览失败错误重试、局部刷新失败行内提示 + 重试。
- **AdminUsersView**：`GET /api/admin/users`，搜索（用户名/昵称/邮箱，`keyword`）、分页（`page`，`size=20`）同步 URL；列：头像/昵称/@username/邮箱/角色徽章/素材数/好友数/注册时间/查看素材；点击「查看素材」→ `/admin/media?userId=<id>`；桌面 table + ≤760 移动端卡片；只读（无编辑/禁用/删除）；骨架/空态/筛选空态/错误重试。
- **AdminMediaView**：`GET /api/admin/media`；关键词、所属用户（从用户页带入 `userId`，显示含昵称/ID 的 chip 可清除）、可见性（全部/PUBLIC/FRIENDS/PRIVATE）、类型（全部/图片/视频）、排序（最新/最早）、分页全部同步 URL（`keyword/userId/visibility/type/sort/page`，刷新保持）；**管理员可见全部三档（含 PRIVATE）**；卡片展示缩略图（图片 admin `streamUrl` `<img>`，视频占位/提示）、标题、类型/大小、可见性 chip、所属用户、上传时间；操作「预览」「下载原文件」；`清空全部筛选` 在任意筛选/排序生效时出现。只读：无上传/编辑/删除按钮。
- **AdminMediaPreview**：只读弹窗（`role=dialog`、`aria-modal`），图片 `<img :src="streamUrl">` / 视频 `<video controls playsinline preload="metadata" :src="streamUrl">`，依赖 `admin_access_token` Cookie（Path=/api/admin）访问 `/api/admin/media/{id}/stream`；显示标题、描述、所属用户（头像/昵称/@username/邮箱，可跳该用户素材）、ID、类型/MIME、可见性、文件大小、原始文件名、上传/更新时间；「下载原文件」用 `downloadUrl`；图片/视频加载失败均有「重新加载」；遮罩/关闭按钮/Esc 关闭，打开锁 body 滚动并管理焦点；桌面两栏、移动端上下堆叠。
- **AdminFriendsView**：两个 Tab `好友关系 / 好友申请` 与 `?tab=applies` 同步（默认关系；切回去掉 `tab`；支持刷新保持与左右方向键）；公共搜索（匹配双方用户名/昵称/邮箱）与分页同步 URL。关系：`GET /api/admin/friends`（每对仅一条去重，`userA ↔ userB` 头像/昵称/@username/邮箱 + 成为好友时间 + 关系 ID）；申请：`GET /api/admin/friend-applies`，状态筛选 `PENDING/ACCEPTED/REJECTED/CANCELLED`（全部状态可查）、显示 from → to、状态 chip（待处理/已同意/已拒绝/已撤销）、申请/更新时间；搜索、状态、分页均同步 URL 并支持刷新保持。桌面 table + ≤760 卡片；只读，无同意/拒绝/撤销/删除操作按钮；骨架/空/筛选空/错误重试。
- **可访问性 / 响应式**：管理台全部图标按钮含 `aria-label`/`title`，Tab 使用 `role=tablist/tab/tabpanel` + `aria-selected/aria-controls`，分页按钮「上一页/下一页/第 N 页」，可编辑区域 `focus-visible` 金色描边，`aria-live` 列表状态；`prefers-reduced-motion` 关闭过渡/骨架动画；1440 / 390 / 360 宽度验证无横向溢出，移动端列表为单列卡片、筛选控件自适应；无 `v-html`、无外部资源。

### 批量上传弹窗（本人）

- 打开即 `GET /api/meta/upload-rules`；加载中 / 失败+重新加载；规则全部来自接口（扩展名、图片/视频上限、`maxBatchCount`、`accept`），`videoMaxBytes=-1` 视为不限。
- 选择/拖拽多文件：空文件、缺失/不支持扩展名、超过大小上限均生成带错误信息的条目并阻止开始上传；单次最多 `maxBatchCount`（20），**超出整批不接受**并提示；重复文件跳过。
- 逐条：文件缩略图/类型/大小/错误、可编辑标题（默认原文件名去扩展名，截断 100）与描述、**必选三档可见范围**（初始均未选；未全部选择时主按钮禁用并提示具体数量）。
- 上传：每文件一次 `POST /api/media`（multipart：`file`、`visibility`、`title`、`description`；标题留空时按契约不传/由后端取原文件名），worker 池并发上限 2；每项进度条 / 百分比、成功 / 失败状态、失败原因；整体进度（正在上传 x / n · %）。
- 一轮全部结束后（即使有失败）刷新父级列表（`NEWEST` 且不在第 1 页时回到第 1 页）；失败项保留并可单项重试或「重试失败项」；服务端 415 等错误原样展示。全部成功后主按钮变「完成」。
- 上传中禁止关闭（X / ESC / 遮罩），不提供中途取消请求；有失败项时关闭会二次确认；关闭/销毁时回收 objectURL。
- 上传后条目、列表与后端状态一致（E2E 验证 multipart 字段、并发峰值 2、失败重试、fake.jpg 415、20 个上限、空文件/超限预校验）。

### 预览弹窗

- 桌面左右分栏（深色舞台 + 米白信息面板），移动端上下堆叠；关闭即销毁（`destroy-on-close` + `v-if`），视频停止播放。
- 图片大图 / `<video controls playsinline :src="streamUrl">` 可实际播放；支持同一页内上一份 / 下一份按钮与 `←` `→` 键盘切换（焦点在 video/输入框时不拦截）；`Esc` / 遮罩 / 关闭按钮均可关闭。
- 信息：标题、描述（保留换行）、上传者（头像 + 昵称 + @username，可点进主页）、上传时间、**仅本人可见的可见范围**、文件大小、原始文件名；所有用户都有「下载原文件」按钮（权限由后端判定）。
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
- 说明：E2E 在本机真实后端 + 真实浏览器完成，但依赖本机账号/状态文件，未纳入 `frontend/` 交付物；`frontend/src` 中不写死任何测试账号/密码。

---

## 6. 已知限制与风险

1. **生产部署 SPA fallback**：history 路由需要由后端或反向代理把非 `/api`、非静态资源路径回退到 `index.html`；否则直接刷新 `/u/xxx`、`/reset-password` 会 404（开发环境 Vite 已处理）。
2. **媒体流过期**：`<img>/<video>/<a download>` 是浏览器原生请求，无法由 Axios 拦截 401。应用启动与每次 API 调用会自动 refresh；若页面长时间停留（access 30 分钟过期）且期间没有任何 API 调用，之后才懒加载的图片/视频可能失败，此时可点击卡片/预览内的「重新加载」或刷新页面（刷新会先 refresh 再加载）。下载同理，若权限被撤销/素材被删会得到服务端错误响应。
3. **跨标签页 refresh 轮换**：单标签内已做单飞（并发 401 只 refresh 一次）；但多标签页同时 refresh 时，服务端 Refresh Token 轮换可能让后到者 40103 而降级游客（未做 BroadcastChannel 跨页协调，属服务端轮换语义，第 1 期未要求）。
4. **上传中途关闭/取消**：上传中禁止关闭窗口，但不支持主动取消/中断正在发送的请求；若浏览器后退等强制卸载，已成功入库的条目仍会存在（列表下次加载可见）。
5. **下载错误反馈**：下载走原生 `<a download>`（契约要求），无法在 JS 中读取响应错误体；权限变更/删除后下载失败可能表现为浏览器错误页/下载失败，需要刷新列表。
6. **包体积**：Element Plus 全量引入 + 图标按需引入；`element` chunk gzip 约 302 kB。第 1 期优先稳定与功能完整，后续可改为 `unplugin-vue-components` 按需引入减小体积。
7. 浏览器兼容目标为现代浏览器（`es2020`；Chrome/Edge/Safari/Firefox 近两年版本），未支持 IE。
8. 自动测试覆盖了正常流程、错误注入（409/429/401/刷新失败/网络中断/404）与移动端视口；未做真实屏幕阅读器审计与跨浏览器矩阵测试（仅 Chromium）。
9. **第 2 期好友体系范围**：不提供好友搜索、分组、备注、私信、拉黑或管理员管理；好友入口只能通过对方主页（`/u/:username`）或已有好友/申请卡片进入；移动端 360–390、平板 820 与桌面 1440 已验证，未做超宽屏/折叠屏专项。好友动作后的可见性刷新以服务端重新请求为准，网络差时以 Toast 与重试入口反馈。
10. **第 3 期管理后台范围与限制**：只读，不提供用户/素材/好友关系的修改、删除、上传、管理员注册/改密/找回密码；管理员账号仅由后端 `ADMIN_*` 环境变量初始化（单一管理员）；admin 登录限流（默认同一用户名+IP 15 分钟内 5 次失败锁定 15 分钟）由后端内存实现，前端仅展示 `retryAfterSeconds` 倒计时；管理员退出会撤销该管理员全部 refresh token 并递增 `token_version`（使其他 admin 浏览器会话失效），属单管理员设计既定语义；管理台图片/视频流同用户前台一样依赖 HttpOnly Cookie，原生媒体请求 401 无法由 Axios 拦截，预览内提供「重新加载」。管理台 `/admin/**` 的 SPA history 同样需要部署 fallback；管理台页面 noindex 不等于访问控制，权限始终由后端 `@AdminApi` 强制。E2E 为 Chromium；未做真实屏幕阅读器与跨浏览器矩阵。

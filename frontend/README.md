# AAALife · 拾光集 — 前端（第 1 期 + 第 2 期好友体系）

> **开源仓库说明**：本仓库不包含 `.npmrc` 的本机缓存配置（原 `cache=F:/AAALife-dev/npm-cache` 已随 `.npmrc` 一起 gitignore）；克隆后 `npm install` 使用默认缓存即可，本机可用 `npm_config_cache` 环境变量覆盖。下文出现的 F 盘路径均为本机实测环境示例。

「轻量私密相册 & 短视频分享」Web 应用前端。Vue 3 + Vite + TypeScript + Vue Router（history）+ Pinia + Axios + Element Plus + @element-plus/icons-vue。

视觉主题为原创的暖纸色 / 陶土橘 / 鼠尾草绿「手账 · 拾光集」：玻璃感胶囊导航、按用户名取色的原创 SVG 风景封面、拍立得拼贴登录画报、拍立得式素材卡片与深色影院感预览舞台。未使用任何外部图片、字体 CDN 或第三方 UI 模板。

第 2 期在既有主页、素材与鉴权之上新增「好友体系」：`/friends` 好友管理页（我的好友 / 好友申请）、主页好友关系操作（加好友 / 同意 / 拒绝 / 撤销 / 删除好友）与登录用户顶部「好友」入口；好友关系决定 FRIENDS 素材是否可见，全部可见性与权限仍以后端为准。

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
├─ index.html                # 中文 lang / viewport / theme-color / SVG favicon
├─ vite.config.ts            # Vue 插件、@ 别名、0.0.0.0:5173、/api 代理、分包
├─ tsconfig.json             # strict + noUnusedLocals + Bundler resolution
├─ public/favicon.svg        # 品牌标记 favicon（原创 SVG）
└─ src/
   ├─ main.ts                # 挂载、Element Plus 中文包、注入 HTTP 鉴权桥、启动 refresh
   ├─ App.vue                # 氛围背景、启动引导、顶部导航/页脚、路由过渡、全局修改密码弹窗
   ├─ env.d.ts
   ├─ types/api.ts           # 严格按 docs/02（第 1 期）与 docs/10（第 2 期好友）契约声明的 VO / Payload 等
   ├─ api/
   │  ├─ http.ts             # Axios 实例、ApiError、错误归一化、401 单飞刷新 + 重试、AuthBridge
   │  ├─ auth.ts             # email-code / register / login / refresh(裸 axios) / logout / reset / change
   │  ├─ users.ts            # 资料、头像、主页、主页素材列表
   │  ├─ media.ts            # upload-rules、upload、PATCH、DELETE、详情
   │  └─ friends.ts          # 第 2 期：好友列表/申请/关系状态、发送/同意/拒绝/撤销/删除好友
   ├─ stores/
   │  ├─ index.ts            # 共享 Pinia 实例
   │  └─ auth.ts             # accessToken 仅内存、user、initialized、单飞 refreshSession、initialize、login/register/logout/changePassword
   ├─ router/
   │  ├─ index.ts            # history 路由（含 /friends requiresAuth + 登录 redirect 回跳）、root 重定向、标题、滚动策略
   │  └─ redirect.ts         # 仅允许站内相对路径的安全 redirect（防开放重定向）
   ├─ composables/           # 验证码 60s 倒计时、退出登录、修改密码弹窗单例
   ├─ utils/                 # 时间/大小格式化、校验规则、可见范围常量、剪贴板、下载、头像校验、字段错误映射、好友确认框/动作类型
   ├─ styles/                # tokens 设计变量、base 基础与响应式栅格、element 主题覆盖、auth 表单、dialogs 弹窗排版
   ├─ views/
   │  ├─ LoginView.vue       # 登录 / 注册双 Tab（与 ?tab=register 同步；发送验证码倒计时；字段错误）
   │  ├─ ResetPasswordView.vue # 忘记密码（RESET_PASSWORD 验证码；中性提示；成功回登录）
   │  ├─ ProfileView.vue     # 统一主页：本人 / 他人 / 游客；筛选、排序、分页、编辑、删除、预览；第 2 期好友状态与操作
   │  ├─ FriendsView.vue     # 第 2 期好友管理：我的好友 / 好友申请（?tab=requests）；骨架/空/错态、响应式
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
      └─ MediaGridSkeleton.vue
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

### 设计 / 响应式 / 可访问性

- 设计语言：暖纸底 + 陶土橘主色 + 鼠尾草/蜜金/暮粉/海盐辅助色；`STKaiti/KaiTi` 中文标题 + Georgia 西文衬线 + 系统无衬线正文；大圆角卡片、暖棕柔和阴影、颗粒与渐变氛围、原创 SVG 插画（封面 5 套按用户名稳定取色、空态 5 种、品牌标记、拍立得拼贴）。
- 响应式断点：素材栅格桌面 4 列（>1100px）→ 平板/中屏 3 列（≤1100px）→ 手机 2 列（≤760px，≤360px 缩间距）；顶部导航收为头像胶囊；hero 操作区 2 列/整行；弹窗 `min(…, 96vw)`、移动端紧凑圆角/内边距并在内部滚动；`el-dialog` 头尾固定、上传列表独立滚动。已在 1440、820、390 宽度验证无横向溢出。
- 可访问性：语义化 `header/main/nav/section/article/dl`、跳过导航链接、表单 label+错误 `aria`、`role=radiogroup/radio` + 方向键、`aria-pressed` 筛选、进度 `role=progressbar`、`aria-live` 状态提示、图标按钮 `aria-label`/`title`、可见 `:focus-visible`、`prefers-reduced-motion` 降级、头像/图片 alt。所有用户内容只用 `{{ }}` 插值，**不使用 `v-html`**。
- 交互细节：按钮 loading、提交防重、关闭忙碌保护、空/错/骨架/Toast 反馈、成功操作 ElMessage、失败有内联或消息提示。

---

## 4. 与契约的对照与特别说明

- 接口字段严格按 [`docs/02-接口文档-第1期.md`](../docs/02-接口文档-第1期.md) 与 [`docs/10-第2期-好友体系.md`](../docs/10-第2期-好友体系.md)：`ApiResponse{code,message,data}`、`AuthResult{accessToken,tokenType,expiresIn,user}`、`UserPrivateVO/UserPublicVO`、`MediaVO`、`PageResult`、`UploadRules` 等；第 2 期 `FriendVO`、`FriendApplyVO{fromUser,toUser,...}`、`FriendUserBriefVO`、`FriendStatusVO{status,pendingRequestId,becameFriendsAt}`、`GET /friends`→`{items,total}`、`GET /friends/requests`→`{incoming,outgoing}`；无自造字段（仅前端本地状态字段不入接口）。
- 列表接口不传非法枚举；`type/sort/page/size` 与契约一致（`size=12`）；所有请求由 `/api` 开头，经 Vite 代理同源。
- `PATCH /api/media/{id}` 在编辑弹窗与快速改可见范围时始终发送完整三字段。
- 上传：文件表单顺序 `file → visibility → title → description`；标题空白时不传，让后端按原文件名兜底；描述为空串也显式传；不并发超过 2。
- 下载与预览流：不拼 token、不走 fetch/Blob；直接使用后端 `streamUrl/downloadUrl`，依赖同源 HttpOnly `access_token` Cookie。
- 主页地址复制使用 `location.origin + homepagePath`（`homepagePath` 缺失时回退 `/u/{username}`）。
- 第 2 期删除好友路径参数是**对方 userId**（`DELETE /api/friends/{userId}`），不是申请 id / 关系 id；同意/拒绝/撤销均为 `POST /friends/requests/{id}/accept|reject|cancel`；发送申请 `POST /friends/requests {toUserId}`；链接与展示统一使用接口返回的 username（保留大小写）、路径 `/u/{username}` 由后端大小写不敏感匹配。
- 不把 409/403/404 当普通前端校验：服务端 `message` 原样展示后重拉 `profile + friend status + 素材列表` 或两个申请列表，状态机以服务端结果为准；`pendingRequestId` 缺失时不盲发动作，提示「好友申请状态已变化，正在刷新…」并重拉状态。
- 未实现（按契约不属于第 1 期 / 第 2 期任务范围）：评论、点赞、收藏、私信、好友搜索/分组/拉黑、管理员后台；好友体系只实现 docs/10 的好友列表、申请收发/处理/撤销、关系状态与主页操作；也未做前端伪权限矩阵（只按 `isSelf`/登录态/`status` 显示控件，全部数据由后端过滤/鉴权）。
- 头像大小限制（50 MiB、5 种图片格式）来自接口文档固定规则（不包含在 `upload-rules` 中），前端 `utils/avatar.ts` 硬编码预校验，最终以后端为准。

---

## 5. 验证记录

构建：

- `npm run type-check`（`vue-tsc --noEmit`）通过（第 2 期最终改动后再次通过）。
- `npm run build`（`vue-tsc --noEmit && vite build`）通过；第 2 期最终产物 `frontend/dist`（22 个文件，约 1.76 MB；主 `element` chunk 934 kB / gzip 302 kB，`vendor` 177 kB / gzip 67 kB；`FriendsView` 懒加载 JS 18.25 kB + CSS 16.95 kB，`ProfileView` 懒加载 JS 79.31 kB + CSS 54.65 kB）；新增 `/friends` 路由为独立懒加载 chunk。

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

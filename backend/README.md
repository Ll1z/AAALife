# 半亩 后端（第 1–4 期：基础 + 好友体系 + 管理员后台 + 媒体处理/资源告警/欢迎邮件 + 4b 流畅播放/封面/MOV）（Spring Boot 3 + MyBatis-Plus + MySQL 8 + JWT）

> **开源仓库说明**：本仓库不包含 `.env` 与 `.mvn/maven.config`（后者是本机把 Maven repo 指向 F 盘 `F:/AAALife-dev/m2repo` 的私有配置，已 gitignore）。克隆后直接 `mvn -q -DskipTests package` 即可使用默认 Maven 仓库；下文出现的 F 盘路径均为本机实测环境示例。

> 范围：邮箱验证码、注册/登录/刷新/退出/改密/重置、个人资料/头像/公开主页、素材上传/详情/stream(Range)/download/PATCH/DELETE、三档可见权限、上传规则；第 2 期好友体系；第 3 期管理员独立认证与只读管理后台（总览/用户/全部素材含 PRIVATE/好友关系/好友申请/预览下载）。
> 第 2 期好友接口已合入（`/api/friends/**`）；第 3 期管理后台已合入（`/api/admin/**` + `/api/admin/auth/**`）；`friend_relation` 已用于权限判断，管理员 `ADMIN` 旁路已由管理端只读接口实际使用。
>
> **安全整改（task-4 / 审查 H-01、M-01、M-02）已合入**：邮箱 NFKC+strip+lower 规范化 + `utf8mb4_bin` 精确匹配、RESET 验证码绑定库中 `user.getEmail()`；multipart `resolve-lazily` + 容器硬上限；Access JWT 携带 `token_version`（退出/改密/重置后旧 Access 立即 40102，其他会话可用有效 Refresh 恢复）。详见 §7、§8.1、§9、§10。
>
> **第 2 期好友体系（task-5）已合入**：`/api/friends` 全套接口（好友列表/待处理申请/关系状态/发送/同意/拒绝/撤销/删除好友），严格按 `docs/10-第2期-好友体系.md` 的状态机、错误码与并发要求实现；`FRIENDS` 可见性仍由 `MediaPermissionService` 实时读 `friend_relation`（接受后立即可见、删除后立即失效，未改权限函数）。详见 §7.6、§8.2、§9、§10。
>
> **第 3 期管理员后台（task-8）已合入**：独立 `admin_access_token` / `admin_refresh_token` Cookie 与管理员登录/刷新/退出、两层内存登录限流（账号键按解析后 uid、可信客户端 IP、per-IP 5 次 + 账号级 20 次）、只读总览/用户/全部素材（含 PRIVATE）/好友/好友申请、管理员 stream/download（复用 Range 逻辑、no-store）、全接口 no-store。安全修复见 §7.7、§8.3、§9、§10。
>
> **第 4 期已合入**：① 媒体压缩/转码流水线（上传返回 PENDING → 进程内 worker 轮询：图片 ImageMagick 长边 1920/去 EXIF/按格式质量；视频 ffprobe+ffmpeg 1080p/30fps/CRF25/H.264 High/AAC128k/faststart/去元数据；`process_status` 状态机与访问语义；`MEDIA_PROCESSING_ENABLED=false` 为 legacy 兼容）；② 注册欢迎邮件（SMTP 开启时事务 afterCommit 后 best-effort 发送；失败不影响注册）；③ `GET /api/admin/system` 服务器资源 + 存储/流量告警阈值 + 每 5 分钟定时告警邮件（同 key+level cooldown、切换 level 立即发）。详见 §11。
>
> **第 4b 期已合入（2026-12-23）**：新上传视频双产物——**main**（1080p 主文件，download；H.264+yuv420p+≤1080p+≤30fps+AAC/无音轨时仅 remux copy 不重编码）+ **playback**（默认 720p ≈1.5Mbps，stream；main ≤720p 且总码率 ≤1.5Mbps 时复用 main，`playback_key=storage_key`）+ **cover**（视频从 main 抽帧、图片从 main 生成 640 JPEG）；playback/cover 失败 best-effort 降级，仅 main 失败才 FAILED；`stream`=默认播放流、`download`=main；新增 `/api/media/{id}/cover`、`/api/admin/media/{id}/cover`；支持 `.mov`（`video/quicktime`，H.264 只 remux、HEVC 转 H.264）；`MediaVO`/`AdminMediaVO` 末尾加 `playbackSize`/`coverUrl`；admin `mediaBytes` 去重计 main+独立 playback+cover；`sql/04_phase4b_playback_cover.sql`（旧行全 NULL 不动，现有 id17/id18 不重处理）。详见 §12。

## 1. 技术栈与要求

| 项 | 版本 / 说明 |
|---|---|
| JDK | 本机 `C:\Users\L1z\.jdks\openjdk-23`，编译 target `17`（`maven.compiler.release=17`） |
| Maven | 3.9.8；**依赖仓库必须用 F 盘**：`F:/AAALife-dev/m2repo`（C 盘空间很小） |
| Spring Boot | 3.4.13（web / validation / mail / jdbc） |
| MyBatis-Plus | 3.5.12 + `mybatis-plus-jsqlparser:3.5.12`（分页插件必需） |
| JWT | jjwt 0.12.6（api/impl/jackson），HS256 |
| 密码学 | 仅 `spring-security-crypto` 的 BCrypt（不引入 Spring Security 完整安全链） |
| 数据库 | MySQL 8.0.30 @ `127.0.0.1:3307`，库 `media_share`，账号见仓库根 `.env` |
| 邮件 | `spring-boot-starter-mail`（`SimpleMailMessage`）；`SMTP_ENABLED=false` 时只打日志 |
| 其它 | Lombok 1.18.36（JDK 23 注解处理，`annotationProcessorPaths` 显式配置） |

## 2. 配置加载（`application.yml`）

- `spring.config.import: optional:file:../.env[.properties],optional:file:.env[.properties]`
  - 在 `backend/` 目录启动（`mvn spring-boot:run` 或 `java -jar target/aaalife-backend.jar`）→ 读 `../.env`；
  - 在仓库根目录启动 `java -jar backend/target/aaalife-backend.jar` → 读 `.env`（已用 8084 临时实例实测：DB 3307 / uploadDir / AdminInitializer 均正确，日志写入 `backend/logs/root-run.log`）。
- `.env` 是 `UPPER_SNAKE_CASE`，而 Spring 的 relaxed binding 不保证把导入的普通属性映射到 `server.port` / `spring.datasource.url`。
  因此 `application.yml` 中显式用占位符映射：`${SERVER_PORT:8080}`、`${DB_URL:...}`、`${JWT_SECRET:}` … 同时兼容真实环境变量（环境变量优先于 `.env`）。
- **真实环境变量可覆盖 `.env`**（例如临时换端口/上限：`$env:SERVER_PORT=8081`），已实测。
- 关键配置项：`SERVER_PORT`、`DB_URL/DB_USERNAME/DB_PASSWORD`、`JWT_SECRET`（≥32 字节，启动校验）、`JWT_ACCESS_TTL_SECONDS`(1800)、`JWT_REFRESH_TTL_SECONDS`(604800)、`COOKIE_SECURE`、`CORS_ALLOWED_ORIGINS`、`UPLOAD_DIR`、`IMAGE_MAX_BYTES`(第 4 期默认 **20MiB=20971520**)、`VIDEO_MAX_BYTES`(第 4 期默认 **1GiB=1073741824**，-1 仅取消业务层视频上限)、`MAX_BATCH_COUNT`(20)、`UPLOAD_HARD_MAX_BYTES`(第 4 期默认 **1073741824**)、`UPLOAD_HARD_MAX_REQUEST_BYTES`(第 4 期默认 **1090519040** = 1GiB+16MiB)、`SMTP_ENABLED`、`MAIL_*`、`FEEDBACK_EMAIL`、`ADMIN_*`、`EMAIL_CODE_TTL_SECONDS`(600)、`EMAIL_CODE_COOLDOWN_SECONDS`(60)、`EMAIL_CODE_MAX_ATTEMPTS`(5)、`MULTIPART_TEMP_DIR`；第 4 期新增 `MEDIA_*`、`TRAFFIC_STATE_FILE`、`STORAGE_*`、`TRAFFIC_*`、`ALERT_*`、`APP_VERSION`（见 §11 与 `.env.example`）。
- **multipart 防护（安全审查 M-01）**：
  - `spring.servlet.multipart.resolve-lazily: true`：multipart 延迟到鉴权拦截器通过后才解析；匿名上传在 401 之前不会落盘。
  - 容器级硬上限：`max-file-size: ${UPLOAD_HARD_MAX_BYTES:1073741824}`、`max-request-size: ${UPLOAD_HARD_MAX_REQUEST_BYTES:1090519040}`（第 4 期默认 1GiB / 1GiB+16MiB；超限在解析阶段被拒绝，由全局异常处理转成 41300）。业务层 `IMAGE_MAX_BYTES`(20MiB) / `VIDEO_MAX_BYTES`(1GiB) 校验保留，更小者先生效。
  - **`VIDEO_MAX_BYTES=-1` 与硬上限的关系**：`-1` 只取消“业务层视频上限”，**不能突破容器硬上限**。默认 `UPLOAD_HARD_MAX_BYTES=1073741824`（1GiB）、`UPLOAD_HARD_MAX_REQUEST_BYTES=1090519040`（文件 + multipart 头尾/文本字段，预留 16MiB）。若要真正允许 >1GiB 上传，必须同步调大这两个硬上限；`/api/meta/upload-rules` 仍按 `VIDEO_MAX_BYTES` 原值返回（契约字段不变）。
  - 大文件临时目录：`spring.servlet.multipart.location=${MULTIPART_TEMP_DIR:F:/AAALife-dev/multipart-tmp}`，启动时由 `StorageInitializer` 自动 `createDirectories`；`file-size-threshold=0`（直接落盘，不占堆内存）。脚本另带 `-Djava.io.tmpdir=F:/AAALife-dev/tmp`，避免 Tomcat/Maven 使用 C 盘临时目录。
- 上传根目录在启动时解析为绝对路径并创建；所有媒体/头像只存到该目录，**不配置静态资源直出**。
- 日志：`logging.file.name=${LOG_FILE:logs/aaalife-backend.log}`（相对当前工作目录；`backend/` 下启动即 `backend/logs/aaalife-backend.log`），同时输出控制台。

## 3. 构建与启动

> **Windows PowerShell 5.1 注意**：未加引号的 `-Dmaven.repo.local=F:/...` 会被 PS 5.1 按 `.` 拆成多个参数（报 `No plugin found for prefix '.repo.local=F'`）。
> 解决：给整个参数加引号，或直接不传（`backend/.mvn/maven.config` 已固定 `-Dmaven.repo.local=F:/AAALife-dev/m2repo`），或改用 `cmd /c`。
> `.mvn/maven.config` 存在时 `mvn -q -DskipTests package` 直接可用（已实测）。

```powershell
$env:JAVA_HOME = 'C:\Users\L1z\.jdks\openjdk-23'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location 半亩\backend

# 方式 A（推荐）：构建脚本（内部已加引号传 repo，跳过测试）
powershell -ExecutionPolicy Bypass -File scripts\build.ps1
# 等价手写：
mvn '-Dmaven.repo.local=F:/AAALife-dev/m2repo' -q -DskipTests package

# 方式 B：后台启动打包产物（等待就绪 + AdminInitializer 完成）
powershell -ExecutionPolicy Bypass -File scripts\start.ps1            # 默认读 .env 的 SERVER_PORT=8080
powershell -ExecutionPolicy Bypass -File scripts\status.ps1
powershell -ExecutionPolicy Bypass -File scripts\stop.ps1

# 方式 C：手工运行打包产物（在 backend/ 下）
& 'C:\Users\L1z\.jdks\openjdk-23\bin\java.exe' '-Djava.io.tmpdir=F:/AAALife-dev/tmp' -Dfile.encoding=UTF-8 -jar target\aaalife-backend.jar

# 方式 D：Maven 直接运行（在 backend/ 下；已验证 .env 加载、管理员跳过覆盖）
mvn -q -DskipTests spring-boot:run
#   （已用 SERVER_PORT=8081、LOG_FILE=logs/springboot-run.log 实测，未占用 8080）
```

- `scripts\start.ps1` / `stop.ps1` / `status.ps1` 已保存为 **UTF-8 with BOM**（Windows PowerShell 5.1 才能正确解析中文）；编辑时请保持 BOM。
- **Windows 文件锁**：8080 运行中时 `target\aaalife-backend.jar` 被 JVM 占用，重新 `mvn package` 可能无法覆盖 jar。先 `scripts\stop.ps1` 再构建/重启。
- 当前交付时运行状态见文末 §9。

## 4. 日志取验证码（本地联调）

`SMTP_ENABLED=false` 时不发真实邮件，后端日志会打印（**仅在服务端日志，绝不出现在 HTTP 响应**）：

```
[AAALIFE_EMAIL_CODE] purpose=REGISTER email=alice@example.com code=123456 expiresInSeconds=600 (SMTP_ENABLED=false，仅本地日志)
```

```powershell
Select-String -Path backend\logs\aaalife-backend.log -Pattern '\[AAALIFE_EMAIL_CODE\]' -Encoding UTF8 | Select-Object -Last 5
```

`SMTP_ENABLED=true` 时通过 Spring Mail 真实发送（`MAIL_HOST/PORT/USERNAME/PASSWORD/FROM/SSL`）；发送失败：作废刚生成的码、返回 `500 / 50000`（消息“验证码发送失败，请稍后重试”），不泄露异常/主机。**真实 SMTP 成功投递未实测（无可用邮箱凭证），失败路径已实测。**

## 5. 目录结构

```
backend/
├── pom.xml
├── .mvn/maven.config                 # -Dmaven.repo.local=F:/AAALife-dev/m2repo + UTF-8
├── src/main/resources/application.yml
├── src/main/java/com/aaalife/
│   ├── AAALifeApplication.java
│   ├── common/       ApiResponse/ErrorCode/BusinessException/GlobalExceptionHandler/PageResult/
│   │                 FieldErrorCollector/TimeUtils/TextUtils/FileNameUtils/RangeNotSatisfiableException/
│   │                 MultipartUtils/EmailNormalizer（H-01 统一邮箱规范化）
│   ├── config/       AppProperties/JacksonConfig/MybatisPlusConfig/CorsConfig/WebConfig/
│   │                 StorageInitializer/AdminInitializer/StartupReporter
│   ├── controller/   AuthController/UserController/MediaController/MetaController/ApiErrorController/FriendController/
│   │                 AdminAuthController/AdminController
│   ├── domain/       User/Media/UserRefreshToken/EmailVerificationCode/FriendRelation/FriendApply + 枚举
│   │                 （Role/Visibility/MediaKind/EmailPurpose/FriendApplyStatus）
│   ├── dto/          auth / user / media / friend / admin（请求 DTO + VO records）
│   ├── mapper/       UserMapper/MediaMapper/UserRefreshTokenMapper/EmailVerificationCodeMapper/FriendRelationMapper/FriendApplyMapper/
│   │                 AdminQueryMapper（管理员只读统计/列表/详情/关键词转义/分页）
│   ├── security/     JwtService/JwtAuthenticationFilter/AuthInterceptor/AuthCookieService/AuthContext/
│   │                 PasswordService/TokenHasher/@PublicApi/@UserApi/@AdminApi/LoginUser/
│   │                 AdminLoginRateLimiter（两层限流）/ClientIpResolver（可信 XFF）
│   ├── permission/   MediaPermissionService（唯一权限判定入口）
│   └── service/      AuthService/EmailCodeService/MailSenderService/UserService/MediaService/FriendService/
│                     AdminAuthService/AdminService/FileValidator/FileStorageService/MediaStreamWriter/UserAssembler
├── scripts/
│   ├── smoke-test.mjs                # 主端到端冒烟（477 项断言；含 M-02 期望）
│   ├── friend-smoke.mjs              # 第 2 期好友体系端到端冒烟（268 项：状态机/越权/排序/权限/并发）
│   ├── admin-smoke.mjs               # 第 3 期管理员后台端到端冒烟（396 项：独立认证/两层限流/全部只读接口/Range）
│   ├── security-regression.mjs       # 安全整改回归：H-01 + M-02 + M-01 临时目录峰值（94 项）
│   ├── m01-hard-limit-test.mjs       # 可选：容器硬上限小上限实例回归（16 项）
│   ├── edge-smoke.mjs                # 可选：小上限/cooldown=1/Secure Cookie/并发 Refresh 实例测试（29 项）
│   ├── smtp-failure-test.mjs         # 可选：SMTP 失败 → 500 且作废验证码（7 项）
│   ├── build.ps1 / start.ps1 / stop.ps1 / status.ps1
└── logs/                             # 运行日志（.gitignore 已忽略）
```

115 个 Java 文件（第 2 期 +14、第 3 期 +20）、约 29.1 万字节 Java 源码；另外 `scripts/smoke-test.mjs` 约 100KB、`scripts/security-regression.mjs` 约 37KB、`scripts/friend-smoke.mjs` 约 56KB、`scripts/admin-smoke.mjs` 约 78KB。分层：controller → service → mapper；用户素材权限只走 `MediaPermissionService`；管理员只读接口全部 `@AdminApi` + 过滤器 DB 角色校验；统一异常与响应。

## 6. 接口清单（均按 docs/02 路径与响应结构）

| 方法 | 路径 | 鉴权 |
|---|---|---|
| POST | `/api/auth/email-code` | 公开 |
| POST | `/api/auth/register` / `login` | 公开 |
| POST | `/api/auth/refresh` / `logout` | 公开（只读 Refresh Cookie / 忽略旧 Token） |
| POST | `/api/auth/password/reset` | 公开 |
| POST | `/api/auth/password/change` | 普通用户登录 |
| GET/PATCH | `/api/users/me` | 普通用户登录 |
| POST | `/api/users/me/avatar` | 普通用户登录 |
| GET | `/api/users/{username}`、`/{username}/media`、`/{username}/avatar` | 公开（可选登录态） |
| GET | `/api/meta/upload-rules` | 公开 |
| POST | `/api/media` | 普通用户登录（multipart 单文件） |
| GET | `/api/media/{id}`、`/{id}/stream`、`/{id}/download` | 公开（可选登录态） |
| PATCH/DELETE | `/api/media/{id}` | 普通用户登录且仅上传者本人 |
| GET | `/api/friends` | 普通用户登录（仅当前用户好友；`{items:[FriendVO],total}`，becameFriendsAt 倒序） |
| GET | `/api/friends/requests` | 普通用户登录（`{incoming,outgoing}`，仅 PENDING，created_at/id 倒序） |
| GET | `/api/friends/status/{userId}` | 普通用户登录（NONE/PENDING_OUTGOING/PENDING_INCOMING/FRIEND） |
| POST | `/api/friends/requests` | 普通用户登录（`{toUserId}`；40020/40401/40910/40911/40912） |
| POST | `/api/friends/requests/{id}/accept` / `reject` / `cancel` | 普通用户登录（仅接收方/发送方；40321/40322/40410/40913） |
| DELETE | `/api/friends/{userId}` | 普通用户登录（删双向两行；40411；`{friendId}`） |
| POST | `/api/admin/auth/login` / `refresh` / `logout` | 公开（管理员认证域；忽略旧 Access；login 内存限流；独立 admin Cookie） |
| GET | `/api/admin/me` | 管理员登录（AdminProfileVO） |
| GET | `/api/admin/overview` | 管理员登录（15 个字段与 DB 全表对账） |
| GET | `/api/admin/users` | 管理员登录（page/size/keyword；含 ADMIN；mediaCount/friendCount） |
| GET | `/api/admin/media`、`/{id}`、`/{id}/stream`、`/{id}/download` | 管理员登录（全部用户、全部可见性含 PRIVATE；Cookie 可用于 stream/download；Range 206/416） |
| GET | `/api/admin/friends`、`/api/admin/friend-applies` | 管理员登录（好友每对唯一 / 全部申请状态、关键字/状态过滤） |

## 7. 关键实现说明

### 7.1 认证 / Token / Cookie
- **Access JWT**：HS256，默认 1800s；载荷 `sub`(userId) / `username` / `role` / `type=access` / `jti` / `iat` / `exp` / **`tv`**(token_version，M-02)。读取顺序：`Authorization: Bearer` → `access_token` Cookie。旧 token 无 `tv` claim 按 0 处理。
- **Refresh JWT**：HS256，默认 604800s，`type=refresh`；**只从 `refresh_token` Cookie** 读取；不携带 `tv`（版本变化不影响 Refresh 校验，仍按数据库摘要轮换/撤销）；SHA-256 摘要存 `user_refresh_token.token_hash`，不存明文。
- **Cookie**：`access_token` HttpOnly/SameSite=Lax/`Path=/api`/Max-Age=1800；`refresh_token` HttpOnly/SameSite=Lax/`Path=/api/auth`/Max-Age=604800；`Secure` 取 `COOKIE_SECURE`。清除 Cookie 用同名同 Path + `Max-Age=0`。
- **刷新轮换**：`SELECT ... FOR UPDATE` 锁摘要行 → 校验未撤销未过期、userId 匹配、用户仍为 USER → 撤销旧记录（`revoked_at`，条件更新 `revoked_at IS NULL`）→ 新 Refresh 入库 + 新 Access。并发重放同一 Refresh 只有一个成功（已实测：一个 200、一个 40103）。失败统一 `40103` 并清除两个 Cookie。
- **M-02 Token 版本吊销**：`user.token_version`（INT UNSIGNED 默认 0，实体 `User.tokenVersion` 映射）；`JwtAuthenticationFilter` 每次请求回查用户并比较 Access 的 `tv` 与 DB `token_version`，不一致 → **40102**（“登录凭证已失效，请重新登录”）。`logout` 在事务中 `SELECT ... FOR UPDATE` 当前 Refresh 行：仅当 Refresh 有效且未撤销时撤销该行并 `token_version = token_version + 1`（SQL 原子 +1）；`changePassword`/`resetPassword`：更新密码哈希 + 撤销全部 Refresh + `token_version + 1`（同一事务、SQL 原子 +1）。效果：退出/改密/重置后该用户**所有**旧 Access 立即 40102；其他会话的旧 Access 也 40102，但其仍有效的 Refresh 刷新时按最新版本签发 Access 从而恢复；当前退出会话的旧 Refresh 已撤销 → 40103。缺失/无效/过期/已撤销 Refresh 的重复 logout 仍幂等 200 且不递增版本（避免重放旧 Cookie 误伤已恢复会话）。
- **退出**：公开接口，只读 `refresh_token` Cookie（不要求 Access Token）；按上条撤销当前有效 Refresh + 递增 token_version；无论结果都在 `finally` 中清两个 Cookie。
- **改密/重置**：更新 BCrypt 哈希 → 撤销该用户**全部** Refresh Token → 递增 token_version → 清两个 Cookie（改密由控制器清；重置也清）。新密码不得与旧密码相同（改密时）；改密响应 200 后当前旧 Access 也立即 40102。
- **Access 失效码**：缺凭证 40100；过期 40101；无效/篡改/类型不符 40102；Refresh 失效 40103；登录凭证错误 40110。
- **公开接口 + 旧 Token**：`@PublicApi` 接口若带过期/无效 Access Token，过滤器仍返回 40101/40102（便于前端刷新）。`/api/auth/**` 下的公开端点完全忽略旧 Token；仅 `/api/auth/password/change` 会校验 Access。
- **管理员**：`/api/auth/login` 验密码后对 `role=ADMIN` 返回 40310。任何 `role=ADMIN` 的有效 Access Token 访问非 `/api/admin/**` 路径（含公开主页/upload-rules）一律 40300；普通用户 Token 访问 `/api/admin/**` 也 40300（第 1 期无 admin 接口）。`AdminInitializer` 启动时初始化唯一管理员：仅无 ADMIN 且用户名/邮箱未被占用时插入；已有 ADMIN 只打日志跳过（不覆盖密码），绝不升级普通用户；未配置时警告并正常启动。
- **密码哈希**：BCrypt(cost=10)。BCrypt 只接受 ≤72 字节输入：对 >72 字节的 8–32 位多字节密码，先 SHA-256 十六进制预哈希（64 字节）再 BCrypt，校验采用同一规则；常规密码为纯 BCrypt。避免“8–32 位中文/emoji 密码”触发 500。
- **验证码**：6 位 `SecureRandom`；仅 BCrypt 哈希入库；TTL/冷却/5 次来自 `.env`。错误尝试用 `REQUIRES_NEW + noRollbackFor=BusinessException` 独立提交，保证 5 次失败后 `attempts=5` 且 `used_at` 非空；校验成功立即 `used_at`（一次性）；重发先作废同邮箱同用途所有未使用旧码；60s 冷却内 42900 + `data.retryAfterSeconds`（并带 `Retry-After` 头）。
- **重置防枚举与 H-01 邮箱绑定**：RESET 用规范化邮箱在 `utf8mb4_bin` 列精确查 USER；命中后验证码的 **issue / 发信目标 / 冷却 / 校验** 一律绑定数据库 `user.getEmail()`（绝不使用请求方提交的地址）；未注册、管理员邮箱、等价重音/兼容字符变体 → 返回相同 200 成功响应、不发信，仅落一条绑定“规范化后的请求地址”的影子码（保持 60s 冷却/429 行为一致，避免枚举）。重置时找不到 USER 统一 40010（即使影子码被猜中也一样），不会命中任何其他用户；管理员邮箱不走重置。
- **注册顺序**：Bean Validation → 保留词（`me/admin/administrator/root/system/null/undefined` + 配置的 `ADMIN_USERNAME`）→ 用户名 40900 → 邮箱 40901 → 验证码 40010 → 插入 USER（`email_verified_at=now`）→ 自动登录。邮箱先经 `EmailNormalizer`（NFKC → strip → lowercase(Locale.ROOT)）规范化，再在 `utf8mb4_bin` 列上精确查重/验码/入库；重音不折叠（á≠a、ß≠ss、重音域名不命中），大小写/全角兼容字符归一到同一地址。用户名转小写（保留词检查不区分大小写）。并发唯一约束冲突映射 40900/40901。管理员初始化 `ADMIN_EMAIL` 使用同一 `EmailNormalizer`。

### 7.2 权限（唯一入口 `MediaPermissionService`）
- `resolveListVisibilities(viewer, owner)`：本人/管理员(预留旁路) → 全部；游客 → PUBLIC；好友 → PUBLIC+FRIENDS；非好友 → PUBLIC。
- `assertCanView(viewer, media)`：资源不存在 40402；管理员旁路(预留)/本人/PUBLIC 允许；游客 40100；FRIENDS 且 `isFriend` 允许；否则 40301。
- `assertCanManage(viewer, media)`：资源不存在 40402；仅 `viewer.id == media.user_id`；管理员也 40302（只读审计；第 1 期普通路由在过滤器已 40300）。
- `isFriend(viewerId, ownerId)`：只读 `friend_relation(user_id=viewer, friend_id=owner)` 计数。
- 列表 SQL 固定 `user_id=owner AND visibility IN (权限函数返回集合)`，再叠加 `media_type` 与 `created_at,id` 同向排序、分页（MyBatis-Plus 分页插件）。
- 详情/stream/download 都走 `assertCanView` 后才打开磁盘文件；PATCH/DELETE 走 `assertCanManage`。Controller 无可见性 if。

### 7.3 上传 / 校验 / 存储
- 存储：媒体 `{UPLOAD_DIR}/{userId}/{uuid}.{ext}`，`storage_key={userId}/{uuid}.{ext}`；头像 `{UPLOAD_DIR}/{userId}/avatars/{uuid}.{ext}`，`avatar_path` 为同结构相对路径（与 docs/01 修订后、docs/02 一致）。
- 扩展名白名单；声明 MIME（去参数、忽略大小写；空或 `application/octet-stream` 视为未声明）必须等于扩展名标准 MIME；文件头魔数：JPEG `FF D8 FF`、PNG 8 字节、GIF87a/89a、WebP `RIFF....WEBP`、MP4 偏移 4 起 `ftyp`（ISO BMFF，真实 MP4 位置）、WebM `1A 45 DF A3`；最终入库 MIME 为扩展名标准 MIME。
- 大小：业务层 图片 ≤`IMAGE_MAX_BYTES`；视频 ≤`VIDEO_MAX_BYTES`（`-1` 表示业务层不设视频上限，但仍受容器硬上限约束，见下）；空文件 40001 fieldErrors.file；超限 41300；类型/MIME/魔数不一致 41500。
- **M-01 延迟解析 + 容器硬上限**：`resolve-lazily=true` 使匿名 multipart 在 `AuthInterceptor.preHandle` 就返回 401（早于参数解析/落盘）；已登录请求才解析，再走业务校验。`UPLOAD_HARD_MAX_BYTES`/`UPLOAD_HARD_MAX_REQUEST_BYTES` 在 multipart 解析阶段生效（超限 → `MaxUploadSizeExceededException` → 全局异常 41300），即使业务层 `VIDEO_MAX_BYTES=-1` 也无法突破；要放宽必须同时调大两个 `UPLOAD_HARD_MAX_*`。实测：匿名 24MiB → 401/40100 且临时目录峰值增量 0B；小上限实例（硬上限 4096B/请求 8192B）下 3000/4096B → 200、4097/5000B → 41300、超请求上限 → 41300。
- 原始文件名：取 basename、去 ISO 控制字符、trim、≤255 字符；默认标题取原名去扩展名、截断 100、空白回退“未命名”；存储名 UUID 与输入无关；路径解析做 `normalize + startsWith(UPLOAD_DIR)` 防穿越。
- 落盘前完成校验；入库失败 catch 后清理已落盘文件（上传/头像均如此）；头像更新成功后删旧文件（删失败只记日志）；删除素材先删 DB（autocommit），再 best-effort 删磁盘（失败不回滚 DB）。
- 页面/下载头：stream `Content-Type=mime_type`、`Content-Disposition: inline`、`Accept-Ranges: bytes`、`X-Content-Type-Options: nosniff`、`Cache-Control: private, no-cache`；单段 Range `206 + Content-Range`（`a-b` / `a-` / `-suffix`；越界/起点≥size → `416 + Content-Range: bytes */size` JSON 错误；多段 Range 按 RFC 忽略返回 200 完整流）；download `Content-Disposition: attachment; filename*=UTF-8''<RFC5987 编码>`（仅 attr-char 原样，其余 UTF-8 %XX）、`Content-Length`、nosniff。分块 FileChannel 输出，2GiB 视频不整文件入内存。
- 头像：复用图片校验（仅图片）；`GET avatar` 公开，`Content-Type` 由存储扩展名推断，`Cache-Control: no-cache`、nosniff；`avatarUrl=/api/users/{username}/avatar?v=<avatar_path sha256 前 8 位>`，换头像自动变版本；旧头像删除；未设置/文件缺失 → 404（补充码 40403）。
- 上传规则端点按 `.env` 实时返回：图片扩展名列表、视频扩展名列表、`imageMaxBytes`、`videoMaxBytes`、`maxBatchCount`、`accept`。
- 单请求仅允许 1 个 `file` part（多 part → 40001 fieldErrors.file）；批量由前端逐个调用。

### 7.4 用户 / 资料 / 主页
- **邮箱（H-01）**：`EmailNormalizer` 统一 `NFKC → strip → lowercase(Locale.ROOT)`；`user.email` 与 `email_verification_code.email` 列为 `utf8mb4_bin`，按字节精确比较。注册查重/验证码、RESET 查找/影子码/冷却、管理员初始化（`AdminInitializer`）全部同一规范；等价重音（á→a、ä→a、ß→ss）、重音域名变体不会命中他人账号，也不会共享冷却/尝试次数；大小写与全角兼容字符归一为同一地址。
- `PATCH /api/users/me`：仅 `nickname`/`bio`；至少一项非 null（否则 40001 `fieldErrors.request`）；nickname trim 后 1–30 码点；bio ≤500 码点；`email/role/username/password` 等未知字段被忽略（Jackson 关闭 FAIL_ON_UNKNOWN_PROPERTIES）。
- 用户名**保留注册时的大小写**；登录 / 查重 / 公开主页按 `utf8mb4_0900_ai_ci` 大小写不敏感匹配（`Alice` 与 `alice` 是同一用户名）。
- `UserPublicVO` 不含 email/role/avatar 存储路径；管理员用户名在公开主页/列表/头像均 40401；`isSelf`/`isFriend` 按当前登录者计算。
- 码点长度按 Unicode 码点计数（与 MySQL VARCHAR 字符语义一致）。

### 7.5 统一响应 / 错误
- 成功 HTTP 200，`{code:0,message:"ok",data:...}`；错误 `{code,message,data}`，不暴露堆栈/路径。字段校验 `40001 data.fieldErrors`；429 `data.retryAfterSeconds`。
- 全局异常处理覆盖：`BusinessException`、Bean Validation、`@ModelAttribute` 绑定、类型不匹配、缺少参数/file part、JSON 不可读（40000，字段级转 40001）、不支持的 Content-Type（41500）、方法不支持（40500）、未知路由（40405）、multipart 大小、Range 416、HttpMessageNotReadable、兜底 50000（响应已提交的流式异常只记日志）。`/error` 由 `ApiErrorController` 接管返回统一 JSON（无 Whitelabel/路径）。
- JSON 时间统一 `yyyy-MM-dd HH:mm:ss`（Asia/Shanghai）；JDBC 连接 `serverTimezone=Asia/Shanghai`；JVM 默认时区在 main 中设为 Asia/Shanghai；写库时间截断到秒。
- CORS：`CorsFilter` 最高优先级（先于 JWT 过滤器，保证 401/403 也带 CORS 头）；允许 `CORS_ALLOWED_ORIGINS`，`allowCredentials=true`；方法 GET/POST/PATCH/DELETE/HEAD/OPTIONS 等；暴露 `Content-Disposition/Content-Range/Content-Length/Accept-Ranges/Retry-After`；非白名单 Origin 由 CorsFilter 拒绝（403，无 ACAO）；Vite 代理同源场景兼容。CORS 预检不校验 Authorization。
- 管理员/普通用户接口保护：`@PublicApi` 允许游客；其余默认必须登录；`@UserApi` 标注普通用户接口；`@AdminApi` 预留。`JwtAuthenticationFilter`（FilterRegistrationBean，固定排在 CorsFilter 之后）+ `AuthInterceptor` 双重把关。

### 7.6 第 2 期好友体系（docs/10；全部 `@UserApi`，当前用户取自 JWT）
- **实现文件**：`controller/FriendController`、`service/FriendService`、`mapper/FriendApplyMapper`（+ `FriendRelationMapper` 新方法）、`domain/FriendApply`、`domain/FriendApplyStatus`、`dto/friend/*`（`FriendListVO`、`FriendRequestsVO`、`FriendStatusVO`、`FriendStatus`、`FriendApplyVO`、`FriendUserBriefVO`、`FriendVO`、`FriendDeleteResponse`、`SendFriendRequest`）；`UserAssembler` 新增 `toFriendBriefVO/toFriendApplyVO/toFriendVO`；`UserMapper.selectByIdForUpdate`。
- **接口**：
  - `GET /api/friends` → `{items:[FriendVO], total}`；`friend_relation WHERE user_id=当前用户 ORDER BY created_at DESC, id DESC`；批量取 USER；`FriendVO` = id/username/nickname/avatarUrl/bio/becameFriendsAt（bio 空值归一 `""`；**不含 email/role/存储路径**；username 保留注册大小写）。
  - `GET /api/friends/requests` → `{incoming, outgoing}`；仅 `status='PENDING'`；incoming=`to_user_id=当前`，outgoing=`from_user_id=当前`；均 `ORDER BY created_at DESC, id DESC`；每项 `FriendApplyVO`（id/status/fromUser/toUser/createdAt/updatedAt），摘要带头像 URL、不含 email。
  - `GET /api/friends/status/{userId}` → `FriendStatusVO{status,pendingRequestId,becameFriendsAt}`：`userId<=0` 或非数字 → 40001；目标不存在/ADMIN → 40401；自身 → NONE（两字段 null）；否则优先级 `FRIEND`(becameFriendsAt=relation.created_at) → `PENDING_OUTGOING`(pendingRequestId) → `PENDING_INCOMING` → `NONE`。
  - `POST /api/friends/requests` `{toUserId}` → `FriendApplyVO(PENDING)`：校验顺序 `40001`（非空正整数）→ 自己 `40020` → 目标不存在/ADMIN `40401` → 已是好友 `40911` → 已有 outgoing PENDING `40910` → 已有 incoming PENDING `40912` → 插入（from=当前 JWT、to=目标；created_at/updated_at=now）。
  - `POST /api/friends/requests/{id}/accept`：仅接收方；返回 `FriendApplyVO(ACCEPTED)`。`reject`：仅接收方，返回 `REJECTED`，不建关系。`cancel`：仅发送方，返回 `CANCELLED`，不建关系。三者错误顺序：不存在 `40410` → 非接收方 `40321` / 非发送方 `40322` → 非 PENDING `40913`；条件更新 0 行 → `40913`。
  - `DELETE /api/friends/{userId}` → `{friendId}`：单条 SQL 原子删除 `(a,b)` 与 `(b,a)` 两行；一行都没删到（非好友/自己/不存在/管理员）→ `40411`；不删 `friend_apply` 历史、不删素材/账号；`userId` 非数字 → 40001。
- **并发/事务**：
  - `sendRequest`：`@Transactional`；按 id 升序 `SELECT ... FOR UPDATE` 锁双方 `user` 行（固定顺序避免死锁；串行化 A→B 与 B→A，避免双向 PENDING 并存）→ 按顺序检查 → 插入 `friend_apply`；仍以唯一待处理索引兜底，`DuplicateKeyException` → 40910。
  - `acceptRequest`：`@Transactional`；`SELECT ... FOR UPDATE` 锁申请行 → 角色/状态校验 → `UPDATE ... WHERE id=? AND status='PENDING'`（0 行 → 40913）→ 同一事务 `INSERT IGNORE` 写 `(from,to)`、`(to,from)` 两行，**created_at 相同**；若关系已存在（历史竞态）幂等不报错。
  - `rejectRequest`/`cancelRequest`：同样行锁 + 角色/状态校验 + 条件更新；不写 `friend_relation`。
  - `removeFriend`：`@Transactional`；单条 `DELETE ... WHERE (user_id=a AND friend_id=b) OR (user_id=b AND friend_id=a)` 原子删两行；返回删除行数用于 40411 判定。
- **权限联动**：`FRIENDS` 可见性不需要新逻辑——`MediaPermissionService` 每次实时 `countRelation` 读 `friend_relation`；同意申请提交后双方立即可见对方 `FRIENDS` 素材（列表/详情/stream/download），删除好友提交后立即失效；`PRIVATE` 对好友始终不可见（40301），`PUBLIC` 不变。`GET /api/users/{username}` 的 `isFriend` 同步由 relation 计算。接受/删除不改素材、不改 `user`、不改 `token_version`（好友操作不影响登录态）。
- **入参细节**：`SendFriendRequest.toUserId` 用 `JsonNode` 严格校验，仅接受 JSON 整数且 `>0` 且在 long 范围；`"abc"`/`"3"`（字符串）/`3.5`/`true`/对象/`null`/缺字段/缺失请求体/超长整数 → `40001 fieldErrors.toUserId`（不静默强转）。多余字段（`fromUserId`/`role` 等）被忽略，当前用户永远来自 JWT。`GET status` 的 `abc` 由类型转换异常 → `40001`（`fieldErrors.userId`）；`status/0`、`status/-1` → 显式 `40001 fieldErrors.userId`。

### 7.7 第 3 期管理员后台（docs/13；`/api/admin/**` 独立认证、只读）
- **实现文件**：`controller/AdminAuthController`（`/api/admin/auth` 登录/刷新/退出）、`controller/AdminController`（`/api/admin/me`、overview、users、media、media/{id}、stream/download、friends、friend-applies，全部 `@AdminApi` + GET）；`service/AdminAuthService`、`service/AdminService`、`security/AdminLoginRateLimiter`、`security/ClientIpResolver`、`mapper/AdminQueryMapper`；`dto/admin/*`（`AdminLoginRequest`、`AdminProfileVO`、`AdminAuthResult`、`AdminAuthSession`、`AdminOverviewVO`、`AdminUserBriefVO`、`AdminUserVO`、`AdminMediaVO`、`AdminFriendVO`、`AdminFriendApplyVO`、`AdminPageQuery`、`AdminMediaQuery`、`AdminFriendApplyQuery`）；`AuthCookieService` 管理员 Cookie 方法、`JwtAuthenticationFilter` 管理员 Access 解析/认证公开域/no-store、`AuthInterceptor` no-store、`MediaStreamWriter` cacheControl 重载、`UserAssembler.avatarUrl(username,avatarPath)`/`toAdminProfileVO`、`ErrorCode` 40120/42920、`GlobalExceptionHandler` 429 Retry-After 通用化。
- **两套 Cookie（完全隔离）**：普通用户 `access_token`(Path=/api) / `refresh_token`(Path=/api/auth)；管理员 `admin_access_token`(Path=/api/admin, HttpOnly, SameSite=Lax, Max-Age=Access TTL) / `admin_refresh_token`(Path=/api/admin/auth, Max-Age=Refresh TTL, DB 仅存 SHA-256 摘要)。管理员 login/refresh 只写 admin Cookie；普通 login/refresh 只写普通 Cookie；logout 只清对应 Cookie。管理员 refresh 轮换复用 `user_refresh_token`（旧行撤销+新行写入），普通 `/api/auth/refresh` 与管理员 `/api/admin/auth/refresh` 各自拒绝对方角色（40103）。
- **JWT 过滤器**：`/api/admin/auth/**` 为认证公开域（忽略旧 Access，避免过期 Cookie 阻塞登录/刷新/退出）；`/api/admin/**` 的 Access 读取顺序 `Authorization: Bearer` → `admin_access_token` Cookie（绝不读普通 `access_token`）；普通接口仍只认 Bearer → `access_token`。管理员 Token 访问非 admin 接口 → 40300；普通用户 Token 访问 admin 接口 → 40300；游客 → 40100；token_version 校验沿用（管理员 logout 递增 admin.token_version → 旧 Access 40102；旧 Refresh 40103）；`/api/admin/**`（含认证、错误、stream/download）全部 `Cache-Control: no-store`；普通接口不受影响。
- **登录限流（安全修复后，docs/13 §1.3）**：
  - 键按**解析后的真实账号**构造：输入先 `NFKC + strip + lower`，按 DB `utf8mb4_0900_ai_ci` 查用户；存在用户（含普通 USER 尝试管理员入口）→ `uid:<userId>`；不存在 → `input:<规范化输入>`。`ádmin`/`àdmin`/全角 `ａｄｍｉｎ` 与 `admin` 共享 `uid:1`，不能靠等价写法各开计数。
  - 可信 IP：`ClientIpResolver` 仅在 `remoteAddr` 为 loopback/私有网段（127/8、::1、10/8、172.16/12、192.168/16、fc00::/7，含 IPv4-mapped）时才采信 `X-Forwarded-For` 第一段；否则用 `remoteAddr`（忽略伪造 XFF）。生产由 Caddy `header_up X-Forwarded-For {remote_host}` 覆盖客户端值（devops）。
  - 两层同一窗口/锁定时长：`accountKey|trustedIp` 默认 5 次失败锁 15 分钟；`accountKey`（跨 IP）默认 20 次失败锁该账号 15 分钟。锁定检查在密码校验前（账号级锁定期间新 IP + 正确密码也 42920）；第 1..N 次失败仍 40120，第 N 次触发锁定，第 N+1 次起 42920（`data.retryAfterSeconds` + `Retry-After` + no-store）；成功登录同时清零两层；锁到期后失败计数清零。内存 map 上限 10,000 键、周期/超限清理（防增长）；单实例、重启清零。
  - 配置：`ADMIN_LOGIN_MAX_ATTEMPTS=5`、`ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS=20`、`ADMIN_LOGIN_WINDOW_SECONDS=900`、`ADMIN_LOGIN_LOCK_SECONDS=900`（`application.yml` 的 `app.admin-login.*`；`.env.example` 由 lead 补；`.env` 未改，默认值生效）。登录/失败/锁定/logout 写结构化日志（不打印密码/Token）。
- **管理员认证接口**：`POST /api/admin/auth/login`（`@Valid` username/password 非空；错误统一 40120；统一 dummy BCrypt 降时序；成功 `AdminAuthResult{accessToken,tokenType:"Bearer",expiresIn,admin:AdminProfileVO}` + 管理员 Cookie + no-store）；`POST /api/admin/auth/refresh`（只读 admin refresh Cookie；DB 行 FOR UPDATE 轮换；失败 40103 并清 admin Cookie）；`POST /api/admin/auth/logout`（公开幂等；总是清 admin Cookie；若携带有效 admin refresh Cookie 或有效 admin Access Bearer/Cookie → 撤销该管理员全部 Refresh + 递增 token_version；普通用户 Token 不识别、不改任何状态）；`GET /api/admin/me` ← `AdminProfileVO`。
- **只读数据接口**（全部 `@AdminApi`；`AdminService` 类级 `@Transactional(readOnly=true)`；无任何管理员写/删/上传路由，错误方法返回 404/405，不得修改数据）：
  - `GET /api/admin/overview` → 15 字段：`userTotal/userRegular/adminTotal/newUsers7d`（全表/角色；7 日新增按 created_at ≥ now-7d 含所有角色）、`mediaTotal/imageTotal/videoTotal/mediaBytes/publicTotal/friendsTotal/privateTotal`（media 全表）、`friendPairTotal`（`user_id<friend_id` 去重）、`friendApplyTotal/friendApplyPending`、`serverTime`（Asia/Shanghai）。
  - `GET /api/admin/users?page&size&keyword` → `PageResult<AdminUserVO>`；含 ADMIN；按 `created_at DESC,id DESC`；`mediaCount`=该用户全部素材（含 PRIVATE）；`friendCount`=`friend_relation.user_id=该用户` 行数；keyword 匹配 username/nickname/email；不含 password_hash/token_version。
  - `GET /api/admin/media?page&size&keyword&userId&visibility&type&sort=NEWEST|OLDEST` → 全部用户全部可见性（含 PRIVATE）；`AdminMediaVO` owner（含 email/avatarUrl）+ 原文件名/MIME/大小/时间 + `streamUrl:/api/admin/media/{id}/stream`、`downloadUrl:/api/admin/media/{id}/download`；keyword 匹配 title/description/original_name/owner username/nickname/email；userId 正整数、visibility/type/sort 严格枚举；NEWEST=`created_at DESC,id DESC`、OLDEST=ASC,ASC。
  - `GET /api/admin/media/{id}` → AdminMediaVO；不存在 40402、非法 id 40001。`/stream` 与 `/download`：管理员 Cookie-only 或 Bearer 均可看/下任意可见性（含 PRIVATE）；**复用** `MediaService.openContent`（管理员 bypass 在 `MediaPermissionService`；40402/40404/权限语义一致）与 `MediaStreamWriter` Range 逻辑（仅传入 `"no-store"` cacheControl 重载）；Range 206/416 + Content-Range；download 沿用 RFC5987 attachment 原文件名；无 Range 时 200 完整字节。
  - `GET /api/admin/friends?page&size&keyword` → `AdminFriendVO{id,userA,userB,createdAt}`：只取 `user_id<friend_id` 一行（每对唯一），`id`=该行 id，`userA.id<userB.id`，createdAt=关系行时间；keyword 匹配双方 username/nickname/email；按 `created_at DESC,id DESC`。
  - `GET /api/admin/friend-applies?page&size&status&keyword` → 全部状态；`AdminFriendApplyVO{id,status,fromUser,toUser,createdAt,updatedAt}`；status 可选 PENDING|ACCEPTED|REJECTED|CANCELLED（空串=全部）；keyword 匹配双方；按 `created_at DESC,id DESC`。
  - 通用查询：`page` 默认 1（≥1）、`size` 默认 20（1–100），`page=0/abc`、`size=101/abc`、非法枚举、userId≤0/非数字 → 40001 `fieldErrors`；keyword trim 后 ≤100（>100 → 40001 `fieldErrors.keyword`），空串视为不筛选，**字面量转义 `\`、`%`、`_`**（MySQL LIKE 默认反斜杠转义）不作为通配符；空结果 `items:[],total:0,totalPages:0`；超出末页 items=[] 但 total/totalPages 保留；`AdminPageQuery`/子类通过 `@Valid @ModelAttribute` 绑定。可选空串（`visibility=&type=&sort=&status=&keyword=`）视同未传；`sort=` 空则默认 NEWEST。

## 8. 补充错误码与契约细节（重要）

**契约错误码表外的补充码**（均 HTTP 语义对应）：

| HTTP | code | 场景 |
|---|---|---|
| 404 | 40403 | 头像未设置/头像文件缺失（`GET /api/users/{u}/avatar`；用户不存在/管理员仍 40401） |
| 404 | 40404 | 素材元数据存在但磁盘文件缺失（stream/download） |
| 404 | 40405 | 未知 `/api` 路由 |
| 405 | 40500 | HTTP 方法不支持 |
| 416 | 41600 | Range 不可满足（同时 `Content-Range: bytes */size`） |

其它未逐字规定的处理：
- 请求 Content-Type 与接口不符（如 JSON 调上传）→ HTTP 415 / 41500；畸形/空 JSON → 40000；空文件/缺 file part → 40001 `fieldErrors.file`（41300 专指超限）。
- `PATCH /api/users/me` 无任何字段 → 40001 `fieldErrors.request`；`PATCH /api/media/{id}` 缺字段 → 40001 对应字段。
- 管理员 Token 访问公开接口（主页/upload-rules/详情/stream）也返回 40300（按 lead 确认口径“ADMIN 访问非 admin 路由 40300”）；`/api/auth/**` 公开端点忽略旧 Token，普通登录仍 40310。
- 429 响应额外带 `Retry-After` 头；CORS 非白名单 Origin 由 Spring CorsFilter 返回 403。
- 上传 `title` 会 trim 后保存；`nickname` 会 trim 后保存；`bio`/`description` 按原样保存（仅校验码点上限）。标题为空白的判定按未填处理。
- 扩展名大小写不敏感且统一为小写存储；下载原文件名保留原大小写（如 `secret.JPG`）。
- 用户名保留注册时的大小写；登录/公开主页/查重按 `utf8mb4_0900_ai_ci` 大小写不敏感匹配（不改变存储与展示的大小写）。邮箱先 `NFKC + strip + lowercase` 规范化，再在 `utf8mb4_bin` 列上精确比较（大小写/全角兼容变体归一；重音不折叠、ß 不折叠为 ss）；邮箱唯一性/冷却/验证码均按此精确语义。
- 保留词：`me/admin/administrator/root/system/null/undefined` + `ADMIN_USERNAME`（不区分大小写）→ 40001 `fieldErrors.username`。
- 发送 REGISTER 验证码前先判断邮箱是否已注册（含管理员邮箱）→ 40901；再判冷却 → 429。注册先查重（40900/40901）再验码。
- 与文档无功能偏离；docs/01 存储路径表述已由 lead 修订为与 docs/02 一致（`{UPLOAD_DIR}/{userId}/{uuid}.{ext}`）。`docs/01` 提到“管理员邮箱可用于找回密码”，`docs/02` 规定管理员邮箱不参与重置码；第 1 期按 docs/02 实现（管理员不发 RESET 码、不走重置）。

### 8.1 安全审查整改（task-4：H-01 / M-01 / M-02）

- **H-01 邮箱精确匹配/账号接管**：`user.email`、`email_verification_code.email` 已由 lead 改为 `utf8mb4_bin`；`EmailNormalizer` 统一 `NFKC → strip → lowercase`。`RESET_PASSWORD` 先按规范化邮箱精确查 USER，命中后 `issue` / `sendEmailCode` / 冷却 / 验证码校验一律使用库中 `user.getEmail()`；未命中（未注册/管理员/等价重音或兼容变体）走绑定规范化请求地址的影子码，不发信、不命中任何用户。`register` 查重/验码/入库、`AdminInitializer` 的 `ADMIN_EMAIL` 同规范。已实测：á↔a、á 域名↔a 域名、ß↔ss、管理员邮箱重音变体均无法接管（用受害者真实验证码 + 攻击地址 reset → 40010；受害者原密码仍可登录；合法大小写/重音混写仍可正常发码并重置）；等价地址注册不被判重复；攻击影子码不与受害者共享冷却。
- **M-01 multipart 前置磁盘防护**：`resolve-lazily: true` + `max-file-size=${UPLOAD_HARD_MAX_BYTES:2GB}` / `max-request-size=${UPLOAD_HARD_MAX_REQUEST_BYTES:2064MB}`；匿名 multipart 不再在 401 前落盘，已登录请求/业务 413/硬上限 413 均正常。已实测：匿名 24MiB → 401/40100，临时目录峰值增量 **0B**（两个匿名端点）；已登录普通上传 200；硬上限小实例（4096B/8192B）4097B/5000B → 41300；`50MiB+1` 仍 41300、2MiB 图片仍 200。
- **M-02 Access Token 版本吊销**：`user.token_version` + Access JWT `tv` claim + 过滤器比对（不一致 40102；无 claim 按 0）；`logout`（仅当当前 Refresh 有效未撤销时，事务内撤销该行 + 原子 +1）、`changePassword`、`resetPassword` 均递增版本（后两者与更新密码、撤销全部 Refresh 同事务）。已实测：退出/改密/重置后旧 Access（含 Cookie、旧格式无 tv）→ 40102；当前退出会话旧 Refresh → 40103；其他会话仍有效 Refresh → 200 得到最新版本 Access 并恢复访问；重复/已撤销 Refresh 的 logout 不再递增版本；旧格式 Access（无 tv）在版本 0 时可用、递增后 40102；改密/重置撤销全部 Refresh。

### 8.2 第 2 期好友错误码（docs/10 §2，文案逐字一致）

| HTTP | code | message | 触发场景 |
|---|---|---|---|
| 400 | 40020 | 不能添加自己为好友 | `POST /api/friends/requests` 的 `toUserId` 等于当前用户 |
| 403 | 40321 | 只能处理发给自己的好友申请 | 非接收方调用 accept / reject |
| 403 | 40322 | 只能撤销自己发出的好友申请 | 非发送方调用 cancel |
| 404 | 40410 | 好友申请不存在 | accept/reject/cancel 的 id 不存在 |
| 404 | 40411 | 你们还不是好友 | `DELETE /api/friends/{userId}` 无好友关系（含自己/不存在/管理员） |
| 409 | 40910 | 已发送过好友申请，请勿重复发送 | 已存在自己→对方的 PENDING |
| 409 | 40911 | 你们已经是好友 | 已是好友时再次发送申请 |
| 409 | 40912 | 对方已向你发送好友申请，请前往「好友申请」处理 | 对方→自己存在 PENDING 时再次发送 |
| 409 | 40913 | 好友申请已处理或已撤销 | accept/reject/cancel 时 status 非 PENDING |

沿用：40001 参数校验（`fieldErrors`）、40100 未登录、40401 用户不存在/ADMIN、40300 管理员 Token、50000。`FriendApplyVO` 不泄露 email/role/路径；`FriendApplyVO.updatedAt` 在发送与每次状态流转时写入/更新。

### 8.3 第 3 期管理员错误码与认证细节（docs/13 §1.3–§1.4）

| HTTP | code | message | 触发场景 |
|---|---|---|---|
| 401 | 40120 | 管理员用户名或密码错误 | 管理员登录：用户名不存在 / 非 ADMIN / 密码错误，**统一**返回（不泄露存在性或角色） |
| 429 | 42920 | 登录失败次数过多，请稍后再试 | 管理员登录限流锁定（单键 5 次或账号级 20 次）；`data.retryAfterSeconds` + `Retry-After` 头 |

- 管理员 refresh 任何失败 → 40103 并清 admin Cookie；管理员 logout 后旧 Access → 40102、旧 Refresh → 40103；管理员 Cookie-only/游客访问受保护 `/api/admin/**` → 40100；普通用户 Token → 40300；管理员 Token 访问普通接口 → 40300；管理员普通登录入口仍 40310。
- 缺失/空白的 login username/password → 40001；`/api/admin/media/abc` → 40001；不存在素材（含 stream/download）→ 40402；磁盘缺文件 → 40404；Range 越界 → 41600。普通用户接口不受管理员 Cookie/Token 影响；普通用户 `access_token` Cookie 不可用于管理员接口（反之亦然）。
- `ADMIN_LOGIN_MAX_ATTEMPTS` / `ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS` / `ADMIN_LOGIN_WINDOW_SECONDS` / `ADMIN_LOGIN_LOCK_SECONDS` 均可通过环境变量（或 `.env`）覆盖；`application.yml` 已配置 `${...:默认值}`。`.env.example` 由 lead 补写；`.env` 未改（缺省 5/20/900/900 生效）。
- **测试适配**：第 3 期管理员 logout 会递增 `admin.token_version`，因此 `backend/scripts/smoke-test.mjs`、`friend-smoke.mjs` 中“自签 admin Access”已改为携带 DB 当前 `tv`；`security-regression.mjs` 中“admin token_version 仍=0”断言改为“存在 ADMIN 且版本不回退（≥脚本开始前）”。这是回归脚本对第 3 期行为的前向适配，**不是生产代码行为回退**；普通用户 M-02 断言未放宽。

## 9. 自测结果与当前运行状态

运行环境：`JAVA_HOME=C:\Users\L1z\.jdks\openjdk-23`，Maven 本地仓库 `F:/AAALife-dev/m2repo`，MySQL 3307，`.env` 原样使用（未修改）。

| 测试 | 命令 | 结果 |
|---|---|---|
| **第 4b 期 · 纯逻辑单测** | `mvn '-Dmaven.repo.local=F:/AAALife-dev/m2repo' test`（`backend/`） | **104/104 通过**（12 个测试类；`logs/phase4b-junit.log`；含 remux/复用/720p ABR/封面/MOV/worker 落位清理/VO 与 62 项旧单测） |
| **第 4b 期 · 新特性 HTTP（legacy）** | `node scripts/phase4b-smoke.mjs`（本地 8080，`MEDIA_PROCESSING_ENABLED=false`） | **PASS=72, FAIL=0**（`logs/phase4b-smoke-run2.log`）：MOV 接受/拒绝、stream=playback（含 Range 206）/download=main、复用 main、cover 权限/非 READY/40404/admin no-store、overview 去重计费、DELETE 清理；自动清理 `p4b_*` |
| **第 4b 期 · 旧回归（legacy）** | `smoke-test.mjs` → `security-regression.mjs` → `friend-smoke.mjs` → `admin-smoke.mjs`；并重跑 `phase4-smoke.mjs` | **477/0**（`logs/phase4b-regress-smoke.log`）、**94/0**（`logs/phase4b-regress-security.log`）、**268/0**（`logs/phase4b-regress-friend.log`）、**396/0**（`logs/phase4b-regress-admin.log`）；phase4-smoke **72/0**（`logs/phase4b-phase4-smoke.log`）；旧脚本仅把 upload-rules 扩展名/accept 断言加 mov/quicktime |
| **第 4b 期 · 本地运行态** | 本地 MySQL 3307 执行 `sql/04_phase4b_playback_cover.sql`；`stop.ps1` → `mvn -DskipTests package`（`logs/phase4b-package.log`，BUILD SUCCESS）→ `start.ps1` | 04 已执行（旧 1 条素材 id51 新列全 NULL、旧字段未变；测试后 media 仍仅 1 行）；重启后 PID 28884（后续重启以 `backend/logs/backend.pid` 为准）；`start.ps1` 修复日志跨天轮转时“已就绪”误报（改为读日志尾部并按本次 PID 匹配），BOM 保留；本地 `.env` 仍 `MEDIA_PROCESSING_ENABLED=false`（未新增必填项） |
| **第 4 期 · 纯逻辑单测** | `mvn '-Dmaven.repo.local=F:/AAALife-dev/m2repo' test`（`backend/`） | **62/62 通过**（7 个测试类：命令/解析/状态访问/告警/邮件；不连 DB/SMTP/ffmpeg；`logs/phase4-junit.log`；见 §11.7） |
| **第 4 期 · 新特性 HTTP（legacy）** | `node scripts/phase4-smoke.mjs`（本地 8080，`MEDIA_PROCESSING_ENABLED=false`） | **PASS=72, FAIL=0**（`logs/phase4-smoke-run1.log`）：列表状态过滤、详情/stream/download 40930/40931/40402、admin 素材 processError、PATCH/DELETE 非 READY、`/api/admin/system` 权限/no-store/结构/流量 85% WARNING/92% CRITICAL/缺失 available=false、欢迎邮件 SMTP=false 跳过；自动清理 `p4test_*` 并恢复 traffic 文件 |
| **第 4 期 · 旧回归（legacy；新上限 20MiB/1GiB）** | `smoke-test.mjs` → `security-regression.mjs` → `friend-smoke.mjs` → `admin-smoke.mjs`（本地 8080，同一构建 PID 23936） | **477/0**（`logs/phase4-regress-smoke.log`）、**94/0**（`logs/phase4-regress-security.log`）、**268/0**（`logs/phase4-regress-friend.log`）、**396/0**（`logs/phase4-regress-admin.log`）；仅把脚本中 50MiB/2GiB 回退默认值与文案改为新默认，安全断言未削弱 |
| **第 4 期 · 本地运行态** | `stop.ps1` → `build.ps1` → `start.ps1`；本地 MySQL 3307 执行 `sql/03_phase4_media_processing.sql` | 构建成功；**PID 23936**（`logs/backend.pid`；start.ps1 已修品牌改名后的“启动完成”匹配）；迁移后旧 1 条素材 `READY`、`original_size` 回填；本地 `.env`：`MEDIA_PROCESSING_ENABLED=false`、上限 20MiB/1GiB/1GiB/1090519040、`TRAFFIC_STATE_FILE=F:/AAALife-dev/state/traffic.json`（文件当前不存在→available=false） |
| **构建/启动（第 3 期管理员）** | stop 旧 26028 → `build.ps1` → `start.ps1`（PID 17516）；HIGH 限流修复后再次 stop 17516 → build → start | 成功；当前 jar **31,748,691B @ 17:24:43**；**PID 21548**（17:24:44 启动，端口 8080，`logs/backend.pid`=21548） |
| **第 3 期管理员 API 独立验收（lead 脚本）** | `python scripts/admin_smoke_test.py`（208 项；含新增 Unicode 等价用户名用例） | **208/208 通过**（`logs/admin-lead-run3.log`；报告 `test-results/admin-api-report.json`；含 `Ádm…C` 5 次 40120 → canonical 同 XFF 42920 → 换 XFF 40120） |
| **第 3 期管理员端到端（自写）** | `node scripts/admin-smoke.mjs`（396 项） | **PASS=396, FAIL=0**（`logs/admin-smoke-run2.log`；安全修复后；覆盖见下） |
| **限流安全修复专项** | admin-smoke 的 Unicode/跨 IP 用例 + `ClientIpResolver` 单测 + 8082 隔离实例小阈值验证 | 等价变体共享 uid 键 42920；账号级跨 IP 20 次锁定后新 IP 正确密码 42920；helper **37/37**（`logs/client-ip-resolver-test.log`）；隔离实例 **10/10**（`logs/limiter-config-check.log`，2/3/2/2 配置） |
| **第 1/2 期回归（第 3 期后）** | `node scripts\smoke-test.mjs`；`node scripts\security-regression.mjs`；`node scripts\friend-smoke.mjs`；`python scripts\api_smoke_test.py`；`python scripts\security_regression_test.py`；`python scripts\friend_smoke_test.py` | **477/0**（`logs/smoke-phase3-run2.log`）、**94/0**（`logs/security-phase3-run2.log`）、**268/0**（`logs/friend-smoke-phase3-run1.log`）、**293/293**（`logs/phase1-api-smoke-phase3-run1.log`）、**39/39**（`logs/phase1-security-phase3-run1.log`）、**231/231**（`logs/friend-lead-phase3-run1.log`） |
| **构建/启动（第 2 期好友）** | lead 停旧 8080（PID 25352）→ `scripts\stop.ps1` → `scripts\build.ps1` → `scripts\start.ps1` | 成功；新 jar **31,692,027B @ 16:27:41**；新 **PID 26028**（16:27:43 启动，端口 8080，日志 `logs/aaalife-backend.log`） |
| **第 2 期好友 API 独立验收（lead 脚本）** | `python scripts\friend_smoke_test.py`（仓库根 `scripts/`，只读后端；期间 lead 修了脚本自身的“大写邮箱与 H-01 规范化冲突”“binary stream/download 被当 JSON”两处问题） | **231/231 通过**（`logs/friend-lead-run3.log`；报告 `test-results/friend-api-report.json`）；自动清理 3 用户/3 素材/2 头像 |
| **第 2 期好友端到端（自写）** | `node scripts\friend-smoke.mjs` | **PASS=268, FAIL=0**（`logs/friend-smoke-run3.log`；重复执行 `logs/friend-smoke-run4.log` 同样 268/0、清理干净） |
| **第 1 期回归（第 2 期后）** | `node scripts\smoke-test.mjs`；`node scripts\security-regression.mjs`；`python scripts\api_smoke_test.py`；`python scripts\security_regression_test.py` | **477/0**（`logs/smoke-phase2-run1.log`）、**94/0**（`logs/security-phase2-run1.log`）、**293/293**（`logs/phase1-api-smoke-run1.log`）、**39/39**（`logs/phase1-security-run1.log`） |
| 构建（安全整改后） | `JAVA_HOME=...openjdk-23`；`mvn -q -DskipTests package`（`.mvn/maven.config` 固定 repo；等价 `scripts\build.ps1`） | 成功；`target/aaalife-backend.jar`（31.6MB，11:29 构建） |
| 主端到端冒烟（整改后） | 停服 → 构建 → `scripts\start.ps1` → `node scripts\smoke-test.mjs`（8080） | **PASS=477, FAIL=0**（19 sections；`logs/smoke-risk-run1.log`）；已更新 M-02 期望（退出/改密/重置旧 Access → 40102） |
| 安全整改回归（H-01/M-01/M-02） | `node scripts\security-regression.mjs`（8080，新 schema） | **PASS=94, FAIL=0**（`logs/security-regression-run2.log`）；详见下方 |
| M-01 容器硬上限 | 8082 临时实例（`UPLOAD_HARD_MAX_BYTES=4096`、`UPLOAD_HARD_MAX_REQUEST_BYTES=8192`）；`node scripts\m01-hard-limit-test.mjs` | **PASS=16, FAIL=0**（`logs/m01-hard-run.log`） |
| 边界实例（整改后） | 8082 临时实例（IMAGE=1024、VIDEO=2048、cooldown=1、COOKIE_SECURE=true）；`node scripts\edge-smoke.mjs` | **PASS=29, FAIL=0**（`logs/edge-sec-run.log`）；验证延迟解析下业务 413、重发旧码作废、并发 Refresh 等仍正常 |
| SMTP 失败（整改后） | 8083 临时实例（SMTP_ENABLED=true 指向 127.0.0.1:1）；`node scripts\smtp-failure-test.mjs` | **PASS=7, FAIL=0**（`logs/smtp-sec-run.log`） |
| 构建/启动（安全整改轮次，历史） | 旧 8080 已由 lead 停；`scripts\start.ps1` 冷启动新包 → 健康 200 | 成功：PID 30724（历史）；当前 PID 见上表/§10 |
| 历史验证（整改前） | `mvn spring-boot:run`（8081）、仓库根 jar（8084）、隔离副本脚本闭环（8085）、`build.ps1` | 之前均已通过；本轮未重复，临时实例已停 |

主冒烟覆盖（均为真实 HTTP + MySQL + 日志取码 + 磁盘检查）：
- 注册/发码（冷却 429、错误码、注册成功、重复 40900/40901、保留词、字段校验、邮箱大小写归一、用户名保留大小写、role 注入忽略、Set-Cookie 属性、JWT 载荷与 TTL）；
- 登录（错误 40110、管理员 40310、过期 40101/无效 40102/Refresh 冒充 40102）、刷新轮换（旧 Refresh 重放 40103、清除 Cookie、Access 冒充 Refresh）、退出幂等；
- 资料 PATCH、头像上传/更换/旧文件清理/头像流、公开主页字段与 isSelf/isFriend（好友关系用 SQL 写入 `friend_relation` 双向行模拟第 2 期）；
- 上传图片（PNG/JPEG/GIF/WebP）、视频（MP4/WebM）、默认标题、中文原名、魔数/MIME/扩展名不一致 41500、缺字段/空文件/多文件 40001、2MiB 图片被接受（证明 multipart 层允许超过容器默认 1MB）、50MiB+1 → 41300 且不落盘；
- 列表三档可见性（游客 3 / 非好友 3 / 好友 4 / 本人 5）、type 筛选、NEWEST/OLDEST（created_at,id）、分页、非法参数 40001、空列表 totalPages=0；
- 详情/stream/download × PUBLIC/FRIENDS/PRIVATE × 游客/非好友/好友/本人完整矩阵；Range（0-99、100-、-50、0-0、越界截断、416、多段忽略）；下载 RFC5987 中文原名；
- PATCH 三字段必填/仅本人/权限立即生效（PRIVATE→PUBLIC→PRIVATE、FRIENDS 恢复）、40402/40302/40100；DELETE 仅本人/DB+磁盘删除/重复 40402/管理员 40300、管理员 token 对用户全部路由 40300；
- 忘记密码（防枚举、校验码错误次数、一次性、撤销全部 Refresh、旧/新密码登录）；改密（旧密错 40012、新=旧 40001、撤销全部 Refresh、清 Cookie）；验证码 5 次失败作废（DB attempts=5, used_at 非空）；
- CORS 预检/实际请求/非白名单 Origin；未知路由统一 404；400/405 等错误结构。

安全整改回归（`scripts/security-regression.mjs`，实测）：
- **H-01**：受害者 A 邮箱 `sec_h01_ác@example.test`、B `sec_h01_straße@example.test`；攻击者用 `sec_h01_ac@example.test`（á→a）、`sec_h01_ác@exämple.test`（重音域名）、`sec_h01_strasse@example.test`（ß→ss）、`ádmin@aaalife.local`（管理员重音变体）请求 RESET → 均 200 相同响应、日志无 `[AAALIFE_EMAIL_CODE]`（不发码）；用受害者真实验证码 + 上述攻击地址 reset → 全部 40010；受害者原密码仍可登录；合法 `SEC_H01_ÁC@EXAMPLE.TEST`（大小写/重音混写）可正常发码并重置；等价邮箱注册进入验码阶段（40010）而非被判重（40901）；管理员仍 40310；影子码/冷却不串扰。
- **M-02**：`token_version` 0→(logout)1→(changePassword)2→(resetPassword)3；旧 Access（Bearer/Cookie/无 tv 旧格式）在版本变化后均 40102；logout 仅撤销当前 Refresh（旧 Refresh 40103），其他会话旧 Access 也 40102，但其有效 Refresh → 200 得到 tv=1 新 Access 恢复；重放已撤销 Refresh 的 logout 不递增版本、不误伤恢复会话；改密/重置后其他会话 Refresh 均 40103，旧密码 40110，新登录 Access tv=2/3 可用；伪造 tv=99 → 40102；旧格式无 tv 的 Access 在版本 0 时按 0 通过；admin token_version 不受影响。
- **M-01**：匿名 24MiB multipart 到 `/api/users/me/avatar`、`/api/media`：均 HTTP 401/40100，临时目录 `baseline=0B, peak=0B, delta=0B, final=0B`；已登录普通上传 200 并真实落盘/删除；临时目录无残留大文件；硬上限实例：3000B/4096B→200，4097B/5000B→41300，multipart 总长 >8192→41300（先于业务 title 校验），超限未入库/未落盘；匿名 6000B（>硬上限）仍先 401（鉴权先于解析）。

第 3 期管理员后端验证（`admin-smoke.mjs` 396 项 + lead `admin_smoke_test.py` 208 项 + 专项）：
- **认证/Cookie 隔离**：游客 9 个 admin 端点全 40100 + no-store；管理员普通登录 40310；普通用户凭据登录管理员入口 40120；login 空字段 40001；成功登录 `AdminAuthResult`、只写 admin_access_token（Path=/api/admin, HttpOnly/SameSite=Lax/Max-Age=1800）与 admin_refresh_token（Path=/api/admin/auth, Max-Age=604800），不写普通 Cookie、响应体不含 refreshToken；`me` Cookie-only/Bearer 均 200；管理员 Token 访问普通接口 40300、普通 Token 访问 admin 40300、Cookie 不跨用（普通 Cookie-only→admin 40100；admin Cookie-only→普通受保护接口 40100）；`/api/admin/auth/login` 忽略旧/无效 Bearer；refresh 轮换新 Cookie+旧 refresh 重放 40103+旧 access 仍有效；refresh 失败清 admin Cookie。
- **限流（安全修复）**：假用户名 5×40120→第 6 次 42920（retryAfterSeconds/Retry-After/no-store/无 Cookie）；XFF 首段/IP/用户名归一化；换 IP 40120；非管理员 B 的 `á…` 变体同 XFF 5×40120→canonical 第 6 次 42920→全角等价 42920→换 XFF 40120；非管理员 C 经 5 个 IP 各 4 次累计 20 次→新 IP + 正确密码 42920→accent 变体新 IP 也 42920；真 admin 仅用随机合成 XFF IP 键做“1 错→成功→4 错→成功”验证成功清零（默认 admin 键未错密码、未锁定）；`ClientIpResolver` 37 项（127/8、::1、10/8、172.16/12、192.168/16、fc00::/7、IPv4-mapped、公网 remote 忽略 XFF、XFF 首段/空白回退、空值）；8082 隔离实例用 `ADMIN_LOGIN_MAX_ATTEMPTS=2/GLOBAL=3/WINDOW=2/LOCK=2` 验证 per-IP 第 3 次 429、跨 IP 累计 3 次锁账号、锁到期后 40120（无真实 admin 登录/无 DB 写入；实例已停）。
- **overview/users/media/friends/friend-applies**：overview 14 个计数与 DB 全表实时对账 + serverTime；users 含 ADMIN、`keyword=run` 3 人按 created_at/id 倒序、mediaCount（含 PRIVATE：A=4/B=2/C=0）、friendCount、avatarUrl、无 password/tv/storage/avatar_path、分页/totalPages/空结果/越界页/空白 keyword/`%run` 字面量；media 全量含 PRIVATE、owner email/avatarUrl、streamUrl/downloadUrl、fileSize/originalName/MIME/title/description、visibility/type/userId/sort 过滤、OLDEST/NEWEST、keyword 六字段匹配（title/description/original_name/owner username/nickname/email）、`%`/`_`/`\` 字面量（A 共 4 条，仅 special 命中）、分页/空结果/可选空串/非法参数、详情 40402/abc 40001；friends 每对唯一 userA.id<userB.id、id/createdAt、双方 email/avatarUrl、keyword/排序/分页/空；friend-applies 4 状态、每个 status 过滤、keyword=run 4 条顺序、emails/timestamps、分页/空/非法 status。
- **stream/download**：Cookie-only PRIVATE 200 字节一致（no-store、image/png、Accept-Ranges、inline、nosniff）；Range 0-99→206 100B + Content-Range；视频 206；越界→416/41600 + `Content-Range: bytes */size`；download 200 + attachment 原文件名 + nosniff；不存在 40402；磁盘移走→40404（恢复后 200）；普通用户 Bearer→40300、Cookie-only→40100、游客→40100、管理员 Bearer 也可用。
- **只读/清理**：10 个管理员写方法 POST/PATCH/DELETE 全部 404/405 且 DB 计数/标题/昵称不变；logout Cookie / 仅 Refresh Cookie / 仅 Bearer Access 三形态均使旧 Access 40102、旧 Refresh 40103、Cookie-only me 40100；无凭据/无效 Bearer logout 幂等 200 且不 bump；普通用户 Bearer 调 admin logout 不 bump admin/用户版本；普通 refresh 不接受 admin refresh、管理员 refresh 不接受普通 refresh（40103 且仅清各自 Cookie）；普通用户 refresh 仍正常轮换；`admtest_` 用户/媒体/申请/关系/Refresh/验证码/上传目录全部清理；本次 admin refresh 行清理；admin/L1z/前台 E2E 数据保留。
- **测试适配**：`smoke-test.mjs` / `friend-smoke.mjs` 自签 admin Access 加当前 `tv`；`security-regression.mjs` 两处 admin token_version 恒 0 断言改为存在且不回退；其余普通用户断言未放宽。前台 e2e 并行数据（用户 131+、media/好友/申请）导致部分全库列表含额外项——本脚本的关键字/相对断言均按 `userId` 或 run 前缀限定，overview 与分页对账动态取 DB。

第 2 期好友端到端覆盖（`friend-smoke.mjs` 268 项 + lead 脚本 231 项 + 两者 DB 校验）：
- 游客全部 8 个好友端点 → 40100；管理员自签 Token 全部 → 40300；当前用户只来自 JWT（请求体塞 `fromUserId`/`role` 被忽略）。
- `GET status`：NONE/自己 NONE/不存在 40401/管理员 40401/`0`、`-1` → 40001 `fieldErrors.userId`/`abc` → 40001；`POST requests`：缺字段、null、0、负、`"abc"`、`"3"`、3.5、true、对象、超 long、无 body → 40001 `fieldErrors.toUserId`；自己 40020；管理员/不存在 40401。
- 发送→状态/列表：A→B PENDING（`PENDING_OUTGOING`/`PENDING_INCOMING` + pendingRequestId；第三方 NONE）；A→B 重复 40910、B→A 反向 40912；A→C 第二条 outgoing 倒序（C 在前）、撤销后剩 B；C→B 拒绝/重发/撤销完整流转，incoming 倒序、仅 PENDING；已处理申请再 accept/reject/cancel 40913（发送方/接收方/第三方先按角色 40321/40322）；不存在申请 40410。
- 同意：返回 ACCEPTED；条件更新 + 同事务 `friend_relation` 双向两行且 created_at 相同；A/B 状态 FRIEND 且 becameFriendsAt 相同；好友列表 [Bob]/[Alice] 字段完整（username 保留 `Fr_Bob` 大小写、nickname、avatarUrl、bio、becameFriendsAt，不含 email/role）；同意后申请列表清空；再次 accept/reject/cancel 40913；已是好友发送 40911。
- 权限实时性：接受前 Bob 看 A 的 FRIENDS 列表/详情/stream/download 全部拒绝（列表仅 PUBLIC；PO 40301）；PRIVATE 40301；接受后 Bob 列表 = PUBLIC+FRIENDS（不含 PRIVATE），详情/stream/download 200 且字节一致；反向 Alice 看 Bob FRIENDS 同理；PRIVATE 始终 40301；删除好友后 Bob 列表立即仅 PUBLIC、FRIENDS 详情/stream/download 40301、isFriend=false；Carol 非好友始终仅 PUBLIC。删好友后素材、ACCEPTED 申请历史保留；双方各自列表正确。
- 多好友/删除/重加：A 好友 [Carol, Bob] 按成为好友倒序（becameFriendsAt 倒序）；A 删除 C 后剩 B；任意一方删除后双方列表为空；删除自己/管理员/不存在/非好友/重复删除 → 40411；B→A 删除后重新申请并同意成功（新 relation，旧 ACCEPTED 历史保留）；历史含 ACCEPTED/REJECTED/CANCELLED。
- 并发：C→D 与 D→C 同时发送 → 恰好一个 200、一个 40912，DB 仅 1 条 PENDING（用户行锁生效）；同一申请并发 accept → 恰好一个 200、一个 40913，DB 两行关系且仅一条 ACCEPTED。

清理：`admin-smoke.mjs` 处理 `admtest_*` 测试用户（3 用户 + 6 素材 + 4 申请 + 1 关系）与本次创建的 admin refresh 行（按快照只删新增，不删既有）；lead `admin_smoke_test.py` 用 `Adm<run>*` 前缀；`friend-smoke.mjs` 处理 `fr_*`；`smoke-test.mjs`/`security-regression.mjs`/`edge-smoke.mjs`/`smtp-failure-test.mjs`/`m01-hard-limit-test.mjs` 清理各自前缀；`friend_smoke_test.py` 清理 `Fr<run>*`。**最终核对（第 3 期测试结束）**：无 `admtest_*`/`fr_*`/`smoke_*`/`sec_*`/`qa*` 用户；对应测试验证码 0 行；无孤儿 refresh/apply/relation；`admin`(id1) 与既有 `L1z`(id34) 保留；前台 E2E 并行生成的用户（`ad3*` 等）、素材、好友关系保留不动（非测试前缀）；`admin.token_version` 因多轮管理员 logout/E2E 递增（17:26 左右为 18），无测试残留 admin refresh 行。测试会推进 `AUTO_INCREMENT`（不影响功能）。自测没有修改 `.env`、`docs/`、`sql/`、`frontend/`、根 `scripts/`（lead 验收脚本为只读运行，仅由脚本自身写 `test-results/*.json` 报告）。注意：`admin-smoke.mjs` 与 lead 的 `admin_smoke_test.py` 会执行管理员 logout（撤销全部 admin Refresh 并递增 token_version），**请与前台 E2E 串行执行**，否则会踢掉当前管理员会话。

**当前服务**：**8080 端口运行中**（第 3 期管理员新包 + 限流 HIGH 修复：`target/aaalife-backend.jar` 31,748,691B @ 17:24:43；经 `scripts\start.ps1` 冷启动，**PID 21548**，17:24:44 启动；`logs/backend.pid`=21548，工作目录 `backend/`）。日志 `backend/logs/aaalife-backend.log`；启动日志确认 `.env` 加载（DB 3307、uploadDir、multipartTempDir）与既有管理员跳过初始化。`5173` 前端仍在运行；前台 E2E 数据在库。**注意 8080 运行中不可重新打包 jar（Windows 文件锁），需先 `scripts\stop.ps1` 再构建/重启；运行管理员 logout/限流测试前先确认前台 E2E 不在用 admin 会话。**

## 10. 已知限制 / 风险 / 未测项（含安全整改后）

1. **H-01 邮箱语义**：`EmailNormalizer` 做 NFKC（兼容字符归一：全角/半角等）+ strip + lowercase，**不做**去重音（á≠a、ä≠a、ß≠ss）；NFC/NFD 表示同一个带重音字符的规范等价形式会归为同一邮箱（符合 Unicode 语义）。`user.email` / `email_verification_code.email` 为 `utf8mb4_bin`，按字节精确比较。生产若迁移旧数据，需先规范化/去重旧邮箱（本次 DB 由 lead 重建，无旧数据）。后续新增邮箱入口（如第 3 期管理员找回）必须复用 `EmailNormalizer` 且保持精确列比较，不要退回 `_ai_ci` 语义。
2. **M-02 语义与残留**：`token_version` 是**用户级全局版本**。logout 成功后该用户所有设备的旧 Access 都立即 40102；其他会话需用仍有效的 Refresh 刷新得到最新版本 Access 才能恢复（若某会话只有 Access、无 Refresh Cookie，则会被登出）。只有“当前有效且未撤销”的 Refresh 才会在 logout 时递增版本：缺失/无效/过期/已撤销 Refresh 的重复 logout 仍幂等 200 且不递增（避免重放旧 Cookie 误伤刚恢复的会话）；当前退出会话旧 Refresh 40103。Refresh JWT 不带 `tv`，版本变化不影响其有效性；改密/重置会撤销全部 Refresh。并发 `refresh` 与 `logout`/改密/重置竞态时，refresh 在版本变化前读到旧版本、可能签发一枚旧版本 Access（下一次 Refresh 即可恢复）；SQL 版本 +1 原子、logout 行锁已实现，但极端并发未压测。按 task-4 口径为全局版本吊销，不是单设备 logout。
3. **M-01 延迟解析/硬上限**：`resolve-lazily=true` 依赖所有 multipart 端点都在参数解析前经过 `AuthInterceptor`（当前 `/api/media`、`/api/users/me/avatar` 均为 `@UserApi`）；未来若新增公开 multipart 端点，应自行先鉴权，或至少依赖容器硬上限。Tomcat 在提前 401 后会对剩余请求体按默认 `maxSwallowSize`（2MB）从 socket 读取丢弃（不写磁盘）后可能关闭连接；未调整该值。匿名 24MiB 实测两个端点均 401、临时目录峰值增量 0B。默认硬上限 **2GB/2064MB** 未用真实 2GiB 文件实测（受本机资源限制）；用 4096B 文件上限 / 8192B 请求上限的临时实例实测：≤4096B→200、4097B/5000B→容器 41300、multipart 总长 >8192→41300、无入库/落盘；主冒烟实测 2MiB 图片 200、50MiB+1→41300。`VIDEO_MAX_BYTES=-1` 仅取消业务层视频上限，**有效上限仍为 `min(业务上限, UPLOAD_HARD_MAX_BYTES)` 且受请求硬上限**；要允许 >2GiB 上传需同时调大 `UPLOAD_HARD_MAX_BYTES` 与 `UPLOAD_HARD_MAX_REQUEST_BYTES`。`/api/meta/upload-rules` 仍只返回业务 `videoMaxBytes`（契约字段不变，可能为 -1），前端/文档需知悉有效硬上限。
4. **真实 SMTP 成功投递未实测**（无可用凭证）；失败路径（500 + 作废 + 不泄露）本轮重测 7/7 通过。`MAIL_SSL=false` 时未配置 STARTTLS（按 `.env.example` 的 SSL 465 场景）；若用 587 STARTTLS 需补 `mail.smtp.starttls.enable`。
5. 真实 2GiB 视频整文件上传未测试；后端按 F 盘 multipart 临时目录流式落盘、FileChannel 分块输出，不会整文件读入内存。2MiB 图片、50MiB+1 拒绝、2048B 小上限视频等已验证。
6. 管理员旁路已由第 3 期管理员只读接口实际使用并验证：`/api/admin/media/{id}`、`stream`、`download` 可读取/下载任意用户含 PRIVATE 素材（`MediaService.openContent` → `MediaPermissionService.assertCanView` 的 ADMIN bypass；详情走 `AdminQueryMapper`）；普通用户路由对 ADMIN Token 仍 40300。第 2 期好友关系已通过真实 API 验证；管理员无任何 `/api/friends/**` 权限（40300）。
7. 文件删除 best-effort（DB 已删后磁盘失败只日志），可能残留孤儿文件；无定时清理过期验证码/Refresh 记录（schema 有索引，留待运维脚本）。
8. 多段 Range 未实现（RFC 允许忽略，返回 200 完整流）；`If-Range`/HEAD 未特别测试（Spring 自动 HEAD 映射）。主冒烟覆盖单段 Range 206、后缀、越界、416。
9. 并发：Refresh 同一 token 单飞（实测一个 200、一个 40103）、并发 Refresh 后新 Access 可用；`token_version` 用 SQL 原子 `+1`，logout 用行锁；未做高并发压测。验证码 5 次失败计数、并发发码等沿用上轮实现与测试。
10. 安全审查 LOW 项：L-01 普通用户/验证码侧仍无 IP/全局限流（管理员登录第 3 期已加两层内存限流）；L-02 魔数校验深度；L-03 原始 URI 匹配边缘；L-04 CSRF/Origin 校验与 `CORS_ALLOWED_ORIGINS=*` + credentials 陷阱；L-05 管理员接口已 `no-store`，普通接口仍默认；L-06 管理员普通登录 40310 口令 oracle（`.env` 管理员口令已由 lead 换为随机强口令）；L-07 文档/校验单位/DB 最小权限。上线前应按审查报告继续处理。
11. `.env` 的 `ADMIN_PASSWORD` 已由 lead 更换为随机强口令，本报告/README 不复述；`.env` 已被 `.gitignore` 忽略，切勿提交。日志/测试日志含本地验证码与测试邮箱，不应随交付包发布。
12. JSON 响应头仍为 Spring Boot 3 默认的 `application/json`（没有 `;charset=UTF-8` 参数；body 为 UTF-8，中文已验证；过滤器直接写出的 401/403 JSON 带 charset）。若验收严格要求 header 精确包含 charset，可加 converter 配置，本轮未改。
13. 脚本：`smoke-test.mjs`（477 项）、`security-regression.mjs`（94 项）、`friend-smoke.mjs`（268 项）、`admin-smoke.mjs`（396 项，第 3 期新增）、`m01-hard-limit-test.mjs`（16 项）、`edge-smoke.mjs`（29 项）、`smtp-failure-test.mjs`（7 项）；根 `scripts/friend_smoke_test.py`（231 项）、`admin_smoke_test.py`（208 项，lead 独立验收；未修改）。第 3 期对 `smoke-test.mjs`/`friend-smoke.mjs`/`security-regression.mjs` 做了 admin token_version 前向适配（见 §8.3）。第 3 期构建/启动使用 `scripts\stop.ps1` → `scripts\build.ps1` → `scripts\start.ps1`；`start.ps1/stop.ps1/status.ps1` 保持 UTF-8 BOM，编辑时请保留。
14. 测试数据：`admin-smoke.mjs`（`admtest_*` 3 用户 + 6 素材 + 4 申请 + 1 关系；仅删本次新增 admin refresh 行）、lead `admin_smoke_test.py`（`Adm<run>*`）、`friend-smoke.mjs`（`fr_*`）、lead `friend_smoke_test.py`（`Fr<run>*`）、`smoke-test.mjs`（`smoke_*`）、`security-regression.mjs`（`sec_*`）、`edge-smoke.mjs`（`edge_*`）、`m01-hard-limit-test.mjs`（`sec_m01_*`）、`smtp-failure-test.mjs`（`smtp_fail@example.test`）均只清理自身前缀/邮箱。第 3 期核对：无 `admtest_*`/`fr_*`/`smoke_*`/`sec_*`/`qa*` 测试用户、无对应验证码/孤儿记录；`admin`/`L1z` 保留；**前台 E2E 并行生成的数据（用户 `ad3*`、素材、好友关系等）未触碰**；admin 当前无测试残留 refresh 行。若前台 e2e 之后继续创建数据，以实际为准。
15. 临时测试实例：安全整改轮次的 8082/8083 已停；第 3 期限流配置验证用 **8082 隔离实例**（MAX=2/GLOBAL=3/WINDOW=2/LOCK=2，假用户名）已验证后停止（`logs/limiter-config-check.log`，10/10；从未登录真实 admin/写 DB）；现仅保留 8080（PID 21548）。管理员仍为既有 `admin`（id=1）；第 3 期启动未重建/未覆盖，登出仅递增其 token_version（现约 18，见 §9）。
16. **当前服务**：8080 运行中（第 3 期管理员后台 + 限流 HIGH 修复，PID **21548**，由 `scripts\start.ps1` 启动；`logs/backend.pid`=21548；日志 `backend/logs/aaalife-backend.log`）。复验/重启：`scripts\stop.ps1` → `scripts\build.ps1`（或 mvn）→ `scripts\start.ps1` → `node scripts\smoke-test.mjs`、`node scripts\security-regression.mjs`、`node scripts\friend-smoke.mjs`、`python scripts\friend_smoke_test.py`、`python scripts\api_smoke_test.py`、`python scripts\security_regression_test.py`。**`node scripts\admin-smoke.mjs` 与 `python scripts\admin_smoke_test.py` 会 logout 管理员并递增 token_version，须与前台管理员 E2E 串行**；8080 运行中不要重新打包（Windows jar 文件锁）。
17. **第 2 期好友实现边界/风险**：
    - 按 docs/10，好友列表与申请列表**不分页**（返回全部自己的好友/待处理申请）；如用户量很大需后续分页（当前契约 `{items,total}` 无 page/size）。
    - 并发：好友申请发送用“双方 user 行 FOR UPDATE（按 id 升序）+ 唯一 pending 索引兜底”串行化 A↔B；accept/reject/cancel 用申请行锁 + 条件更新；删除用单条 SQL 原子删两行。已用 Node 并发请求验证：双向同时发送恰好一个成功（另一个 40912）、同一申请并发 accept 恰好一个成功（另一个 40913）；未做高并发/压力测试，也未穷举 send×accept×delete 的所有交错（正常路径状态机已完整覆盖）。
    - `friend_apply` 历史保留：删除好友不会删 ACCEPTED 历史；被拒/撤销/删除后再次申请会新增行（旧行保留）；历史仅由 DB 保留，无查询历史接口（按 docs/10）。
    - 好友关系不影响认证/`token_version`；删除好友也不会撤销任何会话或删除素材。管理员 `role=ADMIN` 不可成为好友目标、不能调用任何 `/api/friends/**`（40300），也没有管理员好友总览（第 3 期）。
    - 不存在“用户搜索/全站目录/好友分组/备注/私信/拉黑/通知/好友动态”（docs/10 明确不做）；`GET /api/users/{username}` 仅沿用 `isFriend`；关系状态统一走 `/api/friends/status/{userId}`。
18. **第 3 期管理员后台边界/风险**：
    - 管理员唯一（`admin_slot`），无改密/找回/多管理员/管理员管理接口；改密走部署环境变量流程（docs/14）。管理员会话为账号级全局：logout 撤销全部 admin Refresh + 递增 token_version，所有设备旧 Access 立即 40102；**管理员认证测试（login 失败计数、logout）应与前台 E2E 串行**。
    - 登录限流为单实例内存 map（重启清零、不跨实例共享），上限 10,000 键；per-IP 5 次 + 账号级跨 IP 20 次，账号级锁是抗分布式暴力破解的可用性权衡（锁定 15 分钟内所有来源正确密码也 429）；需强管理员密码 + HTTPS。可信 IP 仅在 remoteAddr 为 loopback/私有网段时采信 XFF 第一段；生产依赖 Caddy `header_up X-Forwarded-For {remote_host}` 覆盖（devops）且 backend 不直接公网暴露。helper 单测 37/37、8082 小阈值实例 10/10 已验证绑定/两层/锁到期；生产 15 分钟锁到期未实际等待（用 2 秒配置验证同一逻辑），未做高并发/分布式压测。
    - 管理员只读：无任何数据写/上传/删除路由；错误方法返回 404/405；无管理员审计表（仅登录/失败/锁定/logout 结构化日志，不打印密码/Token；只读访问按现状日志级别）。不提供管理员上传、改密、管理其他管理员等能力（契约外）。
    - 分页为 count + LIMIT/OFFSET 手动实现，最大 size=100；好友关系只按 `user_id<friend_id` 取一行（每对唯一），total 为去重对数；`friend_apply` 显示全部历史状态。keyword trim 后 ≤100、字面量转义 `%`/`_`/`\`；可选空串筛选视同未传（`sort=` 默认 NEWEST）是对前端“全部”的友好处理，非契约偏离；其余非法参数 40001。
    - 管理员接口数据最小化：按契约返回 email（`AdminUserBriefVO`/`AdminUserVO`），不返回 password_hash/token_version/storage_key/avatar_path；`AdminProfileVO` 含管理员 email。详情不检查磁盘（与第 1 期一致），stream/download 磁盘缺 40404；管理员媒体流/下载复用原 Range 与文件定位代码，仅 Cache-Control 覆盖 no-store（普通用户仍 private, no-cache）。
    - 普通用户凭据在管理员入口尝试会被计入该普通用户 `uid:<id>` 的限流计数（账号级 20 次会锁其**管理员入口**尝试）；不影响普通 `/api/auth/**` 登录（已实测普通用户 token/refresh 正常）。`ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS` 等 4 个 env 仅在 backend `application.yml`/`AppProperties` 配置，`.env.example` 待 lead 补；`.env` 未改，默认生效。

## 11. 第 4 期（媒体压缩流水线 + 管理员服务器资源/告警 + 注册欢迎邮件）

> 契约：`F:/AAALife-dev/phase4_contract.md` 的 B/C/D 后端部分。第 4 期默认 `MEDIA_PROCESSING_ENABLED=true`；本地 ignored `.env` 已设为 `false`（legacy：上传直接 READY，旧回归可跑）；**本地 `.env` 同时把 `IMAGE_MAX_BYTES=20971520`、`VIDEO_MAX_BYTES=1073741824`、`UPLOAD_HARD_MAX_BYTES=1073741824`、`UPLOAD_HARD_MAX_REQUEST_BYTES=1090519040`、`TRAFFIC_STATE_FILE=F:/AAALife-dev/state/traffic.json` 更新为第 4 期值；已提交的 `.env.example` 默认 `MEDIA_PROCESSING_ENABLED=true`**。生产 `.env` 由 lead 配置，生产迁移由 lead 执行。

### 11.1 数据库（`sql/01_schema.sql` 新库 + `sql/03_phase4_media_processing.sql` 旧库迁移）

- `media` 新增：`process_status ENUM('PENDING','PROCESSING','READY','FAILED') NOT NULL DEFAULT 'READY'`、`original_size BIGINT UNSIGNED NULL`、`width INT UNSIGNED NULL`、`height INT UNSIGNED NULL`、`duration_ms BIGINT UNSIGNED NULL`、`process_error VARCHAR(255) NULL`、`processed_at DATETIME NULL`、`process_started_at DATETIME NULL`、`KEY idx_media_process (process_status, id)`。
- `03_phase4_media_processing.sql`：旧库停服备份后执行一次（含 `USE media_share;` 的 `ALTER TABLE`，随后把旧行 `original_size` 回填为 `file_size`；`process_status` 列默认 READY）。**不可重复执行**。新库直接 `01_schema.sql` 即带全部列，无需 03。
- 本地 MySQL 3307 已执行 03（旧 1 条素材 READY、original_size 已回填）；迁移未改动旧列/旧数据。

### 11.2 配置（`application.yml` ↔ `AppProperties.Media/Monitor/Email.feedbackEmail`）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `MEDIA_PROCESSING_ENABLED` | `true` | false=legacy（上传直接 READY、不启动 worker/不轮询） |
| `MEDIA_FFMPEG` / `MEDIA_FFPROBE` / `MEDIA_CONVERT` / `MEDIA_IDENTIFY` | `ffmpeg` / `ffprobe` / `convert` / `identify` | 生产 Linux 命令名（ImageMagick 6 `convert`/`identify`） |
| `MEDIA_IMAGE_MAX_EDGE` | `1920` | 图片长边上限（`-resize 1920x1920>` 只缩不放） |
| `MEDIA_VIDEO_MAX_LONG_EDGE` / `MEDIA_VIDEO_MAX_SHORT_EDGE` | `1920` / `1080` | 横屏/方形 1920x1080，竖屏 1080x1920 |
| `MEDIA_VIDEO_MAX_FPS` | `30` | 仅源 fps **> 30** 时 `fps=30`（24fps 不升帧） |
| `MEDIA_VIDEO_CRF` / `MEDIA_VIDEO_PRESET` / `MEDIA_VIDEO_AUDIO_BITRATE` | `25` / `medium` / `128k` | libx264 High/yuv420p；AAC 128k/48kHz/2ch（仅有音轨） |
| `MEDIA_IMAGE_JPEG_QUALITY` / `MEDIA_IMAGE_WEBP_QUALITY` | `86` / `84` | PNG `png:compression-level=9`；GIF `-coalesce -layers Optimize` |
| `MEDIA_PROCESS_POLL_MS` | `2000` | worker 轮询间隔 |
| `MEDIA_IMAGE_TIMEOUT_SECONDS` / `MEDIA_VIDEO_TIMEOUT_SECONDS` | `120` / `43200` | 防卡死；视频不限时长（12h 超时） |
| `MEDIA_PROCESS_TMP_DIR` | `${MULTIPART_TEMP_DIR}/processing` | 处理临时目录；启动/结束清理 `banmu-media-*`/`banmu-cmd-*` |
| `FEEDBACK_EMAIL` | `1272183319@qq.com` | 欢迎邮件/告警邮件展示的反馈邮箱 |
| `TRAFFIC_STATE_FILE` | `/opt/banmu/state/traffic.json` | lead 的 `traffic_meter.py` 状态文件；不存在→`available:false` |
| `STORAGE_WARN_PERCENT` / `STORAGE_CRITICAL_PERCENT` | `80` / `90` | 存储告警阈值（`>=`） |
| `TRAFFIC_WARN_PERCENT` / `TRAFFIC_CRITICAL_PERCENT` | `80` / `90` | 流量告警阈值（`>=`，仅 available 时） |
| `ALERT_EMAIL` | `1272183319@qq.com` | 告警收件人 |
| `ALERT_COOLDOWN_MINUTES` / `ALERT_CHECK_INTERVAL_MS` | `360` / `300000` | 冷却 6h；每 5 分钟检查，启动后首轮 30s |
| `APP_VERSION` | `1.0.0` | 仅 `/api/admin/system` 展示 |

`application.yml` 中 `app.media.*` / `app.monitor.*` 已用 `${ENV:default}` 显式映射；`start.ps1` 的启动完成匹配改为 `(AAALife|半亩) 后端启动完成`（品牌改名后原脚本会误报未就绪，实际已启动）。

### 11.3 上传 / 状态机 / 访问语义

- 上传：校验 → 落盘 → DB 插入（`process_status=PENDING`、`original_size=file_size=原大小`）→ 立即返回 `MediaVO`（200，`processStatus:"PENDING"`），**不阻塞转码**。`MEDIA_PROCESSING_ENABLED=false` 时直接 `READY`、`originalSize=fileSize`、`processedAt=now`、不启动 worker/不轮询（legacy 旧回归）。
- 状态机：`PENDING → PROCESSING → READY | FAILED`；worker 用 `UPDATE ... WHERE id=? AND process_status='PENDING'` 原子认领；写回前重新 `selectById` 校验行存在且仍为 PROCESSING（删除/编辑并发安全）；失败/成功都用 `WHERE process_status='PROCESSING'` 条件更新。删除后 worker 不写回并清理临时产物；文件先替换、DB 后更新，DB 未命中时清理刚写入的文件。
- 单机 worker：`MediaProcessingWorker` 两个 `@Scheduled(fixedDelay=MEDIA_PROCESS_POLL_MS)` 方法（图片/视频各一），fixedDelay 串行 → **图片 1 并发、视频 1 并发、总并发 2**；`SchedulingConfig` 的 `ThreadPoolTaskScheduler` 池大小 4（两条媒体轮询 + 告警检查 + 余量），长视频不阻塞图片/告警。启动时把遗留 `PROCESSING` 全部重置 `PENDING` 并清理处理临时目录；关闭中断时强杀 ffmpeg/convert，不标 FAILED（下次启动重置重跑）。
- 图片：`convert in -auto-orient [-coalesce] -resize 1920x1920> -strip [格式参数] out`；JPEG q86 / WebP q84 / PNG `png:compression-level=9` / GIF `-coalesce -layers Optimize`；`identify -ping -format "%w %h\n"` 校验输出宽高（≤长边 1920）；**原图本就在 1920 内且压缩产物更大时保留原文件（只存一份）**；否则以压缩产物替换 storage_key 文件。格式/MIME/原名不变。
- 视频：`ffprobe -v error -print_format json -show_format -show_streams` 取首路非封面视频流宽高/fps/时长/是否有音轨；目标尺寸：横屏/方形 `fit 1920x1080`、竖屏 `fit 1080x1920`、只缩不放、奇数宽高向下取偶（H.264 yuv420p 要求）；仅 `fps>30` 加 `fps=30`；`-map 0:v:0`，有音轨才 `-map 0:a:0?` + `-c:a aac -b:a 128k -ar 48000 -ac 2`（无音轨 `-an`）；`-c:v libx264 -preset medium -crf 25 -profile:v high -pix_fmt yuv420p -movflags +faststart -map_metadata -1 -map_chapters -1 -nostdin`；输出 MP4，`ffprobe` 复检最终宽高/时长并校验尺寸上限；`mime_type=video/mp4`、`original_name` 扩展名改 `.mp4`（`demo.webm`→`demo.mp4`）、`storage_key` 不变；写 `width/height/duration_ms`。
- 失败：`process_status=FAILED`、`process_error` 简短安全文案（≤255，如「视频转码失败，请稍后重试」「视频处理超时，请稍后重试」「图片处理结果校验失败，请稍后重试」；stderr/路径只进日志）、`processed_at=now`；**删除原文件**释放磁盘；保留 DB 行。失败日志带 `mediaId/type/stage/耗时/size/error/stderrTail`（stderr 尾部 ≤8KB）。
- 日志：开始/完成带 `mediaId/type/耗时ms/size 前后/dims`；失败带 stderr 尾部。`log.info("素材处理完成 ...")` / `log.warn("素材处理失败 ...")`。
- 访问：`MediaProcessAccessPolicy`（纯函数）——先 `MediaPermissionService.assertCanView`（保持 40402/40100/40301 原语义），再判状态：**非 owner/admin 且非 READY → 40402**（隐藏存在性；对 PUBLIC/FRIENDS 可见者生效）；**owner/admin 非 READY → PENDING/PROCESSING: 40930「素材正在处理中，请稍后再试」；FAILED: 40931「素材处理失败，请删除后重新上传」**。`getDetail`、`openContent`（含管理员 stream/download）共用同一判定。列表：owner 全部状态；游客/好友/非 owner 仅 READY；管理员素材 API 不过滤。PATCH/DELETE 仍 owner-only，非 READY 也可操作。`MediaVO` 末尾新增 `processStatus/originalSize/width/height/durationMs/processedAt`，**不含 processError**；`AdminMediaVO` 末尾同上 + `processError`；`AdminQueryMapper.MEDIA_SELECT` 已加新列。
- `ErrorCode` 新增：`MEDIA_PROCESSING(40930, 409, "素材正在处理中，请稍后再试")`、`MEDIA_PROCESS_FAILED(40931, 409, "素材处理失败，请删除后重新上传")`。

### 11.4 管理员服务器资源 + 告警（`GET /api/admin/system`）

- `AdminController.system()`：类级 `@AdminApi`（游客 40100、普通用户 40300、管理员 Bearer/Cookie 200）、只读 GET、显式 `Cache-Control: no-store`（拦截器兜底）。不返回磁盘路径、环境变量、密钥或 traffic 原始 `interfaces`。
- 响应结构：`generatedAt`（全站统一 `yyyy-MM-dd HH:mm:ss` 格式；前端 `formatSystemTime` 兼容 `T`/空格）、`serverCount=1`、`server{hostname,os,kernel,architecture,cpuModel,cpuCores,loadAverage[3],uptimeSeconds,javaVersion,appVersion}`、`memory{totalBytes,usedBytes,availableBytes,usedPercent,swapTotalBytes,swapUsedBytes,swapUsedPercent}`、`storage{totalBytes,usedBytes,freeBytes,usedPercent,uploadsBytes,uploadsFiles}`、`traffic{available,usedBytes,quotaBytes,remainingBytes,usedPercent,cycleStart,cycleEnd,measuredAt,source,note}`、`thresholds{...}`、`alerts[{key,level,title,message,percent,thresholdPercent,remainingBytes}]`。
- Linux：`/etc/os-release`、`/proc/sys/kernel/osrelease`、`/proc/cpuinfo`、`/proc/loadavg`、`/proc/uptime`、`/proc/meminfo`（MemAvailable 优先）；非 Linux（Windows 本地）回退 `os.name`、`OperatingSystemMXBean`、`RuntimeMXBean`，不会报错。`storage` 用 `Files.getFileStore(uploadDir)` 的 total/usable（used=total-usable，free=usable，1 位小数）；`uploadsBytes/uploadsFiles` 遍历 uploads 目录并缓存 30s（上传/删除/处理完成/失败时主动失效缓存，避免管理台看到陈旧计数）。`traffic` 只白名单映射 lead 的状态文件字段；文件缺失/损坏/`usedBytes` 缺失 → `available:false`、数值 0、时间为 null、`note` 说明原因（仍 200）。
- 告警：`storage` percent ≥ 80 → WARNING（`存储空间不足`）、≥ 90 → CRITICAL（`存储空间严重不足`）；`traffic` 同理（`流量使用接近上限` / `流量使用即将超限`），仅 available 时；`alerts` 顺序固定 storage → traffic；无告警 `[]`；阈值/percent 使用原始值比较（`>=`），响应 percent 保留 1 位。
- 定时邮件（`SystemAlertNotifier`，`@Scheduled(initialDelay=30000, fixedDelay=${app.monitor.alert-check-interval-ms})`）：SMTP 关闭只清理冷却状态、不发信；有告警逐条向 `ALERT_EMAIL` 发信（主题 `[半亩告警] 存储空间不足（WARNING）`；正文含当前百分比/阈值/剩余/检测时间/建议/华为云提示）；`AlertCooldown` 内存态：同 key 同 level 在 360 分钟内不重发，WARNING↔CRITICAL 切换立即发（切回也立即），告警恢复清空该 key 状态（再次告警立即发）；**发送成功才 markSent**，失败只 log、下轮重试；重启后内存冷却清空，可重发（契约允许）。

### 11.5 注册欢迎邮件

- `AuthService.register`：user 插入 + 验证码已消费后，注册 `TransactionSynchronization.afterCommit`（事务未提交/回滚不发信；`issueSession` 失败回滚也不发信）→ `MailSenderService.sendWelcomeEmail(email, username, nickname)`；无事务上下文（单测）直接调用。`afterCommit` 回调与 `MailSenderService` 双层 catch，**任何 SMTP 异常/超时/未配置都不影响注册成功**。
- `MailSenderService.sendWelcomeEmail`：`SMTP_ENABLED=false` → 只记 `[AAALIFE_WELCOME_EMAIL] 跳过（SMTP_ENABLED=false）`，不访问 `JavaMailSender`；开启时 `MimeMessageHelper(mime, true, "UTF-8")`，主题 `欢迎来到半亩 · 一封写给你的小信`，HTML + 纯文本备用；失败 `log.warn` 吞掉。`WelcomeEmailComposer` 纯函数提供文案：感谢注册/支持、试运行声明、奇怪问题欢迎吐槽/建议、`1272183319@qq.com`（`mailto:` + 可见文本）、「半亩方塘一鉴开，天光云影共徘徊」、安静/私密/只与重要的人分享日常影像/把日常收进一册温柔里、底部「半亩 · 试运行中」；昵称/用户名/反馈邮箱在 HTML 中全部 `HtmlUtils.htmlEscape`，纯文本不转义、不含 HTML 标签；品牌只写「半亩」。
- 验证码邮件与 `[AAALIFE_EMAIL_CODE]` 标记未改动。告警邮件 `sendAlertEmail(to, alert, detectedAt)` 单独用 `SimpleMailMessage`，SMTP 关闭/失败返回 false 且不抛。

### 11.6 错误码与契约偏差/未验证项

- 新增错误码仅 40930 / 40931（见上）；旧错误码/旧安全断言未改。上传规则字段未增删，仅默认上限按契约更新（`/api/meta/upload-rules` 的 `videoMaxBytes=1073741824`；`.env` 覆盖时仍以 env 为准）。
- **判定顺序**：详情/stream/download 先做可见性鉴权（资源不存在 40402；游客看私有 40100；非好友看 FRIENDS 40301），再判处理状态。因此契约「非 READY 时非 owner → 40402」对**本来可见**的非 owner（游客/好友看 PUBLIC/FRIENDS）成立；对无权查看者仍保留原 40100/40301，不因 PENDING 额外暴露存在性。管理员与 owner 的 40930/40931 完全按契约。
- **保留原文件的例外**：原图长边 ≤1920 且压缩产物比原文件更大时保留原文件（契约允许，仍只存一份；这类小图不会做 EXIF strip，浏览器按原图显示；若希望一律去 EXIF 可把该策略改为始终用压缩产物）。视频不做「更大则保留原文件」（原视频必须转码为 H.264 MP4，契约未给该例外）。
- **`process_error` 文案**为固定安全文案（不含 stderr）；stderr 尾部只进日志，日志可能含内部 storage_key 路径（非用户敏感信息）。
- **未验证（本机 Windows 无 ffmpeg/ImageMagick，真实处理由 lead 在生产 Linux 验证）**：真实 `convert`/`identify`/`ffmpeg`/`ffprobe` 命令执行与产物（JPEG/WebP/PNG/GIF/MP4/WebM、竖屏/旋转、无音轨/有音轨、fps=24/30/60、超 1920 缩放、保留原文件分支、失败/超时/重启恢复/并发长视频+图片）。本机已用纯逻辑单测覆盖命令参数、尺寸/fps 计算、ffprobe/identify 解析、状态访问规则、告警阈值/cooldown、欢迎邮件转义/跳过、`AuthService` afterCommit 与 SMTP 失败不影响注册；`phase4-smoke.mjs` 用 legacy 模式 + SQL 手置状态验证 HTTP 访问语义/管理台接口/流量告警（不依赖 ffmpeg）。
- **`/api/admin/system` 的 storage 百分比**按 `FileStore.getUsableSpace()`（非 `getFreeSpace`，与契约 usable 一致），可能因 root 保留块略低于 `df` 显示；本地/生产以系统为准。`traffic.usedPercent` 直接采用 lead 文件值（缺省才用 used/quota*100 计算并封顶 100），`remainingBytes` 取文件值并 `max(0,...)`。
- **`generatedAt` 格式**沿用全站 `LocalDateTime` 序列化（空格分隔），不是契约示例中的 `T`；前端 `formatSystemTime` 同时接受 `T`/空格。若验收严格按 ISO `T` 可改该字段为 String。
- 欢迎邮件/告警邮件真实 SMTP 投递（QQ 邮箱授权码/IMAP）未在本地验证（本地 `.env` `SMTP_ENABLED=false`），由 lead 在生产验证；本地已验证 SMTP=false 跳过日志、mock 发送成功/失败路径与 HTML+纯文本 multipart/转义。
- 真实 1GiB 视频上传/12h 超时未本机压测；本次按契约把默认上限改为 1GiB / 1GiB+16MiB（本地 `imageMaxBytes` 实测 20MiB；旧回归中 20MiB+1 拒绝用例已跑通）。
- 本地 `.env` 已被本 agent 设置 `MEDIA_PROCESSING_ENABLED=false` 并更新 4 个上限 + `TRAFFIC_STATE_FILE=F:/AAALife-dev/state/traffic.json`（该文件为 ignored，不提交）；`.env.example` 默认仍 `true`（新配置已补齐）。

### 11.7 第 4 期测试（本地）

- `mvn test`（JUnit 5，纯逻辑不连 DB/SMTP/ffmpeg）：**62/62 通过** —— `MediaCommandBuilderTest`(19)、`MediaProbeParserTest`(7)、`MediaProcessAccessPolicyTest`(8)、`SystemAlertRulesTest`(11)、`WelcomeEmailComposerTest`(6)、`MailSenderServiceTest`(6)、`AuthServiceWelcomeEmailTest`(5)。覆盖：命令参数/尺寸/fps/格式质量、ffprobe/identify 解析、状态访问规则与 40930/40931/40402、告警阈值/顺序/文案与 cooldown（同 level 抑制、切换立即、恢复清空、失败不记）、欢迎邮件内容/转义/跳过、SMTP 失败不抛出、注册事务 afterCommit 才发信。
- `node backend/scripts/phase4-smoke.mjs`（本地 legacy 模式，真实 HTTP + MySQL + 日志；不依赖 ffmpeg）：**72/72 通过**（`logs/phase4-smoke-run1.log`）。覆盖列表状态过滤、详情/stream/download 全规则、admin 素材 processError 与 stream 40930/40931、PATCH/DELETE 非 READY、`/api/admin/system` 权限/no-store/结构/traffic 缺失/85% WARNING/92% CRITICAL/50% 无告警、无敏感信息、欢迎邮件 SMTP=false 跳过日志；自动清理 `p4test_*` 与恢复 traffic 文件。
- 旧回归（legacy 模式：`MEDIA_PROCESSING_ENABLED=false`，新上限 20MiB/1GiB）：`smoke-test.mjs` **477/0**、`security-regression.mjs` **94/0**、`friend-smoke.mjs` **268/0**、`admin-smoke.mjs` **396/0**，全部通过（日志 `logs/phase4-regress-*.log`）；旧测试仅把 50MiB/2GiB 回退默认值与文案改为新默认，安全断言未削弱。`phase4-smoke` 先跑（72/0），旧回归随后依次跑；`admin-smoke` 会 logout 管理员（按既有约定）。
- 真实媒体处理（ffmpeg/ImageMagick、1GiB、重启恢复、图片/视频并发）由 lead 在生产 Linux 验证；建议检查 worker 日志 `素材处理开始/完成/失败`、`PROCESSING→PENDING 重置数` 与 `media` 行字段。

## 12. 第 4b 期（流畅播放 720p≈1.5Mbps + 1080p 下载主文件 + 封面 + MOV/HEVC + 小视频不重编码）

> 契约：`F:/AAALife-dev/phase4b_contract.md`。目标：华为云 EIP 2Mbps 下视频优先流畅播放；新视频同时保留 1080p 主文件供下载；现有视频（生产 id17/id18）**不重新处理、不改行/文件**；旧素材无 playback/cover 时行为与字段保持原样（`playbackSize=null`、`coverUrl=null`）。

### 12.1 数据库（`sql/04_phase4b_playback_cover.sql` + `sql/01_schema.sql`）

- `media` 追加（全部 NULL 默认、不 UPDATE 旧行、不加索引、不改旧列语义）：`playback_key VARCHAR(255)`、`playback_size BIGINT UNSIGNED`、`playback_width/height INT UNSIGNED`、`cover_key VARCHAR(255)`、`cover_size BIGINT UNSIGNED`、`cover_mime VARCHAR(64)`、`cover_width/height INT UNSIGNED`。
- 旧库（已执行 03）停服备份后执行 `04_phase4b_playback_cover.sql` **一次**；新库直接 `01_schema.sql`（已含全部列）。旧行全部 NULL，worker 只处理 `process_status='PENDING'` 的新上传，不回溯、不重转码。
- 本地 MySQL 3307 已执行 04；本地既有 1 条素材（id51）新列保持 NULL，`process_status` 等旧字段未变。**未触碰生产 id17/id18**。
- 删除/失败清理：`storage` + playback（仅当 `playback_key` 非空且 ≠ `storage_key`）+ `cover` + 由 storageKey 派生的 `-playback.mp4`/`-cover.jpg` 固定候选（清理「落位后 DB 未写回」的中断遗留；不存在为空操作），`LinkedHashSet` 去重避免重复删。

### 12.2 配置（均有默认，旧 `.env` 无需新增必填项）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `MEDIA_VIDEO_PLAYBACK_MAX_LONG_EDGE` / `MEDIA_VIDEO_PLAYBACK_MAX_SHORT_EDGE` | `1280` / `720` | 播放版目标：横屏/方形 1280x720，竖屏 720x1280；只缩不放；even |
| `MEDIA_VIDEO_PLAYBACK_VIDEO_BITRATE` | `1300k` | `-b:v` 单遍 ABR |
| `MEDIA_VIDEO_PLAYBACK_MAXRATE` | `1500k` | `-maxrate` |
| `MEDIA_VIDEO_PLAYBACK_BUFSIZE` | `3000k` | `-bufsize` |
| `MEDIA_VIDEO_PLAYBACK_AUDIO_BITRATE` | `128k` | 有音轨时 AAC 128k/48k/2ch（无音轨 `-an`） |
| `MEDIA_VIDEO_PLAYBACK_PRESET` | `veryfast` | libx264 preset（High/yuv420p） |
| `MEDIA_VIDEO_PLAYBACK_REUSE_MAX_BPS` | `1500000` | main ≤720p 且 `file_size*8*1000/duration_ms ≤ 该值` → 复用 main，不额外编码 |

`AppProperties.Media` 末尾追加上述 8 字段；`application.yml` `app.media.video-playback-*` 与 `.env.example` 已同步；封面固定常量在 `MediaCommandBuilder`（`COVER_MAX_EDGE=640`、`COVER_JPEG_QUALITY=82`、视频 `-q:v 3`）。

### 12.3 视频产物语义（`MediaProcessingService` + `MediaProcessingWorker`）

- **main（download 始终用；`storage_key`/`file_size` 仍是主文件）**：
  - **remux 不重编码**条件（`MediaCommandBuilder.canRemuxMain`）：`h264` + `pix_fmt=yuv420p` + 尺寸已在 1080p 上限内（`fitsWithin`：横/方 1920x1080、竖 1080x1920）+ 平均 fps >0 且 ≤30 + 音频为 AAC 或没有音轨。命中 →
    `ffmpeg -nostdin -y -i src -map 0:v:0 -map 0:a:0? -c copy -movflags +faststart -map_metadata -1 -map_chapters -1 out.mp4`（视频/音频都 copy；输出 MP4；`originalName` 改 `.mp4`；mime `video/mp4`）。
  - 否则走既有 1080p CRF25/H.264 High/yuv420p/AAC128/30fps 上限转码（HEVC、10bit、4K、>30fps、非 AAC 音轨等）。`.mov` H.264/AAC 合规 → 仅 remux；HEVC `.mov` → 转 H.264。
  - main/remux/转码失败 → 抛 `MediaProcessException` → worker 标 `FAILED` + 安全 `process_error`（如「视频转码失败，请稍后重试」）+ 删原文件/产物；**main 失败才 FAILED**。
  - main 输出 ffprobe 复检：尺寸 ≤1080p、H.264/yuv420p、有音轨时 AAC 且未丢失、avg fps ≤30（未知跳过）；否则按校验失败（`视频处理结果校验失败，请稍后重试`）。
- **playback（`stream` 默认播放流；`playback_key` 可=storage_key）**：
  - 复用条件（`canReusePlayback`）：main 宽高 even 且 ≤720p（1280x720；竖屏 720x1280；不放大）且 `file_size*8*1000/duration_ms ≤ MEDIA_VIDEO_PLAYBACK_REUSE_MAX_BPS` → **不编码**；`playback_key=storage_key`、`playback_size=file_size`、宽高=main 宽高。
  - 否则由 **main** 生成 720p 播放版：`-vf scale=…[,fps=30]`（仅 main fps>30 才加 fps；≥720p 才 scale）、`-c:v libx264 -preset veryfast -b:v 1300k -maxrate 1500k -bufsize 3000k -profile:v high -pix_fmt yuv420p`（**不写 -crf**）、有音轨 `-c:a aac -b:a 128k -ar 48000 -ac 2` / 无音轨 `-an`、`-movflags +faststart -map_metadata -1 -map_chapters -1`；输出 `{storage_base}-playback.mp4`（`playback_key` 为派生 key，`originalName` 仍 `.mp4`）。
  - 输出 ffprobe 校验：尺寸 ≤1280x720、h264/yuv420p、音轨存在性与 AAC、fps≤30；总码率合理（`isReasonablePlaybackBitrate`：≤`max(1.6Mbps, 2×maxrate)`）；失败/超时 → **WARN 降级**（`playback=null`，`stream` 回退 main），不影响 READY。
- **cover（`cover_key` 独立 JPEG 文件 `{storage_base}-cover.jpg`，`cover_mime=image/jpeg`）**：
  - 视频：从 main 在 `min(1.0s, duration/3)` 抽 1 帧：`ffmpeg -ss <t> -i main -map 0:v:0 -frames:v 1 -update 1 -an -vf scale=<w>:<h> -c:v mjpeg -q:v 3 -map_metadata -1 -f image2 out.jpg`；目标 `targetForVideo(mainW, mainH, 640, 640)`（等比、不放大、even）。
  - 图片：从 main（压缩产物；保留原图时用原图）`convert <main>[gif[0]] -auto-orient -resize 640x640> -background white -alpha remove -alpha off -strip -quality 82 out.jpg`（透明 PNG/GIF 白底 flatten；GIF 取第一帧）。
  - 均用 `identify` 校验封面尺寸 ≤640；失败/超时/校验不过 → WARN 降级（cover 字段 null、`coverUrl=null`），不影响 READY。体积 >100KB 只 WARN（目标 <100KB）。
- **落位与 READY 时机**：service 返回 main 临时文件 + playback（复用 or 临时文件）+ cover 临时文件；worker 在 main+playback 尝试+cover 尝试 **全部完成** 后，先检查行仍存在/PROCESSING，再依次落位 main → playback → cover（后两者落位失败也 WARN 降级），最后**一次条件 UPDATE** 写 READY + 全部新字段。
  - 第 4b 期新增列：`playback_key/playback_size/playback_width/playback_height/cover_key/cover_size/cover_mime/cover_width/cover_height`；失败时这些列置 NULL。
  - 写回未命中（行被并发删除/状态变更）→ 删除已落位的 main（仅 mainMoved）、moved playback、moved cover；`finally` 清理未落位临时文件；`markFailed` 删除 `MediaArtifactKeys.cleanupKeys(media)` 全部 key（含派生候选）。
  - 落位阶段失败（IO）处理：main 替换失败 → 按 main 失败标 FAILED；playback/cover 落位失败 → 删除目标残留并降级为 null，继续 READY。
- **进程中断/重启**：维持原语义——中断不标 FAILED，保留 PROCESSING，启动重置 PENDING 重跑；重跑会覆盖派生 key；无新增定时任务，图片/视频各 1 并发、总并发 2、线程池 4 不变。

### 12.4 API 字段与端点

- `MediaVO` 末尾追加：`playbackSize`（默认播放流字节数；无播放版/旧视频/图片 null；复用 main 时=fileSize）、`coverUrl`（READY 且有封面：`/api/media/{id}/cover`；否则 null）。**不暴露** `playback_key/cover_key`。
- `AdminMediaVO` 末尾追加：`playbackSize`、`coverUrl`（`/api/admin/media/{id}/cover`）。`AdminQueryMapper.MEDIA_SELECT` 已加全部新列；admin 查询 SQL 仍显式列清单。
- `streamUrl` 语义不变（`/api/media/{id}/stream`），后端 `stream` 改为 `MediaService.openPlaybackContent`：有 `playback_key` 用 playback 文件（大小/路径），否则 main；mime 仍取 `media.mime_type`（新视频 video/mp4）；Range 206/416 复用 `MediaStreamWriter`。无 playback（旧视频/图片/降级）→ main。
- `downloadUrl` 语义不变，`download`/`openContent` **始终 main**（`storage_key`）。管理员 stream 同样走 playback；管理员 download 走 main。
- 新端点：
  - `GET /api/media/{id}/cover`（`@PublicApi`，普通端 `Cache-Control: private, no-cache`）
  - `GET /api/admin/media/{id}/cover`（`@AdminApi` 类级保护；`Cache-Control: no-store`）
  - 鉴权顺序与 detail/stream 相同：`assertCanView`（游客/PRIVATE 40100、非好友 FRIENDS 40301、不存在 40402）→ `MediaProcessAccessPolicy`（非 READY：非 owner 40402；owner/admin 40930/40931）→ 无 `cover_key`/文件缺失 → **40404**。
  - 响应：`Content-Type=cover_mime`（image/jpeg）、`Content-Length`、`X-Content-Type-Options: nosniff`、`Cache-Control` 如上；不支持 Range（忽略并返回完整 200）；`Content-Disposition: inline`。
  - `MediaStreamWriter.writeCover` 用 FileChannel 分块输出；不打日志字节；封面缺文件只 40404。
- `.mov`：`FileValidator.VIDEO_EXTENSIONS=["mp4","webm","mov"]`；`ACCEPT` 追加 `video/quicktime`；`SPECS` mov → `video/quicktime`；魔数 `ftyp@4`（含 qt 品牌），兼容经典 QuickTime 顶层 atom（`moov/mdat/wide/free@4`）；`.mov` 输出 `.mp4`/originalName 改 `.mp4`（`originalNameToMp4` 已支持，测试含 `clip.mov`）。`.m4v` 未加。`/api/meta/upload-rules` 自动返回含 mov；旧测试断言已更新为 `["mp4","webm","mov"]` 与含 quicktime 的 accept。
- admin 概览 `mediaBytes`（`AdminQueryMapper.sumMediaBytes`）改为去重公式：
  `SUM(file_size + CASE WHEN playback_key IS NOT NULL AND playback_key <> storage_key THEN COALESCE(playback_size,0) ELSE 0 END + COALESCE(cover_size,0))`。
  复用 main（playback_key=storage_key）时不重复计；旧行/无产物时与旧 SUM(file_size) 等价；`uploadsBytes` 仍遍历 uploads 实际占用。
- `MediaProcessAccessPolicy` 未改；`ErrorCode` 未新增（仍 40930/40931/40404）。

### 12.5 第 4b 期测试（本地）

- `mvn test`（JUnit 5，纯逻辑/mock，不连 DB/SMTP/ffmpeg）：**104/104 通过**（12 个测试类；`logs/phase4b-junit.log`）。新增/更新：`MediaCommandBuilderTest`(31：remux 条件/命令、复用条件/边界、720p ABR 命令/竖屏/低帧率/无音轨、封面命令/时间点、MOV 命名、码率解析/合理性)、`MediaProbeParserTest`(8：codec/pix_fmt/audioCodec、HEVC 10bit)、`FileValidatorMovTest`(9：ftyp/qt/经典 atom、MIME/魔数/头像/超限)、`MediaArtifactKeysTest`(5：派生 key/清理去重/复用/旧行)、`MediaPhase4bVoTest`(8：MediaVO/AdminMediaVO playbackSize/coverUrl/非 READY 隐藏/旧行 null)、`MediaProcessingServicePhase4bTest`(4：合规 720p remux+复用 main+封面；HEVC 4K60 转码且 playback/封面失败降级不抛；main 失败抛安全文案并清临时文件；1080p 高码率生成独立 720p playback)、`MediaProcessingWorkerPhase4bTest`(2：成功落位 main/playback/cover 并一次 UPDATE 写 READY+新列；main 失败标 FAILED 并去重删除 storage+派生 playback+派生 cover)；其余 62 项旧单测保持通过。
- `node backend/scripts/phase4b-smoke.mjs`（legacy 模式，真实 HTTP + MySQL + 手动模拟 playback/cover 文件/字段；不依赖 ffmpeg）：结果见 §9 新增行。覆盖 MOV 接受/拒绝、upload-rules、legacy 新字段 null、stream=playback（含 Range）/download=main、复用 main、cover 端点权限/非 READY/40404/admin no-store、Admin VO/列表、overview 去重计费、DELETE 清理与计数回落；自动清理 `p4b_*`。
- 旧回归（legacy）：`smoke-test.mjs` **477/0**、`security-regression.mjs` **94/0**、`friend-smoke.mjs` **268/0**、`admin-smoke.mjs` **396/0**（日志 `logs/phase4b-regress-*.log`）；并重跑 `phase4-smoke.mjs` **72/0**（`logs/phase4b-phase4-smoke.log`）。旧测试仅更新 upload-rules 的扩展名/accept 断言（加入 mov/quicktime），其余安全断言未削弱。frontend 报旧 E2E phase1 89/89、phase2 45/45、admin 59/59 在 4b legacy 后端通过。
- **未覆盖/待生产验证**：真实 ffmpeg/ImageMagick 产物与码率（remux 大小≈源、HEVC 10bit、4K60、720p ABR 实测码率、faststart、封面抽帧质量/体积、GIF/透明 PNG flatten）、真实 2Mbps 网络播放、旧 id17/id18 行/文件/mtime 未变、并发/重启恢复、`.mov` 真文件（含 ftyp/qt 变体）。本机无 ffmpeg/ImageMagick，以上由 lead 在生产验证。

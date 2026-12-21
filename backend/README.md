# AAALife 第 1 期后端（Spring Boot 3 + MyBatis-Plus + MySQL 8 + JWT）

> **开源仓库说明**：本仓库不包含 `.env` 与 `.mvn/maven.config`（后者是本机把 Maven repo 指向 F 盘 `F:/AAALife-dev/m2repo` 的私有配置，已 gitignore）。克隆后直接 `mvn -q -DskipTests package` 即可使用默认 Maven 仓库；下文出现的 F 盘路径均为本机实测环境示例。

> 范围：邮箱验证码、注册/登录/刷新/退出/改密/重置、个人资料/头像/公开主页、素材上传/详情/stream(Range)/download/PATCH/DELETE、三档可见权限、上传规则。
> 不包含好友接口（第 2 期）与管理员后台接口（第 3 期）；`friend_relation` 已用于权限判断，管理员 `ADMIN` 旁路已预留。
>
> **安全整改（task-4 / 审查 H-01、M-01、M-02）已合入**：邮箱 NFKC+strip+lower 规范化 + `utf8mb4_bin` 精确匹配、RESET 验证码绑定库中 `user.getEmail()`；multipart `resolve-lazily` + 容器硬上限；Access JWT 携带 `token_version`（退出/改密/重置后旧 Access 立即 40102，其他会话可用有效 Refresh 恢复）。详见 §7、§8.1、§9、§10。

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
- 关键配置项：`SERVER_PORT`、`DB_URL/DB_USERNAME/DB_PASSWORD`、`JWT_SECRET`（≥32 字节，启动校验）、`JWT_ACCESS_TTL_SECONDS`(1800)、`JWT_REFRESH_TTL_SECONDS`(604800)、`COOKIE_SECURE`、`CORS_ALLOWED_ORIGINS`、`UPLOAD_DIR`、`IMAGE_MAX_BYTES`(50MiB)、`VIDEO_MAX_BYTES`(2GiB，-1 仅取消业务层视频上限)、`MAX_BATCH_COUNT`、`UPLOAD_HARD_MAX_BYTES`(2GB)、`UPLOAD_HARD_MAX_REQUEST_BYTES`(2064MB)、`SMTP_ENABLED`、`MAIL_*`、`ADMIN_*`、`EMAIL_CODE_TTL_SECONDS`(600)、`EMAIL_CODE_COOLDOWN_SECONDS`(60)、`EMAIL_CODE_MAX_ATTEMPTS`(5)、`MULTIPART_TEMP_DIR`。
- **multipart 防护（安全审查 M-01）**：
  - `spring.servlet.multipart.resolve-lazily: true`：multipart 延迟到鉴权拦截器通过后才解析；匿名上传在 401 之前不会落盘。
  - 容器级硬上限：`max-file-size: ${UPLOAD_HARD_MAX_BYTES:2GB}`、`max-request-size: ${UPLOAD_HARD_MAX_REQUEST_BYTES:2064MB}`（超限在解析阶段被拒绝，由全局异常处理转成 41300）。业务层 `IMAGE_MAX_BYTES`(50MiB) / `VIDEO_MAX_BYTES` 校验保留，更小者先生效。
  - **`VIDEO_MAX_BYTES=-1` 与硬上限的关系**：`-1` 只取消“业务层视频上限”，**不能突破容器硬上限**。默认 `UPLOAD_HARD_MAX_BYTES=2GB`（Spring Boot `DataSize` 的 GB/MB 为 1024 进制，即 2GiB=2147483648B）、`UPLOAD_HARD_MAX_REQUEST_BYTES=2064MB`（文件 + multipart 头尾/文本字段，预留 16MiB）。若要真正允许 >2GiB 上传，必须同步调大这两个硬上限；`/api/meta/upload-rules` 仍按 `VIDEO_MAX_BYTES` 原值返回（契约字段不变）。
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
Set-Location AAALife\backend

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
│   ├── controller/   AuthController/UserController/MediaController/MetaController/ApiErrorController
│   ├── domain/       User/Media/UserRefreshToken/EmailVerificationCode/FriendRelation + 枚举
│   ├── dto/          auth / user / media（请求 DTO + VO records）
│   ├── mapper/       UserMapper/MediaMapper/UserRefreshTokenMapper/EmailVerificationCodeMapper/FriendRelationMapper
│   ├── security/     JwtService/JwtAuthenticationFilter/AuthInterceptor/AuthCookieService/AuthContext/
│   │                 PasswordService/TokenHasher/@PublicApi/@UserApi/@AdminApi/LoginUser
│   ├── permission/   MediaPermissionService（唯一权限判定入口）
│   └── service/      AuthService/EmailCodeService/MailSenderService/UserService/MediaService/
│                     FileValidator/FileStorageService/MediaStreamWriter/UserAssembler
├── scripts/
│   ├── smoke-test.mjs                # 主端到端冒烟（477 项断言；含 M-02 期望）
│   ├── security-regression.mjs       # 安全整改回归：H-01 + M-02 + M-01 临时目录峰值（94 项）
│   ├── m01-hard-limit-test.mjs       # 可选：容器硬上限小上限实例回归（16 项）
│   ├── edge-smoke.mjs                # 可选：小上限/cooldown=1/Secure Cookie/并发 Refresh 实例测试（29 项）
│   ├── smtp-failure-test.mjs         # 可选：SMTP 失败 → 500 且作废验证码（7 项）
│   ├── build.ps1 / start.ps1 / stop.ps1 / status.ps1
└── logs/                             # 运行日志（.gitignore 已忽略）
```

81 个 Java 文件（含 `EmailNormalizer`）、约 18 万字节 Java 源码；另外 `scripts/smoke-test.mjs` 约 100KB、`scripts/security-regression.mjs` 约 40KB。分层：controller → service → mapper；权限只走 `MediaPermissionService`；统一异常与响应。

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

## 9. 自测结果与当前运行状态

运行环境：`JAVA_HOME=C:\Users\L1z\.jdks\openjdk-23`，Maven 本地仓库 `F:/AAALife-dev/m2repo`，MySQL 3307，`.env` 原样使用（未修改）。

| 测试 | 命令 | 结果 |
|---|---|---|
| 构建（安全整改后） | `JAVA_HOME=...openjdk-23`；`mvn -q -DskipTests package`（`.mvn/maven.config` 固定 repo；等价 `scripts\build.ps1`） | 成功；`target/aaalife-backend.jar`（31.6MB，11:29 构建） |
| 主端到端冒烟（整改后） | 停服 → 构建 → `scripts\start.ps1` → `node scripts\smoke-test.mjs`（8080） | **PASS=477, FAIL=0**（19 sections；`logs/smoke-risk-run1.log`）；已更新 M-02 期望（退出/改密/重置旧 Access → 40102） |
| 安全整改回归（H-01/M-01/M-02） | `node scripts\security-regression.mjs`（8080，新 schema） | **PASS=94, FAIL=0**（`logs/security-regression-run2.log`）；详见下方 |
| M-01 容器硬上限 | 8082 临时实例（`UPLOAD_HARD_MAX_BYTES=4096`、`UPLOAD_HARD_MAX_REQUEST_BYTES=8192`）；`node scripts\m01-hard-limit-test.mjs` | **PASS=16, FAIL=0**（`logs/m01-hard-run.log`） |
| 边界实例（整改后） | 8082 临时实例（IMAGE=1024、VIDEO=2048、cooldown=1、COOKIE_SECURE=true）；`node scripts\edge-smoke.mjs` | **PASS=29, FAIL=0**（`logs/edge-sec-run.log`）；验证延迟解析下业务 413、重发旧码作废、并发 Refresh 等仍正常 |
| SMTP 失败（整改后） | 8083 临时实例（SMTP_ENABLED=true 指向 127.0.0.1:1）；`node scripts\smtp-failure-test.mjs` | **PASS=7, FAIL=0**（`logs/smtp-sec-run.log`） |
| 构建/启动脚本（本轮） | 旧 8080 已由 lead 停；`scripts\start.ps1` 冷启动新包（写 `logs/backend.pid`）→ 健康 200；`AdminInitializer` 新建管理员 `admin`（id=1） | 成功：**PID 30724**、端口 8080、日志 `backend/logs/aaalife-backend.log` |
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

清理：`smoke-test.mjs` / `edge-smoke.mjs` / `smtp-failure-test.mjs` / `security-regression.mjs` / `m01-hard-limit-test.mjs` 均在开始与结束（异常也）清理自己的测试用户、媒体、好友关系、Refresh/验证码、上传目录与 multipart 临时文件；`security-regression.mjs` 额外清理测试用管理员邮箱变体（`%@aaalife.local`）的 RESET 影子码。交付前核对：数据库仅有 `admin`（id=1，`token_version=0`，email=`admin@aaalife.local`），`media / email_verification_code / user_refresh_token / friend_relation` 均 0 行，`uploads/` 为空，无 `sec_*`/`smoke_*`/`edge_*` 用户。若前端后续联调再产生数据，以实际为准（测试仅按自身前缀清理，不删除其他数据）。测试会推进 `AUTO_INCREMENT`（不影响功能）。自测没有修改 `.env`、`docs/`、`sql/`、`frontend/`。

**当前服务**：**8080 端口运行中**（用整改后重新构建的 jar，经 `scripts\start.ps1` 冷启动，**PID 30724**，工作目录 `backend/`；`logs/backend.pid`=30724，启动于 11:29:39 左右）。日志 `backend/logs/aaalife-backend.log`（控制台 `logs/console.log`）；启动日志已确认 `AdminInitializer: 超级管理员初始化完成 username=admin id=1` 与 `.env` 加载（DB 3307、uploadDir、multipartTempDir）。`5173` 前端仍在运行，可继续联调。**注意 8080 运行中不可重新打包 jar（Windows 文件锁），需先 `scripts\stop.ps1` 再构建/重启。**

## 10. 已知限制 / 风险 / 未测项（含安全整改后）

1. **H-01 邮箱语义**：`EmailNormalizer` 做 NFKC（兼容字符归一：全角/半角等）+ strip + lowercase，**不做**去重音（á≠a、ä≠a、ß≠ss）；NFC/NFD 表示同一个带重音字符的规范等价形式会归为同一邮箱（符合 Unicode 语义）。`user.email` / `email_verification_code.email` 为 `utf8mb4_bin`，按字节精确比较。生产若迁移旧数据，需先规范化/去重旧邮箱（本次 DB 由 lead 重建，无旧数据）。后续新增邮箱入口（如第 3 期管理员找回）必须复用 `EmailNormalizer` 且保持精确列比较，不要退回 `_ai_ci` 语义。
2. **M-02 语义与残留**：`token_version` 是**用户级全局版本**。logout 成功后该用户所有设备的旧 Access 都立即 40102；其他会话需用仍有效的 Refresh 刷新得到最新版本 Access 才能恢复（若某会话只有 Access、无 Refresh Cookie，则会被登出）。只有“当前有效且未撤销”的 Refresh 才会在 logout 时递增版本：缺失/无效/过期/已撤销 Refresh 的重复 logout 仍幂等 200 且不递增（避免重放旧 Cookie 误伤刚恢复的会话）；当前退出会话旧 Refresh 40103。Refresh JWT 不带 `tv`，版本变化不影响其有效性；改密/重置会撤销全部 Refresh。并发 `refresh` 与 `logout`/改密/重置竞态时，refresh 在版本变化前读到旧版本、可能签发一枚旧版本 Access（下一次 Refresh 即可恢复）；SQL 版本 +1 原子、logout 行锁已实现，但极端并发未压测。按 task-4 口径为全局版本吊销，不是单设备 logout。
3. **M-01 延迟解析/硬上限**：`resolve-lazily=true` 依赖所有 multipart 端点都在参数解析前经过 `AuthInterceptor`（当前 `/api/media`、`/api/users/me/avatar` 均为 `@UserApi`）；未来若新增公开 multipart 端点，应自行先鉴权，或至少依赖容器硬上限。Tomcat 在提前 401 后会对剩余请求体按默认 `maxSwallowSize`（2MB）从 socket 读取丢弃（不写磁盘）后可能关闭连接；未调整该值。匿名 24MiB 实测两个端点均 401、临时目录峰值增量 0B。默认硬上限 **2GB/2064MB** 未用真实 2GiB 文件实测（受本机资源限制）；用 4096B 文件上限 / 8192B 请求上限的临时实例实测：≤4096B→200、4097B/5000B→容器 41300、multipart 总长 >8192→41300、无入库/落盘；主冒烟实测 2MiB 图片 200、50MiB+1→41300。`VIDEO_MAX_BYTES=-1` 仅取消业务层视频上限，**有效上限仍为 `min(业务上限, UPLOAD_HARD_MAX_BYTES)` 且受请求硬上限**；要允许 >2GiB 上传需同时调大 `UPLOAD_HARD_MAX_BYTES` 与 `UPLOAD_HARD_MAX_REQUEST_BYTES`。`/api/meta/upload-rules` 仍只返回业务 `videoMaxBytes`（契约字段不变，可能为 -1），前端/文档需知悉有效硬上限。
4. **真实 SMTP 成功投递未实测**（无可用凭证）；失败路径（500 + 作废 + 不泄露）本轮重测 7/7 通过。`MAIL_SSL=false` 时未配置 STARTTLS（按 `.env.example` 的 SSL 465 场景）；若用 587 STARTTLS 需补 `mail.smtp.starttls.enable`。
5. 真实 2GiB 视频整文件上传未测试；后端按 F 盘 multipart 临时目录流式落盘、FileChannel 分块输出，不会整文件读入内存。2MiB 图片、50MiB+1 拒绝、2048B 小上限视频等已验证。
6. 管理员旁路（`resolveListVisibilities` / `assertCanView` 的 ADMIN 分支）仅第 3 期后台审计直接调用；第 1 期 HTTP 层管理员 Token 全被 40300 拦截，bypass 分支未 HTTP 实测（代码审阅）。好友关系由 SQL 直接写 `friend_relation` 验证（第 2 期无好友接口，按设计）。
7. 文件删除 best-effort（DB 已删后磁盘失败只日志），可能残留孤儿文件；无定时清理过期验证码/Refresh 记录（schema 有索引，留待运维脚本）。
8. 多段 Range 未实现（RFC 允许忽略，返回 200 完整流）；`If-Range`/HEAD 未特别测试（Spring 自动 HEAD 映射）。主冒烟覆盖单段 Range 206、后缀、越界、416。
9. 并发：Refresh 同一 token 单飞（实测一个 200、一个 40103）、并发 Refresh 后新 Access 可用；`token_version` 用 SQL 原子 `+1`，logout 用行锁；未做高并发压测。验证码 5 次失败计数、并发发码等沿用上轮实现与测试。
10. 安全审查中除 H-01/M-01/M-02 外的 LOW 项未在本任务范围，行为基本保持：L-01 无 IP/全局限流；L-02 魔数校验深度；L-03 原始 URI 匹配边缘；L-04 CSRF/Origin 校验与 `CORS_ALLOWED_ORIGINS=*` + credentials 陷阱；L-05 JSON `Cache-Control: no-store`/CSP 等安全头；L-06 管理员登录 40310 口令 oracle（`.env` 管理员口令已由 lead 换为随机强口令）；L-07 文档/校验单位/DB 最小权限。上线前应按审查报告继续处理。
11. `.env` 的 `ADMIN_PASSWORD` 已由 lead 更换为随机强口令，本报告/README 不复述；`.env` 已被 `.gitignore` 忽略，切勿提交。日志/测试日志含本地验证码与测试邮箱，不应随交付包发布。
12. JSON 响应头仍为 Spring Boot 3 默认的 `application/json`（没有 `;charset=UTF-8` 参数；body 为 UTF-8，中文已验证；过滤器直接写出的 401/403 JSON 带 charset）。若验收严格要求 header 精确包含 charset，可加 converter 配置，本轮未改。
13. 脚本：`smoke-test.mjs` 已更新 M-02 期望（旧 Access 变 40102、logout 后重新登录继续主流程），并在原 465 项基础上增至 **477** 项；新增 `security-regression.mjs`（94 项）、`m01-hard-limit-test.mjs`（16 项）。本轮构建用 `mvn -q -DskipTests package`（`.mvn/maven.config` 固定 F 盘 repo）；`scripts\start.ps1` 用于冷启动 8080；`scripts\build.ps1` 本轮未单独执行（上轮隔离副本已验证，命令等价）；`start.ps1/stop.ps1/status.ps1` 保持 UTF-8 BOM，编辑时请保留。
14. 测试数据：`smoke-test.mjs`（`smoke_*`）、`security-regression.mjs`（`sec_h01_*` / `sec_m01_*` / `sec_m02_*` + 管理员邮箱变体影子码）、`edge-smoke.mjs`（`edge_*`）、`m01-hard-limit-test.mjs`（`sec_m01_*`）、`smtp-failure-test.mjs`（`smtp_fail@example.test`）均只清理自身前缀/邮箱；`security-regression.mjs` 末尾核对 `sec_*` 用户/媒体/Refresh/验证码均已清理。交付前核对数据库仅 `admin`（id=1，`token_version=0`，email=`admin@aaalife.local`），其余业务表 0 行、`uploads/` 为空。若前端 e2e 之后创建数据，以实际为准（不会被我方脚本删除）。
15. 临时测试实例（本轮 8082 边界/硬上限、8083 SMTP）均已停止；只保留 8080（PID 30724）。管理员账号由本轮启动的 `AdminInitializer` 按新 `.env` 重建（原 admin 已随 lead 重建 DB 删除）。
16. **当前服务**：8080 运行中（整改后新包，PID **30724**，由 `scripts\start.ps1` 启动；`logs/backend.pid`=30724；日志 `backend/logs/aaalife-backend.log`）。复验/重启：`scripts\stop.ps1` → `scripts\build.ps1`（或 mvn）→ `scripts\start.ps1` → `node scripts\smoke-test.mjs`、`node scripts\security-regression.mjs`。8080 运行中不要重新打包（Windows jar 文件锁）。

# 半亩 · 原生部署运维（当前华为云实际采用）

> 当前线上：`http://124.71.236.56`（Ubuntu 24.04 / 2 核 / 1.7GB RAM / 40GB 盘 / Nginx 1.24 + MySQL 8.0.46 + OpenJDK 17 + systemd）。
> Docker Compose 方案仍保留在 [`deploy/`](../README.md) 与 [`docs/14`](../../docs/14-部署与迁移.md)；本目录是本次实际采用的**原生部署**备份/迁移工具与说明。完整决策/资源/安全说明见 [`docs/17-线上部署与半亩更名.md`](../../docs/17-线上部署与半亩更名.md)；压缩/流量/安全待办见 [`docs/18-资源策略与上线待办.md`](../../docs/18-资源策略与上线待办.md)。

## 为什么原生而不是 Docker（本次）

- 服务器只有 **2GB 内存、40GB 系统盘**，无 swap；Docker Engine + 镜像 + 构建缓存通常额外占 **2–4GB**，且本机未安装 Docker；在当前机器上做 Maven/npm 镜像构建也可能吃紧。
- 原生方案：`apt` 安装 Nginx/MySQL 8/JDK17；后端 jar + 前端 dist 在开发机构建后上传；systemd 管理；省磁盘和内存，便于宝塔环境 coexist。
- 一年内不换服务器 → 原生足够；如未来迁移到新机器或需要一致环境，仓库里的 Docker Compose/Caddy 方案随时可用（未在开发机实跑，首次需验收）。

## 线上目录（`/opt/banmu`）

```text
/opt/banmu/
├─ .env                 # 生产环境（600 root:banmu；含 DB/JWT/管理员口令；不入库）
├─ backend/app.jar      # 后端 jar（本地构建上传；和 git commit 同步记录在 docs/17）
├─ web/                 # 前端 dist（Nginx root；不暴露 uploads）
├─ uploads/             # 用户素材（唯一持久媒体目录，banmu:banmu 750）
├─ multipart-tmp/       # 上传临时目录（banmu:banmu 750）
├─ logs/                # aaalife-backend.log（logback 20MB×7 轮转）
├─ source/              # Gitee 源码副本（git；供迁移 source.tar.gz）
├─ backups/             # 备份/迁移包（600；必须复制到服务器之外！）
├─ ops/banmu_ops.py     # 原生备份/迁移/校验/恢复工具；/usr/local/bin/banmu-ops 软链
└─ ops 之外：/etc/nginx/sites-available/banmu、/etc/nginx/snippets/banmu-security-headers.conf、/etc/systemd/system/banmu.service、/etc/mysql/mysql.conf.d/zz-banmu.cnf
```

服务：`systemctl status banmu nginx mysql`；日志：`journalctl -u banmu -n 100` 或 `/opt/banmu/logs/aaalife-backend.log`。

## 工具：`banmu_ops.py`（Python3 标准库；root）

```bash
sudo banmu-ops status
sudo banmu-ops backup --with-config          # 日常备份（推荐 cron 每天；立刻 scp 到服务器之外）
sudo banmu-ops export-migration              # 整站迁移包（含 source/jar/web/config/DB/uploads）
sudo banmu-ops verify <archive>              # 外层 sha256 + manifest 逐文件 + 安全路径
sudo banmu-ops verify-restore <archive>      # dry-run 校验
sudo banmu-ops restore <archive> [--force]   # 恢复/迁移（默认拒绝覆盖非空库；--force 自动 pre-restore 备份）
```

### 备份包（`banmu-backup-<UTC>.tar.gz`）

`backup.sql.gz`（mysqldump 一致快照）+ `uploads.tar.gz` + `manifest.json`（表行数、uploads 文件数/字节、逐文件 sha256、git commit）+ `RESTORE.txt` + `.sha256` 旁车；`--with-config` 另含 `config/`（`.env`、Nginx、systemd；明文密钥注意 600）。
保留策略：默认保留最近 14 份且 30 天内；`banmu-pre-restore-*` 不自动清；迁移包不自动清。

### 迁移包（`banmu-migration-<UTC>.tar.gz`，约 65MB 空库时）

= 备份载荷 + `source.tar.gz`（git archive HEAD，不含 .git/.env/data/backups）+ `app.jar` + `frontend-dist.tar.gz` + `config/` + `ops/banmu_ops.py` + manifest + RESTORE。
迁移包含用户私密素材与明文配置，**600 权限、可信渠道、立刻复制到旧机之外、不放公开网盘/仓库**。

### 迁出 / 新机 / 回退

```bash
# 旧机
sudo banmu-ops backup --with-config                # 或直接 export-migration
sudo banmu-ops export-migration
# scp 到本地/对象存储，并在异地 sha256sum -c
sha256sum -c banmu-migration-<UTC>.tar.gz.sha256
# 新机：安装 Ubuntu24.04 + openjdk-17-jre-headless nginx mysql-server（2GB 内存加 swap）
# 取得迁移包与 ops/banmu_ops.py（可从迁移包解出；RESTORE.txt 有完整步骤）
sudo python3 ops/banmu_ops.py verify <archive>
sudo python3 ops/banmu_ops.py restore <archive>   # 非空库需 --force；会自动 pre-restore 备份
# 切 DNS / 安全组放行 80/443；验证 /api/meta/upload-rules、/admin/login、上传预览下载
```

`restore` 会：校验 → 安全解包 → 还原配置（`--skip-config` 可保留本机）→ 创建/更新 MySQL `media_app` 账号（用包内 `.env` 的 `DB_PASSWORD`）→ 建库导入 SQL → 还原 uploads → 还原 jar/web/source/ops → `nginx -t` → 启动 `banmu` → 健康检查。
**注意**：`restore` 对非空库默认拒绝；`--force` 前自动备份到 `backups/banmu-pre-restore-*`。恢复后会切换 service/.env 配置，请先在演练/新机验证。

## 自动备份（已安装）

`banmu-backup.timer` + `banmu-backup.service` 已安装并启用（位于 `/etc/systemd/system/`，源文件在本目录）：

```bash
systemctl list-timers banmu-backup.timer          # 下一次：每日 03:30（CST，随机延迟 ≤5 分钟）
sudo systemctl start banmu-backup.service        # 立即跑一次
journalctl -u banmu-backup.service -n 20 --no-pager
```

- 执行：`/usr/local/bin/banmu-ops backup --with-config --keep-count 7 --keep-days 14`；保留最近 7 份 / 14 天；`Persistent=true`（停机后会补跑）。
- **同盘自动备份 ≠ 异地备份**：服务器丢失/回收时一起没；仍需定期下载或接 COS/OBS。详见 docs/18 §6。

## 第 4b 期（2026-12-23）：播放体验优化部署

1. 先备份：`sudo banmu-ops backup --with-config`。2. 执行一次迁移 `sql/04_phase4b_playback_cover.sql`（只给 `media` 加 9 个可空列；**不 UPDATE 旧行**，现有 id17/id18 保持原样）。3. 部署新 `app.jar` 与新 `web` dist，重启 `banmu`；`/api/meta/upload-rules` 应含 `videoExtensions: ["mp4","webm","mov"]` 与 `video/quicktime`。4. 新上传视频产出 main（1080p 下载）+ 720p≈1.5Mbps playback（默认 stream）+ 640 JPEG cover；旧视频不重处理（无 playback/cover，页面静态占位）。8 个 `MEDIA_VIDEO_PLAYBACK_*` 都有默认值，旧 `.env` 可不改。详见 [`docs/21`](../../docs/21-第4期b-播放体验优化（720p流畅版·封面·MOV）.md)。

## 流量计量（第 4 期）

`banmu-traffic.timer` 每分钟运行 `traffic_meter.py`：读 `/proc/net/dev` 所有非 lo 接口 tx 字节，写
`/opt/banmu/state/traffic.json`（周期、配额、已用/剩余、百分比、measuredAt；644，无敏感信息）。
周期默认 `2026-12-22T13:00:00+08:00 → 2027-01-23T00:00:00+08:00`、配额 100GiB；到期按同周期时长自动滚动；重启计数器回退按当前值续算。
**本地近似**（SSH/备份下载等也计入，首轮若开机晚于周期开始则计入开机以来），实际以华为云控制台为准；后端 `/api/admin/system` 读取此文件。 
环境变量：`TRAFFIC_STATE_FILE`、`TRAFFIC_QUOTA_BYTES`、`TRAFFIC_CYCLE_START/END`；阈值 `STORAGE_WARN_PERCENT/STORAGE_CRITICAL_PERCENT/TRAFFIC_WARN_PERCENT/TRAFFIC_CRITICAL_PERCENT`、`ALERT_EMAIL`、`ALERT_COOLDOWN_MINUTES`、`ALERT_CHECK_INTERVAL_MS`。 
查看：`systemctl list-timers banmu-traffic.timer`、`cat /opt/banmu/state/traffic.json`、`journalctl -u banmu-traffic.service -n 20`。

## 已验证 / 未验证

- ✅ 已实测：备份生成；迁移生成；`verify`（sha256/manifest/安全路径）；**沙箱恢复**（临时 DB `banmu_restore_test` + 临时 app-dir，`--skip-config --no-start`）导入成功、非空拒绝覆盖守卫生效、生产未受影响；线上生产冒烟 23/23（见 docs/17）；`banmu-backup.timer` 已启用并手动触发成功；`banmu-traffic.timer` 每分钟写 `/opt/banmu/state/traffic.json`；第 4 期生产实测见 docs/20。
- ⚠️ **未做完整生产 restore 演练**：不在运行中的线上直接覆盖；建议首次迁移前在临时 VM/新机演练一次（`verify-restore` + restore + 页面验收）。`restore` 的 `--force` 自动 pre-restore 路径建议演练验证。
- ⚠️ 原生部署不在 `deploy/tools/validate_deploy.py` 的 Docker 校验范围；本目录脚本以服务器实测为准。Docker 迁移 runbook 的未验证边界仍适用 docs/14。

## 首次部署命令记录（本次实际执行）

```bash
apt-get update && apt-get install -y openjdk-17-jre-headless nginx mysql-server
# 2GB swap：fallocate -l 2G /swapfile; chmod 600; mkswap; swapon; 写入 fstab
# MySQL：/etc/mysql/mysql.conf.d/zz-banmu.cnf（bind 127.0.0.1、skip-log-bin、performance_schema=OFF、buffer_pool 128M、max_connections 50、utf8mb4_0900_ai_ci、+08:00）
# 建库：mysql < source/sql/01_schema.sql；创建 media_app@localhost/127.0.0.1 并授权 media_share.*
# 后端：systemd banmu.service，User=banmu，-Xms128m -Xmx384m --server.address=127.0.0.1；Env 来自 /opt/banmu/.env
# Nginx：80 default_server；/api/ → 127.0.0.1:8080；静态 /opt/banmu/web；gzip、assets 长缓存、SPA、安全头/CSP、/uploads 404、X-Forwarded-For $remote_addr
# 上传上限（生产）：图 20MiB、视频 100MiB、批量 20、Nginx client_max_body_size 140m
```

管理员登录：`http://124.71.236.56/admin/login`，用户名 `admin`，密码在 `/opt/banmu/.env` 的 `ADMIN_PASSWORD`；改密见 [`docs/17`](../../docs/17-线上部署与半亩更名.md) §5。

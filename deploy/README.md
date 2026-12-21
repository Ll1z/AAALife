# AAALife 部署与迁移层 · 速查（deploy/）

> **完整 runbook 见 [`docs/14-部署与迁移.md`](../docs/14-部署与迁移.md)**（架构、首次部署、HTTPS、环境变量、管理员改密、备份策略、迁移导出、新机恢复、回滚、演练、排障、安全与未验证边界）。
> 本文件只做文件索引与命令速查。**所有运维脚本在 Linux 云服务器上运行；Windows 开发机没有 Docker，仅做了静态/语法/函数级自检（见文末）。**

## 1. 部署单元是什么

```
deploy/
├─ docker-compose.yml        db(mysql:8.0) + backend(多阶段 JAR) + web(Caddy 2 + 前端 dist)
├─ backend.Dockerfile        后端镜像（Maven 构建 → JRE17，非 root UID 10001）
├─ web.Dockerfile            前端+Caddy 镜像（Node 构建 → caddy:2-alpine，Caddyfile 烘焙）
├─ Caddyfile                 自动 HTTPS、/api 反代、SPA fallback、安全头、uploads 显式 404、XFF 覆盖
├─ .env.production.example   生产环境模板（复制为 .env.production，chmod 600；真实 env 不入库）
├─ up.sh / down.sh / status.sh / verify.sh / logs.sh
├─ backup.sh                 日常备份（在线；默认不含配置；保留策略；可选 rclone 异地）
├─ export-migration.sh       整站迁移包 = DB dump + uploads + 源码 source.tar.gz + manifest [+ 配置]
├─ import-migration.sh       新机恢复 / 同机回滚（默认拒绝覆盖；--force 先自动 pre-restore 备份）
├─ restore.sh                import-migration.sh 的兼容别名
├─ RESTORE.txt               打进每个归档包内的恢复速查
├─ backup.cron.example       cron / systemd timer / 异地同步示例
├─ lib/common.sh             共用函数（compose 调用、env 解析、DB、健康等待、归档、清理）
└─ tools/
   ├─ envtool.py             环境文件解析/校验/端口监听检测
   ├─ manifest.py            project-info、source-archive、manifest build/verify、安全解包、tar 统计
   └─ validate_deploy.py     无 Docker 静态校验（最小 YAML 子集解析 + 结构/环境/挂载/Caddy/脚本检查）
```

运行时数据全部在 `deploy/data/`（**不入 git、不进镜像**）：
`mysql/`（MySQL 数据）、`uploads/`（媒体+头像）、`multipart-tmp/`、`logs/`、`caddy/{data,config}`（证书/ACME 账户）。
备份/迁移包在 `deploy/backups/`。换服务器 = 迁移包 + `deploy/.env.production` 一起带走；新机 `import-migration.sh` 恢复。

## 2. 首次部署（最短路径，完整步骤/注意见 docs/14）

前提：Linux 云服务器（建议 ≥ 2 vCPU / 2 GiB RAM / 40 GiB 系统盘 + 数据盘）、Docker Engine + Compose v2、域名已解析到本机、安全组放行 80/443/tcp（443/udp 可选），**不要放行 3306/8080**。

```bash
git clone <仓库地址> /opt/aaalife && cd /opt/aaalife
cp deploy/.env.production.example deploy/.env.production && chmod 600 deploy/.env.production
# 编辑 deploy/.env.production：把所有 CHANGE_ME 换成真实值（openssl rand -hex 24/48/16）
sudo ./deploy/up.sh                 # 预检 → 构建 → 启动 → 等健康 → verify；首次空 data/mysql 自动执行 sql/01_schema.sql
# 如 DNS 还没生效：先 sudo ./deploy/up.sh --local；DNS 生效后 sudo ./deploy/verify.sh --wait 180 --admin-check
```

- 首次部署必须 `sudo`：创建 `deploy/data/{mysql,uploads,multipart-tmp,logs,caddy/data,caddy/config}`，`uploads/multipart-tmp/logs` 属主 `10001:10001`（0750），空 `mysql` 预授权 `999:999`（MySQL 官方 entrypoint 也会自动修正）。
- 如脚本无可执行位（例如从 Windows 打包）：`sudo bash deploy/up.sh`。
- 管理员：`ADMIN_*` 仅在数据库中还没有 ADMIN 时由 backend 首次启动创建；之后修改 env 不会覆盖。入口：`https://<域名>/admin/login`（普通前台 `/login` 不能登录管理员）。
- 仅 HTTP 临时验证：`SITE_ADDRESS=http://<公网IP>` + `COOKIE_SECURE=false`，验证完务必改回域名 + `true` 并 `up.sh --skip-build`。

## 3. 日常命令

| 场景 | 命令 |
|---|---|
| 更新（先备份） | `sudo ./deploy/backup.sh` → `git pull` → `sudo ./deploy/up.sh` |
| 状态总览（只读） | `sudo ./deploy/status.sh` |
| 完整校验 / 仅本地 | `sudo ./deploy/verify.sh --wait 180` / `sudo ./deploy/verify.sh --local` |
| 校验管理员登录（一次） | `sudo ./deploy/verify.sh --admin-check --wait 60`（失败会计入限流，勿反复） |
| 日志 | `sudo ./deploy/logs.sh backend`、`sudo ./deploy/logs.sh web --tail 300 --no-follow` |
| 停止（保数据） | `sudo ./deploy/down.sh`（保留 deploy/data、deploy/backups）；`--app-only` 只停 web/backend 保留 db |
| 日常备份 | `sudo ./deploy/backup.sh` → **立刻把归档 + `.sha256` 复制到服务器之外** |
| 迁移导出 | `sudo ./deploy/down.sh --app-only` → `sudo ./deploy/export-migration.sh --with-config` → 下载到旧机之外 |
| 新机恢复 | 见 docs/14 或包内 `RESTORE.txt`：`sudo ./deploy/import-migration.sh --archive /root/aaalife-migration-<UTC>.tar.gz` |

> ⚠ 服务器可能过期/欠费/被回收：**本机备份不算备份**。每次 `backup.sh` 后必须 `scp`/下载到旧服务器之外（或配置 `BACKUP_REMOTE` rclone）；`.env.production` 单独离线加密保管。保留建议 ≥7 份。

## 4. 迁移一页纸

**迁出（旧机）**
1. 提前调低 DNS TTL；选维护窗口。
2. `sudo ./deploy/down.sh --app-only`（停 web/backend，保留 db；迁移包要求停写快照）。
3. `sudo ./deploy/export-migration.sh --with-config`（含 `backup.sql.gz` + `uploads.tar.gz` + `source.tar.gz` + `manifest.json` + `config/.env.production` + `Caddyfile`；权限 600）。
4. 立刻把 `aaalife-migration-<UTC>.tar.gz` 和 `.sha256` 复制到旧机之外（`scp`/对象存储），异地核对 `sha256sum -c`。
5. 新机验证通过前**不要销毁旧机**；若暂不迁移，`sudo ./deploy/up.sh --skip-build` 可恢复旧机。

**迁入（新机）**
1. 装 Docker + Compose v2；确认 80/443 空闲；安全组放行 80/443。
2. 取得工程：`git clone <repo> /opt/aaalife`（checkout 到 manifest 的 commit）或按 docs/14 用包内 `source.tar.gz` 引导。
3. 把迁移包传到新机并核对 sha256。
4. `sudo /opt/aaalife/deploy/import-migration.sh --archive /root/aaalife-migration-<UTC>.tar.gz`
   - 新机无 env 且包内含配置 → 先还原 env 并暂停(exit 2)，确认域名后重跑；已有数据默认拒绝，需 `--force`（会自动先做 pre-restore 备份）。
   - 不要先对空盘跑 `up.sh`；若已跑出空库，用 `--force` 覆盖或清空 `deploy/data`。
5. 切 DNS A/AAAA 到新机 IP → 等 Caddy 自动 HTTPS → `sudo ./deploy/verify.sh --wait 180 --admin-check`。
6. 手工验收：用户登录、私密素材预览/下载、`/admin/login`、上传小文件；稳定后再销毁旧机与旧盘。

## 5. 已做的本机验证 / 未验证边界（务必如实转述）

**已做（本机 Windows，无 Docker）**
- `bash -n` 全部脚本（Git Bash 5.2）。
- `python3 deploy/tools/validate_deploy.py --bash <Git Bash>`：最小 YAML 子集解析 compose + 结构/端口/健康检查/挂载路径/schema 库名/环境变量与 `application.yml` 对齐/Caddyfile（含 XFF 覆盖）/Dockerfile/.dockerignore/.gitignore/脚本安全习惯、`bash -n`、Python 编译。
- `python3 deploy/tools/selftest.sh` 等价函数级测试：env 解析/校验、manifest 生成与篡改检测、源码归档排除 `.env`/`deploy/data`/`deploy/backups`、安全解包（拒绝 `..`/符号链接）、uploads 统计、保留清理、rclone 未安装分支等（纯临时目录，不触碰真实数据/Docker/8080/5173/3307）。
- `mysqldump --help` 确认 8.0.30 客户端支持所用参数（未连接任何数据库）。
- `docs/14` 与脚本、`.env.production.example`、compose 交叉核对。

**未做（必须在 Linux 云服务器首次部署时验证）**
- 未实际 `docker compose build` / `up`；未跑过 MySQL 初始化脚本与 dump/restore 真机流程；未实际启动 Caddy 申请证书；未实际执行 `backup.sh`/`export-migration.sh`/`import-migration.sh` 的 Docker 路径；未实测管理员登录、上传、HTTPS、安全头。
- 因此：**不得声称 Docker/Compose 已实测通过**。首次部署按 docs/14「首次部署验收清单」逐项确认；在上线前用真实迁移包做一次「新机恢复演练」。
- 本机没有 PyYAML；compose 合法性由最小子集解析器 + 云上 `up.sh` 的 `docker compose config --quiet` 双重把关。

## 6. 相关文档

- [`docs/14-部署与迁移.md`](../docs/14-部署与迁移.md) —— 完整部署/迁移/备份/回滚/演练/排障手册
- [`docs/13-第3期-管理员后台.md`](../docs/13-第3期-管理员后台.md) —— 管理员后台接口与安全约定（`ADMIN_LOGIN_*`、Cookie、管理员改密）
- [`docs/06-启动部署文档.md`](../docs/06-启动部署文档.md) —— 本地开发与第 1 期 Nginx 参考
- 包内 [`RESTORE.txt`](./RESTORE.txt)；定时备份 [`backup.cron.example`](./backup.cron.example)

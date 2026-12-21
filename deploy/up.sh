#!/usr/bin/env bash
# ============================================================================
# AAALife · 首次部署 / 更新：构建镜像 → 启动 db/backend/web → 等待健康 → 校验
# 用法：sudo ./deploy/up.sh [--skip-build] [--no-verify] [--local] [--http-wait N]
# 详见 docs/14-部署与迁移.md「首次部署」「更新」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 首次部署 / 更新：构建镜像 → 启动 db/backend/web → 等待健康 → verify.sh

用法：
  sudo ./deploy/up.sh [选项]

选项：
  --skip-build        跳过显式镜像构建；compose up 仅在镜像缺失时自动构建（仅重启/已构建时用）
  --no-verify         启动后不运行 verify.sh（不推荐）
  --local             只做本地/内部校验，跳过公网 HTTP(S) 检查（DNS 尚未指向本机时用）
  --http-wait N       verify 等待公网 HTTP(S) 就绪的最长秒数（默认 90；DNS 刚切/ACME 签发需时间）
  -h, --help

前置：
  * 已安装 Docker Engine + Compose v2（脚本不自动安装）；当前用户可访问 Docker（root/sudo）。
  * 已 cp deploy/.env.production.example deploy/.env.production 并填完真实值（chmod 600）。
  * 正式域名已解析到本机（或先用 --local，切好 DNS 后再运行 sudo ./deploy/verify.sh --wait 180）。
  * 首次部署请用 sudo：需要创建 deploy/data/* 并将 uploads/multipart-tmp/logs 授权给
    backend 容器用户 UID 10001（MySQL 空数据目录预授权 UID 999，官方 entrypoint 也会自动修正）。

说明：
  * 首次（deploy/data/mysql 为空）：MySQL 执行 sql/01_schema.sql 建库建表并创建业务账号；
    管理员由 backend 启动时按 ADMIN_* 首次初始化（已有管理员不覆盖）。
  * 更新：先 sudo ./deploy/backup.sh；再 git pull（或替换源码）→ sudo ./deploy/up.sh。
  * 数据恢复/换机：不要在空盘上先跑 up.sh，请用 sudo ./deploy/import-migration.sh --archive ...。
EOF
}

SKIP_BUILD=0
DO_VERIFY=1
LOCAL_VERIFY=0
HTTP_WAIT=90

while [ $# -gt 0 ]; do
    case "$1" in
        --skip-build) SKIP_BUILD=1 ;;
        --no-verify) DO_VERIFY=0 ;;
        --local) LOCAL_VERIFY=1 ;;
        --http-wait) [ $# -ge 2 ] || die "--http-wait 需要一个秒数"; HTTP_WAIT="$2"; shift ;;
        --http-wait=*) HTTP_WAIT="${1#*=}" ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; die "未知参数: $1" ;;
    esac
    shift
done
[[ "$HTTP_WAIT" =~ ^[0-9]+$ ]] || die "--http-wait 必须是非负整数"

init_runtime
init_compose
require_docker_daemon

section "1/6 环境与配置校验"
load_env
validate_env
log "docker compose 配置校验（config --quiet；不输出含密钥的解析结果）..."
if ! compose config --quiet; then
    die "docker compose 配置校验失败；请检查 docker-compose.yml 与 deploy/.env.production（上方为 compose 报错）"
fi
ok "环境变量与 compose 配置校验通过"

section "2/6 端口与数据目录预检"
FIRST_DEPLOY=0
if mysql_data_is_empty; then
    FIRST_DEPLOY=1
fi

if service_is_running web; then
    log "web 已在运行（本次为更新/重启），跳过宿主端口占用检查"
else
    BUSY_PORTS="$(python3 "$TOOLS_DIR/envtool.py" listening-ports "$HTTP_PORT" "$HTTPS_PORT" || true)"
    if [ -n "$BUSY_PORTS" ] && [ "$BUSY_PORTS" != "NONE" ]; then
        err "宿主端口已被占用（tcp）："
        printf '%s\n' "$BUSY_PORTS" >&2
        hint "查看占用: sudo ss -ltnp | grep -E ':(${HTTP_PORT}|${HTTPS_PORT})\\b'"
        hint "停掉旧 nginx/apache/其他服务；或仅临时验证时修改 .env.production 的 HTTP_PORT/HTTPS_PORT（正式域名自动 HTTPS 需 80/443）。"
        die "端口预检失败"
    fi
    ok "宿主端口 ${HTTP_PORT}/tcp、${HTTPS_PORT}/tcp 可用（443/udp 可选）"
fi

ensure_data_layout
if [ "$FIRST_DEPLOY" -eq 1 ]; then
    ok "检测到 deploy/data/mysql 为空：首次启动时 MySQL 将执行 sql/01_schema.sql，创建库 media_share 与业务账号"
else
    log "检测到已有 MySQL 数据目录：不会重新执行初始化脚本（升级前请先 sudo ./deploy/backup.sh）"
fi
if [ -f "$ENV_FILE" ]; then
    ENV_MODE="$(stat -c '%a' "$ENV_FILE" 2>/dev/null || echo '?')"
    if [ "$ENV_MODE" != "600" ] && [ "$ENV_MODE" != "400" ]; then
        warn "deploy/.env.production 权限为 $ENV_MODE（含数据库/JWT/管理员/SMTP 密钥）；建议执行: chmod 600 deploy/.env.production"
    fi
fi
warn_if_low_disk "$DEPLOY_DIR" 3145728
ok "数据目录就绪：deploy/data/{mysql,uploads,multipart-tmp,logs,caddy/data,caddy/config}（backend 10001:10001；mysql 空目录 999:999）"

section "3/6 构建镜像"
if [ "$SKIP_BUILD" -eq 1 ]; then
    log "--skip-build：跳过 compose build（镜像不存在时 compose up 会自动构建）"
else
    log "docker compose build（首次需拉取 mysql:8.0 / maven:3.9-eclipse-temurin-17 / node:22-alpine / caddy:2-alpine 等基础镜像，视网络需数分钟）..."
    if ! compose build; then
        die "镜像构建失败；请检查网络/镜像源与上方 Maven/npm 输出。可重试 sudo ./deploy/up.sh，或先排查 sudo ./deploy/logs.sh（构建日志在 compose build 输出）。"
    fi
    ok "镜像构建完成：aaalife-backend:local、aaalife-web:local"
fi

section "4/6 启动服务"
log "docker compose up -d --remove-orphans ..."
if ! compose up -d --remove-orphans; then
    die "启动失败；查看: sudo ./deploy/logs.sh（或 sudo ./deploy/status.sh）"
fi
wait_for_service db 180 "MySQL" || die "MySQL 未就绪。首次初始化/磁盘/权限问题见 docs/14 常见故障；日志: sudo ./deploy/logs.sh db"
wait_for_service backend 300 "backend" || die "backend 未就绪。常见原因：JWT_SECRET/DB 配置、uploads 权限（需 10001）、内存不足。日志: sudo ./deploy/logs.sh backend"
wait_for_service web 90 "web" || die "web 未就绪。日志: sudo ./deploy/logs.sh web"
ok "db / backend / web 均已运行（db、backend 未发布宿主端口；仅 web 监听 ${HTTP_PORT}/${HTTPS_PORT}）"

section "5/6 启动后校验"
if [ "$DO_VERIFY" -eq 1 ]; then
    if [ "$LOCAL_VERIFY" -eq 1 ]; then
        if ! bash "$DEPLOY_DIR/verify.sh" --local; then
            die "本地校验失败（上方 [FAIL]）；修复后重跑 sudo ./deploy/verify.sh --local，或查看 sudo ./deploy/logs.sh"
        fi
    else
        if ! bash "$DEPLOY_DIR/verify.sh" --wait "$HTTP_WAIT"; then
            die "校验失败：若仅公网 HTTP(S) 未就绪（DNS 尚未指向本机 / ACME 证书签发中），本地服务通常已正常；切好 DNS 后运行 sudo ./deploy/verify.sh --wait 180。其余失败项请按上方 [FAIL] 修复。"
        fi
    fi
else
    warn "--no-verify：已跳过 verify.sh；完成后请手动运行 sudo ./deploy/verify.sh --wait 180（或 --local）"
fi

section "6/6 完成"
BASE_URL="$(site_base_url 2>/dev/null || echo "")"
log "站点地址    : ${BASE_URL:-<按 .env.production>}"
log "管理后台    : ${BASE_URL:-<按 .env.production>}/admin/login"
if [ "$FIRST_DEPLOY" -eq 1 ]; then
    log "管理员账号  : 首次由 .env.production 的 ADMIN_USERNAME/ADMIN_PASSWORD 初始化（未打印口令）；已有管理员时不会覆盖。"
    warn "请立即登录 /admin/login 验证管理员口令；口令请勿复用并单独离线保管。"
else
    log "管理员账号  : 来自现有数据库（ADMIN_* 不会覆盖已有管理员）；忘记口令见 docs/14「管理员初始化与改密」。"
fi
if [ "$LOCAL_VERIFY" -eq 1 ] || [ "$DO_VERIFY" -eq 0 ]; then
    hint "公网校验：DNS 指向本机并放行 80/443 后运行 sudo ./deploy/verify.sh --wait 180"
fi
hint "状态: sudo ./deploy/status.sh    日志: sudo ./deploy/logs.sh backend"
hint "日常备份: sudo ./deploy/backup.sh（生成后立刻 scp/下载到服务器之外！）"
hint "迁移导出: sudo ./deploy/down.sh --app-only && sudo ./deploy/export-migration.sh --with-config"
hint "迁移/恢复手册: docs/14-部署与迁移.md（新机务必先看再操作）"
ok "up.sh 完成"

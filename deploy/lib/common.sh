#!/usr/bin/env bash
# shellcheck shell=bash
# ============================================================================
# AAALife 部署/运维脚本共用库（由 deploy/*.sh source；不要直接执行）
# 兼容：bash 4+ / Linux 云服务器；Git Bash 可用于函数级自测。
# 约定：各入口脚本自行 `set -Eeuo pipefail`；本文件只定义路径/函数，不改变 shell 选项。
# ============================================================================

_COMMON_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# AAALIFE_DEPLOY_DIR / AAALIFE_REPO_ROOT 允许 import-migration.sh 在临时 runner 中重执行时
# 仍指向真实部署目录（避免解包 source.tar.gz 覆盖正在执行的脚本）。
DEPLOY_DIR="${AAALIFE_DEPLOY_DIR:-$(cd -- "$_COMMON_DIR/.." && pwd -P)}"
REPO_ROOT="${AAALIFE_REPO_ROOT:-$(cd -- "$DEPLOY_DIR/.." && pwd -P)}"
COMPOSE_FILE="$DEPLOY_DIR/docker-compose.yml"
ENV_FILE="${AAALIFE_ENV_FILE:-$DEPLOY_DIR/.env.production}"
ENV_EXAMPLE="$DEPLOY_DIR/.env.production.example"
TOOLS_DIR="$DEPLOY_DIR/tools"

DATA_DIR="$DEPLOY_DIR/data"
BACKUP_DIR="$DEPLOY_DIR/backups"
MYSQL_DATA_DIR="$DATA_DIR/mysql"
UPLOADS_DIR="$DATA_DIR/uploads"
MULTIPART_TMP_DIR="$DATA_DIR/multipart-tmp"
LOGS_DIR="$DATA_DIR/logs"
CADDY_DATA_DIR="$DATA_DIR/caddy/data"
CADDY_CONFIG_DIR="$DATA_DIR/caddy/config"

# 与 Dockerfile / compose / docs/14 保持一致的固定约定
BACKEND_UID=10001
BACKEND_GID=10001
DB_NAME="media_share"

# 入口脚本（load_env 前）可安全引用的变量默认值
: "${SITE_ADDRESS:=}"
: "${ACME_EMAIL:=}"
: "${HTTP_PORT:=80}"
: "${HTTPS_PORT:=443}"
: "${COOKIE_SECURE:=}"
: "${CORS_ALLOWED_ORIGINS:=}"
: "${COMPOSE_PROJECT_NAME:=aaalife}"
: "${MYSQL_ROOT_PASSWORD:=}"
: "${MYSQL_USER:=media_app}"
: "${MYSQL_PASSWORD:=}"
: "${ADMIN_USERNAME:=}"
: "${ADMIN_PASSWORD:=}"
: "${SMTP_ENABLED:=false}"
: "${BACKUP_KEEP_COUNT:=14}"
: "${BACKUP_KEEP_DAYS:=30}"
: "${BACKUP_REMOTE:=}"
: "${VERIFY_BASE_URL:=}"

# ---------------------------------------------------------------------------
# 日志
# ---------------------------------------------------------------------------
if [ -t 2 ] && [ -z "${NO_COLOR:-}" ]; then
    _C_RESET=$'\033[0m'; _C_DIM=$'\033[2m'; _C_RED=$'\033[31m'
    _C_GREEN=$'\033[32m'; _C_YELLOW=$'\033[33m'; _C_CYAN=$'\033[36m'
else
    _C_RESET=''; _C_DIM=''; _C_RED=''; _C_GREEN=''; _C_YELLOW=''; _C_CYAN=''
fi

_ts() { date -u +"%Y-%m-%dT%H:%M:%SZ"; }
log()  { printf '%s [aaalife] %s\n' "$(_ts)" "$*" >&2; }
ok()   { printf '%s %s[ OK ]%s %s\n' "$(_ts)" "$_C_GREEN" "$_C_RESET" "$*" >&2; }
warn() { printf '%s %s[WARN]%s %s\n' "$(_ts)" "$_C_YELLOW" "$_C_RESET" "$*" >&2; }
err()  { printf '%s %s[FAIL]%s %s\n' "$(_ts)" "$_C_RED" "$_C_RESET" "$*" >&2; }
die()  { err "$*"; exit 1; }
section() { printf '\n%s---- %s ----%s\n' "$_C_CYAN" "$*" "$_C_RESET" >&2; }
hint() { printf '%s        ↳ %s%s\n' "$_C_DIM" "$*" "$_C_RESET" >&2; }

# ---------------------------------------------------------------------------
# 前置工具 / 路径
# ---------------------------------------------------------------------------
need_cmd() {
    command -v "$1" >/dev/null 2>&1 || die "缺少命令 '$1'。$2"
}

init_runtime() {
    # 脚本创建的临时文件/目录默认仅属主可读写（备份/迁移包/解包目录含敏感数据）
    umask 077
    # 让 envtool/manifest 的中文提示在各 locale 下按 UTF-8 输出（Linux 通常已是 UTF-8）
    export PYTHONIOENCODING="${PYTHONIOENCODING:-utf-8}"
    need_cmd python3 "部署脚本用 Python 3 生成/校验 manifest、解析环境文件；请安装 python3（Ubuntu: apt-get install -y python3）。"
    python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)' \
        || die "需要 Python 3.8+（当前: $(python3 --version 2>&1)）"
    need_cmd tar "需要 GNU tar / gzip / sha256sum（coreutils）。"
    need_cmd gzip
    need_cmd sha256sum
    need_cmd find
    need_cmd awk
    need_cmd sed
    need_cmd stat
}

# 初始化 docker compose 调用数组（必须使用 v2 插件；compose 文件顶层 name / depends_on 条件需要 v2）。
# 仅设置 COMPOSE 数组；不访问 daemon（需要时另调 require_docker_daemon）。
init_compose() {
    need_cmd docker "请先安装 Docker Engine（官方文档 https://docs.docker.com/engine/install/）；脚本不会自动安装。"
    if ! docker compose version >/dev/null 2>&1; then
        die "未找到 Docker Compose v2 插件（'docker compose version' 失败）。请安装 docker-compose-plugin（Compose v2，建议 ≥ 2.20）。旧版 docker-compose v1 不支持本编排。"
    fi
    [ -f "$ENV_FILE" ] || die "缺少环境文件 $ENV_FILE；请先 cp deploy/.env.production.example deploy/.env.production 并填写（chmod 600）。"
    [ -f "$COMPOSE_FILE" ] || die "缺少 compose 文件 $COMPOSE_FILE（部署目录不完整？）"
    COMPOSE=(docker compose --env-file "$ENV_FILE" --project-directory "$DEPLOY_DIR" -f "$COMPOSE_FILE")
}

compose() { "${COMPOSE[@]}" "$@"; }

require_docker_daemon() {
    if ! docker info >/dev/null 2>&1; then
        die "无法访问 Docker daemon。请确认 Docker 服务已启动（systemctl status docker），并以 root 或 docker 组用户运行（sudo）。"
    fi
}

# 读取事件信息（不含密钥）；成功时设置 APP_VERSION GIT_IS_REPO GIT_COMMIT GIT_BRANCH GIT_DIRTY
load_project_info() {
    local out
    out="$(python3 "$TOOLS_DIR/manifest.py" project-info --repo "$REPO_ROOT")" || die "读取工程版本/git 信息失败"
    eval "$out"
}

# ---------------------------------------------------------------------------
# 环境文件
# ---------------------------------------------------------------------------
load_env() {
    [ -f "$ENV_FILE" ] || die "缺少环境文件 $ENV_FILE；请先 cp deploy/.env.production.example deploy/.env.production 并填写（chmod 600）。"
    local exports
    exports="$(python3 "$TOOLS_DIR/envtool.py" shell-export "$ENV_FILE")" \
        || die "解析环境文件失败: $ENV_FILE（请检查是否有未闭合引号/多行值）"
    eval "$exports"
    unset exports
}

# 严格校验（占位符/密钥/端口/HTTPS/CORS/SMTP/上传限额）；失败退出 1。
validate_env() {
    python3 "$TOOLS_DIR/envtool.py" validate "$ENV_FILE" \
        || die "deploy/.env.production 校验未通过；请按上面 ERROR 修正后重试（不会继续执行）。"
}

# 通过 envtool 取单个配置值（不通过 source，避免注入/特殊字符问题）
env_get() { python3 "$TOOLS_DIR/envtool.py" get "$ENV_FILE" "$1" "${2:-}"; }

# 站点根 URL（供 curl 校验；可用 VERIFY_BASE_URL 或 --base-url 覆盖）
site_base_url() {
    if [ -n "${VERIFY_BASE_URL:-}" ]; then
        printf '%s' "${VERIFY_BASE_URL%/}"
        return 0
    fi
    python3 "$TOOLS_DIR/envtool.py" base-url "$ENV_FILE"
}

site_is_http_only() {
    case "${SITE_ADDRESS:-}" in
        http://*|:80) return 0 ;;
        *) return 1 ;;
    esac
}

# ---------------------------------------------------------------------------
# 数据目录与权限
# ---------------------------------------------------------------------------
ensure_data_layout() {
    mkdir -p "$DATA_DIR" "$BACKUP_DIR" "$MYSQL_DATA_DIR" "$UPLOADS_DIR" \
        "$MULTIPART_TMP_DIR" "$LOGS_DIR" "$CADDY_DATA_DIR" "$CADDY_CONFIG_DIR" || \
        die "无法创建 deploy/data 目录；请用 sudo 运行（首次部署必须）。"
    local dir
    if [ "$(id -u)" -eq 0 ]; then
        chown "$BACKEND_UID:$BACKEND_GID" "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR"
        chmod 0750 "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR"
        chmod 0700 "$BACKUP_DIR"
        chmod 0750 "$DATA_DIR" 2>/dev/null || true
        # MySQL 数据目录：仅在「空目录（首次初始化）」时预授权给 mysql 镜像的 mysql 用户（常见 UID/GID 999）。
        # 官方 entrypoint 以 root 启动后也会自行 chown 并降权；这里预授权是为了避免某些 rootless/受限
        # 环境下首次初始化权限失败。已有数据目录绝不改属主（由 MySQL 镜像自己维护）。
        if mysql_data_is_empty; then
            chown 999:999 "$MYSQL_DATA_DIR" 2>/dev/null || true
            chmod 0750 "$MYSQL_DATA_DIR" 2>/dev/null || true
        fi
        # Caddy 数据/配置目录：caddy:2-alpine 默认以 root 运行；保持 root 所有、0700/0750 即可。
        chmod 0700 "$CADDY_DATA_DIR" "$CADDY_CONFIG_DIR" 2>/dev/null || true
    else
        for dir in "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR"; do
            if [ "$(stat -c '%u' "$dir" 2>/dev/null || echo x)" != "$BACKEND_UID" ]; then
                die "目录 $dir 属主不是 UID ${BACKEND_UID}（backend 容器以 10001 运行）。请用 sudo 运行，或先执行: sudo chown -R ${BACKEND_UID}:${BACKEND_GID} '$UPLOADS_DIR' '$MULTIPART_TMP_DIR' '$LOGS_DIR' && sudo chmod 0750 '$UPLOADS_DIR' '$MULTIPART_TMP_DIR' '$LOGS_DIR'"
            fi
        done
        warn "非 root 运行：假定 deploy/data 已由 root 正确授权（UID ${BACKEND_UID}）。首次部署请使用 sudo ./up.sh。"
    fi
    [ -w "$MYSQL_DATA_DIR" ] || die "deploy/data/mysql 不可写；请用 sudo 运行。"
    [ -w "$CADDY_DATA_DIR" ] || die "deploy/data/caddy/data 不可写；请用 sudo 运行。"
    [ -w "$BACKUP_DIR" ] || die "deploy/backups 不可写；请用 sudo 运行。"
}

prepare_backup_dir() {
    umask 077
    mkdir -p "$BACKUP_DIR" || die "无法创建 $BACKUP_DIR；请用 sudo 运行。"
    [ -w "$BACKUP_DIR" ] || die "deploy/backups 不可写；请用 sudo 运行（备份/迁移导出需要读取 0750 的 uploads 与 mysql 数据）。"
    chmod 0700 "$BACKUP_DIR" 2>/dev/null || true
}

mysql_data_is_empty() {
    local first
    first="$(find "$MYSQL_DATA_DIR" -mindepth 1 -maxdepth 1 -print -quit 2>/dev/null || true)"
    [ -z "$first" ]
}

uploads_is_empty() {
    local first
    first="$(find "$UPLOADS_DIR" -mindepth 1 -maxdepth 1 -print -quit 2>/dev/null || true)"
    [ -z "$first" ]
}

require_readable_uploads() {
    [ -d "$UPLOADS_DIR" ] || die "上传目录不存在: $UPLOADS_DIR（尚未部署？先运行 up.sh 或还原数据）"
    if [ ! -r "$UPLOADS_DIR" ] || [ ! -x "$UPLOADS_DIR" ]; then
        die "当前用户无法读取 $UPLOADS_DIR（属主 10001、权限 0750）。请用 sudo 运行本脚本。"
    fi
}

ensure_root() {
    [ "$(id -u)" -eq 0 ] || die "$1 需要 root 权限；请用 sudo 重新运行。"
}

# ---------------------------------------------------------------------------
# 容器状态 / 健康等待
# ---------------------------------------------------------------------------
service_cid() {
    compose ps -q "$1" 2>/dev/null | head -n 1 || true
}

# 输出：healthy | unhealthy | starting | running | exited | dead | missing | unknown（无 healthcheck 时给 running/exited）
service_health() {
    local svc="$1" cid state
    cid="$(service_cid "$svc")"
    if [ -z "$cid" ]; then
        printf 'missing'
        return 0
    fi
    state="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo unknown)"
    printf '%s' "$state"
}

service_is_running() {
    local cid
    cid="$(service_cid "$1")"
    [ -n "$cid" ] || return 1
    [ "$(docker inspect --format '{{.State.Running}}' "$cid" 2>/dev/null || echo false)" = "true" ]
}

app_is_running() {
    service_is_running backend || service_is_running web
}

# 等待服务 healthy（无 healthcheck 的服务等 running）。超时打印最近日志并返回 1。
wait_for_service() {
    local svc="$1" timeout="${2:-180}" label="${3:-$1}"
    local start now state cid
    start="$(date +%s)"
    log "等待 $label 就绪（最多 ${timeout}s）..."
    while :; do
        state="$(service_health "$svc")"
        case "$state" in
            healthy)
                ok "$label 健康（healthy）"
                return 0
                ;;
            running)
                if [ "$svc" = "web" ]; then
                    ok "$label 运行中（running）"
                    return 0
                fi
                ;;
            unhealthy)
                err "$label 健康检查失败（unhealthy）"
                compose logs --no-log-prefix --tail=60 "$svc" >&2 || true
                return 1
                ;;
            exited|dead)
                err "$label 已退出（$state）"
                compose logs --no-log-prefix --tail=60 "$svc" >&2 || true
                return 1
                ;;
            missing|starting|created|restarting|configured|unknown)
                : # 继续等
                ;;
        esac
        now="$(date +%s)"
        if [ $((now - start)) -ge "$timeout" ]; then
            err "$label 在 ${timeout}s 内未就绪（当前状态: $state）"
            compose ps "$svc" >&2 || true
            cid="$(service_cid "$svc")"
            if [ -n "$cid" ]; then
                compose logs --no-log-prefix --tail=80 "$svc" >&2 || true
            fi
            return 1
        fi
        sleep 3
    done
}

# 确保 db 服务运行且健康（备份/导出/导入在仅 db 运行时也可用）。
ensure_db_running() {
    local state
    state="$(service_health db)"
    if [ "$state" = "healthy" ]; then
        return 0
    fi
    log "db 未健康（当前: $state），启动仅数据库服务（不会启动 backend/web）..."
    compose up -d db || die "启动 db 服务失败"
    wait_for_service db 180 "MySQL" || die "MySQL 未能就绪；查看: ./deploy/logs.sh db（首次初始化可能需要更久，或磁盘/权限/端口有问题）"
}

# ---------------------------------------------------------------------------
# MySQL 操作（密码只在容器内以 MYSQL_PWD 传给 mysql，不出现在命令行参数/日志）
# 依赖：db 容器 environment 里的 MYSQL_ROOT_PASSWORD / MYSQL_USER / MYSQL_PASSWORD。
# ---------------------------------------------------------------------------
db_exec() {
    local sql="$1"
    compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 --batch --skip-column-names -e "$1"' sh "$sql"
}

db_table_count() {
    db_exec "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='${DB_NAME}' AND table_type='BASE TABLE';"
}

db_admin_count() {
    db_exec "SELECT COUNT(*) FROM \`user\` WHERE role='ADMIN';"
}

# 六个业务表的精确行数（TSV: table<TAB>count）；缺表时失败（由调用方处理）。
db_count_rows() {
    db_exec "SELECT 'user', COUNT(*) FROM \`user\`
UNION ALL SELECT 'user_refresh_token', COUNT(*) FROM \`user_refresh_token\`
UNION ALL SELECT 'email_verification_code', COUNT(*) FROM \`email_verification_code\`
UNION ALL SELECT 'media', COUNT(*) FROM \`media\`
UNION ALL SELECT 'friend_apply', COUNT(*) FROM \`friend_apply\`
UNION ALL SELECT 'friend_relation', COUNT(*) FROM \`friend_relation\`;"
}

# 用业务账号（MYSQL_USER/MYSQL_PASSWORD）经 TCP 连 media_share 做 SELECT 1；
# 验证 MySQL entrypoint 创建的库/账号/授权可用（迁移/导入后必查）。
db_app_connection_check() {
    compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --protocol=TCP -h 127.0.0.1 -u "$MYSQL_USER" --default-character-set=utf8mb4 --batch --skip-column-names -e "SELECT 1" media_share' >/dev/null
}

# 从 dump 文件核对行数：把 dump.gz 导入一个临时库（不改动 media_share），
# 再统计 6 表行数。这样 manifest 行数与 dump 内容严格一致（即使在线备份期间有写入），
# 同时也等于做了一次真实的可恢复性演练。输出 TSV。失败时清理临时库并返回 1。
count_rows_from_dump() {
    local dump="$1" tmpdb out
    tmpdb="aaalife_rc_$(date -u +%s)_$$"
    if ! db_exec "CREATE DATABASE \`$tmpdb\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"; then
        return 1
    fi
    if ! gzip -dc -- "$dump" | compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 "$1"' sh "$tmpdb"; then
        db_exec "DROP DATABASE IF EXISTS \`$tmpdb\`;" >/dev/null 2>&1 || true
        return 1
    fi
    if ! out="$(db_exec "SELECT 'user', COUNT(*) FROM \`$tmpdb\`.\`user\`
UNION ALL SELECT 'user_refresh_token', COUNT(*) FROM \`$tmpdb\`.\`user_refresh_token\`
UNION ALL SELECT 'email_verification_code', COUNT(*) FROM \`$tmpdb\`.\`email_verification_code\`
UNION ALL SELECT 'media', COUNT(*) FROM \`$tmpdb\`.\`media\`
UNION ALL SELECT 'friend_apply', COUNT(*) FROM \`$tmpdb\`.\`friend_apply\`
UNION ALL SELECT 'friend_relation', COUNT(*) FROM \`$tmpdb\`.\`friend_relation\`;")"; then
        db_exec "DROP DATABASE IF EXISTS \`$tmpdb\`;" >/dev/null 2>&1 || true
        return 1
    fi
    db_exec "DROP DATABASE IF EXISTS \`$tmpdb\`;" >/dev/null 2>&1 || true
    printf '%s\n' "$out"
}

# 比较当前 DB 行数（TSV）与期望（从 manifest summary 环境变量 MANIFEST_ROW_* 读取）。
# 参数：$1 = 实际 TSV 文件路径。返回非 0 表示有差异，并打印差异明细。
compare_row_counts_file() {
    local actual_file="$1" table expected actual bad=0
    while IFS=$'\t' read -r table actual; do
        [ -n "$table" ] || continue
        local var="MANIFEST_ROW_${table^^}"
        expected="${!var:-}"
        if [ -z "$expected" ]; then
            log "行数核对：$table 实际=$actual（manifest 未记录该表，跳过）"
            continue
        fi
        if [ "$actual" = "$expected" ]; then
            ok "行数核对：$table=$actual"
        else
            err "行数不一致：$table 实际=$actual，manifest 期望=$expected"
            bad=1
        fi
    done < "$actual_file"
    return "$bad"
}

# ---------------------------------------------------------------------------
# uploads 统计（文件数/字节；不含目录本身）
# ---------------------------------------------------------------------------
uploads_file_count() {
    find "$UPLOADS_DIR" -type f -printf '.' 2>/dev/null | wc -c | tr -d ' '
}

uploads_total_bytes() {
    find "$UPLOADS_DIR" -type f -printf '%s\n' 2>/dev/null | awk '{ s += $1 } END { printf "%d\n", s + 0 }'
}

# ---------------------------------------------------------------------------
# 文件 / 校验和 / 清理
# ---------------------------------------------------------------------------
sha256_of() { sha256sum -- "$1" | awk '{ print $1 }'; }

file_size_bytes() { stat -c '%s' -- "$1"; }

# 写 <archive>.sha256（chmod 600），echo 输出归档 sha256 供调用方打印。
write_sidecar() {
    local archive="$1" hash
    hash="$(sha256_of "$archive")"
    printf '%s  %s\n' "$hash" "$(basename -- "$archive")" > "${archive}.sha256"
    chmod 600 "${archive}.sha256" 2>/dev/null || true
    printf '%s' "$hash"
}

# 若 sidecar 存在则严格校验归档 sha256；不存在时仅告警（包内 manifest 仍逐文件校验）。
verify_archive_sidecar() {
    local archive="$1" sidecar="${1}.sha256" expected actual
    if [ ! -f "$sidecar" ]; then
        warn "未找到 $(basename -- "$sidecar")；将仅用包内 manifest 校验（建议把 .sha256 一并传输并在新机核对）"
        return 0
    fi
    expected="$(awk 'NR==1 { print $1 }' "$sidecar")"
    actual="$(sha256_of "$archive")"
    if [ -z "$expected" ] || [ "$expected" != "$actual" ]; then
        err "归档 sha256 与 .sha256 不一致（传输损坏或被篡改）"
        err "  sidecar: ${expected:-<empty>}"
        err "  实际   : $actual"
        return 1
    fi
    ok "归档 sha256 与 $(basename -- "$sidecar") 一致"
    return 0
}

make_workdir() {
    prepare_backup_dir
    mktemp -d "$BACKUP_DIR/.work-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX"
}

# 把 media_share 逻辑库 dump 为 gzip（mysqldump 经 db 容器；root 密码只以容器 env 的 MYSQL_PWD 传入）。
# 不传 --databases：dump 内不含 CREATE DATABASE/USE，便于导入临时校验库或任意同名库。
dump_database() {
    local dest="$1"
    mkdir -p "$(dirname -- "$dest")"
    if ! compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --default-character-set=utf8mb4 --single-transaction --routines --triggers --hex-blob --no-tablespaces --set-gtid-purged=OFF --quick media_share' \
        | gzip -c > "$dest"; then
        return 1
    fi
    if ! gzip -t -- "$dest" 2>/dev/null; then
        return 1
    fi
    if [ ! -s "$dest" ]; then
        return 1
    fi
    return 0
}

# 把 deploy/data/uploads 打成 uploads.tar.gz（. 为根；解包时 -C uploads 还原）。
# 返回：0 成功；1 tar 报告归档期间文件变化（在线备份可容忍）；>=2 失败。
archive_uploads() {
    local dest="$1" rc=0
    require_readable_uploads
    tar --warning=no-file-changed -C "$UPLOADS_DIR" -czf "$dest" . || rc=$?
    if [ "$rc" -ne 0 ]; then
        return "$rc"
    fi
    if ! gzip -t -- "$dest" 2>/dev/null; then
        return 2
    fi
    return 0
}

# 把 uploads.tar.gz 内普通文件数/字节数输出为 "count<TAB>bytes"（与 manifest uploads 口径一致）。
uploads_tar_stats() {
    python3 "$TOOLS_DIR/manifest.py" tar-stats --archive "$1"
}

# --with-config：把 .env.production 与 Caddyfile 复制到 workdir/config/（均 600）。
copy_config_files() {
    local work="$1"
    [ -f "$ENV_FILE" ] || die "缺少 $ENV_FILE，无法 --with-config"
    [ -f "$DEPLOY_DIR/Caddyfile" ] || die "缺少 $DEPLOY_DIR/Caddyfile"
    mkdir -p "$work/config"
    chmod 700 "$work/config"
    cp -- "$ENV_FILE" "$work/config/.env.production"
    cp -- "$DEPLOY_DIR/Caddyfile" "$work/config/Caddyfile"
    chmod 600 "$work/config/.env.production" "$work/config/Caddyfile"
}

copy_restore_txt() {
    local work="$1"
    if [ -f "$DEPLOY_DIR/RESTORE.txt" ]; then
        cp -- "$DEPLOY_DIR/RESTORE.txt" "$work/RESTORE.txt"
        chmod 644 "$work/RESTORE.txt"
    else
        warn "缺少 $DEPLOY_DIR/RESTORE.txt（包内恢复说明将缺失；不影响数据）"
    fi
}

# 组装外层归档：tar -czf <out>.tmp -C work <entries...> → mv 到 <out>；chmod 600。
assemble_artifact() {
    local work="$1" out="$2"
    shift 2
    rm -f -- "${out}.tmp"
    tar -czf "${out}.tmp" -C "$work" -- "$@" || { rm -f -- "${out}.tmp"; return 1; }
    chmod 600 "${out}.tmp"
    mv -f -- "${out}.tmp" "$out"
    chmod 600 "$out"
    return 0
}

# 保留策略：仅清理 aaalife-backup-*.tar.gz（及 .sha256）；不会碰 aaalife-migration-*.tar.gz。
# 参数：keep_count keep_days [protect_archive]
prune_backups() {
    local keep_count="${1:-0}" keep_days="${2:-0}" protect="${3:-}"
    local -a files=()
    local line path idx=0 deleted=0 rm
    [ -d "$BACKUP_DIR" ] || return 0
    if [ "$keep_count" -le 0 ] && [ "$keep_days" -le 0 ]; then
        log "保留策略：keep_count=0 且 keep_days=0，跳过清理"
        return 0
    fi
    while IFS= read -r line; do
        if [ -n "$line" ]; then
            files+=("${line#* }")
        fi
    done < <(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-backup-*.tar.gz' -printf '%T@ %p\n' 2>/dev/null | sort -nr)
    for path in "${files[@]}"; do
        idx=$((idx + 1))
        rm=0
        if [ -n "$protect" ] && [ "$path" = "$protect" ]; then
            continue
        fi
        if [ "$keep_count" -gt 0 ] && [ "$idx" -gt "$keep_count" ]; then
            rm=1
        fi
        if [ "$keep_days" -gt 0 ] && [ -n "$(find "$path" -maxdepth 0 -mtime +"$keep_days" -print 2>/dev/null)" ]; then
            rm=1
        fi
        if [ "$rm" -eq 1 ]; then
            rm -f -- "$path" "${path}.sha256"
            log "清理旧备份: $(basename -- "$path")"
            deleted=$((deleted + 1))
        fi
    done
    if [ "$deleted" -gt 0 ]; then
        log "保留策略：删除 $deleted 个旧备份（keep_count=$keep_count, keep_days=$keep_days）"
    else
        log "保留策略：无需清理（现有 ${#files[@]} 个备份，keep_count=$keep_count, keep_days=$keep_days）"
    fi
}

# 可选 rclone 上传（BACKUP_REMOTE 非空时）；失败返回 1（本地归档仍在，会提示）。
maybe_upload_remote() {
    local archive="$1" remote="${BACKUP_REMOTE:-}" dest
    [ -n "$remote" ] || return 0
    if ! command -v rclone >/dev/null 2>&1; then
        err "BACKUP_REMOTE 已设置但未找到 rclone；本地归档已生成，但尚未异地保存！请安装并配置 rclone，或手动 scp 到服务器之外。"
        return 1
    fi
    dest="${remote%/}/$(basename -- "$archive")"
    log "rclone 上传到 ${remote} ..."
    rclone copyto "$archive" "$dest" || { err "rclone 上传失败: $(basename -- "$archive")"; return 1; }
    rclone copyto "${archive}.sha256" "${dest}.sha256" || { err "rclone 上传 .sha256 失败"; return 1; }
    ok "已上传异地: ${remote%/}/$(basename -- "$archive")（含 .sha256）"
    return 0
}

# 检查可用磁盘（KB 阈值）；不足只告警，不阻断。
warn_if_low_disk() {
    local path="$1" need_kb="${2:-1048576}" avail_kb pct
    avail_kb="$(df -Pk "$path" 2>/dev/null | awk 'NR==2 { print $4 }')"
    [ -n "$avail_kb" ] || return 0
    if [ "$avail_kb" -lt "$need_kb" ]; then
        warn "磁盘可用空间不足 $((need_kb / 1024)) MiB（$path 当前可用约 $((avail_kb / 1024)) MiB）；请先清理/扩容。"
    fi
}

# 打印文件大小（人类可读 + 字节）
describe_file() {
    local f="$1"
    printf '%s（%s 字节，%s）' "$(basename -- "$f")" "$(file_size_bytes "$f")" "$(du -h -- "$f" | awk '{ print $1 }')"
}

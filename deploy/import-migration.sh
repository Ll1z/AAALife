#!/usr/bin/env bash
# ============================================================================
# AAALife · 新服务器恢复 / 同机恢复（整站迁移包或日常备份包）
# 流程：校验归档/checksums → 配置检查 → 源码还原 → 启动 db → 导入 DB → 还原 uploads
#       → 行数/上传数核对 → 启动 backend/web → verify.sh
# 安全：默认拒绝覆盖任何已有数据（需 --force；--force 会先自动生成 pre-restore 备份）。
# 详见 docs/14-部署与迁移.md「新服务器恢复」「回滚」「恢复演练」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

# stage2（从临时 runner 执行）若在参数解析/初始化阶段就退出，也要清理 runner 目录。
if [ "${AAALIFE_IMPORT_REEXEC:-0}" = "1" ] && [ -n "${AAALIFE_IMPORT_RUNNER_DIR:-}" ]; then
    trap 'rm -rf -- "${AAALIFE_IMPORT_RUNNER_DIR:-}" 2>/dev/null || true' EXIT
fi

usage() {
    cat <<'EOF'
AAALife 迁移包/备份包恢复（新机部署、灾难恢复、同机回滚）

用法：
  sudo ./deploy/import-migration.sh --archive /path/aaalife-migration-<UTC>.tar.gz [选项]

必填：
  --archive PATH            迁移包（aaalife-migration-*.tar.gz）或备份包（aaalife-backup-*.tar.gz）
                            （也可作为第一个位置参数传入）

选项：
  --force                   允许覆盖已有数据（deploy/data/mysql 或 uploads 非空）。
                            加 --force 时会先自动生成一份 pre-restore 备份（含配置）到 deploy/backups/，
                            备份失败则中止、不覆盖任何数据。默认（不加 --force）只允许恢复到空环境。
  --skip-source             不还原 source.tar.gz，沿用当前目录的工程代码（须与迁移包 schema 匹配）
  --source-only             仅还原工程源码与校验 schema（不动 DB/uploads/env、不启动服务；可非 root）
  --no-start                还原 DB/uploads 后不启动/重建 backend/web（db 仍会保持运行以便导入）
  --skip-build              启动时跳过显式镜像构建（镜像不存在时 compose 仍会自动构建；新机首次导入建议不加）
  --use-packaged-env        包内含 config/.env.production 且本机已有 deploy/.env.production 时，
                            用包内配置覆盖（旧文件自动备份为 .env.production.bak-<UTC>）
  --allow-schema-mismatch   忽略「当前 sql/01_schema.sql 与 manifest 记录的 schema 哈希不一致」（慎用）
  --wait-http N             启动后等待公网 HTTP(S) 就绪并完整校验的最长秒数（默认 0=只做本地校验）。
                            DNS 尚未指向本机时不要加；切好 DNS 后运行 verify.sh --wait 180。
  --keep-workdir            保留本次解包临时目录（排障用；默认成功/未改数据时自动清理，失败且已改数据时保留）
  -h, --help

配置处理（deploy/.env.production）：
  * 本机无 env + 包内有配置（--with-config）：恢复包内配置 → 打印配置摘要并退出(2)，请确认域名后重跑；
  * 本机无 env + 包内无配置：从 .env.production.example 复制 → 提示填写后重跑(2)；
  * 本机已有 env：默认保留；仅 --use-packaged-env 才用包内配置覆盖（自动备份旧文件）。

新机推荐流程（详见 docs/14）：
  1) 装 Docker + Compose v2；把迁移包与 .sha256 传到新机（最好放 /root/ 或 deploy/backups/）。
  2) 取得本工程：git clone <repo> /opt/aaalife（或从迁移包里的 source.tar.gz 引导，见 docs/14）。
  3) sudo /opt/aaalife/deploy/import-migration.sh --archive /root/aaalife-migration-....tar.gz
  4) 按提示确认 .env.production（首次会暂停）；重跑；等待构建/启动/校验完成。
  5) 切 DNS 到新机 IP → 等待 Caddy 自动 HTTPS → sudo ./deploy/verify.sh --wait 180 --admin-check。
  注意：不要先在新机对空盘跑 up.sh（会先生成空库；若已跑过，用 --force 覆盖，或清空 deploy/data 后重试）。
EOF
}

ARCHIVE=""
FORCE=0
SKIP_SOURCE=0
SOURCE_ONLY=0
NO_START=0
SKIP_BUILD=0
USE_PACKAGED_ENV=0
ALLOW_SCHEMA_MISMATCH=0
WAIT_HTTP=0
KEEP_WORKDIR=0
ORIG_ARGS=("$@")   # 解析会 shift 掉参数；re-exec runner 时必须传原始参数

while [ $# -gt 0 ]; do
    case "$1" in
        --archive) [ $# -ge 2 ] || die "--archive 需要路径"; ARCHIVE="$2"; shift ;;
        --archive=*) ARCHIVE="${1#*=}" ;;
        --force) FORCE=1 ;;
        --skip-source) SKIP_SOURCE=1 ;;
        --source-only) SOURCE_ONLY=1 ;;
        --no-start) NO_START=1 ;;
        --skip-build) SKIP_BUILD=1 ;;
        --use-packaged-env) USE_PACKAGED_ENV=1 ;;
        --allow-schema-mismatch) ALLOW_SCHEMA_MISMATCH=1 ;;
        --wait-http) [ $# -ge 2 ] || die "--wait-http 需要秒数"; WAIT_HTTP="$2"; shift ;;
        --wait-http=*) WAIT_HTTP="${1#*=}" ;;
        --keep-workdir) KEEP_WORKDIR=1 ;;
        -h|--help) usage; exit 0 ;;
        --) shift; if [ $# -gt 0 ] && [ -z "$ARCHIVE" ]; then ARCHIVE="$1"; shift; fi ;;
        -*) usage >&2; die "未知参数: $1" ;;
        *)
            if [ -z "$ARCHIVE" ]; then ARCHIVE="$1"; else usage >&2; die "多余的参数: $1"; fi
            ;;
    esac
    shift
done
[ -n "$ARCHIVE" ] || { usage >&2; die "缺少 --archive PATH"; }
[ -f "$ARCHIVE" ] || die "归档文件不存在: $ARCHIVE"
ARCHIVE="$(cd -- "$(dirname -- "$ARCHIVE")" && pwd -P)/$(basename -- "$ARCHIVE")"
[ "$SOURCE_ONLY" -eq 1 ] && [ "$SKIP_SOURCE" -eq 1 ] && die "不能同时指定 --source-only 与 --skip-source"
[[ "$WAIT_HTTP" =~ ^[0-9]+$ ]] || die "--wait-http 必须是非负整数"

# ---------------------------------------------------------------------------
# 自保护：还原 source.tar.gz 会覆盖仓库里的 deploy/*.sh（包括本脚本）。
# 因此只要需要还原源码，就把本脚本 + lib 复制到临时 runner 再从那里执行；
# 真正的部署目录通过 AAALIFE_DEPLOY_DIR / AAALIFE_REPO_ROOT 传入。
# ---------------------------------------------------------------------------
if [ "$SKIP_SOURCE" -eq 0 ] && [ "${AAALIFE_IMPORT_REEXEC:-0}" != "1" ]; then
    RUNNER="$(mktemp -d "${TMPDIR:-/tmp}/aaalife-import-runner.XXXXXX")"
    chmod 700 "$RUNNER"
    cp -- "$DEPLOY_DIR/import-migration.sh" "$RUNNER/import-migration.sh"
    cp -R -- "$DEPLOY_DIR/lib" "$RUNNER/lib"
    export AAALIFE_IMPORT_REEXEC=1
    export AAALIFE_IMPORT_RUNNER_DIR="$RUNNER"
    export AAALIFE_DEPLOY_DIR="$DEPLOY_DIR"
    export AAALIFE_REPO_ROOT="$REPO_ROOT"
    exec bash "$RUNNER/import-migration.sh" "${ORIG_ARGS[@]}"
fi

init_runtime
RESTORE_OK=0
DATA_TOUCHED=0
WORK=""
cleanup() {
    if [ -n "${AAALIFE_IMPORT_RUNNER_DIR:-}" ]; then
        rm -rf -- "$AAALIFE_IMPORT_RUNNER_DIR" 2>/dev/null || true
    fi
    if [ -n "${WORK:-}" ] && [ -d "$WORK" ]; then
        if [ "${KEEP_WORKDIR:-0}" -eq 1 ]; then
            log "--keep-workdir：保留本次临时目录: $WORK"
        elif [ "${RESTORE_OK:-0}" -eq 1 ] || [ "${DATA_TOUCHED:-0}" -eq 0 ]; then
            rm -rf -- "$WORK" 2>/dev/null || true
        else
            warn "恢复未完成（已开始改动数据）：临时目录保留用于排查/重试: $WORK（确认无用后可 rm -rf）"
        fi
    fi
}
trap cleanup EXIT

# 把本次用于恢复的 manifest 另存一份到 deploy/backups/，供清理临时目录后继续
# `verify.sh --manifest <path>` 复核行数/uploads（verify.sh 支持任意文件名的 manifest 副本）。
PERSIST_MANIFEST=""
persist_manifest() {
    local ts path
    ts="$(date -u +%Y%m%dT%H%M%SZ)"
    path="$BACKUP_DIR/restore-$ts-manifest.json"
    cp -- "$WORK/manifest.json" "$path" && chmod 600 "$path" || return 1
    printf '%s' "$path"
}

if [ "$SOURCE_ONLY" -eq 0 ]; then
    ensure_root "恢复数据库与 uploads"
    need_cmd docker "请先安装 Docker Engine + Compose v2（见 docs/14）。"
    require_docker_daemon
fi

section "1/8 校验归档与 manifest/checksums"
verify_archive_sidecar "$ARCHIVE" || die "归档完整性校验失败（请重新传输，勿使用损坏/被篡改的包）。"

umask 077
mkdir -p "$BACKUP_DIR" || die "无法创建 deploy/backups（请用 sudo）"
chmod 700 "$BACKUP_DIR" 2>/dev/null || true
[ -w "$BACKUP_DIR" ] || die "deploy/backups 不可写；请用 sudo 运行。"
WORK="$(mktemp -d "$BACKUP_DIR/.restore-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")" || die "无法创建临时解包目录"
chmod 700 "$WORK"

log "解包归档（安全校验：拒绝绝对路径 / .. / 符号链接 / 设备文件）→ $WORK"
python3 "$TOOLS_DIR/manifest.py" extract --archive "$ARCHIVE" --dest "$WORK" --kind outer \
    || die "解包失败；归档损坏或包含不安全条目。"
python3 "$TOOLS_DIR/manifest.py" verify --workdir "$WORK" \
    || die "manifest/逐文件 sha256 校验失败：归档可能损坏或不完整，已中止（未改动任何数据）。"
SUMMARY_OUT="$(python3 "$TOOLS_DIR/manifest.py" summary --workdir "$WORK" --shell)" \
    || die "无法读取 manifest 摘要"
eval "$SUMMARY_OUT"
ok "manifest 校验通过：kind=${MANIFEST_KIND} formatVersion=${MANIFEST_FORMAT_VERSION} createdAt=${MANIFEST_CREATED_AT}"
log "内容：appVersion=${MANIFEST_APP_VERSION:-unknown} gitCommit=${MANIFEST_GIT_COMMIT:-未记录} dirty=${MANIFEST_GIT_DIRTY} sourceMode=${MANIFEST_SOURCE_MODE} includeConfig=${MANIFEST_INCLUDE_CONFIG} consistency=${MANIFEST_CONSISTENCY}"
log "快照：DB 行数 …；uploads ${MANIFEST_UPLOADS_COUNT} 文件 / ${MANIFEST_UPLOADS_BYTES} 字节"
if [ "$MANIFEST_CONSISTENCY" = "online" ]; then
    warn "该包是在线备份/导出（consistency=online）：DB 与 uploads 可能非同一时刻，恢复后请人工抽查最新上传/删除是否一致。"
fi

# ---------------------------------------------------------------------------
# 2) 数据覆盖保护（在任何改动之前判断）
# ---------------------------------------------------------------------------
DB_DATA_PRESENT=0
UPLOADS_PRESENT=0
NEED_PRE_BACKUP=0
if [ "$SOURCE_ONLY" -eq 0 ]; then
    if ! mysql_data_is_empty; then DB_DATA_PRESENT=1; fi
    if ! uploads_is_empty; then UPLOADS_PRESENT=1; fi
    if [ "$DB_DATA_PRESENT" -eq 1 ] || [ "$UPLOADS_PRESENT" -eq 1 ]; then
        if [ "$FORCE" -eq 0 ]; then
            err "检测到已有数据：deploy/data/mysql $([ "$DB_DATA_PRESENT" -eq 1 ] && echo '非空' || echo '空')；deploy/data/uploads $([ "$UPLOADS_PRESENT" -eq 1 ] && echo '非空' || echo '空')。"
            hint "本脚本默认只允许恢复到「空环境」。如确认要用本迁移包覆盖现有数据：加 --force。"
            hint "--force 会先自动生成 pre-restore 备份（DB + uploads + 配置）到 deploy/backups/；备份失败则中止、不覆盖。"
            hint "同机演练/验证恢复请优先使用另一台机器或独立目录；生产回滚前先看 docs/14「回滚」。"
            die "拒绝覆盖已有数据（未加 --force）"
        fi
        NEED_PRE_BACKUP=1
        log "检测到已有数据且指定了 --force：稍后将先做 pre-restore 自动备份，再覆盖。"
    fi
fi

# ---------------------------------------------------------------------------
# 3) --source-only：仅还原源码，早退（不动 DB/uploads/env）
# ---------------------------------------------------------------------------
if [ "$SOURCE_ONLY" -eq 1 ]; then
    if [ "$MANIFEST_SOURCE_INCLUDED" != "1" ] || [ ! -f "$WORK/source.tar.gz" ]; then
        die "该归档不含 source.tar.gz（是日常备份包），不能使用 --source-only。"
    fi
    section "2/8 --source-only：还原工程源码"
    log "将用包内源码覆盖当前工作区（保留 .env.production、deploy/data、deploy/backups 等未入包内容）..."
    python3 "$TOOLS_DIR/manifest.py" extract --archive "$WORK/source.tar.gz" --dest "$REPO_ROOT" --kind source \
        || die "源码解包失败（部分文件可能已写入；检查磁盘/权限后重试）"
    CUR_SCHEMA_SHA="$(sha256_of "$REPO_ROOT/sql/01_schema.sql" 2>/dev/null || true)"
    if [ "$CUR_SCHEMA_SHA" != "$MANIFEST_SCHEMA_SHA256" ]; then
        if [ "$ALLOW_SCHEMA_MISMATCH" -eq 1 ]; then
            warn "源码的 sql/01_schema.sql 哈希与 manifest 不一致（--allow-schema-mismatch 已忽略）"
        else
            die "源码的 sql/01_schema.sql 与 manifest 记录的 schema 哈希不一致；迁移包可能不配套/被修改。确认可用 --allow-schema-mismatch 覆盖（不建议）。"
        fi
    else
        ok "sql/01_schema.sql 哈希与 manifest 一致"
    fi
    ok "--source-only 完成：仅还原工程源码；未触碰数据库/uploads/.env.production，未启动服务。"
    log "如需恢复数据，去掉 --source-only 重新运行（已有数据时需 --force）。"
    RESTORE_OK=1
    exit 0
fi

# ---------------------------------------------------------------------------
# 4) 配置处理（deploy/.env.production）
# ---------------------------------------------------------------------------
section "2/8 配置检查（deploy/.env.production）"
PACKAGED_ENV="$WORK/config/.env.production"
if [ ! -f "$ENV_FILE" ]; then
    if [ -f "$PACKAGED_ENV" ]; then
        cp -- "$PACKAGED_ENV" "$ENV_FILE"
        chmod 600 "$ENV_FILE"
        ok "已从包内恢复 deploy/.env.production（来源旧服务器）。"
        log "包内配置摘要（不打印密钥）：SITE_ADDRESS=$(env_get SITE_ADDRESS '<空>')；ACME_EMAIL=$(env_get ACME_EMAIL '<空>')；COOKIE_SECURE=$(env_get COOKIE_SECURE '<空>')；CORS_ALLOWED_ORIGINS=$(env_get CORS_ALLOWED_ORIGINS '<空>')；COMPOSE_PROJECT_NAME=$(env_get COMPOSE_PROJECT_NAME 'aaalife')"
        warn "若新机域名/端口与旧机不同：请先编辑 deploy/.env.production 的 SITE_ADDRESS、ACME_EMAIL、CORS_ALLOWED_ORIGINS（以及必要时 HTTP_PORT/HTTPS_PORT），再重新运行本命令。"
        if [ -f "$WORK/config/Caddyfile" ] && ! cmp -s -- "$WORK/config/Caddyfile" "$DEPLOY_DIR/Caddyfile"; then
            log "注：包内 Caddyfile 与当前工程不同；将以源码中的 deploy/Caddyfile 构建 web 镜像（包内 config/Caddyfile 仅作留档/比对）。"
        fi
        log "已暂停（未改动数据）。请确认配置后重新运行本命令；若无需修改，直接重跑即可。"
        RESTORE_OK=1
        exit 2
    else
        cp -- "$ENV_EXAMPLE" "$ENV_FILE"
        chmod 600 "$ENV_FILE"
        err "未找到 deploy/.env.production，且迁移包不含配置（未用 --with-config）。已从模板创建 deploy/.env.production。"
        log "请填写所有 CHANGE_ME：SITE_ADDRESS / ACME_EMAIL / CORS_ALLOWED_ORIGINS / COOKIE_SECURE / MYSQL_* / JWT_SECRET / ADMIN_* / SMTP_* 等。"
        hint "随机值生成：openssl rand -hex 24（数据库密码）、openssl rand -hex 48（JWT_SECRET）、openssl rand -hex 16（ADMIN_PASSWORD）"
        hint "填写并 chmod 600 deploy/.env.production 后，重新运行本命令。"
        log "已暂停（未改动数据）。"
        RESTORE_OK=1
        exit 2
    fi
else
    if [ -f "$PACKAGED_ENV" ]; then
        if [ "$USE_PACKAGED_ENV" -eq 1 ]; then
            ENV_BAK="${ENV_FILE}.bak-$(date -u +%Y%m%dT%H%M%SZ)"
            cp -- "$ENV_FILE" "$ENV_BAK"
            chmod 600 "$ENV_BAK"
            cp -- "$PACKAGED_ENV" "$ENV_FILE"
            chmod 600 "$ENV_FILE"
            ok "已用包内配置覆盖 deploy/.env.production（旧配置备份: $ENV_BAK）"
        else
            warn "保留现有 deploy/.env.production；包内 config/.env.production 未使用（如需改用包内配置：加 --use-packaged-env，旧文件会自动备份）。"
        fi
    else
        log "使用现有 deploy/.env.production（包内未含配置）。"
    fi
fi

if ! python3 "$TOOLS_DIR/envtool.py" validate "$ENV_FILE"; then
    err "deploy/.env.production 校验未通过（上方 ERROR）。请修正后重新运行本命令；未改动任何数据。"
    RESTORE_OK=1
    exit 2
fi
load_env
init_compose

# ---------------------------------------------------------------------------
# 5) 源码还原（可选）与 schema 兼容校验
# ---------------------------------------------------------------------------
section "3/8 源码还原 / schema 兼容校验"
RESTORE_SOURCE=1
if [ "$SKIP_SOURCE" -eq 1 ]; then
    RESTORE_SOURCE=0
    log "--skip-source：沿用当前工作区工程代码，不还原 source.tar.gz。"
elif [ "$MANIFEST_SOURCE_INCLUDED" != "1" ] || [ ! -f "$WORK/source.tar.gz" ]; then
    RESTORE_SOURCE=0
    warn "归档是 backup 包（不含 source.tar.gz）：跳过源码还原，沿用当前工作区工程代码。"
fi
if [ "$RESTORE_SOURCE" -eq 1 ]; then
    log "还原源码到 $REPO_ROOT（覆盖工程文件；保留 .env.production、deploy/data、deploy/backups）..."
    python3 "$TOOLS_DIR/manifest.py" extract --archive "$WORK/source.tar.gz" --dest "$REPO_ROOT" --kind source \
        || die "源码解包失败（code 可能部分更新；未改动数据；请检查磁盘/权限后重试）。"
    # 新源码可能带来新的 env 规则/compose 变量：重新校验并重载
    if ! python3 "$TOOLS_DIR/envtool.py" validate "$ENV_FILE"; then
        err "新源码的配置规则校验未通过（上方 ERROR）。源码已更新但未改动数据；请修正 deploy/.env.production 后重新运行。"
        RESTORE_OK=1
        exit 2
    fi
    load_env
    init_compose
    log "已还原源码并重新加载配置。"
else
    log "未还原源码（--skip-source / backup 包）；使用当前工作区代码。"
fi

CUR_SCHEMA_SHA="$(sha256_of "$REPO_ROOT/sql/01_schema.sql" 2>/dev/null || true)"
if [ "$CUR_SCHEMA_SHA" != "$MANIFEST_SCHEMA_SHA256" ]; then
    if [ "$ALLOW_SCHEMA_MISMATCH" -eq 1 ]; then
        warn "当前 sql/01_schema.sql 哈希与 manifest 不一致（--allow-schema-mismatch 已忽略）；请确认代码与旧库兼容。"
    else
        die "当前 sql/01_schema.sql 与 manifest 记录的 schema 哈希不一致：代码/迁移包不配套。请使用配套 commit 的代码（或不要 --skip-source 让包内源码还原），确认兼容后可加 --allow-schema-mismatch。未改动数据。"
    fi
else
    ok "sql/01_schema.sql 哈希与 manifest 一致（${MANIFEST_SCHEMA_SHA256:0:12}…）"
fi

# ---------------------------------------------------------------------------
# 6) 停应用（防止恢复期间写入）、pre-restore 备份、启动 db
# ---------------------------------------------------------------------------
section "4/8 停应用 / 覆盖前安全备份 / 启动 db"
ensure_data_layout
if app_is_running; then
    warn "检测到 web/backend 正在运行：先停止它们，避免覆盖数据库期间产生读写。"
    compose stop web backend || die "停止 web/backend 失败；请手动 sudo ./deploy/down.sh --app-only 后重试。"
    ok "已停止 web/backend（db 保留）。"
fi

if [ "$NEED_PRE_BACKUP" -eq 1 ]; then
    log "--force：在覆盖前自动生成 pre-restore 备份（DB + uploads + 当前配置；写入 deploy/backups/，不触发保留清理）..."
    if ! bash "$DEPLOY_DIR/backup.sh" --with-config --no-prune; then
        die "pre-restore 自动备份失败：已中止，未覆盖任何现有数据！（修复 DB/磁盘/权限问题后重试）"
    fi
    ok "pre-restore 备份完成（见上方归档路径；确认成功后再继续）"
fi

ensure_db_running
DB_TABLES_BEFORE="$(db_table_count 2>/dev/null || echo '?')"
log "db 已就绪；当前 media_share 基础表数: ${DB_TABLES_BEFORE}"

# ---------------------------------------------------------------------------
# 7) 导入 DB → 验证业务账号/行数 → 还原 uploads
# ---------------------------------------------------------------------------
section "5/8 导入数据库（backup.sql.gz → media_share）"
DATA_TOUCHED=1
db_exec "CREATE DATABASE IF NOT EXISTS \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" \
    || die "无法确保数据库 ${DB_NAME} 存在（db 异常）；未改动 uploads、未启动服务。"
log "导入 media_share（dump 含 DROP TABLE IF EXISTS，将重建 6 张业务表；目标库固定 media_share）..."
if ! gzip -dc -- "$WORK/backup.sql.gz" | compose exec -T db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 media_share'; then
    die "数据库导入失败！未改动 uploads、未启动服务。若已有数据，pre-restore 备份在 deploy/backups/；排除问题后用 --force 重试。"
fi
ok "backup.sql.gz 已导入 media_share"

if ! db_app_connection_check 2>/dev/null; then
    err "导入完成，但业务账号 ${MYSQL_USER:-media_app} 无法经 TCP 连接 media_share。"
    hint "常见原因：MYSQL_USER/MYSQL_PASSWORD 与当前数据目录中的账号不一致（迁移请沿用旧 .env.production；或首次初始化时环境变量已固定）。"
    hint "修复（db 容器内以 root）：查看 SELECT user,host,plugin FROM mysql.user; 然后 ALTER USER / GRANT（详见 docs/14 常见故障）；或恢复正确的 .env.production 后重试。"
    die "业务账号连接校验失败（未启动 backend/web）"
fi
pass_note="业务账号 ${MYSQL_USER:-media_app} 可连接 media_share（库/账号/授权正常）"
ok "$pass_note"

if ! ACTUAL_ROWS="$(db_count_rows 2>/dev/null)" || [ -z "$ACTUAL_ROWS" ]; then
    die "导入后无法统计业务表行数（schema 不完整？）；未启动 backend/web。"
fi
printf '%s\n' "$ACTUAL_ROWS" > "$WORK/rows-actual.tsv"
ROW_MISMATCH=0
while IFS=$'\t' read -r table actual; do
    [ -n "$table" ] || continue
    var="MANIFEST_ROW_${table^^}"
    expected="${!var:-}"
    if [ -z "$expected" ]; then
        log "行数核对：$table 实际=$actual（manifest 未记录，跳过）"
        continue
    fi
    if [ "$actual" = "$expected" ]; then
        ok "行数核对：$table=$actual"
    else
        err "行数不一致：$table 实际=$actual，manifest 期望=$expected"
        ROW_MISMATCH=1
    fi
done <<< "$ACTUAL_ROWS"
if [ "$ROW_MISMATCH" -ne 0 ]; then
    die "导入后的表行数与 manifest 不一致：恢复不可信，未启动 backend/web。请检查 dump/包完整性（必要时用 --force 重试；pre-restore 备份可恢复旧数据）。"
fi
ok "DB 行数核对全部一致（与 manifest 相同）"

section "6/8 还原 uploads（deploy/data/uploads）"
if ! uploads_is_empty; then
    # 只有 --force 才能走到这里（前面已做 pre-restore 备份）
    log "清空现有 uploads 内容（--force；旧 uploads 已在上方 pre-restore 备份中）..."
    find "$UPLOADS_DIR" -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +
fi
python3 "$TOOLS_DIR/manifest.py" extract --archive "$WORK/uploads.tar.gz" --dest "$UPLOADS_DIR" --kind uploads \
    || die "uploads 解包失败；DB 已导入但 uploads 未恢复完整。修复磁盘/权限后可用 --force 重试（会先做新的 pre-restore 备份）。"
chown -R "${BACKEND_UID}:${BACKEND_GID}" "$UPLOADS_DIR" 2>/dev/null || true
chmod 0750 "$UPLOADS_DIR"
chown "${BACKEND_UID}:${BACKEND_GID}" "$MULTIPART_TMP_DIR" "$LOGS_DIR" 2>/dev/null || true
chmod 0750 "$MULTIPART_TMP_DIR" "$LOGS_DIR" 2>/dev/null || true
find "$MULTIPART_TMP_DIR" -mindepth 1 -maxdepth 1 -exec rm -rf -- {} + 2>/dev/null || true
ACT_UPLOADS_COUNT="$(uploads_file_count)"
ACT_UPLOADS_BYTES="$(uploads_total_bytes)"
if [ "$ACT_UPLOADS_COUNT" != "$MANIFEST_UPLOADS_COUNT" ] || [ "$ACT_UPLOADS_BYTES" != "$MANIFEST_UPLOADS_BYTES" ]; then
    die "uploads 还原数量不一致：实际 ${ACT_UPLOADS_COUNT} 文件/${ACT_UPLOADS_BYTES} 字节，manifest 期望 ${MANIFEST_UPLOADS_COUNT}/${MANIFEST_UPLOADS_BYTES}；未启动 backend/web。"
fi
ok "uploads 核对一致：${ACT_UPLOADS_COUNT} 个文件，${ACT_UPLOADS_BYTES} 字节（属主 ${BACKEND_UID}:${BACKEND_GID}，权限已收紧）"

# ---------------------------------------------------------------------------
# 8) 启动 backend/web（或 --no-start）→ verify.sh
# ---------------------------------------------------------------------------
section "7/8 启动服务与校验"
if [ "$NO_START" -eq 1 ]; then
    warn "--no-start：不启动/重建 backend/web；db 保持运行。"
    log "需要时运行: sudo ./deploy/up.sh$([ "$SKIP_BUILD" -eq 1 ] && echo ' --skip-build')  （会构建并启动 web/backend）"
    PERSIST_MANIFEST="$(persist_manifest || true)"
    if [ -n "$PERSIST_MANIFEST" ]; then
        log "本次 manifest 已另存: $PERSIST_MANIFEST（供 verify.sh --manifest 复核）"
        log "启动后请运行: sudo ./deploy/verify.sh --local --manifest '$PERSIST_MANIFEST'"
    else
        log "启动后请运行: sudo ./deploy/verify.sh --local"
    fi
    ok "数据恢复完成（--no-start）"
    RESTORE_OK=1
    exit 0
fi

UP_ARGS=(--no-verify)
if [ "$SKIP_BUILD" -eq 1 ]; then
    UP_ARGS+=(--skip-build)
fi
log "调用 up.sh ${UP_ARGS[*]}（启动 db/backend/web；镜像不存在时会自动构建，首次可能需数分钟）..."
if ! bash "$DEPLOY_DIR/up.sh" "${UP_ARGS[@]}"; then
    die "服务启动失败（数据已恢复，DB/uploads 可用）。修复后手动运行: sudo ./deploy/up.sh --skip-build --no-verify，再 sudo ./deploy/verify.sh --local --manifest '$WORK/manifest.json'"
fi

if [ "$WAIT_HTTP" -gt 0 ]; then
    log "公网校验（--wait-http ${WAIT_HTTP}）..."
    if ! bash "$DEPLOY_DIR/verify.sh" --wait "$WAIT_HTTP" --manifest "$WORK/manifest.json"; then
        die "公网校验失败（服务已启动、数据已恢复）。若 DNS 尚未切到新机/证书未签发：切好 DNS 后运行 sudo ./deploy/verify.sh --wait 180 --manifest '$WORK/manifest.json'；然后 --admin-check 验证管理员登录。"
    fi
else
    log "本地校验（含 manifest 行数/uploads 比对）；公网 HTTP(S) 待 DNS 切到新机后再验..."
    if ! bash "$DEPLOY_DIR/verify.sh" --local --manifest "$WORK/manifest.json"; then
        die "本地校验失败（服务已启动、数据已恢复）；请按上方 [FAIL] 修复后运行 sudo ./deploy/verify.sh --local --manifest '$WORK/manifest.json'。"
    fi
fi

# ---------------------------------------------------------------------------
# 完成
# ---------------------------------------------------------------------------
section "8/8 恢复完成"
RESTORE_OK=1
BASE_URL="$(site_base_url 2>/dev/null || echo '')"
PERSIST_MANIFEST="$(persist_manifest || true)"
if [ -n "$PERSIST_MANIFEST" ]; then
    log "本次 manifest 已另存: $PERSIST_MANIFEST（清理临时目录后仍可用 verify.sh --manifest 复核）"
fi
log "迁移包     : $ARCHIVE"
log "恢复内容   : DB 行数一致；uploads ${ACT_UPLOADS_COUNT} 文件 / ${ACT_UPLOADS_BYTES} 字节一致；sourceMode=${MANIFEST_SOURCE_MODE}；commit=${MANIFEST_GIT_COMMIT:-未记录}"
log "站点地址   : ${BASE_URL:-<按 .env.production>}"
log "管理后台   : ${BASE_URL:-<按 .env.production>}/admin/login"
if [ "$WAIT_HTTP" -eq 0 ]; then
    VERIFY_MANIFEST_HINT=""
    if [ -n "$PERSIST_MANIFEST" ]; then
        VERIFY_MANIFEST_HINT=" --manifest '$PERSIST_MANIFEST'"
    fi
    warn "尚未做公网校验（DNS 还没切到新机或未加 --wait-http）。下一步："
    hint "1) 把域名的 DNS A/AAAA 记录改为新机公网 IP（旧机应用已停；TTL 越短越好）"
    hint "2) 等待 DNS 生效；Caddy 会自动申请 Let's Encrypt 证书（sudo ./deploy/logs.sh web 观察）"
    hint "3) 运行: sudo ./deploy/verify.sh --wait 180${VERIFY_MANIFEST_HINT} --admin-check"
    hint "4) 手工验收：用户登录；私密素材预览/下载；/admin/login；上传 1 个小文件并确认可见"
    hint "5) 验收稳定前保留旧机；确认后再销毁旧机与旧磁盘（旧机含用户数据，按合规要求擦除）"
else
    VERIFY_MANIFEST_HINT=""
    if [ -n "$PERSIST_MANIFEST" ]; then
        VERIFY_MANIFEST_HINT=" --manifest '$PERSIST_MANIFEST'"
    fi
    log "建议再执行一次管理员登录/会话校验: sudo ./deploy/verify.sh --wait 60${VERIFY_MANIFEST_HINT} --admin-check"
fi
warn "管理员口令：迁移后使用旧数据库中的管理员口令（BCrypt 哈希随 dump 恢复；修改 .env.production 的 ADMIN_PASSWORD 不会覆盖已有管理员）。若忘记，见 docs/14「管理员初始化与改密」。"
warn "若包内含配置且新机域名已变：改完 SITE_ADDRESS/ACME_EMAIL/CORS_ALLOWED_ORIGINS 后运行 sudo ./deploy/up.sh --skip-build 重新创建 web，再 verify --wait。"
ok "import-migration.sh 完成：整站已在新机恢复并通过本地校验"

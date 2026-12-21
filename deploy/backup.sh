#!/usr/bin/env bash
# ============================================================================
# AAALife · 日常备份（不停服；默认不含配置）
# 产物：deploy/backups/aaalife-backup-<UTC>.tar.gz + .sha256（chmod 600）
# 内容：backup.sql.gz（mysqldump 逻辑备份）、uploads.tar.gz（deploy/data/uploads）、
#       manifest.json（时间/提交/表行数/uploads 统计/sha256/appVersion）、RESTORE.txt；
#       --with-config 追加 config/.env.production 与 config/Caddyfile（明文密钥警告）。
# 注意：日常备份只在本机！服务器过期/欠费/磁盘损坏会连同备份一起消失 —— 生成后
#       必须立刻 scp/下载到服务器之外（或配置 BACKUP_REMOTE 的 rclone 钩子）。
# 详见 docs/14-部署与迁移.md「备份策略」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 日常备份（在线；默认不含配置；只写 deploy/backups/，不修改业务数据）

用法：
  sudo ./deploy/backup.sh [选项]

选项：
  --with-config        额外把 deploy/.env.production 与 Caddyfile 打进包（明文密钥！仅用于完整迁移备份）
  --keep-count N       保留最近 N 份 aaalife-backup-*.tar.gz（默认取 .env.production 的 BACKUP_KEEP_COUNT=14；0=关闭该维度）
  --keep-days D        删除超过 D 天的 aaalife-backup-*.tar.gz（默认 BACKUP_KEEP_DAYS=30；0=关闭）
  --no-prune           本次不清理旧备份（保留策略下次生效）
  -h, --help

产物：
  deploy/backups/aaalife-backup-<UTC时间>.tar.gz （600）
  deploy/backups/aaalife-backup-<UTC时间>.tar.gz.sha256 （600）
  包内：backup.sql.gz / uploads.tar.gz / manifest.json / RESTORE.txt [/ config/...]
  * manifest.json 的 DB 行数由「把 dump 导入临时库再统计」得到，与 dump 严格一致（也验证 dump 可恢复）；
  * uploads 文件数/字节由 uploads.tar.gz 内实际内容统计，确保恢复后可比对；
  * 日常备份在运行中执行：DB dump（--single-transaction 快照）与 uploads 归档不是同一事务，
    在线写入可能造成极小不一致；迁移前请用 down.sh --app-only + export-migration.sh 生成停写快照。
  * 不会自动清理迁移包（aaalife-migration-*.tar.gz）。
  * 旧备份清理只按 aaalife-backup-*.tar.gz 匹配，且永远保护本次新归档。
EOF
}

WITH_CONFIG=0
NO_PRUNE=0
KEEP_COUNT_FLAG=""
KEEP_DAYS_FLAG=""
while [ $# -gt 0 ]; do
    case "$1" in
        --with-config) WITH_CONFIG=1 ;;
        --keep-count) [ $# -ge 2 ] || die "--keep-count 需要数字"; KEEP_COUNT_FLAG="$2"; shift ;;
        --keep-count=*) KEEP_COUNT_FLAG="${1#*=}" ;;
        --keep-days) [ $# -ge 2 ] || die "--keep-days 需要数字"; KEEP_DAYS_FLAG="$2"; shift ;;
        --keep-days=*) KEEP_DAYS_FLAG="${1#*=}" ;;
        --no-prune) NO_PRUNE=1 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; die "未知参数: $1" ;;
    esac
    shift
done

init_runtime
init_compose
require_docker_daemon
load_env
validate_env

KEEP_COUNT="${KEEP_COUNT_FLAG:-${BACKUP_KEEP_COUNT:-14}}"
KEEP_DAYS="${KEEP_DAYS_FLAG:-${BACKUP_KEEP_DAYS:-30}}"
[[ "$KEEP_COUNT" =~ ^[0-9]+$ ]] || die "--keep-count / BACKUP_KEEP_COUNT 必须是非负整数"
[[ "$KEEP_DAYS" =~ ^[0-9]+$ ]] || die "--keep-days / BACKUP_KEEP_DAYS 必须是非负整数"
if [ "$NO_PRUNE" -eq 1 ]; then
    KEEP_COUNT=0
    KEEP_DAYS=0
fi

[ -d "$MYSQL_DATA_DIR" ] && [ -d "$UPLOADS_DIR" ] || die "deploy/data 尚未初始化；请先 sudo ./deploy/up.sh（或确认在正确的部署目录运行）。"
prepare_backup_dir
require_readable_uploads

load_project_info
log "工程版本: appVersion=${APP_VERSION:-unknown} commit=${GIT_COMMIT:-未记录} dirty=${GIT_DIRTY:-unknown}"

CONSISTENCY="online"
if app_is_running; then
    CONSISTENCY="online"
    warn "检测到 backend/web 正在运行：本次为在线备份（DB 快照与 uploads 归档非同一事务）；迁移前请用 down.sh --app-only + export-migration.sh 生成停写迁移包。"
else
    CONSISTENCY="quiesced"
    log "backend/web 未运行：本次为停写状态备份。"
fi

ensure_db_running

WORK="$(make_workdir)"
ROWS_FILE="$BACKUP_DIR/.rowcounts-$(date -u +%Y%m%dT%H%M%SZ)-$$.tsv"
CLEAN_WORK=1
cleanup() {
    if [ "${CLEAN_WORK:-1}" -eq 1 ]; then
        rm -rf -- "${WORK:-}" 2>/dev/null || true
    fi
    if [ -n "${ROWS_FILE:-}" ]; then
        rm -f -- "$ROWS_FILE" 2>/dev/null || true
    fi
}
trap cleanup EXIT

section "1/5 数据库逻辑备份（mysqldump --single-transaction）"
log "导出 media_share（--single-transaction --routines --triggers --hex-blob utf8mb4；密码仅在 db 容器内以 MYSQL_PWD 传递）..."
if ! dump_database "$WORK/backup.sql.gz"; then
    die "mysqldump 失败（检查 db 健康/磁盘空间；日志: sudo ./deploy/logs.sh db）"
fi
ok "backup.sql.gz 生成完成（$(du -h -- "$WORK/backup.sql.gz" | awk '{ print $1 }')）"

log "核对 dump：导入临时库并统计 6 张表行数（不触碰 media_share）..."
if ! ROWCOUNTS="$(count_rows_from_dump "$WORK/backup.sql.gz")"; then
    die "dump 校验失败：无法把 backup.sql.gz 导入临时库（备份不可用，请勿依赖！检查磁盘/MySQL 日志后重试）"
fi
printf '%s\n' "$ROWCOUNTS" > "$ROWS_FILE"
ROWS_SUMMARY="$(printf '%s\n' "$ROWCOUNTS" | awk -F'\t' '{ printf "%s%s=%s", (n++ ? ", " : ""), $1, $2 }')"
ok "dump 可导入，表行数: $ROWS_SUMMARY"

section "2/5 上传文件归档（deploy/data/uploads）"
UPLOADS_RC=0
archive_uploads "$WORK/uploads.tar.gz" || UPLOADS_RC=$?
if [ "$UPLOADS_RC" -gt 1 ]; then
    die "uploads 归档失败（tar exit $UPLOADS_RC；磁盘空间/读取权限？请用 sudo 运行并检查磁盘）"
fi
if [ "$UPLOADS_RC" -eq 1 ]; then
    warn "uploads 在归档期间发生变化（在线备份，tar exit 1）：归档为读取时刻内容；如需严格一致请停应用后重试或使用 export-migration.sh。"
fi
STATS="$(uploads_tar_stats "$WORK/uploads.tar.gz")" || die "无法统计 uploads.tar.gz 内容"
UPLOADS_COUNT="${STATS%%$'\t'*}"
UPLOADS_BYTES="${STATS#*$'\t'}"
ok "uploads.tar.gz 生成完成：${UPLOADS_COUNT} 个文件，${UPLOADS_BYTES} 字节"

section "3/5 可选配置与恢复说明"
if [ "$WITH_CONFIG" -eq 1 ]; then
    copy_config_files "$WORK"
    warn "本次包含 --with-config：归档内有明文 deploy/.env.production（数据库/JWT/管理员/SMTP 密钥）与 Caddyfile。归档权限 600，请按密钥同等保管：不要上传公开网盘、不要提交 Git、不要经聊天工具明文发送。"
else
    log "默认不含配置（.env.production 单独离线加密保管；迁移请用 export-migration.sh --with-config 或另行携带配置）"
fi
copy_restore_txt "$WORK"

section "4/5 生成 manifest 并打包"
python3 "$TOOLS_DIR/manifest.py" build \
    --kind backup \
    --workdir "$WORK" \
    --app-version "${APP_VERSION:-unknown}" \
    --git-commit "${GIT_COMMIT:-}" \
    --git-branch "${GIT_BRANCH:-}" \
    --git-dirty "${GIT_DIRTY:-unknown}" \
    --source-mode none \
    --rowcounts "$ROWS_FILE" \
    --uploads-count "$UPLOADS_COUNT" \
    --uploads-bytes "$UPLOADS_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" \
    --consistency "$CONSISTENCY" || die "生成 manifest 失败"

TS="$(date -u +%Y%m%dT%H%M%SZ)"
ARCHIVE="$BACKUP_DIR/aaalife-backup-$TS.tar.gz"
if [ -e "$ARCHIVE" ]; then
    sleep 1
    TS="$(date -u +%Y%m%dT%H%M%SZ)"
    ARCHIVE="$BACKUP_DIR/aaalife-backup-$TS.tar.gz"
fi
[ -e "$ARCHIVE" ] || [ -e "${ARCHIVE}.tmp" ] && die "同名归档已存在: $ARCHIVE（同一秒内重复运行？稍后重试）"
ENTRIES=(manifest.json backup.sql.gz uploads.tar.gz)
if [ -f "$WORK/RESTORE.txt" ]; then
    ENTRIES+=(RESTORE.txt)
fi
if [ "$WITH_CONFIG" -eq 1 ]; then
    ENTRIES+=(config)
fi
assemble_artifact "$WORK" "$ARCHIVE" "${ENTRIES[@]}" || die "归档打包失败（磁盘空间？）"
ARCHIVE_SHA="$(write_sidecar "$ARCHIVE")"
ARCHIVE_BYTES="$(file_size_bytes "$ARCHIVE")"
ARCHIVE_HUMAN="$(du -h -- "$ARCHIVE" | awk '{ print $1 }')"
CLEAN_WORK=1
ok "备份归档已生成"

section "5/5 归档信息 / 保留策略 / 异地提醒"
log "归档路径 : $ARCHIVE"
log "大小     : ${ARCHIVE_BYTES} 字节（${ARCHIVE_HUMAN}）"
log "sha256   : $ARCHIVE_SHA"
log "校验文件 : ${ARCHIVE}.sha256"
CONTENTS="manifest.json, backup.sql.gz, uploads.tar.gz"
if [ -f "$WORK/RESTORE.txt" ]; then
    CONTENTS="$CONTENTS, RESTORE.txt"
fi
if [ "$WITH_CONFIG" -eq 1 ]; then
    CONTENTS="$CONTENTS, config/.env.production, config/Caddyfile"
fi
log "包含     : $CONTENTS（共 ${#ENTRIES[@]} 个顶层条目）"
log "备份模式 : $CONSISTENCY；git commit=${GIT_COMMIT:-未记录} dirty=${GIT_DIRTY:-unknown}；行数: $ROWS_SUMMARY；uploads: ${UPLOADS_COUNT} 文件/${UPLOADS_BYTES} 字节"

if [ "$WITH_CONFIG" -eq 1 ]; then
    warn "再次提醒：本归档含明文密钥配置（config/.env.production）与用户私密上传文件。请加密保管/安全传输。"
fi

if [ "$NO_PRUNE" -eq 1 ]; then
    log "--no-prune：跳过旧备份清理"
else
    prune_backups "$KEEP_COUNT" "$KEEP_DAYS" "$ARCHIVE"
fi

REMOTE_RC=0
if [ -n "${BACKUP_REMOTE:-}" ]; then
    maybe_upload_remote "$ARCHIVE" || REMOTE_RC=$?
fi

warn "本机备份 ≠ 异地备份：服务器过期/欠费/磁盘损坏会连同 deploy/backups 一起消失！"
log "请立刻把归档复制到旧服务器之外（至少做到：电脑/对象存储/另一台机器有一份）："
hint "scp '$ARCHIVE' '${ARCHIVE}.sha256' <user>@<你的电脑或备份主机>:/path/to/aaalife-offsite/"
hint "在异地校验: cd /path/to/aaalife-offsite && sha256sum -c $(basename -- "$ARCHIVE").sha256"
hint "或配置 .env.production 的 BACKUP_REMOTE（rclone remote:path）并重跑 backup.sh 自动上传"
hint "建议 cron/systemd timer 每日备份并异地同步：见 deploy/backup.cron.example；至少保留 7 份（本机默认 14 份/30 天）"
hint "迁移前另做：sudo ./deploy/down.sh --app-only && sudo ./deploy/export-migration.sh --with-config"

if [ "$REMOTE_RC" -ne 0 ]; then
    err "本地备份已生成（$ARCHIVE），但 rclone 异地同步失败；请手动 scp 或修复 rclone 后重试！"
    exit 1
fi
ok "backup.sh 完成：$ARCHIVE"

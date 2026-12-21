#!/usr/bin/env bash
# ============================================================================
# AAALife · 整站迁移包导出（工程 + 数据，可整体搬到新服务器）
# 产物：deploy/backups/aaalife-migration-<UTC>.tar.gz + .sha256（chmod 600）
# 内容：backup.sql.gz + uploads.tar.gz + source.tar.gz + manifest.json + RESTORE.txt
#       [+ config/.env.production + config/Caddyfile（--with-config）]
# 默认要求 backend/web 已停止（停写快照）；在线导出必须显式 --online（不推荐）。
# 详见 docs/14-部署与迁移.md「迁移导出」「新服务器恢复」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 整站迁移包导出（工程源码 + 数据库 + 上传文件；用于整体搬到新服务器/新机器）

用法：
  sudo ./deploy/down.sh --app-only          # 1) 先停 web/backend（db 保留用于 dump）
  sudo ./deploy/export-migration.sh --with-config
  # 2) 立刻把生成的 .tar.gz 与 .sha256 复制到旧服务器之外，并在异地核对 sha256

选项：
  --with-config    把 deploy/.env.production（明文密钥！）与 Caddyfile 一并打进包 —— 完整迁移推荐；
                   包内 config/.env.production 需按密码等级保管，并注意新域名可能需修改
  --allow-dirty    允许在 git 工作区不干净（有未提交/未跟踪源码）时导出：改用工作区打包(sourceMode=worktree)
                   默认：git 仓库工作区不干净会拒绝（避免 git archive HEAD 丢失未提交改动）
  --online         允许在 backend/web 仍运行时导出（DB 与 uploads 非同一时刻快照，不推荐用于正式迁移）
  -h, --help

包内结构（formatVersion=1）：
  manifest.json        格式版本/UTC 时间/git commit/dirty/DB 行数/uploads 统计/各文件 sha256/appVersion
  backup.sql.gz        mysqldump（--single-transaction --routines --triggers --hex-blob utf8mb4）
  uploads.tar.gz       deploy/data/uploads 归档（普通文件数/字节由归档内容统计，恢复后可精确比对）
  source.tar.gz        git archive HEAD（干净工作区）或工作区源码（--allow-dirty / 非 git 部署）
  RESTORE.txt          包内操作速查
  config/...           仅 --with-config

保证与限制：
  * DB 行数由「dump 导入临时库再统计」得到，与 dump 严格一致；uploads 统计来自归档本身。
  * 默认必须停应用：先 sudo ./deploy/down.sh --app-only（保留 db），导出后再决定恢复/销毁旧机。
  * 不会自动清理已有迁移包（aaalife-migration-*.tar.gz）或日常备份；请自行规划异地副本与保留。
  * 迁移包 = 用户私密照片/视频（明文）+ 工程源码 [+ 明文密钥配置]，请通过 scp/SFTP/私有对象存储传输。
EOF
}

WITH_CONFIG=0
ALLOW_DIRTY=0
ONLINE=0
while [ $# -gt 0 ]; do
    case "$1" in
        --with-config) WITH_CONFIG=1 ;;
        --allow-dirty) ALLOW_DIRTY=1 ;;
        --online) ONLINE=1 ;;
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

[ -d "$MYSQL_DATA_DIR" ] && [ -d "$UPLOADS_DIR" ] || die "deploy/data 尚未初始化；请在已部署的旧服务器上运行本脚本。"
prepare_backup_dir
require_readable_uploads

if app_is_running; then
    if [ "$ONLINE" -eq 0 ]; then
        err "检测到 backend/web 仍在运行。迁移包要求「停写快照」：DB dump 与 uploads 归档必须一致。"
        hint "请先停应用（保留 db）：sudo ./deploy/down.sh --app-only"
        hint "然后重新运行本脚本；导出后可 sudo ./deploy/up.sh --skip-build 恢复旧机，或直接准备迁新机。"
        hint "确实只能在线导出（可能少量不一致，不推荐）：加 --online。"
        die "export-migration 需要先停应用（或显式 --online）"
    fi
    CONSISTENCY="online"
    warn "--online：backend/web 仍在运行，DB dump 与 uploads 归档不是同一时刻快照；迁移后请用 verify.sh 核对并人工抽查。"
else
    CONSISTENCY="quiesced"
    log "backend/web 未运行：将生成停写快照（DB + uploads 一致）。"
fi

ensure_db_running
load_project_info
log "工程版本: appVersion=${APP_VERSION:-unknown} commit=${GIT_COMMIT:-未记录} dirty=${GIT_DIRTY:-unknown}"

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

# ===========================================================================
section "1/5 源码归档（source.tar.gz）"
# ===========================================================================
SOURCE_MODE=""
GIT_DIRTY_EFFECTIVE="${GIT_DIRTY:-unknown}"
if [ "${GIT_IS_REPO:-0}" = "1" ]; then
    if [ "${GIT_DIRTY:-unknown}" = "false" ]; then
        SOURCE_MODE="git-archive"
        GIT_DIRTY_EFFECTIVE="false"
        log "工作区干净：使用 git archive HEAD（${GIT_COMMIT:-?}）→ source.tar.gz ..."
        python3 "$TOOLS_DIR/manifest.py" source-archive --repo "$REPO_ROOT" --out "$WORK/source.tar.gz" --mode git-archive \
            || die "git archive 失败（检查 .git 是否完整、是否有 HEAD commit）"
    else
        if [ "$ALLOW_DIRTY" -eq 0 ]; then
            err "git 工作区有未提交变更（gitDirty=true）：git archive HEAD 会丢失这些改动，默认拒绝导出。"
            hint "推荐：git add -A && git commit，把部署层/文档一起提交后重跑（sourceMode=git-archive，可复现）。"
            hint "仅应急：加 --allow-dirty 以工作区文件打包（sourceMode=worktree，记录 gitDirty=true 与当前 commit）。"
            err "当前未提交变更（前 30 行）："
            git -C "$REPO_ROOT" status --short 2>/dev/null | head -n 30 >&2 || true
            die "工作区不干净；请提交或加 --allow-dirty"
        fi
        SOURCE_MODE="worktree"
        GIT_DIRTY_EFFECTIVE="true"
        warn "--allow-dirty：以当前工作区源码打包（含未提交/未跟踪且未被 git 忽略的文件；自动排除 .env、deploy/data、deploy/backups、构建产物等）。生产发布前请尽快提交并对齐版本。"
        python3 "$TOOLS_DIR/manifest.py" source-archive --repo "$REPO_ROOT" --out "$WORK/source.tar.gz" --mode worktree \
            || die "工作区源码打包失败"
    fi
else
    SOURCE_MODE="worktree"
    GIT_DIRTY_EFFECTIVE="unknown"
    GIT_COMMIT=""
    GIT_BRANCH=""
    warn "当前目录不是 git 仓库（例如由 source.tar.gz 引导、没有 .git 的部署）：使用工作区源码打包（sourceMode=worktree，gitCommit 未记录）。"
    python3 "$TOOLS_DIR/manifest.py" source-archive --repo "$REPO_ROOT" --out "$WORK/source.tar.gz" --mode worktree \
        || die "工作区源码打包失败"
fi

# 源码包安全自检：绝不能包含任何 .env（模板除外）或 deploy/data|backups
if ! tar -tzf "$WORK/source.tar.gz" > "$WORK/source.list"; then
    die "无法读取 source.tar.gz 清单（归档损坏？）"
fi
BAD_SOURCE="$(grep -E '(^|/)\.env($|\.)|^deploy/(data|backups)/' "$WORK/source.list" \
    | grep -vE '(^|/)\.env\.example$|(^|/)\.env\.production\.example$' || true)"
if [ -n "$BAD_SOURCE" ]; then
    die "source.tar.gz 安全检查失败：包含 .env 或 deploy/data|backups（已中止，请检查仓库）：$(printf '%s' "$BAD_SOURCE" | head -n 5 | tr '\n' ' ')"
fi
rm -f -- "$WORK/source.list"   # 仅用于校验，不能留在 workdir（否则 manifest 会登记未进归档的文件）
ok "source.tar.gz 就绪（mode=${SOURCE_MODE}；$(du -h -- "$WORK/source.tar.gz" | awk '{ print $1 }')）"

# ===========================================================================
section "2/5 数据库逻辑备份 + dump 可恢复校验"
# ===========================================================================
log "导出 media_share（--single-transaction --routines --triggers --hex-blob utf8mb4；密码仅在 db 容器内以 MYSQL_PWD 传递）..."
if ! dump_database "$WORK/backup.sql.gz"; then
    die "mysqldump 失败（检查 db 健康/磁盘空间；日志: sudo ./deploy/logs.sh db）"
fi
log "核对 dump：导入临时库并统计 6 张表行数（不触碰 media_share）..."
if ! ROWCOUNTS="$(count_rows_from_dump "$WORK/backup.sql.gz")"; then
    die "dump 校验失败：无法把 backup.sql.gz 导入临时库（迁移包不可用！检查磁盘/MySQL 日志后重试）"
fi
printf '%s\n' "$ROWCOUNTS" > "$ROWS_FILE"
ROWS_SUMMARY="$(printf '%s\n' "$ROWCOUNTS" | awk -F'\t' '{ printf "%s%s=%s", (n++ ? ", " : ""), $1, $2 }')"
ok "backup.sql.gz 生成并验证可导入；表行数: $ROWS_SUMMARY"

# ===========================================================================
section "3/5 上传文件归档（deploy/data/uploads）"
# ===========================================================================
UPLOADS_RC=0
archive_uploads "$WORK/uploads.tar.gz" || UPLOADS_RC=$?
if [ "$UPLOADS_RC" -gt 1 ]; then
    die "uploads 归档失败（tar exit $UPLOADS_RC；磁盘空间/读取权限？请用 sudo 运行并检查磁盘）"
fi
if [ "$UPLOADS_RC" -eq 1 ]; then
    if [ "$CONSISTENCY" = "quiesced" ]; then
        die "停写状态下 uploads 归档仍报告文件变化（tar exit 1）：可能有其他进程在写 uploads；请确认无写入后重试。"
    fi
    warn "uploads 在归档期间发生变化（在线导出，tar exit 1）：归档为读取时刻内容，可能与 DB 不完全一致。"
fi
STATS="$(uploads_tar_stats "$WORK/uploads.tar.gz")" || die "无法统计 uploads.tar.gz 内容"
UPLOADS_COUNT="${STATS%%$'\t'*}"
UPLOADS_BYTES="${STATS#*$'\t'}"
ok "uploads.tar.gz 就绪：${UPLOADS_COUNT} 个文件，${UPLOADS_BYTES} 字节"

# ===========================================================================
section "4/5 可选配置 / manifest / 打包"
# ===========================================================================
if [ "$WITH_CONFIG" -eq 1 ]; then
    copy_config_files "$WORK"
    warn "包含 --with-config：config/.env.production 为明文（数据库/JWT/管理员/SMTP 密钥），另有 config/Caddyfile。归档权限 600；请按密钥同等保管并安全传输。"
else
    log "未包含配置（--with-config 未启用）：新机需自行提供 deploy/.env.production（或手动带入；管理员/数据库口令需与数据一致）。完整迁移建议加 --with-config。"
fi
copy_restore_txt "$WORK"

python3 "$TOOLS_DIR/manifest.py" build \
    --kind migration \
    --workdir "$WORK" \
    --app-version "${APP_VERSION:-unknown}" \
    --git-commit "${GIT_COMMIT:-}" \
    --git-branch "${GIT_BRANCH:-}" \
    --git-dirty "$GIT_DIRTY_EFFECTIVE" \
    --source-mode "$SOURCE_MODE" \
    --rowcounts "$ROWS_FILE" \
    --uploads-count "$UPLOADS_COUNT" \
    --uploads-bytes "$UPLOADS_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" \
    --consistency "$CONSISTENCY" || die "生成 manifest 失败"

TS="$(date -u +%Y%m%dT%H%M%SZ)"
ARCHIVE="$BACKUP_DIR/aaalife-migration-$TS.tar.gz"
if [ -e "$ARCHIVE" ]; then
    sleep 1
    TS="$(date -u +%Y%m%dT%H%M%SZ)"
    ARCHIVE="$BACKUP_DIR/aaalife-migration-$TS.tar.gz"
fi
if [ -e "$ARCHIVE" ] || [ -e "${ARCHIVE}.tmp" ]; then
    die "同名迁移包已存在: $ARCHIVE（同一秒内重复运行？稍后重试）"
fi
ENTRIES=(manifest.json backup.sql.gz uploads.tar.gz source.tar.gz)
if [ -f "$WORK/RESTORE.txt" ]; then
    ENTRIES+=(RESTORE.txt)
fi
if [ "$WITH_CONFIG" -eq 1 ]; then
    ENTRIES+=(config)
fi
assemble_artifact "$WORK" "$ARCHIVE" "${ENTRIES[@]}" || die "迁移包打包失败（磁盘空间？）"
ARCHIVE_SHA="$(write_sidecar "$ARCHIVE")"
ARCHIVE_BYTES="$(file_size_bytes "$ARCHIVE")"
ARCHIVE_HUMAN="$(du -h -- "$ARCHIVE" | awk '{ print $1 }')"
ok "整站迁移包已生成"

# ===========================================================================
section "5/5 迁移包信息 / 下一步"
# ===========================================================================
log "迁移包   : $ARCHIVE"
log "大小     : ${ARCHIVE_BYTES} 字节（${ARCHIVE_HUMAN}）"
log "sha256   : $ARCHIVE_SHA"
log "校验文件 : ${ARCHIVE}.sha256"
CONTENTS="manifest.json, backup.sql.gz, uploads.tar.gz, source.tar.gz"
if [ -f "$WORK/RESTORE.txt" ]; then CONTENTS="$CONTENTS, RESTORE.txt"; fi
if [ "$WITH_CONFIG" -eq 1 ]; then CONTENTS="$CONTENTS, config/.env.production, config/Caddyfile"; fi
log "包含     : $CONTENTS（共 ${#ENTRIES[@]} 个顶层条目）"
log "快照模式 : $CONSISTENCY；sourceMode=$SOURCE_MODE；gitCommit=${GIT_COMMIT:-未记录} dirty=$GIT_DIRTY_EFFECTIVE"
log "数据概况 : 行数 $ROWS_SUMMARY；uploads ${UPLOADS_COUNT} 文件 / ${UPLOADS_BYTES} 字节"
if [ "$WITH_CONFIG" -eq 1 ]; then
    warn "本迁移包含明文 .env.production 与用户私密上传文件：请加密保管，仅通过 scp/SFTP/私有对象存储传输，勿放公开链接/聊天工具。"
else
    warn "本迁移包不含 .env.production：请另行携带配置（建议加密保管），并确保新机数据库/JWT/管理员/SMTP 设置与数据一致。"
fi
if [ "$CONSISTENCY" = "online" ]; then
    warn "在线导出（--online）：DB 与 uploads 可能不是同一时刻；导入新机后请按 docs/14 做人工抽查（最新上传/删除是否一致）。"
fi

if [ -n "${BACKUP_REMOTE:-}" ]; then
    if ! maybe_upload_remote "$ARCHIVE"; then
        err "迁移包已生成，但 rclone 异地上传失败；请立即手动 scp 到旧服务器之外！"
        exit 1
    fi
fi

warn "服务器可能随时过期：请立刻把迁移包复制到旧服务器之外（电脑/对象存储/另一台机器），并在异地核对 sha256！"
log "下一步（详见 docs/14-部署与迁移.md「新服务器恢复」）："
hint "1) 复制到旧机之外：scp '$ARCHIVE' '${ARCHIVE}.sha256' <user>@<新机或你的电脑>:/root/"
hint "2) 异地先核对：sha256sum -c $(basename -- "$ARCHIVE").sha256"
hint "3) 新机（已装 Docker + Compose v2）：git clone 仓库到 /opt/aaalife（或用本包的 source.tar.gz 引导），"
hint "   把迁移包放到新机后执行：sudo /opt/aaalife/deploy/import-migration.sh --archive /root/$(basename -- "$ARCHIVE")"
hint "   （包内含配置且新机无 .env.production 时，首次运行会先还原配置并暂停，确认域名后重跑）"
hint "4) 新机本地 verify → 切 DNS 到新 IP → Caddy 自动 HTTPS → sudo ./deploy/verify.sh --wait 180 --admin-check"
hint "5) 新机验收通过并观察稳定前，不要销毁旧机；旧机当前应用已停，如暂不迁移可 sudo ./deploy/up.sh --skip-build 恢复"
ok "export-migration.sh 完成：$ARCHIVE"

#!/usr/bin/env bash
# ============================================================================
# AAALife · 状态总览（只读）：容器/健康、站点、DB 行数、数据目录、备份、磁盘
# 用法：sudo ./deploy/status.sh
# 说明：信息展示脚本，始终以 0 退出；自动化校验请用 verify.sh（失败退出 1）。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 状态总览（只读）
用法：sudo ./deploy/status.sh
输出：容器状态/健康、站点 URL、数据库表/行数/管理员数、数据目录占用、备份与迁移包、磁盘空间。
不做任何修改；不会打印任何密钥。
EOF
}
case "${1:-}" in -h|--help) usage; exit 0 ;; esac

init_runtime
init_compose
require_docker_daemon
load_env

section "服务状态"
printf '%-8s %-13s %-10s %-10s %s\n' "SERVICE" "CONTAINER" "STATE" "HEALTH" "IMAGE"
for svc in db backend web; do
    cid="$(service_cid "$svc")"
    if [ -z "$cid" ]; then
        printf '%-8s %-13s %-10s %-10s %s\n' "$svc" "-" "missing" "-" "-"
        continue
    fi
    short="${cid:0:12}"
    state="$(docker inspect --format '{{.State.Status}}' "$cid" 2>/dev/null || echo unknown)"
    health="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}-{{end}}' "$cid" 2>/dev/null || echo '-')"
    image="$(docker inspect --format '{{.Config.Image}}' "$cid" 2>/dev/null || echo '-')"
    printf '%-8s %-13s %-10s %-10s %s\n' "$svc" "$short" "$state" "$health" "$image"
done
compose ps 2>/dev/null || true

section "站点"
BASE_URL="$(site_base_url 2>/dev/null || echo '-')"
log "站点地址  : $BASE_URL"
log "管理后台  : $BASE_URL/admin/login"
log "公开 API  : $BASE_URL/api/meta/upload-rules"
log "HTTP 端口 : ${HTTP_PORT} → 容器 80；HTTPS 端口: ${HTTPS_PORT} → 容器 443（仅 web 发布）"

section "数据库概览"
DB_STATE="$(service_health db)"
if [ "$DB_STATE" = "healthy" ]; then
    if TABLES="$(db_table_count 2>/dev/null)" && [ -n "$TABLES" ]; then
        log "media_share 基础表数量: $TABLES（期望 6）"
    else
        warn "无法读取表数量（schema 未初始化？）"
    fi
    if ROWS="$(db_count_rows 2>/dev/null)" && [ -n "$ROWS" ]; then
        printf '%s\n' "$ROWS" | while IFS=$'\t' read -r t n; do
            printf '  %-28s %s\n' "$t" "$n"
        done
    else
        warn "无法统计业务表行数（缺表/权限？）"
    fi
    ADMIN_N="$(db_admin_count 2>/dev/null || echo '?')"
    log "ADMIN 账号数量: $ADMIN_N（期望 1；不要打印口令）"
else
    warn "db 当前状态=$DB_STATE，跳过数据库统计"
fi

section "数据目录 / 备份 / 磁盘"
for d in "$MYSQL_DATA_DIR" "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR" "$CADDY_DATA_DIR" "$CADDY_CONFIG_DIR" "$BACKUP_DIR"; do
    if [ -d "$d" ]; then
        sz="$(du -sh -- "$d" 2>/dev/null | awk '{ print $1 }' || echo '?')"
        printf '  %-28s %s\n' "${d#$DEPLOY_DIR/}" "${sz:-?}"
    else
        printf '  %-28s %s\n' "${d#$DEPLOY_DIR/}" "(不存在)"
    fi
done
if [ -r "$UPLOADS_DIR" ] && [ -x "$UPLOADS_DIR" ]; then
    log "uploads: $(uploads_file_count) 个文件，$(uploads_total_bytes) 字节"
else
    warn "当前用户无法读取 uploads（权限 0750、属主 10001）；请用 sudo 查看"
fi
BACKUPS="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-backup-*.tar.gz' 2>/dev/null | wc -l | tr -d ' ')"
MIGRATIONS="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-migration-*.tar.gz' 2>/dev/null | wc -l | tr -d ' ')"
log "日常备份: ${BACKUPS} 份；迁移包: ${MIGRATIONS} 份（位于 deploy/backups/）"
if [ "$BACKUPS" -gt 0 ]; then
    find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-backup-*.tar.gz' -printf '%T@ %TY-%Tm-%Td %TH:%TM %f\n' 2>/dev/null \
        | sort -nr | head -n 3 | awk '{ printf "  最近备份: %s %s %s\n", $2, $3, $4 }'
else
    warn "尚未发现日常备份！请运行 sudo ./deploy/backup.sh，并立即把归档复制到服务器之外（服务器过期/欠费会连同磁盘一起消失）。"
fi
if [ "$MIGRATIONS" -gt 0 ]; then
    find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-migration-*.tar.gz' -printf '%T@ %TY-%Tm-%Td %TH:%TM %f\n' 2>/dev/null \
        | sort -nr | head -n 2 | awk '{ printf "  最近迁移包: %s %s %s\n", $2, $3, $4 }'
fi
df -Ph -- "$DEPLOY_DIR" 2>/dev/null | sed 's/^/  /' || true
log "完整校验（含公网 HTTP/安全头/管理员门禁）: sudo ./deploy/verify.sh --wait 60"
log "仅本地校验（DNS 未切）: sudo ./deploy/verify.sh --local"

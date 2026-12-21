#!/usr/bin/env bash
# ============================================================================
# AAALife · 停止服务
#   ./down.sh              停止并移除容器/网络（deploy/data、deploy/backups 全部保留）
#   ./down.sh --app-only   只停 web/backend，保留 db —— 迁移导出前「停写」用
# 详见 docs/14-部署与迁移.md「迁移导出」「回滚」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 停服（不会删除任何数据；不要用 docker compose down -v）

用法：
  sudo ./deploy/down.sh            停止并移除本项目的容器与网络（bind 数据全部保留）
  sudo ./deploy/down.sh --app-only 只停止 web/backend，保留 db 运行（迁移导出前停写用）
  ./deploy/down.sh -h, --help      查看帮助

说明：
  * 本脚本不删除 deploy/data/*、deploy/backups/*、镜像；不做任何 git 操作。
  * --app-only 后 db 仍健康运行，可直接 sudo ./deploy/export-migration.sh --with-config；
    导出完成可 sudo ./deploy/up.sh --skip-build 恢复，或在新机验证通过后直接销毁旧机。
  * 全量 down 后恢复启动：sudo ./deploy/up.sh --skip-build（数据仍在，不需要 import）。
EOF
}

APP_ONLY=0
while [ $# -gt 0 ]; do
    case "$1" in
        --app-only) APP_ONLY=1 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; die "未知参数: $1" ;;
    esac
    shift
done

init_runtime
need_cmd docker
require_docker_daemon

if [ ! -f "$ENV_FILE" ] || [ ! -f "$COMPOSE_FILE" ]; then
    # 兜底：环境文件丢失时也必须能停服 —— 直接按 compose project 标签操作容器。
    warn "缺少 $ENV_FILE 或 $COMPOSE_FILE；改用 Docker 标签兜底停止（不删除网络/数据）"
    project="${COMPOSE_PROJECT_NAME:-aaalife}"
    if [ -f "$ENV_FILE" ]; then
        project="$(python3 "$TOOLS_DIR/envtool.py" get "$ENV_FILE" COMPOSE_PROJECT_NAME "$project" 2>/dev/null || echo "$project")"
    fi
    if [ "$APP_ONLY" -eq 1 ]; then
        ids=()
        for svc in web backend; do
            while IFS= read -r id; do
                [ -n "$id" ] && ids+=("$id")
            done < <(docker ps -q \
                --filter "label=com.docker.compose.project=$project" \
                --filter "label=com.docker.compose.service=$svc" 2>/dev/null || true)
        done
        [ "${#ids[@]}" -gt 0 ] || { log "没有运行中的 web/backend 容器（project=$project）"; exit 0; }
        printf '%s\n' "${ids[@]}" | xargs -r docker stop
        ok "已停止 web/backend（项目 $project；db 保持运行）"
    else
        mapfile -t ids < <(docker ps -q --filter "label=com.docker.compose.project=$project" 2>/dev/null || true)
        [ "${#ids[@]}" -gt 0 ] || { log "没有运行中的本项目容器（project=$project）"; exit 0; }
        printf '%s\n' "${ids[@]}" | xargs -r docker rm -f
        ok "已移除本项目容器（project=$project）；deploy/data 与 deploy/backups 未触碰"
    fi
    exit 0
fi

init_compose
# 注意：有意不做 validate_env —— 即使配置有误/待修，也必须允许停服。
if [ "$APP_ONLY" -eq 1 ]; then
    log "仅停止 web/backend（保留 db 运行，供迁移导出/维护窗口使用）..."
    if ! compose stop web backend; then
        die "停止失败；可手动执行: cd deploy && docker compose --env-file .env.production stop web backend"
    fi
    ok "已停止 web/backend；db 保持运行。导出完成后可 sudo ./deploy/up.sh --skip-build 恢复。"
else
    log "停止并移除本项目的容器与网络（deploy/data/* 与 deploy/backups/* 全部保留）..."
    if ! compose down --remove-orphans; then
        die "停止失败；可手动执行: cd deploy && docker compose --env-file .env.production down --remove-orphans（切勿加 -v）"
    fi
    ok "已 down：数据未删除（deploy/data/*、deploy/backups/* 原样保留）；再次启动: sudo ./deploy/up.sh --skip-build"
fi
compose ps 2>/dev/null || true

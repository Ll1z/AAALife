#!/usr/bin/env bash
# ============================================================================
# AAALife · 查看容器日志（只读）
# 用法：./deploy/logs.sh [--tail N] [--no-follow] [service...]
#   service 可选 db / backend / web；不写 = 全部（带前缀）
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 日志查看（只读，默认跟随即滚动）
用法：
  sudo ./deploy/logs.sh                      全部服务（带 service 前缀），最近 200 行并跟随
  sudo ./deploy/logs.sh backend              仅后端，最近 200 行并跟随
  sudo ./deploy/logs.sh web --tail 500 --no-follow
选项：
  --tail N       显示最近 N 行（默认 200）
  --no-follow    只打印当前日志后退出（排障/脚本用）
  -f, --follow   跟随（默认）
服务：db | backend | web
说明：后端文件日志也在 deploy/data/logs/aaalife-backend.log（logback 20MB×7、总量 100MB 轮转）；
      Caddy access log 与容器 stdout 由 Docker json-file 10MB×5 轮转。
EOF
}

TAIL=200
FOLLOW=1
SERVICES=()
while [ $# -gt 0 ]; do
    case "$1" in
        --tail) [ $# -ge 2 ] || die "--tail 需要行数"; TAIL="$2"; shift ;;
        --tail=*) TAIL="${1#*=}" ;;
        --no-follow) FOLLOW=0 ;;
        -f|--follow) FOLLOW=1 ;;
        -h|--help) usage; exit 0 ;;
        --) shift; while [ $# -gt 0 ]; do SERVICES+=("$1"); shift; done; break ;;
        -*) usage >&2; die "未知参数: $1" ;;
        *) SERVICES+=("$1") ;;
    esac
    shift
done
[[ "$TAIL" =~ ^[0-9]+$ ]] || die "--tail 必须是非负整数"

init_runtime
init_compose
require_docker_daemon

ARGS=(logs "--tail=$TAIL")
if [ "$FOLLOW" -eq 1 ]; then
    ARGS+=(-f)
fi
if [ "${#SERVICES[@]}" -gt 0 ]; then
    for s in "${SERVICES[@]}"; do
        case "$s" in db|backend|web) ;; *) die "未知服务名: $s（只能是 db / backend / web）" ;; esac
    done
    compose "${ARGS[@]}" "${SERVICES[@]}"
else
    compose "${ARGS[@]}"
fi

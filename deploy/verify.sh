#!/usr/bin/env bash
# ============================================================================
# AAALife · 部署校验（只读为主；--admin-check 可选做一次管理员登录）
# 默认：容器健康 + DB 表/行数/管理员/业务账号 + 数据目录/上传权限 + DB 备份现状
#       + 公网 HTTP(S)：SPA 200、/api/meta/upload-rules、/admin/login、uploads 404、
#         未登录 /api/admin/me 401、安全响应头、HTTP→HTTPS 跳转。
# 选项：--local / --manifest PATH / --base-url URL / --wait N / --admin-check
# 详见 docs/14-部署与迁移.md「验证清单」「新机恢复」。
# ============================================================================
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
# shellcheck source=lib/common.sh
source "$SCRIPT_DIR/lib/common.sh"

usage() {
    cat <<'EOF'
AAALife 部署校验（失败退出 1；所有检查项打印 [ OK ] / [FAIL] / [WARN]）

用法：
  sudo ./deploy/verify.sh [选项]

选项：
  --local             只做本地/内部检查，跳过公网 HTTP(S) 检查（DNS 未指向本机时）
  --manifest PATH     额外比对 manifest：DB 关键表行数、uploads 文件数/字节、schema hash
                      （PATH 可为解包目录中的 manifest.json，或 import 另存的
                       deploy/backups/restore-<UTC>-manifest.json）
  --base-url URL      覆盖公网校验地址（默认按 SITE_ADDRESS 推导；同机演练/临时 HTTP 时用）
  --wait N            等待公网 HTTP(S) 就绪的最长秒数（默认 0；DNS 刚切/ACME 签发时用 180）
  --admin-check       可选：用 ADMIN_* 做「一次」管理员登录 + /api/admin/me + Cookie 属性检查
                      注意：登录失败会计入管理员登录限流（40120 后勿反复重试）；登录成功会留下
                      一条 7 天有效的管理员 refresh token 记录（不输出 Token；不调用 logout，
                      以免吊销其他管理员会话）。仅首次部署后建议执行一次。
  -h, --help

最小示例：
  sudo ./deploy/verify.sh --local                         # 新机/DNS 未切时验证本地
  sudo ./deploy/verify.sh --wait 180                      # 切 DNS 后完整公网验证
  sudo ./deploy/verify.sh --admin-check --wait 60         # 首次部署后验证管理员登录
  sudo ./deploy/verify.sh --local --manifest /path/manifest.json  # 恢复后核对行数/上传
EOF
}

LOCAL_ONLY=0
WAIT_SECONDS=0
MANIFEST_PATH=""
BASE_URL_OVERRIDE=""
ADMIN_CHECK=0

while [ $# -gt 0 ]; do
    case "$1" in
        --local) LOCAL_ONLY=1 ;;
        --manifest) [ $# -ge 2 ] || die "--manifest 需要路径"; MANIFEST_PATH="$2"; shift ;;
        --manifest=*) MANIFEST_PATH="${1#*=}" ;;
        --base-url) [ $# -ge 2 ] || die "--base-url 需要 URL"; BASE_URL_OVERRIDE="$2"; shift ;;
        --base-url=*) BASE_URL_OVERRIDE="${1#*=}" ;;
        --wait) [ $# -ge 2 ] || die "--wait 需要秒数"; WAIT_SECONDS="$2"; shift ;;
        --wait=*) WAIT_SECONDS="${1#*=}" ;;
        --admin-check) ADMIN_CHECK=1 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; die "未知参数: $1" ;;
    esac
    shift
done
[[ "$WAIT_SECONDS" =~ ^[0-9]+$ ]] || die "--wait 必须是非负整数"

init_runtime
init_compose
require_docker_daemon

[ -f "$ENV_FILE" ] || die "缺少环境文件 $ENV_FILE（无法校验）。"
load_env
if ! python3 "$TOOLS_DIR/envtool.py" validate "$ENV_FILE"; then
    die "环境文件校验未通过（上方 ERROR）；修复后再 verify。"
fi

# 计数器
PASS=0
FAIL=0
WARNINGS=0
pass()  { PASS=$((PASS + 1)); ok "$*"; }
fail()  { FAIL=$((FAIL + 1)); err "$*"; }
vwarn() { WARNINGS=$((WARNINGS + 1)); warn "$*"; }

TMP_WORK="$(mktemp -d "${TMPDIR:-/tmp}/aaalife-verify.XXXXXX")"
chmod 700 "$TMP_WORK"
cleanup() { rm -rf -- "$TMP_WORK"; }
trap cleanup EXIT

MANIFEST_KIND=""
MANIFEST_GIT_COMMIT=""
MANIFEST_GIT_DIRTY="unknown"
MANIFEST_INCLUDE_CONFIG="0"
MANIFEST_SCHEMA_SHA256=""
MANIFEST_UPLOADS_COUNT=""
MANIFEST_UPLOADS_BYTES=""
MANIFEST_APP_VERSION=""
MANIFEST_CREATED_AT=""
MANIFEST_SOURCE_MODE="none"
MANIFEST_CONSISTENCY="unknown"
for t in USER USER_REFRESH_TOKEN EMAIL_VERIFICATION_CODE MEDIA FRIEND_APPLY FRIEND_RELATION; do
    eval "MANIFEST_ROW_${t}=''"
done

if [ -n "$MANIFEST_PATH" ]; then
    [ -f "$MANIFEST_PATH" ] || die "--manifest 指向的文件不存在: $MANIFEST_PATH"
    MANIFEST_PATH="$(cd -- "$(dirname -- "$MANIFEST_PATH")" && pwd -P)/$(basename -- "$MANIFEST_PATH")"
    # manifest.py summary 需要目录内文件名为 manifest.json：若是单独保存的 manifest（如
    # deploy/backups/restore-<UTC>-manifest.json），在临时目录中放为 manifest.json 再读取。
    if [ "$(basename -- "$MANIFEST_PATH")" != "manifest.json" ]; then
        mkdir -p "$TMP_WORK/manifest-only"
        cp -- "$MANIFEST_PATH" "$TMP_WORK/manifest-only/manifest.json"
        MANIFEST_PATH="$TMP_WORK/manifest-only/manifest.json"
    fi
    MANIFEST_DIR="$(dirname -- "$MANIFEST_PATH")"
    SUMMARY_OUT="$(python3 "$TOOLS_DIR/manifest.py" summary --workdir "$MANIFEST_DIR" --shell)" \
        || die "无法读取 manifest: $MANIFEST_PATH"
    eval "$SUMMARY_OUT"
    log "将比对 manifest：kind=${MANIFEST_KIND} createdAt=${MANIFEST_CREATED_AT} commit=${MANIFEST_GIT_COMMIT:-未记录} dirty=${MANIFEST_GIT_DIRTY}"
fi

# ===========================================================================
section "1) 容器与健康状态"
# ===========================================================================
DB_READY=0
for svc in db backend web; do
    state="$(service_health "$svc")"
    case "$svc" in
        db)
            if [ "$state" = "healthy" ]; then
                pass "容器 db: healthy"
                DB_READY=1
            else
                fail "容器 db 状态=$state（期望 healthy）；查看 sudo ./deploy/logs.sh db"
            fi
            ;;
        backend)
            if [ "$state" = "healthy" ]; then
                pass "容器 backend: healthy"
            else
                fail "容器 backend 状态=$state（期望 healthy）；查看 sudo ./deploy/logs.sh backend"
            fi
            ;;
        web)
            if service_is_running web; then
                pass "容器 web: running"
            else
                fail "容器 web 未运行（状态=$state）；查看 sudo ./deploy/logs.sh web"
            fi
            ;;
    esac
done

# ===========================================================================
section "2) 数据库（表 / 行数 / 管理员 / 业务账号）"
# ===========================================================================
ROWS_TSV="$TMP_WORK/rows.tsv"
ROWS_OK=0
if [ "$DB_READY" -eq 1 ]; then
    EXPECTED_TABLES="user user_refresh_token email_verification_code media friend_apply friend_relation"
    if TABLES="$(db_exec "SHOW TABLES FROM ${DB_NAME}" 2>/dev/null)"; then
        MISSING_TABLES=""
        for t in $EXPECTED_TABLES; do
            printf '%s\n' "$TABLES" | grep -Fxq "$t" || MISSING_TABLES="${MISSING_TABLES} ${t}"
        done
        if [ -z "$MISSING_TABLES" ]; then
            pass "数据表齐全（user / user_refresh_token / email_verification_code / media / friend_apply / friend_relation）"
        else
            fail "缺少数据表:${MISSING_TABLES}（schema 未初始化？检查 MySQL 初始化日志）"
        fi
    else
        fail "无法读取 media_share 表清单（schema 未初始化 / MySQL 不可用）"
    fi

    if ROWS_OUT="$(db_count_rows 2>/dev/null)" && [ -n "$ROWS_OUT" ]; then
        printf '%s\n' "$ROWS_OUT" > "$ROWS_TSV"
        ROWS_OK=1
        ROWS_SUMMARY="$(printf '%s\n' "$ROWS_OUT" | awk -F'\t' '{ printf "%s%s=%s", (n++ ? ", " : ""), $1, $2 }')"
        pass "表行数: $ROWS_SUMMARY"
    else
        fail "无法统计业务表行数（缺表或 DB 异常）"
    fi

    if ADMIN_N="$(db_admin_count 2>/dev/null)"; then
        case "$ADMIN_N" in
            1) pass "ADMIN 账号数量=1" ;;
            0) fail "ADMIN 账号数量=0：检查 ADMIN_*（需 3–20 位用户名、8–32 位口令）与 backend 日志中的 AdminInitializer 输出；若 ADMIN_USERNAME 被普通用户占用则不会被创建/提权" ;;
            *) fail "ADMIN 账号数量=$ADMIN_N（数据库约束应保证 ≤1；请立即人工检查 user 表 role='ADMIN'）" ;;
        esac
    else
        fail "无法统计 ADMIN 账号数量"
    fi

    if db_app_connection_check 2>/dev/null; then
        pass "业务账号 ${MYSQL_USER:-media_app} 可经 TCP 连接 media_share（库/账号/授权正常）"
    else
        fail "业务账号 ${MYSQL_USER:-media_app} 无法连接 media_share：MYSQL_USER/MYSQL_PASSWORD 与数据库内账号不一致，或授权缺失（迁移后请沿用原 .env.production；修复见 docs/14 常见故障）"
    fi
else
    log "SKIP: db 未 healthy，跳过数据库检查"
fi

# ===========================================================================
section "3) 数据目录 / 上传权限 / 备份 / 磁盘"
# ===========================================================================
for d in "$MYSQL_DATA_DIR" "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR" "$CADDY_DATA_DIR" "$CADDY_CONFIG_DIR" "$BACKUP_DIR"; do
    if [ -d "$d" ]; then
        pass "目录存在: ${d#$DEPLOY_DIR/}"
    else
        fail "目录缺失: ${d#$DEPLOY_DIR/}（请用 sudo 运行 up.sh；勿手工删除 data）"
    fi
done

for d in "$UPLOADS_DIR" "$MULTIPART_TMP_DIR" "$LOGS_DIR"; do
    if [ -d "$d" ]; then
        uid="$(stat -c '%u' "$d" 2>/dev/null || echo '?')"
        gid="$(stat -c '%g' "$d" 2>/dev/null || echo '?')"
        if [ "$uid" = "$BACKEND_UID" ]; then
            pass "目录属主: ${d#$DEPLOY_DIR/} → ${uid}:${gid}（backend UID ${BACKEND_UID}）"
        else
            fail "目录 ${d#$DEPLOY_DIR/} 属主为 ${uid}:${gid}，期望 ${BACKEND_UID}:${BACKEND_GID}；执行: sudo chown -R ${BACKEND_UID}:${BACKEND_GID} '$UPLOADS_DIR' '$MULTIPART_TMP_DIR' '$LOGS_DIR' && sudo chmod 0750 '$UPLOADS_DIR' '$MULTIPART_TMP_DIR' '$LOGS_DIR'"
        fi
    fi
done
if [ -d "$MYSQL_DATA_DIR" ]; then
    MYSQL_OWNER="$(stat -c '%u:%g' "$MYSQL_DATA_DIR" 2>/dev/null || echo '?')"
    if mysql_data_is_empty; then
        vwarn "deploy/data/mysql 为空（尚未初始化？若已部署成功，请检查是否挂载错目录）"
    else
        log "deploy/data/mysql 属主 ${MYSQL_OWNER}（由 MySQL 镜像 entrypoint 管理；首次空目录时 up.sh 预授权 999:999）"
    fi
fi

UPLOADS_COUNT=""
UPLOADS_BYTES=""
if [ -r "$UPLOADS_DIR" ] && [ -x "$UPLOADS_DIR" ]; then
    UPLOADS_COUNT="$(uploads_file_count)"
    UPLOADS_BYTES="$(uploads_total_bytes)"
    pass "uploads: ${UPLOADS_COUNT} 个文件，${UPLOADS_BYTES} 字节"
else
    fail "当前用户无法读取 uploads（0750/属主 10001）；请用 sudo 运行 verify.sh"
fi

ENV_MODE="$(stat -c '%a' "$ENV_FILE" 2>/dev/null || echo '?')"
if [ "$ENV_MODE" = "600" ] || [ "$ENV_MODE" = "400" ]; then
    pass ".env.production 权限=${ENV_MODE}"
else
    vwarn ".env.production 权限为 ${ENV_MODE}；建议 chmod 600 deploy/.env.production（含数据库/JWT/管理员/SMTP 密钥）"
fi

BACKUP_COUNT="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-backup-*.tar.gz' 2>/dev/null | wc -l | tr -d ' ')"
MIGRATION_COUNT="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-migration-*.tar.gz' 2>/dev/null | wc -l | tr -d ' ')"
if [ "$BACKUP_COUNT" -eq 0 ]; then
    vwarn "尚未发现日常备份（deploy/backups/aaalife-backup-*.tar.gz）：请立刻 sudo ./deploy/backup.sh 并复制到服务器之外！"
else
    LATEST_BACKUP="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aaalife-backup-*.tar.gz' -printf '%T@ %f\n' 2>/dev/null | sort -nr | head -n 1 | cut -d' ' -f2-)"
    pass "日常备份 ${BACKUP_COUNT} 份（最新: ${LATEST_BACKUP}）；迁移包 ${MIGRATION_COUNT} 份"
    if [ -n "$LATEST_BACKUP" ] && [ -n "$(find "$BACKUP_DIR/$LATEST_BACKUP" -maxdepth 0 -mtime +2 -print 2>/dev/null)" ]; then
        vwarn "最新日常备份已超过 2 天（${LATEST_BACKUP}）：请检查 cron/systemd timer 是否在跑"
    fi
    vwarn "本机备份不是异地备份：服务器过期/欠费/磁盘损坏会一起消失；请确认已 scp/rclone 到服务器之外"
fi

if DISK_AVAIL_KB="$(df -Pk "$DEPLOY_DIR" 2>/dev/null | awk 'NR==2 { print $4 }')" && [ -n "$DISK_AVAIL_KB" ]; then
    DISK_USE="$(df -Pk "$DEPLOY_DIR" 2>/dev/null | awk 'NR==2 { print $5 }')"
    if [ "$DISK_AVAIL_KB" -lt 2097152 ]; then
        vwarn "磁盘可用空间不足 2 GiB（当前约 $((DISK_AVAIL_KB / 1024)) MiB，使用率 ${DISK_USE}）；上传/备份可能失败"
    else
        pass "磁盘可用约 $((DISK_AVAIL_KB / 1024 / 1024)) GiB（使用率 ${DISK_USE}）"
    fi
fi

# ===========================================================================
section "4) manifest 比对（--manifest；DB 行数 / uploads / schema）"
# ===========================================================================
if [ -n "$MANIFEST_PATH" ]; then
    if [ "$ROWS_OK" -eq 1 ]; then
        while IFS=$'\t' read -r table actual; do
            [ -n "$table" ] || continue
            var="MANIFEST_ROW_${table^^}"
            expected="${!var:-}"
            if [ -z "$expected" ]; then
                log "SKIP: manifest 未记录表 $table（实际=$actual）"
                continue
            fi
            if [ "$actual" = "$expected" ]; then
                pass "manifest 行数一致: $table=$actual"
            else
                fail "manifest 行数不一致: $table 实际=$actual，期望=$expected"
            fi
        done < "$ROWS_TSV"
    else
        fail "无法读取当前 DB 行数，不能与 manifest 比对"
    fi

    if [ -n "$UPLOADS_COUNT" ]; then
        if [ "$UPLOADS_COUNT" = "${MANIFEST_UPLOADS_COUNT:-}" ] && [ "$UPLOADS_BYTES" = "${MANIFEST_UPLOADS_BYTES:-}" ]; then
            pass "manifest uploads 一致: ${UPLOADS_COUNT} 个文件 / ${UPLOADS_BYTES} 字节"
        else
            fail "manifest uploads 不一致: 实际 ${UPLOADS_COUNT} 个文件 / ${UPLOADS_BYTES} 字节，manifest 期望 ${MANIFEST_UPLOADS_COUNT} 个 / ${MANIFEST_UPLOADS_BYTES} 字节（是否漏还原/多出旧文件？）"
        fi
    fi

    if [ -f "$REPO_ROOT/sql/01_schema.sql" ] && [ -n "$MANIFEST_SCHEMA_SHA256" ]; then
        CUR_SCHEMA_SHA="$(sha256_of "$REPO_ROOT/sql/01_schema.sql")"
        if [ "$CUR_SCHEMA_SHA" = "$MANIFEST_SCHEMA_SHA256" ]; then
            pass "当前 sql/01_schema.sql 哈希与 manifest 一致"
        else
            vwarn "当前 sql/01_schema.sql 哈希与 manifest 不一致（当前代码版本与导出时不同？若用 --skip-source 或升级后恢复属预期；请确认 schema 兼容）"
        fi
    fi

    load_project_info
    if [ "$GIT_IS_REPO" = "1" ] && [ -n "$MANIFEST_GIT_COMMIT" ]; then
        if [ "$GIT_COMMIT" = "$MANIFEST_GIT_COMMIT" ]; then
            pass "当前 git commit 与 manifest 一致: ${GIT_COMMIT}"
        else
            vwarn "当前 git commit=${GIT_COMMIT:-?}，manifest=${MANIFEST_GIT_COMMIT}（使用 --skip-source 时为预期；请确认代码版本）"
        fi
    fi
    if [ "$MANIFEST_INCLUDE_CONFIG" = "1" ]; then
        log "manifest 显示包内含配置（--with-config）：请确认 deploy/.env.production 正是你打算使用的版本"
    fi
else
    log "SKIP: 未指定 --manifest（不比对行数/uploads/schema）"
fi

# ===========================================================================
section "5) 公网 HTTP(S) 校验"
# ===========================================================================
if [ "$LOCAL_ONLY" -eq 1 ]; then
    log "SKIP: --local，跳过公网 HTTP(S) 校验。DNS 指向本机后请运行: sudo ./deploy/verify.sh --wait 180"
    if [ "$ADMIN_CHECK" -eq 1 ]; then
        log "SKIP: --admin-check 需要公网地址，--local 下不执行"
    fi
else
    need_cmd curl "公网校验需要 curl（Ubuntu: apt-get install -y curl）；也可加 --local 跳过。"
    BASE_URL="${BASE_URL_OVERRIDE:-$(site_base_url)}"
    BASE_URL="${BASE_URL%/}"
    log "校验地址: $BASE_URL"
    ROOT_CODE=""
    ROOT_DEADLINE=$(( $(date +%s) + WAIT_SECONDS ))
    while :; do
        ROOT_CODE="$(curl -sS -o "$TMP_WORK/root.html" -D "$TMP_WORK/root.headers" \
            -w '%{http_code}' --max-time 20 "$BASE_URL/" 2>"$TMP_WORK/curl-root.err" || true)"
        if [ "$ROOT_CODE" = "200" ] && grep -q '<div id="app">' "$TMP_WORK/root.html" 2>/dev/null; then
            break
        fi
        NOW="$(date +%s)"
        if [ "$NOW" -ge "$ROOT_DEADLINE" ]; then
            break
        fi
        log "公网尚未就绪（HTTP ${ROOT_CODE:-?}）；剩余等待 $((ROOT_DEADLINE - NOW))s（DNS 传播 / ACME 证书签发可能需要时间）..."
        sleep 3
    done
    if [ "$ROOT_CODE" = "200" ] && grep -q '<div id="app">' "$TMP_WORK/root.html" 2>/dev/null; then
        pass "GET $BASE_URL/ → 200（SPA index.html）"
    else
        fail "GET $BASE_URL/ 未返回 200 SPA（最后 HTTP ${ROOT_CODE:-?}）。排查：DNS 是否已指向本机？安全组/防火墙 80、443 是否放行？Caddy 证书是否签发（sudo ./deploy/logs.sh web）？"
        [ -s "$TMP_WORK/curl-root.err" ] && sed 's/^/        curl: /' "$TMP_WORK/curl-root.err" >&2
    fi

    if [ -f "$TMP_WORK/root.headers" ]; then
        tr -d '\r' < "$TMP_WORK/root.headers" > "$TMP_WORK/root.headers.norm"
        HEADERS="$TMP_WORK/root.headers.norm"
    else
        : > "$TMP_WORK/root.headers.norm"
        HEADERS="$TMP_WORK/root.headers.norm"
    fi

    if grep -qi '^content-type:[[:space:]]*text/html' "$HEADERS"; then
        pass "首页 Content-Type: text/html"
    else
        fail "首页 Content-Type 不是 text/html（Caddy 未正确提供 SPA？）"
    fi

    MISSING_HEADERS=""
    grep -qi '^x-content-type-options:[[:space:]]*nosniff' "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS X-Content-Type-Options"
    grep -qi '^x-frame-options:[[:space:]]*DENY' "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS X-Frame-Options"
    grep -qi '^referrer-policy:' "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS Referrer-Policy"
    grep -qi '^permissions-policy:' "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS Permissions-Policy"
    grep -qi "^content-security-policy:.*default-src .self." "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS CSP(default-src)"
    grep -qi "^content-security-policy:.*frame-ancestors .none." "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS CSP(frame-ancestors)"
    case "$BASE_URL" in
        https://*) grep -qi '^strict-transport-security:.*max-age=' "$HEADERS" || MISSING_HEADERS="$MISSING_HEADERS HSTS" ;;
    esac
    if [ -z "$MISSING_HEADERS" ]; then
        pass "安全响应头齐全（nosniff / DENY / Referrer-Policy / Permissions-Policy / CSP / HSTS(https)）"
    else
        fail "安全响应头缺失或不符合:${MISSING_HEADERS}（检查 deploy/Caddyfile 是否被正确构建进 web 镜像）"
    fi
    if grep -qi '^server:' "$HEADERS"; then
        vwarn "响应仍带 Server 头（Caddyfile 的 -Server 未生效？）"
    fi

    # --- 公开 API / SPA fallback / uploads 不外露 / 管理员接口鉴权门禁 ---
    API_CODE="$(curl -sS -o "$TMP_WORK/upload-rules.json" -w '%{http_code}' --max-time 15 \
        "$BASE_URL/api/meta/upload-rules" 2>"$TMP_WORK/curl-api.err" || true)"
    if [ "$API_CODE" = "200" ]; then
        if python3 - "$TMP_WORK/upload-rules.json" "${IMAGE_MAX_BYTES:-52428800}" "${VIDEO_MAX_BYTES:-2147483648}" "${MAX_BATCH_COUNT:-20}" <<'PY'
import json
import sys

try:
    with open(sys.argv[1], "r", encoding="utf-8") as fh:
        doc = json.load(fh)
except Exception as exc:  # noqa: BLE001
    print("响应不是合法 JSON: %s" % exc, file=sys.stderr)
    sys.exit(1)
if doc.get("code") != 0:
    print("code != 0（API 异常）", file=sys.stderr)
    sys.exit(1)
data = doc.get("data") or {}
bad = []
for field, idx in (("imageMaxBytes", 2), ("videoMaxBytes", 3), ("maxBatchCount", 4)):
    got = data.get(field)
    if str(got) != str(sys.argv[idx]):
        bad.append("%s=%r（期望 %s）" % (field, got, sys.argv[idx]))
if bad:
    print("upload-rules 与 .env 不一致: " + "; ".join(bad), file=sys.stderr)
    sys.exit(1)
PY
        then
            pass "GET /api/meta/upload-rules → 200, code=0，image/video/batch 限额与 .env 一致"
        else
            fail "GET /api/meta/upload-rules 返回异常或限额与 .env 不一致（见上）；检查 backend 是否拿到最新环境变量"
        fi
    else
        fail "GET /api/meta/upload-rules → HTTP ${API_CODE:-?}（Caddy /api 反代或 backend 异常；看 sudo ./deploy/logs.sh backend web）"
    fi

    ADMIN_SPA_CODE="$(curl -sS -o "$TMP_WORK/admin.html" -w '%{http_code}' --max-time 15 \
        "$BASE_URL/admin/login" 2>/dev/null || true)"
    if [ "$ADMIN_SPA_CODE" = "200" ] && grep -q '<div id="app">' "$TMP_WORK/admin.html" 2>/dev/null; then
        pass "GET /admin/login → 200（SPA history fallback 正常）"
    else
        fail "GET /admin/login → HTTP ${ADMIN_SPA_CODE:-?}（应 200 且返回 SPA；检查 try_files fallback / 前端构建）"
    fi

    UPLOADS_CODE="$(curl -sS -o "$TMP_WORK/uploads-probe.txt" -w '%{http_code}' --max-time 15 \
        "$BASE_URL/uploads/aaalife-verify-should-404.txt" 2>/dev/null || true)"
    if [ "$UPLOADS_CODE" = "404" ]; then
        pass "GET /uploads/... → 404（上传文件未静态暴露，只能经 /api 鉴权访问）"
    else
        fail "GET /uploads/... → HTTP ${UPLOADS_CODE:-?}（期望 404！检查 Caddyfile /uploads/* 与静态目录）"
    fi

    UNAUTH_CODE="$(curl -sS -o "$TMP_WORK/admin-unauth.json" -w '%{http_code}' --max-time 15 \
        "$BASE_URL/api/admin/me" 2>/dev/null || true)"
    if [ "$UNAUTH_CODE" = "401" ] && python3 - "$TMP_WORK/admin-unauth.json" <<'PY' 2>/dev/null
import json
import sys

doc = json.load(open(sys.argv[1], encoding="utf-8"))
sys.exit(0 if doc.get("code") == 40100 else 1)
PY
    then
        pass "未登录 GET /api/admin/me → 401 + code 40100（管理员接口鉴权门禁生效）"
    else
        fail "未登录 GET /api/admin/me → HTTP ${UNAUTH_CODE:-?}（期望 401 + 40100；检查 Caddy /api 反代与管理员鉴权）"
    fi

    # HTTP→HTTPS 跳转（仅正式 https 域名、标准端口时）
    case "$BASE_URL" in
        https://*)
            if site_is_http_only; then
                log "SITE_ADDRESS 为 http://...（HTTP-only），跳过 HTTP→HTTPS 跳转检查"
            elif [ "$HTTP_PORT" = "80" ] && [ "$HTTPS_PORT" = "443" ]; then
                REDIR_HOST="${SITE_ADDRESS#https://}"
                REDIR_HOST="${REDIR_HOST%%/*}"
                REDIR_HOST="${REDIR_HOST%:443}"
                if [[ "$REDIR_HOST" =~ ^[0-9.]+$ ]] || [[ "$REDIR_HOST" == *:* ]]; then
                    log "站点地址为 IP，跳过 HTTP→HTTPS 跳转检查（正式请用域名）"
                else
                    REDIR="$(curl -sS -o /dev/null -w '%{http_code} %{redirect_url}' --max-time 15 "http://${REDIR_HOST}/" 2>/dev/null || true)"
                    REDIR_CODE="${REDIR%% *}"
                    REDIR_TO="${REDIR#* }"
                    case "$REDIR_CODE" in
                        301|302|307|308)
                            if [[ "$REDIR_TO" == https://* ]]; then
                                pass "HTTP→HTTPS 跳转: ${REDIR_CODE} → ${REDIR_TO}"
                            else
                                fail "http://${REDIR_HOST}/ 返回 ${REDIR_CODE}，但跳转目标不是 https://（${REDIR_TO:-空}）"
                            fi
                            ;;
                        *)
                            fail "http://${REDIR_HOST}/ 未返回 HTTPS 跳转（HTTP ${REDIR_CODE:-?}；检查 80 端口/安全组/Caddy 自动 HTTPS）"
                            ;;
                    esac
                fi
            else
                log "HTTP_PORT/HTTPS_PORT 非标准 80/443，跳过 HTTP→HTTPS 跳转检查"
            fi
            ;;
    esac

    # --- 可选：管理员登录 + /api/admin/me + Cookie 属性（仅一次尝试，不打印密钥/Token）---
    if [ "$ADMIN_CHECK" -eq 1 ]; then
        if [ -z "${ADMIN_USERNAME:-}" ] || [ -z "${ADMIN_PASSWORD:-}" ]; then
            fail "--admin-check 需要 .env.production 中非空的 ADMIN_USERNAME / ADMIN_PASSWORD"
        else
            LOGIN_BODY="$(python3 -c 'import json, os; print(json.dumps({"username": os.environ["ADMIN_USERNAME"], "password": os.environ["ADMIN_PASSWORD"]}))')" \
                || die "无法构造管理员登录请求体"
            LOGIN_CODE="$(printf '%s' "$LOGIN_BODY" | curl -sS -o "$TMP_WORK/admin-login.json" -D "$TMP_WORK/admin-login.headers" \
                -c "$TMP_WORK/admin-cookies.txt" -H 'Content-Type: application/json' --data-binary @- \
                -w '%{http_code}' --max-time 20 "$BASE_URL/api/admin/auth/login" 2>"$TMP_WORK/curl-login.err" || true)"
            unset LOGIN_BODY
            if [ "$LOGIN_CODE" = "200" ]; then
                if python3 - "$TMP_WORK/admin-login.json" <<'PY' 2>"$TMP_WORK/admin-login-check.err"
import json
import sys

doc = json.load(open(sys.argv[1], encoding="utf-8"))
data = doc.get("data") or {}
admin = data.get("admin") or {}
ok = (doc.get("code") == 0 and admin.get("role") == "ADMIN"
      and isinstance(data.get("accessToken"), str) and len(data["accessToken"]) > 20)
sys.exit(0 if ok else 1)
PY
                then
                    pass "管理员登录成功（code=0, role=ADMIN；未打印口令/Token）"
                else
                    fail "管理员登录响应不是预期结构（未打印响应体）"
                fi

                tr -d '\r' < "$TMP_WORK/admin-login.headers" > "$TMP_WORK/admin-login.headers.norm"
                LOGIN_H="$TMP_WORK/admin-login.headers.norm"
                COOKIE_ACCESS="$(grep -i '^set-cookie:[[:space:]]*admin_access_token=' "$LOGIN_H" | head -n 1 || true)"
                COOKIE_REFRESH="$(grep -i '^set-cookie:[[:space:]]*admin_refresh_token=' "$LOGIN_H" | head -n 1 || true)"
                COOKIE_PROBLEMS=""
                if [ -z "$COOKIE_ACCESS" ]; then
                    COOKIE_PROBLEMS="${COOKIE_PROBLEMS} 未设置 admin_access_token;"
                else
                    case "$COOKIE_ACCESS" in *HttpOnly*) ;; *) COOKIE_PROBLEMS="${COOKIE_PROBLEMS} access 缺 HttpOnly;" ;; esac
                    case "$COOKIE_ACCESS" in *SameSite=Lax*) ;; *) COOKIE_PROBLEMS="${COOKIE_PROBLEMS} access 缺 SameSite=Lax;" ;; esac
                    if [ "${COOKIE_SECURE:-}" = "true" ]; then
                        case "$COOKIE_ACCESS" in *Secure*) ;; *) COOKIE_PROBLEMS="${COOKIE_PROBLEMS} access 缺 Secure;" ;; esac
                    fi
                fi
                if [ -z "$COOKIE_REFRESH" ]; then
                    COOKIE_PROBLEMS="${COOKIE_PROBLEMS} 未设置 admin_refresh_token;"
                else
                    case "$COOKIE_REFRESH" in *HttpOnly*) ;; *) COOKIE_PROBLEMS="${COOKIE_PROBLEMS} refresh 缺 HttpOnly;" ;; esac
                    case "$COOKIE_REFRESH" in *Path=/api/admin/auth*) ;; *) COOKIE_PROBLEMS="${COOKIE_PROBLEMS} refresh 缺 Path=/api/admin/auth;" ;; esac
                fi
                if [ -z "$COOKIE_PROBLEMS" ]; then
                    pass "管理员 Cookie 属性正确（admin_access_token: HttpOnly/SameSite=Lax/Secure=${COOKIE_SECURE:-?}; admin_refresh_token: HttpOnly/Path=/api/admin/auth）"
                else
                    fail "管理员 Cookie 属性不符:${COOKIE_PROBLEMS}（检查 COOKIE_SECURE 与后端 AuthCookieService）"
                fi
                if grep -qi '^cache-control:.*no-store' "$LOGIN_H"; then
                    pass "管理员登录响应 Cache-Control: no-store"
                else
                    fail "管理员登录响应缺少 Cache-Control: no-store"
                fi

                ME_CODE="$(curl -sS -o "$TMP_WORK/admin-me.json" -w '%{http_code}' -b "$TMP_WORK/admin-cookies.txt" \
                    --max-time 15 "$BASE_URL/api/admin/me" 2>/dev/null || true)"
                if [ "$ME_CODE" = "200" ] && python3 - "$TMP_WORK/admin-me.json" <<'PY' 2>/dev/null
import json
import sys

doc = json.load(open(sys.argv[1], encoding="utf-8"))
data = doc.get("data") or {}
sys.exit(0 if doc.get("code") == 0 and data.get("role") == "ADMIN" else 1)
PY
                then
                    pass "管理员 Cookie 会话 GET /api/admin/me → 200, role=ADMIN"
                else
                    fail "管理员 Cookie 会话 GET /api/admin/me → HTTP ${ME_CODE:-?}（期望 200；检查 Cookie Path/COOKIE_SECURE/Caddy 透传）"
                fi
                rm -f -- "$TMP_WORK/admin-cookies.txt" "$TMP_WORK/admin-login.json" "$TMP_WORK/admin-me.json"
            elif [ "$LOGIN_CODE" = "401" ]; then
                fail "管理员登录 HTTP 401（40120）：ADMIN_* 与当前库内管理员不一致或口令错误。本次失败已计入登录限流，请勿反复重试；核对 .env.production（管理员来自 DB，修改 env 不会覆盖已有管理员）"
            elif [ "$LOGIN_CODE" = "429" ]; then
                fail "管理员登录 HTTP 429（42920）：触发登录限流/锁定；请等待锁定窗口结束，勿继续尝试"
            else
                fail "管理员登录 HTTP ${LOGIN_CODE:-?}（未打印请求/响应体；检查 8000/反代/后端日志）"
            fi
        fi
    fi
fi

# ===========================================================================
section "校验结果"
# ===========================================================================
log "通过 ${PASS} 项，失败 ${FAIL} 项，警告 ${WARNINGS} 项"
if [ "$FAIL" -gt 0 ]; then
    err "校验失败：请按上方 [FAIL] 逐项修复后重跑 sudo ./deploy/verify.sh"
    [ "$LOCAL_ONLY" -eq 0 ] && hint "若仅公网 HTTP(S)/证书失败：确认 DNS 已指向本机、云安全组放行 80/443；稍等 30–120s 后重跑 sudo ./deploy/verify.sh --wait 180"
    exit 1
fi
ok "全部校验通过（${PASS} 项；警告 ${WARNINGS} 项）"
if [ "$LOCAL_ONLY" -eq 1 ]; then
    hint "本次为 --local（未验证公网）。DNS 指向本机后运行: sudo ./deploy/verify.sh --wait 180"
fi
exit 0

#!/usr/bin/env bash
# ============================================================================
# AAALife 部署工具 · 本机无 Docker 自测（临时目录；不触碰真实数据/服务/Docker）
# 覆盖：envtool 解析/校验、manifest 生成/篡改检测、source-archive 排除规则、
#       安全解包（拒绝 .. / 符号链接）、uploads 统计与解包、保留策略清理等。
# 运行：bash deploy/tools/selftest.sh   （Git Bash / Linux 均可；全部 fixture 写在 deploy/backups/.selftest-*）
# 说明：这是函数级自测，不等价于 Docker Compose/MySQL 实机验证。
# ============================================================================
set -Eeuo pipefail
SELF_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
DEPLOY_DIR="$(cd -- "$SELF_DIR/.." && pwd -P)"
REPO_ROOT="$(cd -- "$DEPLOY_DIR/.." && pwd -P)"
# shellcheck source=../lib/common.sh
source "$DEPLOY_DIR/lib/common.sh"

ENVTOOL="$DEPLOY_DIR/tools/envtool.py"
MANIFEST_TOOL="$DEPLOY_DIR/tools/manifest.py"
ENV_EXAMPLE="$DEPLOY_DIR/.env.production.example"

PASS=0
FAIL=0
FAILS=()
pass() { PASS=$((PASS + 1)); printf '  [ OK ] %s\n' "$*"; }
fail() { FAIL=$((FAIL + 1)); FAILS+=("$*"); printf '  [FAIL] %s\n' "$*" >&2; }
assert_eq() {
    if [ "$1" = "$2" ]; then pass "$3"; else fail "$3（实际=[$1]，期望=[$2]）"; fi
}
assert_contains() {
    case "$1" in *"$2"*) pass "$3" ;; *) fail "$3（输出缺少: $2）" ;; esac
}
expect_fail() {
    local desc="$1"; shift
    if "$@" >"$BASE/last.out" 2>"$BASE/last.err"; then
        fail "$desc（预期失败，但返回 0）"
    else
        pass "$desc"
    fi
}
expect_ok() {
    local desc="$1"; shift
    if "$@" >"$BASE/last.out" 2>"$BASE/last.err"; then
        pass "$desc"
    else
        fail "$desc（退出码非 0；见下方输出）"
        sed 's/^/        /' "$BASE/last.err" >&2 || true
    fi
}

mkdir -p "$DEPLOY_DIR/backups"
BASE="$DEPLOY_DIR/backups/.selftest-$(date -u +%Y%m%dT%H%M%SZ)-$$"
mkdir -p "$BASE"
chmod 700 "$BASE"
cleanup() { rm -rf -- "${BASE:-}" 2>/dev/null || true; }
trap cleanup EXIT

# 本机 Git Bash 下 Python 命令名通常是 `python`（Linux 云服务器是 `python3`）。
# 仅为自测创建临时 python3 shim；不改系统 PATH / 不安装任何东西。
export PYTHONIOENCODING=utf-8
export PYTHONUTF8=1
if ! command -v python3 >/dev/null 2>&1; then
    if command -v python >/dev/null 2>&1; then
        mkdir -p "$BASE/bin"
        printf '#!/usr/bin/env bash\nexec python "$@"\n' > "$BASE/bin/python3"
        chmod +x "$BASE/bin/python3"
        export PATH="$BASE/bin:$PATH"
        echo "（本机无 python3，已临时使用 python 作为 python3 shim）"
    else
        echo "缺少 python3/python，无法运行 selftest。" >&2
        exit 1
    fi
fi

echo "== A. envtool：解析 / 校验 / shell 安全导出 / base-url =="
python3 - "$ENV_EXAMPLE" "$BASE" <<'PY'
import os
import re
import sys

src, outdir = sys.argv[1], sys.argv[2]
text = open(src, "r", encoding="utf-8").read()
repl = {
    "SITE_ADDRESS": "aaalife.test",
    "ACME_EMAIL": "ops@aaalife.test",
    "CORS_ALLOWED_ORIGINS": "https://aaalife.test",
    "MYSQL_ROOT_PASSWORD": "'rootpass_0123456789abcdef'",
    "MYSQL_PASSWORD": "'apppass_0123456789abcdef'",
    "JWT_SECRET": "'0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef'",
    "ADMIN_PASSWORD": "'adminpass_0123456789abcdef'",
    "ADMIN_EMAIL": "admin@aaalife.test",
    "MAIL_USERNAME": "sender@aaalife.test",
    "MAIL_PASSWORD": "'smtp_auth_0123456789'",
    "MAIL_FROM": "sender@aaalife.test",
}
lines = []
for ln in text.splitlines():
    m = re.match(r"^([A-Z][A-Z0-9_]*)=", ln)
    if m and m.group(1) in repl:
        lines.append(m.group(1) + "=" + repl[m.group(1)])
    else:
        lines.append(ln)
valid = "\n".join(lines) + "\n"
open(os.path.join(outdir, "env.valid"), "w", encoding="utf-8").write(valid)


def mutate(name, pairs, drop=()):
    t = valid
    for key, value in pairs.items():
        t = re.sub(r"(?m)^" + key + r"=.*$", key + "=" + value.replace("\\", "\\\\"), t)
    for key in drop:
        t = re.sub(r"(?m)^" + key + r"=.*\n?", "", t)
    open(os.path.join(outdir, name), "w", encoding="utf-8").write(t)


mutate("env.http", {"SITE_ADDRESS": "http://1.2.3.4", "COOKIE_SECURE": "false",
                    "CORS_ALLOWED_ORIGINS": "http://1.2.3.4"})
mutate("env.http_badcookie", {"SITE_ADDRESS": "http://1.2.3.4", "COOKIE_SECURE": "true",
                              "CORS_ALLOWED_ORIGINS": "http://1.2.3.4"})
mutate("env.https_badcookie", {"COOKIE_SECURE": "false"})
mutate("env.shortjwt", {"JWT_SECRET": "'short'"})
mutate("env.rootuser", {"MYSQL_USER": "root"})
mutate("env.dollar", {"ADMIN_PASSWORD": "abc$def12345678"})
mutate("env.missing_smtp", {}, drop=("MAIL_PASSWORD",))
mutate("env.special", {"ADMIN_PASSWORD": "'P@ss $w0rd #1234567890'"})
mutate("env.bad_admin", {"ADMIN_PASSWORD": "'short'"})
PY

expect_ok "合法 env（HTTPS 域名）校验通过" python3 "$ENVTOOL" validate "$BASE/env.valid"
expect_fail "模板 .env.production.example 被拒绝（占位符）" python3 "$ENVTOOL" validate "$ENV_EXAMPLE"
expect_fail "HTTPS 站点 COOKIE_SECURE=false 被拒绝" python3 "$ENVTOOL" validate "$BASE/env.https_badcookie"
expect_fail "HTTP 临时站点 COOKIE_SECURE=true 被拒绝" python3 "$ENVTOOL" validate "$BASE/env.http_badcookie"
expect_fail "JWT_SECRET 过短被拒绝" python3 "$ENVTOOL" validate "$BASE/env.shortjwt"
expect_fail "MYSQL_USER=root 被拒绝" python3 "$ENVTOOL" validate "$BASE/env.rootuser"
expect_fail "未加单引号的 \$ 被拒绝（避免 compose 插值）" python3 "$ENVTOOL" validate "$BASE/env.dollar"
expect_fail "SMTP_ENABLED=true 但缺 MAIL_PASSWORD 被拒绝" python3 "$ENVTOOL" validate "$BASE/env.missing_smtp"
expect_fail "ADMIN_PASSWORD 过短被拒绝" python3 "$ENVTOOL" validate "$BASE/env.bad_admin"
expect_ok "HTTP 临时验证 env（http://IP + COOKIE_SECURE=false）通过" python3 "$ENVTOOL" validate "$BASE/env.http"

out="$(python3 "$ENVTOOL" validate "$ENV_EXAMPLE" 2>&1 || true)"
assert_contains "$out" "占位符" "模板校验错误信息明确提到占位符"
out="$(python3 "$ENVTOOL" validate "$BASE/env.dollar" 2>&1 || true)"
assert_contains "$out" "单引号" "未加引号 \$ 的错误提示提到单引号"

# shell-export 用 shlex 安全转义：含 $ / 空格 / # 的密码经 eval 后原样为单值
eval "$(python3 "$ENVTOOL" shell-export "$BASE/env.special" ADMIN_PASSWORD)"
assert_eq "${ADMIN_PASSWORD:-}" 'P@ss $w0rd #1234567890' "shell-export + eval：特殊字符密码原样还原（不被拆词/展开）"
( ENV_FILE="$BASE/env.special"; load_env; printf '%s' "$ADMIN_PASSWORD" > "$BASE/loadenv.out" )
assert_eq "$(cat "$BASE/loadenv.out")" 'P@ss $w0rd #1234567890' "common.sh load_env 安全载入特殊字符值"

assert_eq "$(python3 "$ENVTOOL" base-url "$BASE/env.valid")" "https://aaalife.test" "base-url：裸域名 → https://"
assert_eq "$(python3 "$ENVTOOL" base-url "$BASE/env.http")" "http://1.2.3.4" "base-url：http://IP 原样"
printf 'SITE_ADDRESS=:80\n' > "$BASE/env.colon80"
assert_eq "$(python3 "$ENVTOOL" base-url "$BASE/env.colon80")" "http://127.0.0.1" "base-url：:80 → http://127.0.0.1"
python3 "$ENVTOOL" listening-ports 80 443 >/dev/null 2>&1 && pass "listening-ports 在非 Linux 上安全返回（不阻断）" || fail "listening-ports 异常退出"

echo
echo "== B. project-info（真实仓库，只读）=="
INFO="$(python3 "$MANIFEST_TOOL" project-info --repo "$REPO_ROOT" 2>"$BASE/pi.err")" || { fail "project-info 失败"; sed 's/^/        /' "$BASE/pi.err" >&2; INFO=""; }
assert_contains "$INFO" "APP_VERSION=" "project-info 输出 APP_VERSION"
assert_contains "$INFO" "GIT_DIRTY=" "project-info 输出 GIT_DIRTY"

echo
echo "== C. source-archive：干净 git-archive / 脏工作区 worktree / 排除敏感文件 =="
FAKE="$BASE/fakerepo"
mkdir -p "$FAKE/deploy/data/uploads" "$FAKE/deploy/backups" "$FAKE/frontend/node_modules" \
    "$FAKE/backend/target" "$FAKE/docs" "$FAKE/sql" "$FAKE/deploy/.mvn"
printf 'app-v1\n' > "$FAKE/app.txt"
printf 'example\n' > "$FAKE/.env.example"
printf 'example\n' > "$FAKE/deploy/.env.production.example"
printf 'REAL_SECRET=should-not-be-archived\n' > "$FAKE/.env"
printf 'DB_PASSWORD=should-not-be-archived\n' > "$FAKE/deploy/.env.production"
printf 'upload-bytes\n' > "$FAKE/deploy/data/uploads/secret.jpg"
printf 'archive\n' > "$FAKE/deploy/backups/aaalife-backup-20000101T000000Z.tar.gz"
printf 'node\n' > "$FAKE/frontend/node_modules/x.js"
printf 'jar\n' > "$FAKE/backend/target/x.jar"
printf 'registry=http://windows-host\n' > "$FAKE/frontend/.npmrc"
printf 'maven local repo setting\n' > "$FAKE/deploy/.mvn/maven.config"
printf 'doc\n' > "$FAKE/docs/a.md"
printf 'schema\n' > "$FAKE/sql/01_schema.sql"
printf 'name: fake\n' > "$FAKE/deploy/docker-compose.yml"
printf '<project/>\n' > "$FAKE/backend/pom.xml"
cat > "$FAKE/.gitignore" <<'EOF'
.env
.env.*
!.env.example
!deploy/.env.production.example
deploy/data/
deploy/backups/
frontend/node_modules/
backend/target/
frontend/.npmrc
EOF
git -C "$FAKE" init -q
git -C "$FAKE" config user.email selftest@aaalife.test
git -C "$FAKE" config user.name aaalife-selftest
git -C "$FAKE" add -A
git -C "$FAKE" commit -q -m "selftest baseline"

# 工作区脏：修改 tracked + 新增未跟踪（未忽略）文件 → worktree 模式应都包含
printf 'app-v2-uncommitted\n' > "$FAKE/app.txt"
printf 'untracked but source\n' > "$FAKE/new-file.txt"
expect_ok "source-archive worktree 模式成功" python3 "$MANIFEST_TOOL" source-archive --repo "$FAKE" --out "$BASE/src-worktree.tar.gz" --mode worktree
tar -tzf "$BASE/src-worktree.tar.gz" > "$BASE/src-worktree.list"
for f in app.txt new-file.txt .env.example deploy/.env.production.example deploy/docker-compose.yml docs/a.md sql/01_schema.sql; do
    if grep -Fxq "$f" "$BASE/src-worktree.list"; then pass "worktree 源码包含 $f"; else fail "worktree 源码缺少 $f"; fi
done
for f in .env deploy/.env.production deploy/data/uploads/secret.jpg deploy/backups/aaalife-backup-20000101T000000Z.tar.gz frontend/node_modules/x.js backend/target/x.jar frontend/.npmrc deploy/.mvn/maven.config; do
    if grep -Fxq "$f" "$BASE/src-worktree.list"; then fail "worktree 源码不应包含 $f"; else pass "worktree 源码排除 $f"; fi
done

# 提交后干净工作区 → git archive HEAD
git -C "$FAKE" add -A
git -C "$FAKE" commit -q -m "selftest clean"
expect_ok "source-archive git-archive 模式成功" python3 "$MANIFEST_TOOL" source-archive --repo "$FAKE" --out "$BASE/src-git.tar.gz" --mode git-archive
tar -tzf "$BASE/src-git.tar.gz" > "$BASE/src-git.list"
grep -Fxq "app.txt" "$BASE/src-git.list" && pass "git-archive 源码包含 tracked app.txt" || fail "git-archive 源码缺少 app.txt"
grep -Fxq "new-file.txt" "$BASE/src-git.list" && pass "git-archive 源码包含 tracked new-file.txt" || fail "git-archive 源码缺少 new-file.txt"
grep -Fxq ".env" "$BASE/src-git.list" && fail "git-archive 不应包含 .env" || pass "git-archive 排除 .env"
grep -Fxq "deploy/.env.production" "$BASE/src-git.list" && fail "git-archive 不应包含 deploy/.env.production" || pass "git-archive 排除 deploy/.env.production"

echo
echo "== D. manifest build / verify / summary / 篡改与缺文件检测 =="
WORK="$BASE/work"
mkdir -p "$WORK/config" "$BASE/up1/1/avatars" "$BASE/up1/1/media" "$BASE/up1/2/avatars"
printf 'PNGDATA...\n' > "$BASE/up1/1/avatars/a.png"
printf 'JPGDATA-123\n' > "$BASE/up1/1/media/b.jpg"
printf 'WEBP\n' > "$BASE/up1/2/avatars/c.webp"
tar -C "$BASE/up1" -czf "$WORK/uploads.tar.gz" .
UP_STATS="$(python3 "$MANIFEST_TOOL" tar-stats --archive "$WORK/uploads.tar.gz")"
UP_COUNT="${UP_STATS%%$'\t'*}"
UP_BYTES="${UP_STATS#*$'\t'}"
assert_eq "$UP_COUNT" "3" "tar-stats：uploads 文件数=3"
EXPECT_BYTES=$(( $(file_size_bytes "$BASE/up1/1/avatars/a.png") + $(file_size_bytes "$BASE/up1/1/media/b.jpg") + $(file_size_bytes "$BASE/up1/2/avatars/c.webp") ))
assert_eq "$UP_BYTES" "$EXPECT_BYTES" "tar-stats：uploads 字节数精确"
printf -- '-- fake mysqldump\nCREATE TABLE t (id int);\n' | gzip -c > "$WORK/backup.sql.gz"
cp "$BASE/env.valid" "$WORK/config/.env.production"
cp "$DEPLOY_DIR/Caddyfile" "$WORK/config/Caddyfile"
cp "$DEPLOY_DIR/RESTORE.txt" "$WORK/RESTORE.txt"
printf 'user\t3\nuser_refresh_token\t4\nemail_verification_code\t5\nmedia\t6\nfriend_apply\t7\nfriend_relation\t8\n' > "$BASE/rowcounts.tsv"

expect_ok "manifest build（backup，--with-config 内容）" python3 "$MANIFEST_TOOL" build \
    --kind backup --workdir "$WORK" --app-version 1.0.0 --git-commit deadbeef --git-branch main \
    --git-dirty false --source-mode none --rowcounts "$BASE/rowcounts.tsv" \
    --uploads-count "$UP_COUNT" --uploads-bytes "$UP_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" --consistency quiesced
python3 - "$WORK/manifest.json" "$UP_COUNT" "$UP_BYTES" <<'PY' && pass "manifest 字段完整（UTC 时间/DB 行数/uploads/checksums/config/source=null）" || fail "manifest 字段校验失败"
import json
import sys

m = json.load(open(sys.argv[1], encoding="utf-8"))
assert m["format"] == "aaalife-backup" and m["formatVersion"] == 1 and m["kind"] == "backup"
assert m["createdAt"].endswith("Z") and m["createdAtLocal"]
assert m["dbName"] == "media_share" and m["database"]["name"] == "media_share"
assert m["database"]["rowCounts"]["user"] == 3 and m["database"]["rowCounts"]["friend_relation"] == 8
assert m["uploads"]["fileCount"] == int(sys.argv[2]) and m["uploads"]["totalBytes"] == int(sys.argv[3])
assert m["includeConfig"] is True and "config/.env.production" in m["checksums"]
assert m["source"] is None and m["sourceMode"] == "none" and m["gitDirty"] is False
assert "backup.sql.gz" in m["checksums"] and "uploads.tar.gz" in m["checksums"] and "RESTORE.txt" in m["checksums"]
assert len(m["database"]["schemaSha256"]) == 64
PY
expect_ok "manifest verify 通过" python3 "$MANIFEST_TOOL" verify --workdir "$WORK"

cp -R "$WORK" "$BASE/work-tamper"
printf 'X' >> "$BASE/work-tamper/uploads.tar.gz"
expect_fail "篡改 uploads.tar.gz 后 verify 失败" python3 "$MANIFEST_TOOL" verify --workdir "$BASE/work-tamper"
assert_contains "$(cat "$BASE/last.err")" "sha256 不匹配" "篡改检测输出 sha256 不匹配"
cp -R "$WORK" "$BASE/work-extra"
printf 'unexpected\n' > "$BASE/work-extra/extra.txt"
expect_fail "多出未登记文件时 verify 失败" python3 "$MANIFEST_TOOL" verify --workdir "$BASE/work-extra"
cp -R "$WORK" "$BASE/work-missing"
rm -f "$BASE/work-missing/RESTORE.txt"
expect_fail "缺少 manifest 登记文件时 verify 失败" python3 "$MANIFEST_TOOL" verify --workdir "$BASE/work-missing"

MIG="$BASE/mig"
cp -R "$WORK" "$MIG"
cp "$BASE/src-worktree.tar.gz" "$MIG/source.tar.gz"
expect_ok "manifest build（migration，含 source.tar.gz）" python3 "$MANIFEST_TOOL" build \
    --kind migration --workdir "$MIG" --app-version 1.0.0 --git-commit deadbeef --git-branch main \
    --git-dirty true --source-mode worktree --rowcounts "$BASE/rowcounts.tsv" \
    --uploads-count "$UP_COUNT" --uploads-bytes "$UP_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" --consistency quiesced
expect_ok "migration manifest verify 通过" python3 "$MANIFEST_TOOL" verify --workdir "$MIG" --expect-kind migration
SUM="$(python3 "$MANIFEST_TOOL" summary --workdir "$MIG" --shell)" || fail "summary 失败"
eval "$SUM"
assert_eq "${MANIFEST_KIND:-}" "migration" "summary MANIFEST_KIND=migration"
assert_eq "${MANIFEST_ROW_USER:-}" "3" "summary MANIFEST_ROW_USER=3"
assert_eq "${MANIFEST_UPLOADS_COUNT:-}" "$UP_COUNT" "summary MANIFEST_UPLOADS_COUNT 与 tar 统计一致"
assert_eq "${MANIFEST_SOURCE_INCLUDED:-}" "1" "summary 标记含源码"
MIGBAD="$BASE/mig-bad"
cp -R "$WORK" "$MIGBAD"
expect_fail "migration 缺 source.tar.gz 时 build 被拒绝" python3 "$MANIFEST_TOOL" build \
    --kind migration --workdir "$MIGBAD" --app-version 1.0.0 --git-commit deadbeef --git-branch main \
    --git-dirty true --source-mode worktree --rowcounts "$BASE/rowcounts.tsv" \
    --uploads-count "$UP_COUNT" --uploads-bytes "$UP_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" --consistency quiesced
UNEXP="$BASE/work-unexpected"
cp -R "$WORK" "$UNEXP"
printf 'user\t1\n' > "$UNEXP/rowcounts.tsv"
expect_fail "manifest build 拒绝 workdir 未预期文件（防止 checksums 与归档内容不一致）" python3 "$MANIFEST_TOOL" build \
    --kind backup --workdir "$UNEXP" --app-version 1.0.0 --git-commit deadbeef --git-branch main \
    --git-dirty false --source-mode none --rowcounts "$BASE/rowcounts.tsv" \
    --uploads-count "$UP_COUNT" --uploads-bytes "$UP_BYTES" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" --consistency quiesced

echo
echo "== E. 外层归档 / 安全解包 / uploads 还原 / 恶意 tar 拒绝 =="
( cd "$BASE" && tar -czf "pkg.tar.gz" -C "$WORK" -- manifest.json backup.sql.gz uploads.tar.gz RESTORE.txt config )
EXPECTED_SHA="$(sha256_of "$BASE/pkg.tar.gz")"
SIDECAR_SHA="$(write_sidecar "$BASE/pkg.tar.gz")"
assert_eq "$SIDECAR_SHA" "$EXPECTED_SHA" "write_sidecar 输出与归档 sha256 一致"
expect_ok "verify_archive_sidecar 通过" bash -c 'source "$1"; verify_archive_sidecar "$2"' _ "$DEPLOY_DIR/lib/common.sh" "$BASE/pkg.tar.gz"
expect_ok "外层归档安全解包" python3 "$MANIFEST_TOOL" extract --archive "$BASE/pkg.tar.gz" --dest "$BASE/unpacked" --kind outer
expect_ok "解包后 manifest verify 通过" python3 "$MANIFEST_TOOL" verify --workdir "$BASE/unpacked"
[ -f "$BASE/unpacked/config/.env.production" ] && pass "解包含 config/.env.production" || fail "解包缺 config/.env.production"
MODE_ENV="$(stat -c '%a' "$BASE/unpacked/config/.env.production" 2>/dev/null || echo '?')"
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*)
        pass "Windows/Git Bash 对 Python os.chmod(600) 的 POSIX 权限回显受限（Linux 上为 600；import 也会再次 chmod 600）"
        ;;
    *)
        assert_eq "$MODE_ENV" "600" "解包后的 .env.production 权限=600"
        ;;
esac

python3 - "$BASE/evil-outer.tar.gz" <<'PY'
import io
import tarfile

with tarfile.open(__import__("sys").argv[1], "w:gz") as tf:
    ti = tarfile.TarInfo("../evil-escape.txt")
    data = b"pwned"
    ti.size = len(data)
    tf.addfile(ti, io.BytesIO(data))
PY
expect_fail "含 ../ 路径穿越的外层归档被拒绝" python3 "$MANIFEST_TOOL" extract --archive "$BASE/evil-outer.tar.gz" --dest "$BASE/evil-unpack" --kind outer
[ ! -e "$BASE/evil-escape.txt" ] && pass "路径穿越未写出文件" || fail "路径穿越写出了文件！"

python3 - "$BASE/evil-symlink.tar.gz" <<'PY'
import io
import tarfile
import sys

with tarfile.open(sys.argv[1], "w:gz") as tf:
    ti = tarfile.TarInfo("link-out")
    ti.type = tarfile.SYMTYPE
    ti.linkname = "/etc/passwd"
    tf.addfile(ti)
PY
expect_fail "含符号链接的归档被拒绝" python3 "$MANIFEST_TOOL" extract --archive "$BASE/evil-symlink.tar.gz" --dest "$BASE/evil-unpack2" --kind outer

expect_ok "uploads.tar.gz 解包" python3 "$MANIFEST_TOOL" extract --archive "$WORK/uploads.tar.gz" --dest "$BASE/uploads-extracted" --kind uploads
EXT_COUNT="$(find "$BASE/uploads-extracted" -type f | wc -l | tr -d ' ')"
EXT_BYTES="$(find "$BASE/uploads-extracted" -type f -printf '%s\n' | awk '{ s += $1 } END { printf "%d\n", s + 0 }')"
assert_eq "$EXT_COUNT" "$UP_COUNT" "解包 uploads 文件数与 tar 统计一致"
assert_eq "$EXT_BYTES" "$UP_BYTES" "解包 uploads 字节数与 tar 统计一致"
if cmp -s "$BASE/up1/1/media/b.jpg" "$BASE/uploads-extracted/1/media/b.jpg"; then pass "解包 uploads 内容逐字节一致"; else fail "解包 uploads 内容不一致"; fi

python3 - "$BASE/evil-uploads.tar.gz" <<'PY'
import io
import tarfile
import sys

with tarfile.open(sys.argv[1], "w:gz") as tf:
    ti = tarfile.TarInfo("../oops.txt")
    data = b"x"
    ti.size = 1
    tf.addfile(ti, io.BytesIO(data))
PY
expect_fail "uploads 归档中的 ../ 路径穿越被拒绝" python3 "$MANIFEST_TOOL" extract --archive "$BASE/evil-uploads.tar.gz" --dest "$BASE/evil-uploads" --kind uploads

expect_ok "source.tar.gz 安全解包" python3 "$MANIFEST_TOOL" extract --archive "$BASE/src-worktree.tar.gz" --dest "$BASE/src-extracted" --kind source
if cmp -s "$FAKE/app.txt" "$BASE/src-extracted/app.txt"; then pass "源码解包内容一致（含未提交工作区内容）"; else fail "源码解包内容不一致"; fi
[ ! -e "$BASE/src-extracted/.env" ] && [ ! -e "$BASE/src-extracted/deploy/.env.production" ] && pass "源码解包不含 .env / deploy/.env.production" || fail "源码解包意外含 .env"

echo
echo "== F. 保留策略 prune_backups（只清 aaalife-backup-*.tar.gz，不动迁移包/其他文件）=="
PRUNE="$BASE/prune"
mkdir -p "$PRUNE"
python3 - "$PRUNE" <<'PY'
import os
import sys
import time

d = sys.argv[1]
now = time.time()
for name, age in [
    ("aaalife-backup-20260101T000000Z.tar.gz", 40),
    ("aaalife-backup-20260110T000000Z.tar.gz", 20),
    ("aaalife-backup-20260120T000000Z.tar.gz", 10),
    ("aaalife-backup-20260201T000000Z.tar.gz", 2),
    ("aaalife-backup-20260203T000000Z.tar.gz", 0),
    ("aaalife-migration-20260101T000000Z.tar.gz", 40),
    ("keep.txt", 40),
]:
    p = os.path.join(d, name)
    with open(p, "wb") as fh:
        fh.write(b"x")
    os.utime(p, (now - age * 86400, now - age * 86400))
with open(os.path.join(d, "aaalife-backup-20260101T000000Z.tar.gz.sha256"), "w") as fh:
    fh.write("deadbeef  x\n")
PY
BACKUP_DIR="$PRUNE"
prune_backups 2 30 "" >/dev/null 2>"$BASE/prune.log" || fail "prune_backups 执行失败"
[ -f "$PRUNE/aaalife-backup-20260101T000000Z.tar.gz" ] && fail "超 30 天备份未删除" || pass "超 30 天备份已删除"
[ -f "$PRUNE/aaalife-backup-20260101T000000Z.tar.gz.sha256" ] && fail "旧备份 .sha256 未同步删除" || pass "旧备份 .sha256 同步删除"
[ -f "$PRUNE/aaalife-backup-20260110T000000Z.tar.gz" ] && fail "超出保留份数(2)的旧备份未删除" || pass "超出保留份数的旧备份已删除"
[ -f "$PRUNE/aaalife-backup-20260120T000000Z.tar.gz" ] && fail "超出保留份数(2)的旧备份未删除(2)" || pass "超出保留份数的旧备份已删除(2)"
[ -f "$PRUNE/aaalife-backup-20260201T000000Z.tar.gz" ] && pass "保留最近 2 份之一 (20260201)" || fail "误删最近备份 20260201"
[ -f "$PRUNE/aaalife-backup-20260203T000000Z.tar.gz" ] && pass "保留最新备份 (20260203)" || fail "误删最新备份 20260203"
[ -f "$PRUNE/aaalife-migration-20260101T000000Z.tar.gz" ] && pass "迁移包不受日常保留策略影响" || fail "误删迁移包！"
[ -f "$PRUNE/keep.txt" ] && pass "其他文件不受清理影响" || fail "误删无关文件"
BACKUP_DIR="$DEPLOY_DIR/backups"

echo
echo "== G. 行数比对 compare_row_counts_file =="
printf 'user\t3\nmedia\t6\n' > "$BASE/actual.tsv"
( MANIFEST_ROW_USER=3; MANIFEST_ROW_MEDIA=6; compare_row_counts_file "$BASE/actual.tsv" >/dev/null 2>&1 ) && pass "行数一致时返回 0" || fail "行数一致时返回非 0"
if ( MANIFEST_ROW_USER=3; MANIFEST_ROW_MEDIA=7; compare_row_counts_file "$BASE/actual.tsv" >/dev/null 2>&1 ); then
    fail "行数不一致时应返回非 0"
else
    pass "行数不一致时返回非 0"
fi

echo
echo "== H. import --source-only 集成（临时假部署目录：runner 自保护 + 安全解包 + 源码还原）=="
IREPO="$BASE/import-fake-repo"
IWORK="$BASE/import-work"
ISRC="$BASE/import-src"
IUP="$BASE/import-up"
mkdir -p "$IREPO/sql" "$IWORK" "$ISRC/sql" "$IUP/1"
mkdir -p "$IREPO/deploy" "$ISRC/deploy"
# 注意：selftest 的 BASE 在 deploy/backups 下；不能直接 `cp -R deploy`（会递归复制自身）。
tar -C "$DEPLOY_DIR" --exclude='./backups' --exclude='./data' --exclude='./tools/__pycache__' -cf - . \
    | tar -C "$IREPO/deploy" -xf -
cp "$REPO_ROOT/sql/01_schema.sql" "$IREPO/sql/01_schema.sql"
printf 'SENTINEL_ENV=keep-me\n' > "$IREPO/deploy/.env.production"
printf 'old-only\n' > "$IREPO/OLD_ONLY.txt"
tar -C "$DEPLOY_DIR" --exclude='./backups' --exclude='./data' --exclude='./tools/__pycache__' -cf - . \
    | tar -C "$ISRC/deploy" -xf -
cp "$REPO_ROOT/sql/01_schema.sql" "$ISRC/sql/01_schema.sql"
printf '\n<!-- NEW FROM SELFTEST SOURCE -->\n' >> "$ISRC/deploy/README.md"
printf 'new marker\n' > "$ISRC/MARKER.txt"
tar -C "$ISRC" -czf "$IWORK/source.tar.gz" .
printf 'JPGDATA' > "$IUP/1/a.jpg"
tar -C "$IUP" -czf "$IWORK/uploads.tar.gz" .
ISTATS="$(python3 "$MANIFEST_TOOL" tar-stats --archive "$IWORK/uploads.tar.gz")"
printf -- '-- fake dump\n' | gzip -c > "$IWORK/backup.sql.gz"
cp "$DEPLOY_DIR/RESTORE.txt" "$IWORK/RESTORE.txt"
printf 'user\t1\nuser_refresh_token\t0\nemail_verification_code\t0\nmedia\t1\nfriend_apply\t0\nfriend_relation\t0\n' > "$BASE/irows.tsv"
if python3 "$MANIFEST_TOOL" build --kind migration --workdir "$IWORK" \
    --app-version 1.0.0 --git-commit deadbeef --git-branch test --git-dirty true --source-mode worktree \
    --rowcounts "$BASE/irows.tsv" --uploads-count "${ISTATS%%$'\t'*}" --uploads-bytes "${ISTATS#*$'\t'}" \
    --schema-file "$REPO_ROOT/sql/01_schema.sql" --consistency quiesced >/dev/null 2>"$BASE/i-build.err"; then
    pass "import 集成：构造迁移包（含完整 deploy/ 源码，含会覆盖运行中脚本的 import-migration.sh）"
else
    fail "import 集成：构造迁移包失败"; sed 's/^/        /' "$BASE/i-build.err" >&2 || true
fi
tar -czf "$BASE/i-archive.tar.gz" -C "$IWORK" -- manifest.json backup.sql.gz uploads.tar.gz source.tar.gz RESTORE.txt
( cd "$BASE" && sha256sum i-archive.tar.gz > i-archive.tar.gz.sha256 )
BEFORE_RUNNERS="$(ls -d "${TMPDIR:-/tmp}"/aaalife-import-runner.* 2>/dev/null | sort || true)"
if bash "$IREPO/deploy/import-migration.sh" --archive "$BASE/i-archive.tar.gz" --source-only > "$BASE/i-import.out" 2>&1; then
    pass "import-migration.sh --source-only 成功（非 root、无 Docker；经临时 runner 重执行）"
else
    fail "import-migration.sh --source-only 失败"
    tail -n 20 "$BASE/i-import.out" | sed 's/^/        /' >&2 || true
fi
if grep -q 'NEW FROM SELFTEST SOURCE' "$IREPO/deploy/README.md" 2>/dev/null; then
    pass "源码还原覆盖了部署目录中的 README.md（运行中的 import 脚本未损坏）"
else
    fail "源码还原未覆盖 README.md"
fi
[ -f "$IREPO/MARKER.txt" ] && pass "源码还原新增 MARKER.txt" || fail "源码还原缺少 MARKER.txt"
if grep -q 'SENTINEL_ENV=keep-me' "$IREPO/deploy/.env.production" 2>/dev/null; then
    pass "--source-only 保留 deploy/.env.production（未被源码包覆盖/删除）"
else
    fail "--source-only 破坏了 deploy/.env.production"
fi
[ -f "$IREPO/OLD_ONLY.txt" ] && pass "包外旧文件保留（源码还原只覆盖/新增，不删除；与文档一致）" || fail "包外旧文件被删除"
[ -f "$IREPO/deploy/tools/manifest.py" ] && pass "还原后 deploy/tools 仍完整（源码包带完整部署层）" || fail "还原后缺少 deploy/tools/manifest.py"
AFTER_RUNNERS="$(ls -d "${TMPDIR:-/tmp}"/aaalife-import-runner.* 2>/dev/null | sort || true)"
if [ "$BEFORE_RUNNERS" = "$AFTER_RUNNERS" ]; then
    pass "import runner 临时目录已清理（无新增残留）"
else
    fail "import runner 临时目录有残留（before/after 不一致）"
fi

echo
echo "============================================================"
echo "selftest 结果：通过 ${PASS} 项，失败 ${FAIL} 项"
if [ "$FAIL" -gt 0 ]; then
    echo "失败清单："
    for f in "${FAILS[@]}"; do echo "  - $f"; done
    echo "注意：以上为函数级自测，不等价于 Docker Compose / MySQL / Caddy 实机运行验证。"
    exit 1
fi
echo "全部通过（函数级自测）。注意：未启动 Docker/Compose/Caddy，未连接任何真实数据库；"
echo "首次在 Linux 云服务器部署仍需按 docs/14 做真实构建/启动/HTTPS/恢复验证。"
echo "============================================================"

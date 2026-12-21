#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AAALife 部署脚本 · 环境文件工具（仅 Python 标准库，Python 3.8+）

用法（由 deploy/lib/common.sh 与各 *.sh 调用）：
  envtool.py validate ENV_FILE              校验 deploy/.env.production（占位符/密钥/端口/HTTPS/CORS/SMTP/上传限额…）
  envtool.py shell-export ENV_FILE [KEY...] 输出可直接 eval 的 export 语句（shlex 安全转义）
  envtool.py get ENV_FILE KEY [DEFAULT]     取单个值
  envtool.py base-url ENV_FILE              按 SITE_ADDRESS 推导 verify.sh 使用的站点根 URL
  envtool.py listening-ports PORT...        读 /proc/net/tcp{,6}，输出当前正在监听的 TCP 端口（Linux）

解析规则与 Docker Compose 的 .env / env_file 语法保持兼容的最小子集：
  * 每行 KEY=VALUE（不支持多行值）；# 开头为注释；未加引号/双引号的值去掉“空白+#”行内注释；
  * 单引号内为字面值（不解释 $、\）；双引号支持 \\n \\r \\t \\\\ \\" 转义；
  * 未加引号/双引号的值若包含 $，Docker Compose 会做变量插值，validate 会报错并提示用单引号；
  * 同名的后出现覆盖先出现（并给出警告）。

退出码：validate 有 error 时 1；其余异常 1；正常 0。
本工具不打印任何密钥值（错误信息只报 KEY 名或非敏感说明）。
"""

import errno
import os
import re
import shlex
import sys

# 与 docs/14、deploy/.env.production.example、docker-compose.yml、application.yml 保持一致。
KNOWN_KEYS = [
    "COMPOSE_PROJECT_NAME",
    "SITE_ADDRESS", "ACME_EMAIL", "HTTP_PORT", "HTTPS_PORT",
    "CORS_ALLOWED_ORIGINS", "COOKIE_SECURE",
    "MYSQL_ROOT_PASSWORD", "MYSQL_USER", "MYSQL_PASSWORD",
    "JWT_SECRET", "JWT_ACCESS_TTL_SECONDS", "JWT_REFRESH_TTL_SECONDS",
    "ADMIN_USERNAME", "ADMIN_PASSWORD", "ADMIN_NICKNAME", "ADMIN_EMAIL",
    "ADMIN_LOGIN_MAX_ATTEMPTS", "ADMIN_LOGIN_WINDOW_SECONDS", "ADMIN_LOGIN_LOCK_SECONDS",
    "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS",
    "SMTP_ENABLED", "MAIL_HOST", "MAIL_PORT", "MAIL_USERNAME", "MAIL_PASSWORD",
    "MAIL_FROM", "MAIL_SSL",
    "EMAIL_CODE_TTL_SECONDS", "EMAIL_CODE_COOLDOWN_SECONDS", "EMAIL_CODE_MAX_ATTEMPTS",
    "IMAGE_MAX_BYTES", "VIDEO_MAX_BYTES", "UPLOAD_HARD_MAX_BYTES",
    "UPLOAD_HARD_MAX_REQUEST_BYTES", "MAX_BATCH_COUNT",
    "BACKUP_KEEP_COUNT", "BACKUP_KEEP_DAYS", "BACKUP_REMOTE",
    "VERIFY_BASE_URL",
]

REQUIRED_KEYS = [
    "SITE_ADDRESS", "ACME_EMAIL", "COOKIE_SECURE", "CORS_ALLOWED_ORIGINS",
    "MYSQL_ROOT_PASSWORD", "MYSQL_USER", "MYSQL_PASSWORD",
    "JWT_SECRET", "ADMIN_USERNAME", "ADMIN_PASSWORD", "SMTP_ENABLED",
]

SECRET_KEYS = {
    "MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD", "JWT_SECRET",
    "ADMIN_PASSWORD", "MAIL_PASSWORD", "BACKUP_REMOTE",
}

KEY_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
PLACEHOLDER_RE = re.compile(r"CHANGE_ME|请替换|your-domain|placeholder", re.IGNORECASE)
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


class EnvError(Exception):
    pass


# ---------------------------------------------------------------------------
# 解析
# ---------------------------------------------------------------------------
def _parse_quoted(raw, quote, key):
    """raw 以 quote 开头；返回 (value, rest_after_quote) 或抛 EnvError。仅支持单行。"""
    out = []
    i = 1
    n = len(raw)
    if quote == "'":
        while i < n:
            ch = raw[i]
            if ch == "\\" and i + 1 < n and raw[i + 1] == "'":
                out.append("'")
                i += 2
                continue
            if ch == "'":
                return "".join(out), raw[i + 1:]
            out.append(ch)
            i += 1
        raise EnvError("单引号未闭合（值必须保持单行；如需换行请改用 openssl rand -hex 生成）")
    # double quote
    while i < n:
        ch = raw[i]
        if ch == "\\" and i + 1 < n:
            nxt = raw[i + 1]
            mapping = {"n": "\n", "r": "\r", "t": "\t", "\\": "\\", '"': '"', "$": "$"}
            out.append(mapping.get(nxt, nxt))
            i += 2
            continue
        if ch == '"':
            return "".join(out), raw[i + 1:]
        out.append(ch)
        i += 1
    raise EnvError("双引号未闭合（值必须保持单行）")


def parse_env_file(path):
    """返回 (values: dict, styles: dict, warnings: list)。语法错误抛 EnvError。"""
    try:
        with open(path, "r", encoding="utf-8-sig") as fh:
            lines = fh.readlines()
    except FileNotFoundError:
        raise EnvError("环境文件不存在: %s" % path)
    except OSError as exc:
        raise EnvError("无法读取环境文件 %s: %s" % (path, exc))

    values = {}
    styles = {}
    warnings = []
    for lineno, line in enumerate(lines, 1):
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        raw_line = line.rstrip("\r\n")
        if "=" not in raw_line:
            raise EnvError("第 %d 行缺少 '='：应为 KEY=VALUE" % lineno)
        key, raw = raw_line.split("=", 1)
        key = key.strip()
        if key.startswith("export "):  # 容错；Docker Compose 也接受
            key = key[len("export "):].strip()
        if not KEY_RE.match(key):
            raise EnvError("第 %d 行变量名不合法: %r" % (lineno, key[:40]))
        raw = raw.strip()
        if raw == "":
            value, style = "", "plain"
        elif raw[0] in ("'", '"'):
            try:
                value, rest = _parse_quoted(raw, raw[0], key)
            except EnvError as exc:
                raise EnvError("第 %d 行 %s: %s" % (lineno, key, exc))
            rest = rest.strip()
            if rest and not rest.startswith("#"):
                raise EnvError("第 %d 行 %s: 引号结束后有多余字符（值请用单引号包住，行尾只能跟注释）"
                               % (lineno, key))
            style = "single" if raw[0] == "'" else "double"
        else:
            # 未加引号：行内注释仅在 “空白 + #” 时开始（与 Compose 一致）
            m = re.search(r"\s#", raw)
            if m:
                raw = raw[:m.start()].rstrip()
            value, style = raw, "plain"
        if key in values:
            warnings.append("第 %d 行重复定义 %s（后者生效）" % (lineno, key))
        values[key] = value
        styles[key] = style
    return values, styles, warnings


def _get(values, key, default=""):
    return values.get(key, default)


# ---------------------------------------------------------------------------
# 校验辅助
# ---------------------------------------------------------------------------
def _is_int(v):
    return bool(re.fullmatch(r"[+-]?\d+", v or ""))


def _is_bool(v):
    return (v or "").strip().lower() in ("true", "false")


def parse_datasize(text):
    """解析 Spring DataSize 风格的二进制大小（2GB / 2064MB / 512KB / 1024B）；失败返回 None。"""
    m = re.fullmatch(r"\s*(\d+)\s*(B|KB|MB|GB|TB)\s*", text or "", re.IGNORECASE)
    if not m:
        return None
    units = {"B": 1, "KB": 1024, "MB": 1024 ** 2, "GB": 1024 ** 3, "TB": 1024 ** 4}
    return int(m.group(1)) * units[m.group(2).upper()]


def parse_site_address(site):
    """返回 (scheme, host, explicit_port, http_only)。scheme ∈ {'http','https'}。非法抛 EnvError。"""
    s = (site or "").strip()
    if not s:
        raise EnvError("SITE_ADDRESS 为空")
    if s == ":80":
        return "http", "", 80, True
    if s.startswith(":") and s[1:].isdigit():
        # 非 :80 的 :port 在容器内无法映射（compose 固定 80→HTTP_PORT）
        raise EnvError("SITE_ADDRESS 不能写 :%s（容器内固定监听 80；请写 http://公网IP 并将宿主端口用 HTTP_PORT 映射）"
                       % s[1:])
    scheme = None
    m = re.match(r"^(https?)://(.*)$", s, re.IGNORECASE)
    if m:
        scheme = m.group(1).lower()
        rest = m.group(2)
    else:
        rest = s
    if "/" in rest or "?" in rest or "#" in rest or " " in rest:
        raise EnvError("SITE_ADDRESS 只能是域名/IP（可带 http:// 或 https:// 前缀），不能包含路径/空格/查询串")
    if "@" in rest or "*" in rest:
        raise EnvError("SITE_ADDRESS 不支持 user@host 或通配符 *（通配符证书需 DNS-01，本配置未启用）")
    host = rest
    port = None
    if rest.startswith("["):  # IPv6 [::1]:443
        m6 = re.match(r"^\[([0-9A-Fa-f:.]+)\](?::(\d+))?$", rest)
        if not m6:
            raise EnvError("SITE_ADDRESS 的 IPv6 格式不合法")
        host = m6.group(1)
        port = int(m6.group(2)) if m6.group(2) else None
    elif rest.count(":") == 1:
        host, p = rest.rsplit(":", 1)
        if not p.isdigit():
            raise EnvError("SITE_ADDRESS 端口不合法")
        port = int(p)
    elif ":" in rest:
        host = rest  # 裸 IPv6
    if not host:
        raise EnvError("SITE_ADDRESS 缺少域名/IP")
    if scheme is None:
        scheme = "http" if port == 80 else "https"
    if port is not None:
        expected = 80 if scheme == "http" else 443
        if port != expected:
            raise EnvError(
                "SITE_ADDRESS 不能带非标准端口 :%d。容器内 Caddy 固定监听 80/443；"
                "宿主端口请通过 HTTP_PORT/HTTPS_PORT 映射，并让 SITE_ADDRESS 只写域名/IP。" % port)
    http_only = scheme == "http"
    return scheme, host, port, http_only


def expected_origin(host, scheme, http_port, https_port):
    if scheme == "http":
        port = http_port
        if port and port != 80:
            return "http://%s:%d" % (_bracket_host(host), port)
        return "http://%s" % _bracket_host(host)
    port = https_port
    if port and port != 443:
        return "https://%s:%d" % (_bracket_host(host), port)
    return "https://%s" % _bracket_host(host)


def _bracket_host(host):
    return "[%s]" % host if ":" in host and not host.startswith("[") else host


def validate(path):
    errors = []
    warnings = []

    def err(msg):
        errors.append(msg)

    def warn(msg):
        warnings.append(msg)

    try:
        values, styles, parse_warnings = parse_env_file(path)
    except EnvError as exc:
        return ["环境文件解析失败: %s" % exc], []

    warnings.extend(parse_warnings)

    # 权限：只告警，不阻断（部署脚本可能在 root 下使用组可读文件）
    try:
        mode = os.stat(path).st_mode & 0o777
        if mode & 0o077:
            warn("环境文件权限为 %o，建议执行 chmod 600 %s（含数据库/JWT/管理员/SMTP 密钥）"
                 % (mode, os.path.basename(path)))
    except OSError:
        pass

    # 未知键（多半是拼写错误；只告警）
    for key in sorted(values):
        if key not in KNOWN_KEYS:
            warn("未知配置项 %s（不会被部署脚本/compose 使用；请检查拼写）" % key)

    # 必需的键
    for key in REQUIRED_KEYS:
        if not values.get(key, "").strip():
            err("缺少必填项 %s（请从 deploy/.env.production.example 复制并填写）" % key)

    # 占位符（只报 KEY 名，不打印值）
    for key, val in values.items():
        if PLACEHOLDER_RE.search(val or ""):
            err("%s 仍是模板占位符，请替换为真实值" % key)

    # $ 未用单引号：compose 会对 unquoted/double-quoted 值做变量插值
    for key, val in values.items():
        if "$" in (val or "") and styles.get(key) != "single":
            err("%s 的值包含 '$' 且未用单引号；Docker Compose 会把它当变量插值。"
                "请用单引号包住（如 KEY='a$b'），或改用 openssl rand -hex 生成" % key)

    # 所有布尔/整数字段如出现则校验
    bool_keys = ["COOKIE_SECURE", "SMTP_ENABLED", "MAIL_SSL"]
    for key in bool_keys:
        if key in values and not _is_bool(values[key]):
            err("%s 必须是 true 或 false（当前值不是布尔）" % key)
    int_keys = [
        "HTTP_PORT", "HTTPS_PORT", "JWT_ACCESS_TTL_SECONDS", "JWT_REFRESH_TTL_SECONDS",
        "ADMIN_LOGIN_MAX_ATTEMPTS", "ADMIN_LOGIN_WINDOW_SECONDS", "ADMIN_LOGIN_LOCK_SECONDS",
        "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS",
        "MAIL_PORT", "EMAIL_CODE_TTL_SECONDS", "EMAIL_CODE_COOLDOWN_SECONDS",
        "EMAIL_CODE_MAX_ATTEMPTS", "IMAGE_MAX_BYTES", "VIDEO_MAX_BYTES",
        "MAX_BATCH_COUNT", "BACKUP_KEEP_COUNT", "BACKUP_KEEP_DAYS",
    ]
    for key in int_keys:
        if key in values and not _is_int(values[key]):
            err("%s 必须是整数" % key)

    # 项目名
    project = values.get("COMPOSE_PROJECT_NAME", "aaalife")
    if project and not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", project):
        err("COMPOSE_PROJECT_NAME 只能包含小写字母/数字/下划线/连字符，且以字母或数字开头")

    # 端口
    http_port = 80
    https_port = 443
    if _is_int(values.get("HTTP_PORT", "")):
        http_port = int(values["HTTP_PORT"])
        if not (1 <= http_port <= 65535):
            err("HTTP_PORT 必须在 1–65535")
    if _is_int(values.get("HTTPS_PORT", "")):
        https_port = int(values["HTTPS_PORT"])
        if not (1 <= https_port <= 65535):
            err("HTTPS_PORT 必须在 1–65535")
    if http_port == https_port:
        err("HTTP_PORT 与 HTTPS_PORT 不能相同")

    # 站点 / HTTPS / Cookie / CORS
    site_scheme = None
    site_host = ""
    http_only = None
    site = values.get("SITE_ADDRESS", "").strip()
    if site and "CHANGE_ME" not in site.upper():
        try:
            site_scheme, site_host, _site_port, http_only = parse_site_address(site)
        except EnvError as exc:
            err("SITE_ADDRESS 不合法: %s" % exc)
    cookie_secure = values.get("COOKIE_SECURE", "").strip().lower()
    if http_only is True:
        if cookie_secure == "true":
            err("SITE_ADDRESS 是 http://（仅 HTTP 临时验证），COOKIE_SECURE 必须为 false，"
                "否则浏览器不会回传登录 Cookie（正式上线请改 https 域名 + true）")
        if https_port != 443:
            warn("仅 HTTP 验证时 HTTPS_PORT 不生效；正式上线请使用 443")
    elif http_only is False:
        if cookie_secure == "false":
            err("正式 HTTPS 站点必须设置 COOKIE_SECURE=true（否则登录 Cookie 可被明文传输/降级）")
        if https_port != 443:
            warn("HTTPS_PORT=%d 非 443：Caddy 自动 80→443 跳转不会带宿主自定义端口，"
                 "正式域名请使用 443；非标端口只适合临时验证" % https_port)
        if http_port != 80:
            warn("HTTP_PORT=%d 非 80：Let's Encrypt HTTP-01 校验与 80→443 跳转会失败；"
                 "域名自动 HTTPS 需要 80 端口，正式请用 80" % http_port)

    acme_email = values.get("ACME_EMAIL", "").strip()
    if acme_email and "CHANGE_ME" not in acme_email.upper() and not EMAIL_RE.match(acme_email):
        err("ACME_EMAIL 不是合法邮箱")
    if "CHANGE_ME" in acme_email.upper():
        pass  # 已由占位符检查报错

    cors = values.get("CORS_ALLOWED_ORIGINS", "").strip()
    if cors:
        entries = [x.strip() for x in cors.split(",") if x.strip()]
        if not entries:
            err("CORS_ALLOWED_ORIGINS 为空（同源部署也建议填 https://你的域名）")
        for origin in entries:
            if origin == "*" or "*" in origin:
                err("CORS_ALLOWED_ORIGINS 不允许 '*'（会配合 credentials 放开任意站点）")
            elif not re.fullmatch(r"https?://[^/\s]+", origin):
                err("CORS_ALLOWED_ORIGINS 条目格式应为 https://host[:port]（不能有路径/结尾斜杠）: %s" % origin)
        if site_scheme and site_host and "CHANGE_ME" not in site.upper():
            want = expected_origin(site_host, site_scheme, http_port, https_port)
            if want not in entries:
                warn("CORS_ALLOWED_ORIGINS 未包含本站期望 Origin %s（同源部署通常无影响；"
                     "若前端只经本站访问可忽略，建议保持一致）" % want)

    # 数据库
    root_pw = values.get("MYSQL_ROOT_PASSWORD", "")
    app_pw = values.get("MYSQL_PASSWORD", "")
    db_user = values.get("MYSQL_USER", "media_app")
    if root_pw and len(root_pw) < 12:
        err("MYSQL_ROOT_PASSWORD 太短（建议 ≥ 16 位随机值：openssl rand -hex 24）")
    if app_pw and len(app_pw) < 12:
        err("MYSQL_PASSWORD 太短（建议 ≥ 16 位随机值：openssl rand -hex 24）")
    if root_pw and app_pw and root_pw == app_pw:
        err("MYSQL_ROOT_PASSWORD 与 MYSQL_PASSWORD 不能相同")
    if db_user and not re.fullmatch(r"[A-Za-z0-9_]{1,32}", db_user):
        err("MYSQL_USER 只能包含字母/数字/下划线，长度 1–32")
    if db_user.lower() in ("root", "mysql", "mysql.sys", "mysql.session", "mysql.infoschema"):
        err("MYSQL_USER 不能用 MySQL 保留账号名（root 等）")

    # JWT
    jwt = values.get("JWT_SECRET", "")
    if jwt:
        b = len(jwt.encode("utf-8"))
        if b < 32:
            err("JWT_SECRET 至少需要 32 字节（当前 %d 字节；建议 openssl rand -hex 48）" % b)
        elif b < 48:
            warn("JWT_SECRET 仅 %d 字节，建议使用 openssl rand -hex 48（96 字节）" % b)
        if len(set(jwt)) < 8:
            err("JWT_SECRET 随机性过低（不同字符过少），请用 openssl rand -hex 48 重新生成")
    for key in ("JWT_ACCESS_TTL_SECONDS", "JWT_REFRESH_TTL_SECONDS"):
        if _is_int(values.get(key, "")) and int(values[key]) <= 0:
            err("%s 必须为正整数" % key)

    # 管理员
    admin_user = values.get("ADMIN_USERNAME", "")
    admin_pw = values.get("ADMIN_PASSWORD", "")
    if admin_user and not re.fullmatch(r"[A-Za-z0-9_]{3,20}", admin_user):
        err("ADMIN_USERNAME 需为 3–20 位字母/数字/下划线（与后端 AdminInitializer 规则一致）")
    if admin_pw and not (8 <= len(admin_pw) <= 32):
        err("ADMIN_PASSWORD 长度需为 8–32 位（后端 AdminInitializer 规则；建议 openssl rand -hex 16 = 32 位）")
    admin_nick = values.get("ADMIN_NICKNAME", "超级管理员")
    if len(admin_nick) > 30:
        err("ADMIN_NICKNAME 不能超过 30 个字符")
    admin_email = values.get("ADMIN_EMAIL", "").strip()
    if admin_email and "CHANGE_ME" not in admin_email.upper() and not EMAIL_RE.match(admin_email):
        err("ADMIN_EMAIL 不是合法邮箱（可为空）")
    for key in ("ADMIN_LOGIN_MAX_ATTEMPTS", "ADMIN_LOGIN_WINDOW_SECONDS", "ADMIN_LOGIN_LOCK_SECONDS",
                "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS"):
        if _is_int(values.get(key, "")) and int(values[key]) <= 0:
            err("%s 必须为正整数" % key)
    if _is_int(values.get("ADMIN_LOGIN_MAX_ATTEMPTS", "")) and int(values["ADMIN_LOGIN_MAX_ATTEMPTS"]) > 100:
        warn("ADMIN_LOGIN_MAX_ATTEMPTS 过大，会削弱管理员登录防暴力破解")
    if _is_int(values.get("ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS", "")) \
            and int(values["ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS"]) < 5:
        warn("ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS 过小（默认 20）：可能被攻击者用少量失败就锁死管理员账号")

    # SMTP
    smtp = values.get("SMTP_ENABLED", "").strip().lower()
    if smtp == "false":
        warn("SMTP_ENABLED=false：验证码只会写入后端日志，真实用户收不到注册/重置邮件；仅限临时验证")
    if smtp == "true":
        for key in ("MAIL_HOST", "MAIL_USERNAME", "MAIL_PASSWORD", "MAIL_FROM"):
            if not values.get(key, "").strip():
                err("SMTP_ENABLED=true 时必须设置 %s" % key)
        if _is_int(values.get("MAIL_PORT", "")):
            if not (1 <= int(values["MAIL_PORT"]) <= 65535):
                err("MAIL_PORT 必须在 1–65535")
        if values.get("MAIL_FROM", "").strip() and "CHANGE_ME" not in values["MAIL_FROM"].upper() \
                and not EMAIL_RE.match(values["MAIL_FROM"].strip()):
            warn("MAIL_FROM 看起来不是邮箱地址（部分 SMTP 服务要求与 MAIL_USERNAME 一致）")
        if values.get("MAIL_SSL", "true").strip().lower() == "false":
            warn("MAIL_SSL=false：后端当前只配置 465 SSL，未配置 STARTTLS；587 端口需改 application.yml 并另测")
        for key in ("EMAIL_CODE_TTL_SECONDS", "EMAIL_CODE_COOLDOWN_SECONDS", "EMAIL_CODE_MAX_ATTEMPTS"):
            if _is_int(values.get(key, "")) and int(values[key]) <= 0:
                err("%s 必须为正整数" % key)

    # 上传与限制
    image_max = int(values.get("IMAGE_MAX_BYTES", "0")) if _is_int(values.get("IMAGE_MAX_BYTES", "")) else 0
    video_max = int(values.get("VIDEO_MAX_BYTES", "0")) if _is_int(values.get("VIDEO_MAX_BYTES", "")) else 0
    if _is_int(values.get("IMAGE_MAX_BYTES", "")) and image_max <= 0:
        err("IMAGE_MAX_BYTES 必须为正整数（字节）")
    if _is_int(values.get("VIDEO_MAX_BYTES", "")) and not (video_max == -1 or video_max > 0):
        err("VIDEO_MAX_BYTES 必须为正整数（字节）或 -1（业务层不限）")
    hard_file = parse_datasize(values.get("UPLOAD_HARD_MAX_BYTES", "2GB"))
    hard_req = parse_datasize(values.get("UPLOAD_HARD_MAX_REQUEST_BYTES", "2064MB"))
    if hard_file is None:
        err("UPLOAD_HARD_MAX_BYTES 格式不合法（示例：2GB / 512MB；Spring DataSize 二进制单位）")
    if hard_req is None:
        err("UPLOAD_HARD_MAX_REQUEST_BYTES 格式不合法（示例：2064MB）")
    if hard_file is not None and hard_req is not None and hard_req < hard_file:
        err("UPLOAD_HARD_MAX_REQUEST_BYTES 必须 ≥ UPLOAD_HARD_MAX_BYTES（还需给 multipart 头尾留余量）")
    if hard_file is not None and video_max == -1:
        warn("VIDEO_MAX_BYTES=-1（业务层不限）但容器硬上限仍为 %s；要允许更大视频须同步调大 "
             "UPLOAD_HARD_MAX_BYTES 与 UPLOAD_HARD_MAX_REQUEST_BYTES" % values.get("UPLOAD_HARD_MAX_BYTES", "2GB"))
    if hard_file is not None and video_max > 0 and hard_file < video_max:
        err("UPLOAD_HARD_MAX_BYTES（%s）小于 VIDEO_MAX_BYTES（%d 字节），视频会被容器层提前拒绝（41300）"
            % (values.get("UPLOAD_HARD_MAX_BYTES", "2GB"), video_max))
    if hard_file is not None and hard_file > 8 * 1024 ** 3:
        warn("UPLOAD_HARD_MAX_BYTES > 8GiB：请确认磁盘/内存与 Caddy 超时能承受")
    if _is_int(values.get("MAX_BATCH_COUNT", "")) and not (1 <= int(values["MAX_BATCH_COUNT"]) <= 100):
        warn("MAX_BATCH_COUNT 超出常见范围 1–100，请确认前端可接受")

    # 备份保留
    for key in ("BACKUP_KEEP_COUNT", "BACKUP_KEEP_DAYS"):
        if _is_int(values.get(key, "")) and int(values[key]) < 0:
            err("%s 不能为负（0 表示关闭该维度清理）" % key)
    if _is_int(values.get("BACKUP_KEEP_COUNT", "")) and 0 < int(values["BACKUP_KEEP_COUNT"]) < 7:
        warn("BACKUP_KEEP_COUNT=%s 少于建议的 7 份；服务器过期时本机备份会一起消失，请确保异地副本"
             % values["BACKUP_KEEP_COUNT"])

    return errors, warnings


# ---------------------------------------------------------------------------
# 子命令
# ---------------------------------------------------------------------------
def cmd_validate(args):
    if len(args) != 1:
        print("用法: envtool.py validate ENV_FILE", file=sys.stderr)
        return 2
    errors, warnings = validate(args[0])
    for w in warnings:
        print("WARN  " + w, file=sys.stderr)
    for e in errors:
        print("ERROR " + e, file=sys.stderr)
    if errors:
        print("环境校验失败：%d 个错误，%d 个警告。" % (len(errors), len(warnings)), file=sys.stderr)
        return 1
    print("环境校验通过：0 个错误，%d 个警告。" % len(warnings))
    return 0


def cmd_shell_export(args):
    if not args:
        print("用法: envtool.py shell-export ENV_FILE [KEY...]", file=sys.stderr)
        return 2
    path = args[0]
    keys = args[1:] or KNOWN_KEYS
    try:
        values, _styles, _warnings = parse_env_file(path)
    except EnvError as exc:
        print("ERROR " + str(exc), file=sys.stderr)
        return 1
    for key in keys:
        if key in values:
            print("export %s=%s" % (key, shlex.quote(values[key])))
    return 0


def cmd_get(args):
    if len(args) < 2:
        print("用法: envtool.py get ENV_FILE KEY [DEFAULT]", file=sys.stderr)
        return 2
    path, key = args[0], args[1]
    default = args[2] if len(args) > 2 else None
    try:
        values, _styles, _warnings = parse_env_file(path)
    except EnvError as exc:
        print("ERROR " + str(exc), file=sys.stderr)
        return 1
    if key in values:
        sys.stdout.write(values[key])
        return 0
    if default is not None:
        sys.stdout.write(default)
        return 0
    print("ERROR 未找到配置项 %s" % key, file=sys.stderr)
    return 1


def cmd_base_url(args):
    if len(args) != 1:
        print("用法: envtool.py base-url ENV_FILE", file=sys.stderr)
        return 2
    try:
        values, _styles, _warnings = parse_env_file(args[0])
    except EnvError as exc:
        print("ERROR " + str(exc), file=sys.stderr)
        return 1
    site = values.get("SITE_ADDRESS", "").strip()
    try:
        scheme, host, port, _http_only = parse_site_address(site)
    except EnvError as exc:
        print("ERROR SITE_ADDRESS: %s" % exc, file=sys.stderr)
        return 1
    if site == ":80":
        scheme, host, port = "http", "127.0.0.1", 80
    out = "%s://%s" % (scheme, _bracket_host(host))
    # 宿主端口可能通过 HTTP_PORT/HTTPS_PORT 映射到非标准端口（同机演练/临时验证）；
    # base-url 用于本机 curl/浏览器校验，因此带上宿主映射端口（标准 80/443 不显示）。
    http_port = values.get("HTTP_PORT", "80")
    https_port = values.get("HTTPS_PORT", "443")
    if scheme == "http":
        hp = int(http_port) if str(http_port).isdigit() else 80
        if hp != 80:
            out += ":%d" % hp
    else:
        sp = int(https_port) if str(https_port).isdigit() else 443
        if sp != 443:
            out += ":%d" % sp
    print(out)
    return 0


def _listening_tcp_ports():
    """解析 /proc/net/tcp{,6}，返回 {port: set('tcp4','tcp6')}；仅 Linux 可用。"""
    found = {}
    for name in ("tcp", "tcp6"):
        path = "/proc/net/" + name
        try:
            with open(path, "r", encoding="ascii", errors="ignore") as fh:
                lines = fh.readlines()[1:]
        except OSError:
            continue
        for line in lines:
            parts = line.split()
            if len(parts) < 4 or parts[3] != "0A":  # 0A = LISTEN
                continue
            local = parts[1]
            if ":" not in local:
                continue
            try:
                port = int(local.rsplit(":", 1)[1], 16)
            except ValueError:
                continue
            found.setdefault(port, set()).add("tcp4" if name == "tcp" else "tcp6")
    return found


def cmd_listening_ports(args):
    if not args:
        print("用法: envtool.py listening-ports PORT...", file=sys.stderr)
        return 2
    table = _listening_tcp_ports()
    if not os.path.isdir("/proc/net"):
        print("WARN 当前系统没有 /proc/net（非 Linux），跳过端口监听检查", file=sys.stderr)
        return 0
    any_busy = False
    for raw in args:
        if not raw.isdigit():
            continue
        port = int(raw)
        if port in table:
            any_busy = True
            print("%d %s" % (port, ",".join(sorted(table[port]))))
    if not any_busy:
        print("NONE")
    return 0


def main(argv):
    if len(argv) < 2 or argv[1] in ("-h", "--help"):
        print(__doc__)
        return 0
    cmd, args = argv[1], argv[2:]
    handlers = {
        "validate": cmd_validate,
        "shell-export": cmd_shell_export,
        "get": cmd_get,
        "base-url": cmd_base_url,
        "listening-ports": cmd_listening_ports,
    }
    if cmd not in handlers:
        print("未知子命令: %s（用 --help 查看）" % cmd, file=sys.stderr)
        return 2
    try:
        return handlers[cmd](args)
    except EnvError as exc:
        print("ERROR " + str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))

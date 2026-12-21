#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AAALife 部署层静态校验器（仅 Python 标准库；可在没有 Docker 的开发机/CI 运行）

为什么需要它：
  本项目的开发机没有 Docker/PyYAML。本脚本内置一个「YAML 块式子集解析器」来解析
  deploy/docker-compose.yml（本项目 compose 只使用块式 mapping/sequence/引号标量，
  不使用 flow 集合、锚点、多行块标量），再做结构、环境变量、挂载路径、Caddyfile、
  Dockerfile、.dockerignore/.gitignore、脚本 bash -n 等一致性校验。

边界（不会声称 Docker 实测）：
  * 这不是完整 YAML 1.1/1.2 解析器；只保证能严格解析本仓库的 compose 写法。
  * 它不能替代真实 Docker Compose 的 `docker compose config --quiet`：
    首次在 Linux 云服务器部署时，up.sh 会调用官方 compose 校验；本脚本是开发机侧兜底。

用法：
  python3 deploy/tools/validate_deploy.py [--bash PATH] [--quiet]
退出码：0 全部通过；1 有 FAIL。
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DEPLOY_DIR = os.path.dirname(HERE)
REPO_ROOT = os.path.dirname(DEPLOY_DIR)
COMPOSE = os.path.join(DEPLOY_DIR, "docker-compose.yml")
ENV_EXAMPLE = os.path.join(DEPLOY_DIR, ".env.production.example")
CADDYFILE = os.path.join(DEPLOY_DIR, "Caddyfile")
DOCKERIGNORE = os.path.join(REPO_ROOT, ".dockerignore")
GITIGNORE = os.path.join(REPO_ROOT, ".gitignore")
APP_YML = os.path.join(REPO_ROOT, "backend", "src", "main", "resources", "application.yml")
SCHEMA = os.path.join(REPO_ROOT, "sql", "01_schema.sql")

sys.path.insert(0, HERE)
import envtool  # noqa: E402


# ===========================================================================
# 最小 YAML 块式子集解析器（严格：未知写法直接报错，不猜测）
# ===========================================================================
class YamlError(Exception):
    pass


def _strip_comment(line):
    in_s = in_d = False
    i = 0
    while i < len(line):
        ch = line[i]
        if ch == "'" and not in_d:
            in_s = not in_s
        elif ch == '"' and not in_s:
            if i == 0 or line[i - 1] != "\\":
                in_d = not in_d
        elif ch == "#" and not in_s and not in_d:
            if i == 0 or line[i - 1] in " \t":
                return line[:i].rstrip()
        i += 1
    return line.rstrip()


def _parse_scalar(text, lineno, allow_flow=False):
    t = text.strip()
    if t == "":
        return None
    if t.startswith(("&", "*", "!")):
        raise YamlError("第 %d 行：不支持锚点/别名/标签: %r" % (lineno, t[:60]))
    if t[0] in "[{":
        if not allow_flow:
            raise YamlError("第 %d 行：本校验器不支持 flow 集合 %r（请改用块式写法）" % (lineno, t[:60]))
        # 仅允许简单流式列表字符串（不用于 compose；保留给将来）
        if t.startswith("[") and t.endswith("]"):
            inner = t[1:-1].strip()
            if inner == "":
                return []
            return [_parse_scalar(x, lineno, allow_flow=False) for x in inner.split(",")]
        raise YamlError("第 %d 行：不支持的 flow 集合 %r" % (lineno, t[:60]))
    if t[0] == '"':
        if len(t) < 2 or not t.endswith('"'):
            raise YamlError("第 %d 行：双引号未闭合（不支持多行标量）" % lineno)
        try:
            return json.loads(t)
        except Exception:
            return t[1:-1]
    if t[0] == "'":
        if len(t) < 2 or not t.endswith("'"):
            raise YamlError("第 %d 行：单引号未闭合（不支持多行标量）" % lineno)
        return t[1:-1].replace("''", "'")
    if t in ("|", ">", "|-", ">-", "|+", ">+"):
        raise YamlError("第 %d 行：不支持多行块标量 %r" % (lineno, t))
    if t in ("null", "Null", "NULL", "~"):
        return None
    if t in ("true", "True", "TRUE"):
        return True
    if t in ("false", "False", "FALSE"):
        return False
    if re.fullmatch(r"[+-]?\d+", t):
        return int(t)
    return t


_KEY_RE = re.compile(r"^([A-Za-z0-9_.-]+):(?:\s+(.*))?$")


def parse_yaml(text):
    raw_lines = text.splitlines()
    lines = []
    for idx, raw in enumerate(raw_lines, 1):
        if "\t" in raw[: len(raw) - len(raw.lstrip(" \t"))]:
            raise YamlError("第 %d 行：缩进不能包含 Tab（YAML 规范）" % idx)
        if raw.strip() == "---" or raw.strip() == "...":
            continue
        content = _strip_comment(raw)
        if content.strip() == "":
            continue
        indent = len(content) - len(content.lstrip(" "))
        lines.append((idx, indent, content[indent:]))

    def parse_block(i, indent):
        if i >= len(lines):
            return None, i
        lineno, ind, content = lines[i]
        if ind != indent:
            raise YamlError("第 %d 行：缩进异常（期望 %d 空格，实际 %d）" % (lineno, indent, ind))
        if content.startswith("- ") or content == "-":
            return parse_seq(i, indent)
        return parse_map(i, indent)

    def parse_map(i, indent):
        out = {}
        while i < len(lines):
            lineno, ind, content = lines[i]
            if ind < indent:
                break
            if ind > indent:
                raise YamlError("第 %d 行：多余的缩进（期望 %d，实际 %d）: %r" % (lineno, indent, ind, content[:60]))
            if content.startswith("- "):
                raise YamlError("第 %d 行：mapping 中不能出现列表项: %r" % (lineno, content[:60]))
            m = _KEY_RE.match(content)
            if not m:
                raise YamlError("第 %d 行：无法解析为 `key: value`: %r" % (lineno, content[:80]))
            key, rest = m.group(1), m.group(2)
            if key in out:
                raise YamlError("第 %d 行：重复 key %r" % (lineno, key))
            if rest is None or rest.strip() == "":
                # 嵌套块必须比当前 key 更深；否则视为 null
                if i + 1 < len(lines) and lines[i + 1][1] > indent:
                    val, i = parse_block(i + 1, lines[i + 1][1])
                else:
                    val, i = None, i + 1
            else:
                val = _parse_scalar(rest, lineno)
                if i + 1 < len(lines) and lines[i + 1][1] > indent:
                    raise YamlError("第 %d 行：标量值后出现多余缩进（不支持多行值）: %r" % (lineno, content[:60]))
                i += 1
            out[key] = val
        return out, i

    def parse_seq(i, indent):
        out = []
        while i < len(lines):
            lineno, ind, content = lines[i]
            if ind < indent:
                break
            if ind > indent:
                raise YamlError("第 %d 行：列表项缩进异常（期望 %d，实际 %d）" % (lineno, indent, ind))
            if not (content.startswith("- ") or content == "-"):
                raise YamlError("第 %d 行：列表中期望 '- ' 开头: %r" % (lineno, content[:60]))
            item = content[1:].strip()
            if item == "":
                if i + 1 < len(lines) and lines[i + 1][1] > indent:
                    val, i = parse_block(i + 1, lines[i + 1][1])
                else:
                    val, i = None, i + 1
            else:
                val = _parse_scalar(item, lineno)
                if i + 1 < len(lines) and lines[i + 1][1] > indent:
                    raise YamlError("第 %d 行：列表标量后出现多余缩进（不支持 `- key: value` 嵌套映射）: %r"
                                    % (lineno, content[:60]))
                i += 1
            out.append(val)
        return out, i

    if not lines:
        raise YamlError("文件为空")
    root, pos = parse_block(0, lines[0][1])
    if pos != len(lines):
        raise YamlError("第 %d 行：解析未消费完（缩进不一致？）" % lines[pos][0])
    if not isinstance(root, dict):
        raise YamlError("根节点必须是 mapping")
    return root


def walk_strings(node):
    if isinstance(node, str):
        yield node
    elif isinstance(node, dict):
        for v in node.values():
            yield from walk_strings(v)
    elif isinstance(node, list):
        for v in node:
            yield from walk_strings(v)


# ===========================================================================
# 校验框架
# ===========================================================================
class Report:
    def __init__(self):
        self.passed = 0
        self.failed = 0
        self.warned = 0
        self.failures = []
        self.warnings = []

    def check(self, cond, msg, detail=""):
        if cond:
            self.passed += 1
            print("  [ OK ] " + msg)
        else:
            self.failed += 1
            self.failures.append(msg + ((" — " + detail) if detail else ""))
            print("  [FAIL] " + msg + ((" — " + detail) if detail else ""))
        return bool(cond)

    def warn(self, msg):
        self.warned += 1
        self.warnings.append(msg)
        print("  [WARN] " + msg)


def read(path):
    with open(path, "r", encoding="utf-8") as fh:
        return fh.read()


def main():
    ap = argparse.ArgumentParser(description="AAALife 部署层静态校验（无需 Docker）")
    ap.add_argument("--bash", default=None, help="bash 可执行文件（默认 PATH 中 bash；用于 bash -n）")
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()
    rep = Report()

    # ------------------------------------------------------------------ 1 YAML
    print("\n== 1) docker-compose.yml：YAML 子集解析 ==")
    try:
        compose = parse_yaml(read(COMPOSE))
    except YamlError as exc:
        rep.check(False, "compose YAML 解析失败: %s" % exc)
        return finish(rep)
    rep.check(True, "compose 通过块式 YAML 子集解析（mapping/sequence/引号标量；无 flow/锚点/多行）")

    services = compose.get("services")
    rep.check(isinstance(services, dict), "顶层 services 是 mapping")
    if not isinstance(services, dict):
        return finish(rep)
    rep.check(set(services.keys()) == {"db", "backend", "web"},
              "services 恰为 db / backend / web", "实际: %s" % sorted(services.keys()))
    db = services.get("db") or {}
    backend = services.get("backend") or {}
    web = services.get("web") or {}
    networks = compose.get("networks") or {}

    # 顶层 name 可变（同机演练）
    name_val = compose.get("name", "")
    rep.check(isinstance(name_val, str) and "${COMPOSE_PROJECT_NAME" in name_val,
              "顶层 name 支持 COMPOSE_PROJECT_NAME（默认 aaalife）")

    # ------------------------------------------------------------------ 2 services basics
    print("\n== 2) 服务编排：镜像/端口/健康检查/依赖/重启/日志轮转 ==")
    rep.check(db.get("image") == "mysql:8.0", "db 镜像 = mysql:8.0", str(db.get("image")))
    rep.check(backend.get("build", {}).get("context") == "..", "backend build.context = ..（仓库根）")
    rep.check(backend.get("build", {}).get("dockerfile") == "deploy/backend.Dockerfile",
              "backend build.dockerfile = deploy/backend.Dockerfile")
    rep.check(web.get("build", {}).get("context") == "..", "web build.context = ..（仓库根）")
    rep.check(web.get("build", {}).get("dockerfile") == "deploy/web.Dockerfile",
              "web build.dockerfile = deploy/web.Dockerfile")
    rep.check("ports" not in db or not db.get("ports"), "db 不发布宿主端口")
    rep.check("ports" not in backend or not backend.get("ports"), "backend 不发布宿主端口")
    web_ports = web.get("ports") or []
    rep.check("${HTTP_PORT:-80}:80" in web_ports, "web 发布 HTTP_PORT→80")
    rep.check("${HTTPS_PORT:-443}:443" in web_ports, "web 发布 HTTPS_PORT→443")
    rep.check("${HTTPS_PORT:-443}:443/udp" in web_ports, "web 发布 HTTPS_PORT→443/udp（HTTP/3 可选）")
    rep.check(all("3306" not in str(p) and "8080" not in str(p) for p in web_ports),
              "web 未发布 3306/8080")
    for svc_name, svc in (("db", db), ("backend", backend), ("web", web)):
        rep.check(svc.get("restart") == "unless-stopped", "%s restart=unless-stopped" % svc_name)
        lg = svc.get("logging") or {}
        opts = lg.get("options") or {}
        rep.check(lg.get("driver") == "json-file" and opts.get("max-size") == "10m" and opts.get("max-file") == "5",
                  "%s logging=json-file 10m×5 轮转" % svc_name)
        rep.check("aaalife" in (svc.get("networks") or []), "%s 接入内部网络 aaalife" % svc_name)
    rep.check("ports" not in db and "ports" not in backend, "db/backend 仅 expose/内部网络，不暴露公网")
    rep.check(backend.get("expose") == ["8080"], "backend expose 8080（仅内部）")
    rep.check(db.get("healthcheck", {}).get("test", [None])[0] == "CMD-SHELL",
              "db healthcheck 使用 CMD-SHELL")
    rep.check("mysqladmin ping" in " ".join(str(x) for x in (db.get("healthcheck", {}).get("test") or [])),
              "db healthcheck = mysqladmin ping（不把 root 密码放进程参数）")
    bh = backend.get("healthcheck") or {}
    bh_test = " ".join(str(x) for x in (bh.get("test") or []))
    rep.check(bh_test.startswith("CMD-SHELL") and "/api/meta/upload-rules" in bh_test and "curl" in bh_test,
              "backend healthcheck 走公开 GET /api/meta/upload-rules（curl）")
    rep.check(backend.get("depends_on", {}).get("db", {}).get("condition") == "service_healthy",
              "backend depends_on db: service_healthy")
    rep.check(web.get("depends_on", {}).get("backend", {}).get("condition") == "service_healthy",
              "web depends_on backend: service_healthy")
    rep.check((backend.get("security_opt") or []) == ["no-new-privileges:true"],
              "backend security_opt=no-new-privileges:true")
    rep.check((web.get("security_opt") or []) == ["no-new-privileges:true"],
              "web security_opt=no-new-privileges:true")
    rep.check(backend.get("init") is True, "backend init=true（PID1 信号处理）")

    # ------------------------------------------------------------------ 3 volumes
    print("\n== 3) 数据持久化 / 初始化脚本 / 路径映射 ==")
    db_vols = db.get("volumes") or []
    be_vols = backend.get("volumes") or []
    web_vols = web.get("volumes") or []
    rep.check("./data/mysql:/var/lib/mysql" in db_vols, "db 数据 bind: ./data/mysql → /var/lib/mysql")
    rep.check("../sql/01_schema.sql:/docker-entrypoint-initdb.d/01_schema.sql:ro" in db_vols,
              "首次初始化仅挂载 sql/01_schema.sql 到 /docker-entrypoint-initdb.d:ro")
    rep.check(os.path.isfile(SCHEMA), "sql/01_schema.sql 存在")
    rep.check("./data/uploads:/data/uploads" in be_vols, "backend uploads bind: ./data/uploads → /data/uploads")
    rep.check("./data/multipart-tmp:/data/multipart-tmp" in be_vols,
              "backend multipart-tmp bind: ./data/multipart-tmp → /data/multipart-tmp")
    rep.check("./data/logs:/data/logs" in be_vols, "backend logs bind: ./data/logs → /data/logs")
    rep.check("./data/caddy/data:/data" in web_vols, "web Caddy 数据 bind: ./data/caddy/data → /data")
    rep.check("./data/caddy/config:/config" in web_vols, "web Caddy 配置 bind: ./data/caddy/config → /config")
    all_vols = db_vols + be_vols + web_vols
    rep.check(not any(v.startswith("/") for v in all_vols if isinstance(v, str)),
              "所有持久化/挂载均为相对 deploy/ 的 bind，无宿主绝对路径")
    rep.check(not any("docker.sock" in str(v) for v in all_vols), "未挂载 docker.sock")
    # 数据目录不挂进 Caddy（除 caddy 自己的证书目录）→ uploads 不会静态暴露
    rep.check(not any("uploads" in str(v) or "data/mysql" in str(v) for v in web_vols),
              "web 未挂载 uploads / mysql 数据目录")
    rep.check("root * /srv" in read(CADDYFILE), "Caddy 静态根目录固定 /srv（仅前端 dist）")

    be_env = backend.get("environment") or {}
    rep.check(be_env.get("UPLOAD_DIR") == "/data/uploads", "backend UPLOAD_DIR=/data/uploads 与挂载一致")
    rep.check(be_env.get("MULTIPART_TEMP_DIR") == "/data/multipart-tmp",
              "backend MULTIPART_TEMP_DIR=/data/multipart-tmp 与挂载一致")
    rep.check(be_env.get("LOG_FILE") == "/data/logs/aaalife-backend.log",
              "backend LOG_FILE=/data/logs/aaalife-backend.log 与 /data/logs 挂载一致")
    rep.check(be_env.get("SERVER_PORT") == "8080", "backend SERVER_PORT=8080（与 healthcheck/Caddy 一致）")
    db_url = str(be_env.get("DB_URL", ""))
    rep.check("jdbc:mysql://db:3306/media_share?" in db_url, "DB_URL 指向 db:3306 且库名固定 media_share")
    rep.check("serverTimezone=Asia/Shanghai" in db_url and "allowPublicKeyRetrieval=true" in db_url,
              "DB_URL 时区/公钥检索参数与现有后端配置一致")
    db_env = db.get("environment") or {}
    rep.check(db_env.get("MYSQL_DATABASE") == "media_share", "db MYSQL_DATABASE=media_share（固定）")
    rep.check("${MYSQL_ROOT_PASSWORD" in str(db_env.get("MYSQL_ROOT_PASSWORD", "")),
              "db MYSQL_ROOT_PASSWORD 来自 .env.production 插值")
    rep.check("${MYSQL_PASSWORD" in str(db_env.get("MYSQL_PASSWORD", "")),
              "db MYSQL_PASSWORD 来自 .env.production 插值")
    rep.check("${MYSQL_USER" in str(db_env.get("MYSQL_USER", "")), "db MYSQL_USER 来自 .env.production 插值")
    rep.check("${MYSQL_USER" in str(be_env.get("DB_USERNAME", "")) and
              "${MYSQL_PASSWORD" in str(be_env.get("DB_PASSWORD", "")),
              "backend DB_USERNAME/DB_PASSWORD 复用 MYSQL_USER/MYSQL_PASSWORD")
    rep.check(not db.get("env_file") and not backend.get("env_file") and not web.get("env_file"),
              "未用 env_file 整包注入（避免把无关密钥传给容器；统一 --env-file 插值 + environment 白名单）")

    schema_txt = read(SCHEMA)
    rep.check("CREATE DATABASE IF NOT EXISTS `media_share`" in schema_txt and "USE `media_share`;" in schema_txt,
              "schema 内 CREATE DATABASE/USE 均为 media_share（与 MYSQL_DATABASE/DB_URL 一致）")
    for tbl in ("user", "user_refresh_token", "email_verification_code", "media", "friend_apply", "friend_relation"):
        rep.check(("CREATE TABLE IF NOT EXISTS `%s`" % tbl) in schema_txt, "schema 含表 %s" % tbl)

    # ------------------------------------------------------------------ 4 env consistency
    print("\n== 4) 环境变量一致性（compose ↔ .env 模板 ↔ application.yml ↔ docs/13）==")
    env_values, env_styles, _ = envtool.parse_env_file(ENV_EXAMPLE)
    env_keys = set(env_values.keys())
    compose_text = read(COMPOSE)
    compose_values = list(walk_strings(compose))
    compose_interp = set()
    for s in compose_values:
        for m in re.finditer(r"\$\{([A-Z][A-Z0-9_]*)(?::[?\-][^}]*)?\}", s):
            compose_interp.add(m.group(1))
    missing_in_env = sorted(compose_interp - env_keys)
    rep.check(not missing_in_env, "compose 中所有 ${VAR...} 插值变量都在 .env.production.example 中定义",
              "缺少: %s" % ", ".join(missing_in_env))
    required_interp = set()
    for s in compose_values:
        for m in re.finditer(r"\$\{([A-Z][A-Z0-9_]*):\?", s):
            required_interp.add(m.group(1))
    rep.check(required_interp <= env_keys, "compose 的必填变量（:?）在模板中均有定义",
              "缺少: %s" % ", ".join(sorted(required_interp - env_keys)))
    rep.check({"MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD", "JWT_SECRET", "SITE_ADDRESS"} <= required_interp,
              "关键变量在 compose 中为必填（:?）：MYSQL_ROOT_PASSWORD/MYSQL_PASSWORD/JWT_SECRET/SITE_ADDRESS")

    # application.yml 引用的 ${ENV}
    app_yml = read(APP_YML)
    # 去掉纯注释行（注释里可能有 ${UPPER_CASE:default} 这类示例占位符）
    app_yml = "\n".join(ln for ln in app_yml.splitlines() if not ln.lstrip().startswith("#"))
    app_vars = set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)(?::[^}]*)?\}", app_yml))
    app_required = set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)\}", app_yml))
    missing_in_backend = sorted(app_vars - set(be_env.keys()))
    rep.check(not missing_in_backend,
              "application.yml 引用的所有环境变量都由 compose backend.environment 注入",
              "缺少: %s" % ", ".join(missing_in_backend))
    extra_be = sorted(set(be_env.keys()) - app_vars - {"TZ"})
    rep.check(not extra_be, "backend.environment 无 application.yml 未使用的多余键", "多余: %s" % ", ".join(extra_be))
    # 反向：compose 注入的每个 ${VAR} 应在 env 模板出现（刚才已查 compose 全部值）
    # 模板键与 envtool KNOWN_KEYS 对齐
    rep.check(env_keys <= set(envtool.KNOWN_KEYS),
              "模板中所有键都在 envtool.KNOWN_KEYS 白名单内",
              "多出: %s" % ", ".join(sorted(env_keys - set(envtool.KNOWN_KEYS))))
    optional_known = set(envtool.KNOWN_KEYS) - env_keys
    rep.check(optional_known <= {"BACKUP_REMOTE", "VERIFY_BASE_URL"},
              "envtool 已知键除可选注释项（BACKUP_REMOTE/VERIFY_BASE_URL）外均在模板中",
              "未在模板: %s" % ", ".join(sorted(optional_known)))
    forbidden_env = {"DB_URL", "DB_USERNAME", "DB_PASSWORD", "UPLOAD_DIR", "MULTIPART_TEMP_DIR",
                     "LOG_FILE", "SERVER_PORT", "MYSQL_DATABASE"}
    rep.check(not (env_keys & forbidden_env),
              "模板未包含应由 compose 固定注入的路径/DB_URL/库名键",
              "不应出现: %s" % ", ".join(sorted(env_keys & forbidden_env)))
    # 关键应用变量在模板中
    for key in ("JWT_SECRET", "COOKIE_SECURE", "CORS_ALLOWED_ORIGINS", "ADMIN_USERNAME", "ADMIN_PASSWORD",
                "ADMIN_NICKNAME", "ADMIN_EMAIL", "ADMIN_LOGIN_MAX_ATTEMPTS", "ADMIN_LOGIN_WINDOW_SECONDS",
                "ADMIN_LOGIN_LOCK_SECONDS", "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS", "SMTP_ENABLED",
                "MAIL_HOST", "MAIL_PORT", "MAIL_USERNAME", "MAIL_PASSWORD", "MAIL_FROM", "MAIL_SSL",
                "IMAGE_MAX_BYTES", "VIDEO_MAX_BYTES", "UPLOAD_HARD_MAX_BYTES",
                "UPLOAD_HARD_MAX_REQUEST_BYTES", "MAX_BATCH_COUNT"):
        rep.check(key in env_keys, "模板含 %s" % key)
    # 管理员登录限流（docs/13 + HIGH 修复）四项
    for key in ("ADMIN_LOGIN_MAX_ATTEMPTS", "ADMIN_LOGIN_WINDOW_SECONDS", "ADMIN_LOGIN_LOCK_SECONDS",
                "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS"):
        rep.check(key in be_env and key in env_keys, "管理员限流变量 %s 同时注入 backend 并列入模板" % key)
    rep.check("${ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS:-20}" == str(be_env.get("ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS", "")),
              "ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS 默认值 20（安全审查 HIGH 修复）")
    # 模板敏感项必须是占位符
    for key in ("MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD", "JWT_SECRET", "ADMIN_PASSWORD", "MAIL_PASSWORD",
                "SITE_ADDRESS", "ACME_EMAIL", "CORS_ALLOWED_ORIGINS", "ADMIN_EMAIL"):
        val = env_values.get(key, "")
        rep.check("CHANGE_ME" in val.upper(), "模板 %s 是占位符（不可直接用于生产）" % key, val[:60])
    rep.check(not (env_keys & {"BACKUP_REMOTE"}), "BACKUP_REMOTE 在模板中默认注释（可选 rclone 钩子）")
    # 模板权限（非强制；shell 脚本会检查）
    # app_config defaults: CORS etc.
    rep.check("${CORS_ALLOWED_ORIGINS:-}" == str(be_env.get("CORS_ALLOWED_ORIGINS", "")),
              "CORS_ALLOWED_ORIGINS 透传（同源部署）")
    rep.check("${COOKIE_SECURE:-true}" == str(be_env.get("COOKIE_SECURE", "")),
              "COOKIE_SECURE 默认 true（安全默认；HTTP 验证须显式 false）")
    rep.check("${JWT_SECRET:?" in str(be_env.get("JWT_SECRET", "")), "JWT_SECRET 在 backend 中为必填")
    rep.check("${MYSQL_PASSWORD:?" in str(be_env.get("DB_PASSWORD", "")), "DB_PASSWORD 在 backend 中为必填")
    # 上传限额透传
    for key in ("IMAGE_MAX_BYTES", "VIDEO_MAX_BYTES", "UPLOAD_HARD_MAX_BYTES",
                "UPLOAD_HARD_MAX_REQUEST_BYTES", "MAX_BATCH_COUNT"):
        rep.check(key in be_env, "上传限额 %s 注入 backend" % key)
    # 模板数值的静态合理性（envtool.validate 会报占位符错误，这里只做关系检查）
    def _int(k):
        v = env_values.get(k, "")
        return int(v) if re.fullmatch(r"-?\d+", v) else None
    vm = _int("VIDEO_MAX_BYTES")
    hf = envtool.parse_datasize(env_values.get("UPLOAD_HARD_MAX_BYTES", ""))
    hr = envtool.parse_datasize(env_values.get("UPLOAD_HARD_MAX_REQUEST_BYTES", ""))
    rep.check(vm is not None and hf is not None and hf >= vm, "模板硬上限 ≥ 视频上限（2GB 默认）")
    rep.check(hf is not None and hr is not None and hr > hf, "模板请求硬上限 > 文件硬上限（留 multipart 余量）")
    rep.check(_int("IMAGE_MAX_BYTES") == 52428800, "模板图片上限 50MiB=52428800")
    rep.check(_int("MAX_BATCH_COUNT") == 20, "模板批量上限 20")

    # 模板键全部被脚本/模板自身/compose 使用？(提示性)
    deploy_sh = ""
    for dirpath, _dn, fns in os.walk(DEPLOY_DIR):
        if os.path.join(DEPLOY_DIR, "data") in dirpath or os.path.join(DEPLOY_DIR, "backups") in dirpath:
            continue
        for fn in fns:
            if fn.endswith((".sh", ".py", ".example", "README.md")) or fn == "RESTORE.txt":
                p = os.path.join(dirpath, fn)
                if p == ENV_EXAMPLE:
                    continue
                try:
                    deploy_sh += "\n" + read(p)
                except OSError:
                    pass
    unused_env = sorted(k for k in env_keys if ("$" + k) not in compose_text and ("${" + k) not in compose_text
                        and k not in deploy_sh and ("$" + k) not in deploy_sh and ("${" + k) not in deploy_sh)
    rep.check(not unused_env, "模板键均被 compose/脚本/示例引用（无死配置）", "未见引用: %s" % ", ".join(unused_env))

    # ------------------------------------------------------------------ 5 Caddyfile
    print("\n== 5) Caddyfile 静态校验（无 caddy 二进制；不做真实语法/证书测试）==")
    caddy = read(CADDYFILE)
    caddy_no_comments = "\n".join(re.sub(r"#.*$", "", ln) for ln in caddy.splitlines())
    rep.check(caddy_no_comments.count("{") == caddy_no_comments.count("}"),
              "Caddyfile 花括号配平（%d 对）" % caddy_no_comments.count("{"))
    depth = 0
    bal_ok = True
    for ch in caddy_no_comments:
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth < 0:
                bal_ok = False
    rep.check(bal_ok and depth == 0, "Caddyfile 花括号嵌套不出现负深度")
    for needle, label in [
        ("{$SITE_ADDRESS}", "站点地址来自 {$SITE_ADDRESS}"),
        ("email {$ACME_EMAIL:", "ACME 邮箱来自 {$ACME_EMAIL:...}"),
        ("admin off", "关闭 Caddy admin API"),
        ("reverse_proxy backend:8080", "/api 反代 backend:8080"),
        ("header_up X-Forwarded-For {remote_host}", "覆盖 X-Forwarded-For 为 {remote_host}（不信任客户端 XFF）"),
        ("header_up X-Real-IP {remote_host}", "覆盖 X-Real-IP 为 {remote_host}"),
        ("header_up X-Forwarded-Proto {scheme}", "设置 X-Forwarded-Proto={scheme}"),
        ("header_up X-Forwarded-Host {host}", "设置 X-Forwarded-Host={host}"),
        ("header_up Host {host}", "保留原始 Host"),
        ("handle /api/*", "handle /api/*"),
        ("handle /uploads/*", "handle /uploads/* 显式拦截"),
        ('respond "Not Found" 404', "/uploads/* 返回 404"),
        ("root * /srv", "静态根 /srv（仅前端 dist）"),
        ("try_files {path} /index.html", "SPA history fallback"),
        ("file_server", "file_server"),
        ("X-Content-Type-Options \"nosniff\"", "X-Content-Type-Options: nosniff"),
        ("X-Frame-Options \"DENY\"", "X-Frame-Options: DENY"),
        ("Referrer-Policy", "Referrer-Policy"),
        ("Permissions-Policy", "Permissions-Policy"),
        ("Content-Security-Policy", "CSP"),
        ("Strict-Transport-Security", "HSTS"),
        ("-Server", "移除 Server 头"),
        ("flush_interval -1", "流式响应不缓冲（大文件/Range）"),
        ("@admin_pages path /admin /admin/*", "仅对 /admin 与 /admin/* 页面匹配"),
        ('X-Robots-Tag "noindex, nofollow"', "管理员页面响应头 X-Robots-Tag: noindex, nofollow（INFO-03）"),
    ]:
        rep.check(needle in caddy, "Caddyfile: " + label)
    rep.check("http.request.header" not in caddy_no_comments,
              "Caddyfile 未从客户端请求头读取 XFF（不信任客户端转发头）")
    xff_lines = [ln.strip() for ln in caddy.splitlines() if "X-Forwarded-For" in ln and not ln.strip().startswith("#")]
    rep.check(len(xff_lines) == 1 and xff_lines[0] == "header_up X-Forwarded-For {remote_host}",
              "X-Forwarded-For 只有一行且为 header_up 覆盖 {remote_host}", str(xff_lines))
    rep.check("trusted_proxies" not in caddy, "未配置 trusted_proxies（无需信任前置代理；如有 CDN 需另行评估）")
    rep.check("camera=()" in caddy and "geolocation=()" in caddy, "Permissions-Policy 关闭摄像头/麦克风/定位")
    rep.check("frame-ancestors 'none'" in caddy and "default-src 'self'" in caddy,
              "CSP default-src 'self' 且 frame-ancestors 'none'")
    rep.check("'unsafe-inline'" in caddy and "script-src 'self'" in caddy,
              "CSP 仅 style 允许 inline（适配 Element Plus），script 仅 self")
    rep.check("admin off" in caddy and "2019" not in caddy, "未开启/暴露 Caddy admin 端口")
    # 反向代理顺序：/api 与 /uploads 的 handle 必须在兜底 handle 之前（Caddy 按路径具体度匹配；
    # 这里只检查存在显式 handle，且兜底 handle 无路径）
    rep.check(re.search(r"handle\s+\{", caddy_no_comments) is not None, "存在无路径兜底 handle 处理 SPA")
    rep.check("max_size" not in caddy, "未在 Caddy 设置额外 body 大小上限（由后端 UPLOAD_HARD_MAX_* 控制；Caddy 默认不限制）")
    rep.check("uploads" not in "\n".join(re.findall(r"root \* \S+", caddy)), "Caddy root 不指向 uploads")

    # ------------------------------------------------------------------ 6 Dockerfiles
    print("\n== 6) Dockerfile 静态校验 ==")
    bdf = read(os.path.join(DEPLOY_DIR, "backend.Dockerfile"))
    wdf = read(os.path.join(DEPLOY_DIR, "web.Dockerfile"))
    rep.check(bdf.count("FROM ") >= 2 and "AS build" in bdf and "AS runtime" in bdf, "backend 多阶段构建（build/runtime）")
    rep.check("FROM maven:3.9-eclipse-temurin-17 AS build" in bdf, "backend builder = maven:3.9-eclipse-temurin-17")
    rep.check("COPY backend/pom.xml" in bdf and "COPY backend/src ./src" in bdf,
              "backend 仅复制 pom.xml 与 src（不复制 .mvn/.env）")
    rep.check(not re.search(r"^\s*COPY\s+[^\n]*\.mvn", bdf, re.M),
              "backend 未 COPY 本机 .mvn/maven.config")
    rep.check("mvn -B -q -DskipTests package" in bdf and "aaalife-backend.jar" in bdf,
              "backend 构建 mvn -DskipTests package → target/aaalife-backend.jar")
    rep.check("FROM eclipse-temurin:17-jre-jammy AS runtime" in bdf, "backend runtime = eclipse-temurin:17-jre-jammy（JRE17）")
    rep.check("groupadd --gid 10001 aaalife" in bdf and "useradd --uid 10001 --gid 10001" in bdf,
              "backend 运行用户固定 UID/GID 10001（aaalife）")
    rep.check("USER 10001:10001" in bdf, "backend 以非 root 用户运行")
    rep.check("curl" in bdf and "ca-certificates" in bdf and "tzdata" in bdf,
              "backend runtime 安装 curl（healthcheck）/ca-certificates/tzdata")
    rep.check("COPY --from=build --chown=10001:10001" in bdf, "jar COPY 带 --chown=10001:10001")
    rep.check("EXPOSE 8080" in bdf and "ENTRYPOINT" in bdf, "backend EXPOSE 8080 + ENTRYPOINT")
    rep.check("MaxRAMPercentage" in bdf, "backend JVM 使用 MaxRAMPercentage（容器内存自适应）")
    rep.check(not re.search(r"^\s*COPY\s+[^\n]*\.env", bdf, re.M), "backend 未 COPY .env")
    rep.check(wdf.count("FROM ") >= 2 and "AS build" in wdf and "AS runtime" in wdf, "web 多阶段构建")
    rep.check("FROM node:22-alpine AS build" in wdf, "web builder = node:22-alpine（满足 engines>=20.19）")
    rep.check("COPY frontend/package.json frontend/package-lock.json ./" in wdf, "web 先复制 package*.json")
    rep.check("npm ci --no-audit --no-fund" in wdf, "web npm ci（按 lockfile）")
    rep.check("COPY frontend/ ./" in wdf and "npm run build" in wdf and "test -f dist/index.html" in wdf,
              "web COPY frontend + npm run build + 校验 dist/index.html")
    rep.check("FROM caddy:2-alpine AS runtime" in wdf, "web runtime = caddy:2-alpine")
    rep.check("COPY --from=build /app/dist /srv" in wdf, "web dist 放 /srv（与 Caddyfile root 一致）")
    rep.check("COPY deploy/Caddyfile /etc/caddy/Caddyfile" in wdf, "Caddyfile 烘焙进镜像（不运行时挂载）")
    rep.check("EXPOSE 80 443 443/udp" in wdf, "web EXPOSE 80/443/udp")
    rep.check(not re.search(r"^\s*COPY\s+[^\n]*\.env", wdf, re.M), "web 未 COPY .env")
    for rel in ["backend/pom.xml", "backend/src", "frontend/package.json", "frontend/package-lock.json",
                "frontend/src", "frontend/public", "frontend/index.html", "frontend/vite.config.ts",
                "frontend/tsconfig.json", "deploy/Caddyfile"]:
        rep.check(os.path.exists(os.path.join(REPO_ROOT, rel)), "构建输入存在: %s" % rel)
    # ------------------------------------------------------------------ 7 ignore files
    print("\n== 7) .dockerignore / .gitignore 安全边界 ==")
    di = read(DOCKERIGNORE)
    for pat in (".git", ".env", "deploy/data", "deploy/backups", "frontend/node_modules",
                "backend/target", "docs", "**/.env.*" if "**/.env.*" in di else ".env.*"):
        rep.check(pat in di, ".dockerignore 排除 %s" % pat)
    rep.check("deploy/.env.production" in di, ".dockerignore 明确排除 deploy/.env.production")
    rep.check(not any(ln.strip().startswith("!") for ln in di.splitlines()),
              ".dockerignore 无反向放行（不把密钥/数据重新纳入构建上下文）")
    gi = read(GITIGNORE)
    for pat in ("deploy/data/", "deploy/backups/", "deploy/.env.production", "deploy/.env.production.*",
                "!deploy/.env.production.example"):
        rep.check(pat in gi, ".gitignore 含 %s" % pat)
    # 模拟忽略判定：deploy/.env.production.example 应被 ! 规则放行（后出现的 ! 覆盖先前 .env.*）
    gi_lines = [ln.strip() for ln in gi.splitlines() if ln.strip() and not ln.strip().startswith("#")]
    last_relevant = [ln for ln in gi_lines
                     if ln in (".env.*", "deploy/.env.production.example", "!deploy/.env.production.example",
                               "deploy/.env.production.*", "deploy/.env.production")]
    rep.check(last_relevant and last_relevant[-1] == "!deploy/.env.production.example",
              ".gitignore 最后一条相关规则放行 deploy/.env.production.example（模板入库）",
              str(last_relevant[-2:]))
    rep.check(os.path.isfile(ENV_EXAMPLE), "deploy/.env.production.example 存在")

    # ------------------------------------------------------------------ 8 scripts
    print("\n== 8) 脚本存在性 / bash -n / 关键安全习惯 ==")
    required_scripts = ["up.sh", "down.sh", "status.sh", "verify.sh", "logs.sh", "backup.sh",
                        "export-migration.sh", "import-migration.sh", "restore.sh"]
    for name in required_scripts:
        p = os.path.join(DEPLOY_DIR, name)
        rep.check(os.path.isfile(p), "存在 deploy/%s" % name)
    common = read(os.path.join(DEPLOY_DIR, "lib", "common.sh"))
    rep.check("--env-file \"$ENV_FILE\"" in common and "--project-directory \"$DEPLOY_DIR\"" in common
              and "-f \"$COMPOSE_FILE\"" in common,
              "compose 调用统一带 --env-file / --project-directory / -f（路径健壮）")
    rep.check("MYSQL_PWD=" in common and " -p\"$" not in common and " -p'$" not in common,
              "MySQL 密码通过容器内 MYSQL_PWD 传递，不在命令行参数（避免进程列表泄露）")
    rep.check("--single-transaction --routines --triggers --hex-blob" in common,
              "mysqldump 参数含 --single-transaction --routines --triggers --hex-blob")
    rep.check("--default-character-set=utf8mb4" in common, "mysqldump 使用 utf8mb4")
    rep.check("set -x" not in "\n".join(read(os.path.join(DEPLOY_DIR, n)) for n in required_scripts),
              "入口脚本未使用 set -x（避免密钥/命令被回显）")
    for name in required_scripts:
        body = read(os.path.join(DEPLOY_DIR, name))
        if name == "restore.sh":
            rep.check("set -Eeuo pipefail" in body, "restore.sh set -Eeuo pipefail")
        else:
            rep.check("set -Eeuo pipefail" in body, "%s set -Eeuo pipefail" % name)
    for name in ("up.sh", "backup.sh", "export-migration.sh", "import-migration.sh"):
        body = read(os.path.join(DEPLOY_DIR, name))
        rep.check("--help" in body and "usage" in body.lower(), "%s 提供 --help" % name)

    bash_bin = args.bash or shutil.which("bash")
    if bash_bin:
        bad = []
        targets = [os.path.join(DEPLOY_DIR, "lib", "common.sh")] + [
            os.path.join(DEPLOY_DIR, n) for n in required_scripts]
        for p in targets:
            r = subprocess.run([bash_bin, "-n", p], stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            if r.returncode != 0:
                bad.append("%s: %s" % (os.path.basename(p), r.stderr.decode("utf-8", "replace").strip()))
        rep.check(not bad, "bash -n 全部通过（%d 个脚本，bash=%s）" % (len(targets), bash_bin), "; ".join(bad))
    else:
        rep.warn("未找到 bash，跳过 bash -n；请手动执行: bash -n deploy/*.sh deploy/lib/common.sh")

    # Python 工具编译
    py_bad = []
    for name in ("envtool.py", "manifest.py", "validate_deploy.py"):
        p = os.path.join(HERE, name)
        try:
            compile(read(p), p, "exec")
        except SyntaxError as exc:
            py_bad.append("%s: %s" % (name, exc))
    rep.check(not py_bad, "deploy/tools/*.py 语法编译通过", "; ".join(py_bad))

    # 只读/安全习惯抽查
    up = read(os.path.join(DEPLOY_DIR, "up.sh"))
    rep.check("compose config --quiet" in up, "up.sh 调 docker compose config --quiet 做官方 compose 语法/插值校验")
    rep.check("listening-ports" in up, "up.sh 预检宿主端口占用")
    rep.check("chown" in common and "BACKEND_UID=10001" in common, "目录属主固定 backend UID 10001")
    rep.check("chown 999:999" in common, "空 mysql 数据目录预授权 999:999（entrypoint 亦会修正）")
    imp = read(os.path.join(DEPLOY_DIR, "import-migration.sh"))
    rep.check("--force" in imp and "NEED_PRE_BACKUP" in imp and "backup.sh\" --with-config --no-prune" in imp,
              "import：默认拒绝覆盖已有数据；--force 先自动 pre-restore 备份")
    rep.check("verify_archive_sidecar" in imp and "manifest.py\" verify" in imp,
              "import：先校验 sidecar 与 manifest/checksums，再解包数据")
    rep.check("AAALIFE_IMPORT_REEXEC" in imp and "AAALIFE_IMPORT_RUNNER_DIR" in imp,
              "import：还原源码时用临时 runner 重执行，避免覆盖正在运行的脚本")
    rep.check("--source-only" in imp and "--skip-source" in imp and "--no-start" in imp,
              "import 支持 --source-only / --skip-source / --no-start")
    exp = read(os.path.join(DEPLOY_DIR, "export-migration.sh"))
    rep.check("--online" in exp and "down.sh --app-only" in exp and "app_is_running" in exp,
              "export：默认要求停应用（--online 才允许在线）")
    rep.check("git archive HEAD" in exp or "--mode git-archive" in exp, "export：干净工作区使用 git archive HEAD")
    rep.check("--allow-dirty" in exp and "--mode worktree" in exp, "export：脏工作区需 --allow-dirty，改用 worktree 打包")
    rep.check("source.tar.gz" in exp and "BAD_SOURCE" in exp, "export：源码包安全自检（禁 .env/deploy/data/backups）")
    bk = read(os.path.join(DEPLOY_DIR, "backup.sh"))
    rep.check("count_rows_from_dump" in bk, "backup：dump 导入临时库核对行数（行数与 dump 一致）")
    rep.check("prune_backups" in bk and "aaalife-backup-*" in common, "backup：保留份数/天数只清理日常备份")
    rep.check("BACKUP_KEEP_COUNT" in bk and "BACKUP_KEEP_DAYS" in bk, "backup：支持 --keep-count/--keep-days 与 env 默认值")
    rep.check("BACKUP_REMOTE" in common and "rclone" in common, "backup/export：可选 rclone 异地钩子（BACKUP_REMOTE）")
    for label, path in (("docs/14-部署与迁移.md", os.path.join(REPO_ROOT, "docs", "14-部署与迁移.md")),
                        ("deploy/README.md", os.path.join(DEPLOY_DIR, "README.md")),
                        ("deploy/RESTORE.txt", os.path.join(DEPLOY_DIR, "RESTORE.txt")),
                        ("deploy/backup.cron.example", os.path.join(DEPLOY_DIR, "backup.cron.example"))):
        rep.check(os.path.isfile(path), "存在 %s" % label)

    return finish(rep)


def finish(rep):
    print("\n============================================================")
    print("静态校验结果：通过 %d 项，失败 %d 项，警告 %d 项" % (rep.passed, rep.failed, rep.warned))
    if rep.failures:
        print("失败清单：")
        for f in rep.failures:
            print("  - " + f)
    print("注意：本脚本是静态检查，不等于 Docker/Compose/Caddy/MySQL 运行时验证；")
    print("      首次在 Linux 云服务器部署时仍须验证镜像构建、Compose 启动、HTTPS 证书与备份/恢复。")
    print("============================================================")
    return 0 if rep.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

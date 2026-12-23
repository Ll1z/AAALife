#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 第 1 期 API 独立验收脚本（不依赖前端）
================================================

覆盖：
  · 上传规则、公开/隐私信息边界
  · 邮箱验证码（冷却、错误码、一次性、5 次上限）
  · 注册校验 / 登录 / Cookie / 刷新轮换 / 退出 / 改密 / 重置密码
  · 图片与视频上传（类型、MIME、魔数、大小、默认标题、归属）
  · 三档权限矩阵（游客 / 本人 / 好友 / 非好友）对 列表、详情、stream、download、PATCH、DELETE
  · 解除好友后立即失效
  · 标题/描述/可见范围修改、删除、Range 206、下载内容与原文件一致、静态路径不可达
  · 个人资料、头像上传与缓存版本、防提权（role 注入无效）
  · 管理员初始化 + 普通登录入口拒绝管理员

用法（在仓库根目录）：
  python scripts/api_smoke_test.py
  python scripts/api_smoke_test.py --keep --no-large-upload
  python scripts/api_smoke_test.py --base-url http://127.0.0.1:8080 --log backend/logs/aaalife-backend.log

依赖：requests、pymysql（当前开发机已安装）。
数据库连接默认读取仓库根 .env（DB_URL / DB_USERNAME / DB_PASSWORD）。
脚本只创建/清理自己前缀（qa<runId>）的测试数据；不会改动管理员账号。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import time
import traceback
from pathlib import Path

import pymysql
import requests

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "test-assets"


# --------------------------------------------------------------------------- env
def read_dotenv(path: Path) -> dict:
    result = {}
    if not path.exists():
        return result
    for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        result[key.strip()] = value.strip().strip('"').strip("'")
    return result


ENV = read_dotenv(ROOT / ".env")


def env(name: str, default: str = "") -> str:
    if os.environ.get(name) is not None:
        return os.environ[name]
    return ENV.get(name, default)


def parse_jdbc(url: str):
    m = re.match(r"jdbc:mysql://([^:/?]+)(?::(\d+))?/([^?]+)", url or "")
    if not m:
        return "127.0.0.1", 3306, "media_share"
    return m.group(1), int(m.group(2) or 3306), m.group(3)


DB_HOST, DB_PORT, DB_NAME = parse_jdbc(env("DB_URL"))
DB_USER = env("DB_USERNAME", "media_app")
DB_PASSWORD = env("DB_PASSWORD", "")
UPLOAD_DIR = Path(env("UPLOAD_DIR", "./uploads"))
if not UPLOAD_DIR.is_absolute():
    UPLOAD_DIR = (ROOT / "backend" / UPLOAD_DIR).resolve()


# --------------------------------------------------------------------------- framework
class TestFailure(AssertionError):
    pass


RESULTS = []


def record(ok: bool, name: str, detail: str = ""):
    RESULTS.append({"name": name, "ok": bool(ok), "detail": str(detail)[:500]})
    mark = "PASS" if ok else "FAIL"
    suffix = f"  [{detail}]" if detail and not ok else ""
    print(f"[{mark}] {name}{suffix}", flush=True)


def check(condition, name: str, detail: str = ""):
    if not condition:
        record(False, name, detail)
        raise TestFailure(f"{name}: {detail}")
    record(True, name)


def section(title: str):
    print("\n" + "=" * 78 + f"\n{title}\n" + "=" * 78, flush=True)


def expect(resp, name: str, status: int, code: int | None = None):
    """断言 HTTP 状态码与业务 code，返回解析后的 data。"""
    body = None
    try:
        body = resp.json()
    except Exception:
        pass
    ok = resp.status_code == status and (code is None or (isinstance(body, dict) and body.get("code") == code))
    if not ok:
        text = resp.text[:600] if resp.text else ""
        record(False, name, f"期望 HTTP {status}/code {code}，实际 HTTP {resp.status_code} body={text}")
        raise TestFailure(name)
    record(True, name)
    if isinstance(body, dict) and body.get("code") == 0:
        return body.get("data")
    return body


class Client:
    """带独立 Cookie Jar 的 HTTP 客户端；token 仅作为 Bearer 头，不写 Cookie。"""

    def __init__(self):
        self.s = requests.Session()
        self.token = None
        self.user = None

    def req(self, method, path, *, auth=True, timeout=30, **kwargs):
        headers = dict(kwargs.pop("headers", {}) or {})
        if auth and self.token:
            headers["Authorization"] = "Bearer " + self.token
        return self.s.request(method, BASE + path, headers=headers, timeout=timeout, **kwargs)

    # shortcut helpers
    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, **kw):
        return self.req("POST", path, **kw)

    def patch(self, path, **kw):
        return self.req("PATCH", path, **kw)

    def delete(self, path, **kw):
        return self.req("DELETE", path, **kw)


# --------------------------------------------------------------------------- log helpers
def log_size() -> int:
    try:
        return LOG_PATH.stat().st_size
    except OSError:
        return 0


def log_chunk(offset: int) -> str:
    try:
        with open(LOG_PATH, "rb") as f:
            f.seek(offset)
            return f.read().decode("utf-8", errors="ignore")
    except OSError:
        return ""


def wait_email_code(email: str, purpose: str, offset: int, timeout=15.0) -> str:
    """从后端日志 [AAALIFE_EMAIL_CODE] 中读取验证码（SMTP_ENABLED=false 的本地联调模式）。"""
    pattern = re.compile(
        r"\[AAALIFE_EMAIL_CODE\]\s+purpose=" + re.escape(purpose) + r"\s+email=" + re.escape(email) + r"\s+code=(\d{6})"
    )
    deadline = time.time() + timeout
    while time.time() < deadline:
        m = pattern.search(log_chunk(offset))
        if m:
            return m.group(1)
        time.sleep(0.1)
    raise TestFailure(f"日志中未找到验证码：email={email} purpose={purpose} log={LOG_PATH}")


def request_code(client: Client, email: str, purpose: str, *, expect_status=200, expect_code=0):
    offset = log_size()
    resp = client.post("/api/auth/email-code", json={"email": email, "purpose": purpose})
    data = expect(
        resp,
        f"发送验证码 {purpose} {email} → {expect_status}",
        expect_status,
        expect_code,
    )
    code = wait_email_code(email, purpose, offset) if expect_status == 200 else None
    return code, data, resp


# --------------------------------------------------------------------------- DB helpers
def db_conn():
    return pymysql.connect(
        host=DB_HOST,
        port=DB_PORT,
        user=DB_USER,
        password=DB_PASSWORD,
        database=DB_NAME,
        charset="utf8mb4",
        cursorclass=pymysql.cursors.DictCursor,
        autocommit=True,
    )


def db_query(sql, params=()):
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            cur.execute(sql, params)
            return cur.fetchall()
    finally:
        conn.close()


def db_exec(sql, params=()):
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            cur.execute(sql, params)
            return cur.rowcount
    finally:
        conn.close()


# --------------------------------------------------------------------------- asset helpers
MIME = {
    "jpg": "image/jpeg",
    "jpeg": "image/jpeg",
    "png": "image/png",
    "gif": "image/gif",
    "webp": "image/webp",
    "mp4": "video/mp4",
    "webm": "video/webm",
}


def file_bytes(name: str) -> bytes:
    return (ASSETS / name).read_bytes()


def upload_file(client: Client, filename: str, *, content: bytes | None = None, mime: str | None = None,
                visibility: str | None = "PUBLIC", title: str | None = None, description: str | None = None,
                timeout=180, extra=None):
    data = {}
    if visibility is not None:
        data["visibility"] = visibility
    if title is not None:
        data["title"] = title
    if description is not None:
        data["description"] = description
    if extra:
        data.update(extra)
    if content is None:
        content = file_bytes(filename)
    ext = filename.rsplit(".", 1)[-1].lower() if "." in filename else ""
    if mime is None:
        mime = MIME.get(ext, "application/octet-stream")
    files = {"file": (filename, content, mime)}
    return client.post("/api/media", data=data, files=files, timeout=timeout)


def media_by_id(items, mid):
    for item in items:
        if item["id"] == mid:
            return item
    return None


# --------------------------------------------------------------------------- suite
def suite(ctx):
    owner = ctx["owner"]
    guest = ctx["guest"]
    emails = ctx["emails"]
    owner_id = None
    friend = None
    stranger = None

    # ---------------------------------------------------------------- 0. 基础 & 管理员
    section("0. 基础规则 / 管理员初始化 / 游客拦截")
    rules = expect(guest.get("/api/meta/upload-rules"), "GET /api/meta/upload-rules 游客可读", 200, 0)
    check(
        rules["imageExtensions"] == ["jpg", "jpeg", "png", "gif", "webp"],
        "上传规则：图片扩展名白名单一致",
        str(rules),
    )
    check(rules["videoExtensions"] == ["mp4", "webm", "mov"], "上传规则：视频扩展名白名单一致（4b 起含 mov）")
    img_limit = int(env("IMAGE_MAX_BYTES", "20971520"))
    check(rules["imageMaxBytes"] == img_limit, "上传规则：图片上限与配置一致", str(rules["imageMaxBytes"]))
    check(rules["videoMaxBytes"] == int(env("VIDEO_MAX_BYTES", "1073741824")), "上传规则：视频上限与配置一致")
    check(rules["maxBatchCount"] == 20, "上传规则：批量上限 20")
    expect(guest.get("/api/users/me"), "游客 GET /api/users/me → 40100", 401, 40100)
    expect(guest.get("/api/users/qa_no_such_user_" + ctx["run"]), "不存在的主页 → 40401", 404, 40401)
    expect(
        guest.post("/api/auth/email-code", json={"email": "not-an-email", "purpose": "REGISTER"}),
        "邮箱格式错误 → 40001",
        400,
        40001,
    )
    expect(
        guest.post("/api/auth/email-code", json={"email": "qa_bad@example.test", "purpose": "BAD"}),
        "验证码 purpose 非法 → 40001",
        400,
        40001,
    )

    admin_rows = db_query("SELECT id, username, password_hash, role, email FROM `user` WHERE role='ADMIN'")
    check(len(admin_rows) == 1, "数据库仅 1 个内置管理员", f"count={len(admin_rows)}")
    admin = admin_rows[0]
    check(admin["username"] == env("ADMIN_USERNAME", "admin"), "管理员用户名来自 ADMIN_USERNAME", admin["username"])
    check(admin["password_hash"].startswith("$2"), "管理员密码为 BCrypt 哈希（非明文）")
    check(admin["password_hash"] != env("ADMIN_PASSWORD"), "数据库未保存管理员明文密码")
    expect(
        guest.post("/api/auth/login", json={"username": admin["username"], "password": env("ADMIN_PASSWORD")}),
        "管理员普通登录入口 → 40310",
        403,
        40310,
    )

    # ---------------------------------------------------------------- 1. 注册 & 邮箱验证码
    section("1. 邮箱验证码 / 注册 / 登录 / Token")
    o_user = ctx["owner_username"]
    o_email = ctx["owner_email"]
    # 混合大小写用户名：验证“注册保留大小写 + 登录/查重/路径大小写不敏感”
    owner_case = "Qa" + ctx["run"] + "O"

    code, data, _ = request_code(guest, o_email, "REGISTER")
    check(isinstance(data, dict) and data.get("expiresInSeconds") == 600, "发码返回 expiresInSeconds=600", str(data))
    check(data.get("cooldownSeconds") == 60, "发码返回 cooldownSeconds=60")
    check(re.fullmatch(r"\d{6}", code) is not None, "日志中验证码为 6 位数字", code)

    # 冷却 429
    resp = guest.post("/api/auth/email-code", json={"email": o_email, "purpose": "REGISTER"})
    body = expect(resp, "60 秒内重复发码 → 42900", 429, 42900)
    check(
        isinstance(body.get("data"), dict) and int(body["data"].get("retryAfterSeconds", 0)) >= 1,
        "429 响应带 data.retryAfterSeconds",
        str(body),
    )
    check(resp.headers.get("Retry-After") is not None, "429 响应带 Retry-After 头")

    # 错误验证码 → 40010（attempts+1），同一正确码仍可继续使用
    wrong_code = "000000" if code != "000000" else "111111"
    expect(
        guest.post(
            "/api/auth/register",
            json={
                "username": o_user,
                "nickname": "测试主",
                "email": o_email,
                "password": "Smoke@Pass123",
                "emailCode": wrong_code,
            },
        ),
        "错误邮箱验证码注册 → 40010",
        400,
        40010,
    )

    # 参数校验错误（40001）
    bad_cases = [
        ("用户名过短", {"username": "ab", "nickname": "x", "email": "qa_bad1@example.test", "password": "Smoke@Pass123", "emailCode": "123456"}),
        ("用户名保留词 me", {"username": "me", "nickname": "x", "email": "qa_bad2@example.test", "password": "Smoke@Pass123", "emailCode": "123456"}),
        ("用户名保留词 Me（大小写不敏感）", {"username": "Me", "nickname": "x", "email": "qa_bad2@example.test", "password": "Smoke@Pass123", "emailCode": "123456"}),
        ("昵称为空", {"username": "qa_validname", "nickname": "   ", "email": "qa_bad3@example.test", "password": "Smoke@Pass123", "emailCode": "123456"}),
        ("密码过短", {"username": "qa_validname", "nickname": "x", "email": "qa_bad4@example.test", "password": "1234567", "emailCode": "123456"}),
        ("邮箱格式错误", {"username": "qa_validname", "nickname": "x", "email": "bad-email", "password": "Smoke@Pass123", "emailCode": "123456"}),
        ("验证码非 6 位", {"username": "qa_validname", "nickname": "x", "email": "qa_bad5@example.test", "password": "Smoke@Pass123", "emailCode": "abc"}),
    ]
    for label, payload in bad_cases:
        r = guest.post("/api/auth/register", json=payload)
        b = r.json() if r.content else {}
        check(
            r.status_code == 400 and b.get("code") == 40001,
            f"注册参数校验：{label} → 40001",
            f"HTTP {r.status_code} {r.text[:200]}",
        )

    # 注册成功（用 owner 客户端，Cookie 落到本人会话；guest 保持匿名）
    resp = owner.post(
        "/api/auth/register",
        json={
            "username": owner_case,  # 混合大小写，应原样保留
            "nickname": "测试主",
            "email": o_email,
            "password": "Smoke@Pass123",
            "emailCode": code,
        },
    )
    auth = expect(resp, "注册成功（用户名保留字母大小写）", 200, 0)
    check(auth["user"]["username"] == owner_case, "注册响应 username 保留注册大小写", auth["user"]["username"])
    check(auth["user"]["homepagePath"] == f"/u/{owner_case}", "主页地址保留用户名大小写", auth["user"]["homepagePath"])
    check(auth["user"]["role"] == "USER", "注册用户 role=USER")
    check(auth["user"]["email"] == o_email, "注册返回本人邮箱")
    check("password" not in json.dumps(auth).lower() or "password" not in auth["user"], "注册响应不含密码字段")
    check(bool(auth.get("accessToken")), "注册返回 accessToken")
    check(auth.get("tokenType") == "Bearer" and auth.get("expiresIn") == 1800, "AuthResult tokenType/expiresIn 正确")
    owner.token = auth["accessToken"]
    owner.user = auth["user"]
    owner_id = auth["user"]["id"]
    ctx["user_ids"].add(owner_id)

    # Cookie 属性
    set_cookies = resp.raw.headers.getlist("Set-Cookie")
    joined = "\n".join(set_cookies)
    check("access_token=" in joined and "HttpOnly" in joined and "Path=/api" in joined, "Set-Cookie 含 HttpOnly access_token Path=/api")
    check("refresh_token=" in joined and "HttpOnly" in joined and "Path=/api/auth" in joined, "Set-Cookie 含 HttpOnly refresh_token Path=/api/auth")
    check("SameSite=Lax" in joined, "Cookie SameSite=Lax")
    check(owner.s.cookies.get("refresh_token") is not None, "客户端持有 refresh_token Cookie")

    # Cookie-only 访问
    me = expect(owner.get("/api/users/me", auth=False), "仅凭 access_token Cookie 可访问 /api/users/me", 200, 0)
    check(me["id"] == owner_id and me["email"] == o_email, "GET /api/users/me 返回本人资料")
    check("role" in me and me["role"] == "USER", "me 接口返回 role")

    # 验证码一次性：已使用注册码注册新账号应失败
    expect(
        guest.post(
            "/api/auth/register",
            json={
                "username": "qa_dup_code_" + ctx["run"],
                "nickname": "x",
                "email": "qa_dup_code_" + ctx["run"] + "@example.test",
                "password": "Smoke@Pass123",
                "emailCode": code,
            },
        ),
        "已使用的注册验证码不可复用 → 40010",
        400,
        40010,
    )

    # 邮箱已被注册 → 40901
    expect(
        guest.post("/api/auth/email-code", json={"email": o_email, "purpose": "REGISTER"}),
        "已注册邮箱再次请求注册码 → 40901",
        409,
        40901,
    )

    # 登录错误/管理员/正确
    expect(
        guest.post("/api/auth/login", json={"username": o_user, "password": "WrongPass123"}),
        "登录密码错误 → 40110",
        401,
        40110,
    )
    expect(
        guest.post("/api/auth/login", json={"username": "qa_no_such_" + ctx["run"], "password": "WrongPass123"}),
        "登录用户不存在 → 40110（统一提示）",
        401,
        40110,
    )

    # 新会话登录（用户名大小写不敏感）
    login_client = Client()
    resp = login_client.post("/api/auth/login", json={"username": o_user.upper(), "password": "Smoke@Pass123"})
    login_auth = expect(resp, "正确凭据登录成功（用户名大小写不敏感）", 200, 0)
    login_client.token = login_auth["accessToken"]
    login_client.user = login_auth["user"]
    check(login_auth["user"]["id"] == owner_id, "登录返回同一用户")
    check(login_auth["user"]["username"] == owner_case, "登录响应保留注册大小写", login_auth["user"]["username"])
    me2 = expect(login_client.get("/api/users/me"), "登录会话访问 /api/users/me", 200, 0)
    check(me2["id"] == owner_id, "登录会话用户一致")

    # 公开主页资料边界
    pub = expect(guest.get("/api/users/" + o_user), "游客可访问公开主页资料（小写路径）", 200, 0)
    check(pub["username"] == owner_case and pub["homepagePath"] == f"/u/{owner_case}", "大小写不敏感路径命中混合大小写主页并保留原名", str(pub.get("username")))
    check("email" not in pub, "公开主页不返回 email")
    check(pub["isSelf"] is False and pub["isFriend"] is False, "游客访问主页 isSelf/isFriend=false")
    check("role" not in pub, "公开主页不返回 role")
    pub_self = expect(owner.get("/api/users/" + o_user), "本人访问自己公开主页", 200, 0)
    check(pub_self["isSelf"] is True and pub_self["isFriend"] is False, "本人主页 isSelf=true")
    expect(guest.get("/api/users/" + o_user + "/media"), "新用户主页素材列表为空", 200, 0)

    # 注册好友 / 陌生人
    def register_second(role_label: str):
        username = f"{ctx['prefix']}{ctx['run']}{role_label}"
        email = f"qa{ctx['run']}.{role_label}@example.test"
        ctx["emails"].add(email)
        c = Client()
        code2, _, _ = request_code(guest, email, "REGISTER")
        r = c.post(
            "/api/auth/register",
            json={
                "username": username,
                "nickname": "好友" if role_label == "f" else "陌生人",
                "email": email,
                "password": "Smoke@Pass123",
                "emailCode": code2,
            },
        )
        a = expect(r, f"注册{'好友' if role_label == 'f' else '陌生人'}账号", 200, 0)
        c.token = a["accessToken"]
        c.user = a["user"]
        ctx["user_ids"].add(a["user"]["id"])
        return c

    friend = register_second("f")
    stranger = register_second("s")
    friend_id = friend.user["id"]
    stranger_id = stranger.user["id"]
    ctx["friend"] = friend
    ctx["stranger"] = stranger
    ctx["owner_id"] = owner_id
    ctx["friend_id"] = friend_id
    ctx["stranger_id"] = stranger_id

    # 用户名重复：先发码再注册已存在用户名 → 40900，并且验证码不因此消耗
    dup_email = f"qa{ctx['run']}.dupuser@example.test"
    ctx["emails"].add(dup_email)
    dup_code, _, _ = request_code(guest, dup_email, "REGISTER")
    expect(
        guest.post(
            "/api/auth/register",
            json={
                "username": o_user,
                "nickname": "重复",
                "email": dup_email,
                "password": "Smoke@Pass123",
                "emailCode": dup_code,
            },
        ),
        "用户名重复注册 → 40900",
        409,
        40900,
    )
    str_username = f"{ctx['prefix']}{ctx['run']}s"
    email_dup_username = f"{ctx['prefix']}{ctx['run']}e"
    # 回归：用已注册的邮箱（friend 的邮箱）+ 新用户名 + 任意 6 位码；查重应先于验码，返回 40901
    r = guest.post(
        "/api/auth/register",
        json={
            "username": email_dup_username,
            "nickname": "重复邮箱",
            "email": f"qa{ctx['run']}.f@example.test",
            "password": "Smoke@Pass123",
            "emailCode": "123456",
        },
    )
    b = r.json() if r.content else {}
    check(r.status_code == 409 and b.get("code") == 40901, "邮箱重复注册 → 40901（查重先于验码）", f"HTTP {r.status_code} {r.text[:200]}")

    # 验证码 5 次失败后作废
    lim_email = f"qa{ctx['run']}.limit@example.test"
    ctx["emails"].add(lim_email)
    lim_code, _, _ = request_code(guest, lim_email, "REGISTER")
    lim_username = f"{ctx['prefix']}{ctx['run']}l"
    for i in range(5):
        wrong = "000000" if lim_code != "000000" else "111111"
        rr = guest.post(
            "/api/auth/register",
            json={
                "username": lim_username,
                "nickname": "限制",
                "email": lim_email,
                "password": "Smoke@Pass123",
                "emailCode": wrong,
            },
        )
        if not (rr.status_code == 400 and rr.json().get("code") == 40010):
            check(False, f"验证码错误尝试第 {i + 1} 次应 40010", f"HTTP {rr.status_code} {rr.text[:120]}")
    rr = guest.post(
        "/api/auth/register",
        json={
            "username": lim_username,
            "nickname": "限制",
            "email": lim_email,
            "password": "Smoke@Pass123",
            "emailCode": lim_code,
        },
    )
    check(
        rr.status_code == 400 and rr.json().get("code") == 40010,
        "验证码连续错误 5 次后，正确验证码也失效（一次性/尝试上限）",
        f"HTTP {rr.status_code} {rr.text[:200]}",
    )

    # 清理临时错误测试用户引用：friend 用本地变量，不覆盖 ctx
    ctx["friend"] = friend
    ctx["stranger"] = stranger

    # ---------------------------------------------------------------- 2. 资料 / 头像
    section("2. 个人资料 / 头像 / 防提权")
    me = expect(owner.patch("/api/users/me", json={"nickname": "  拾光测试主  ", "bio": "记录日常与山海"}), "PATCH /api/users/me 修改昵称与简介", 200, 0)
    check(me["nickname"] == "拾光测试主", "昵称去除首尾空白", me["nickname"])
    check(me["bio"] == "记录日常与山海", "简介更新成功")

    # role/email/username 注入应被忽略（DTO 不含这些字段）
    me = expect(
        owner.patch(
            "/api/users/me",
            json={"nickname": "拾光测试主", "bio": "记录日常与山海", "role": "ADMIN", "email": "hacker@example.test", "username": "hacker", "id": 1},
        ),
        "PATCH 注入 role/email/username 仍返回 200（应被忽略）",
        200,
        0,
    )
    check(me["role"] == "USER" and me["username"] == owner_case and me["email"] == o_email, "资料接口拒绝提权/改邮箱/改用户名")
    row = db_query("SELECT role, username, email FROM `user` WHERE id=%s", (owner_id,))[0]
    check(row["role"] == "USER", "数据库 role 仍为 USER（未提权）")

    expect(owner.patch("/api/users/me", json={"nickname": "   "}), "昵称全空白 → 40001", 400, 40001)
    expect(owner.patch("/api/users/me", json={"bio": "x" * 501}), "简介超 500 字 → 40001", 400, 40001)
    expect(owner.patch("/api/users/me", json={}), "空 PATCH 资料 → 40001", 400, 40001)

    avatar_bytes = file_bytes("avatar.png")
    av = expect(
        owner.post("/api/users/me/avatar", files={"file": ("avatar.png", avatar_bytes, "image/png")}),
        "上传头像成功",
        200,
        0,
    )
    check(av["avatarUrl"] and av["avatarUrl"].startswith(f"/api/users/{owner_case}/avatar?v="), "返回带版本号头像 URL（保留用户名大小写）", av["avatarUrl"])
    av_path = av["avatarUrl"]
    r = guest.get(av_path)
    check(r.status_code == 200 and r.headers.get("Content-Type", "").startswith("image/png"), "头像公开可读取且 Content-Type=image/png")
    check(r.content == avatar_bytes, "头像二进制与原文件一致")
    old_avatar_path = db_query("SELECT avatar_path FROM `user` WHERE id=%s", (owner_id,))[0]["avatar_path"]
    check(old_avatar_path and (UPLOAD_DIR / old_avatar_path).exists(), "头像落盘在 UPLOAD_DIR/{userId}/avatars/...", old_avatar_path)

    av2 = expect(
        owner.post("/api/users/me/avatar", files={"file": ("mountain.png", file_bytes("mountain.png"), "image/png")}),
        "更换头像成功",
        200,
        0,
    )
    check(av2["avatarUrl"] != av_path, "更换头像后 URL 版本变化")
    check(not (UPLOAD_DIR / old_avatar_path).exists(), "旧头像文件已清理")
    expect(
        owner.post("/api/users/me/avatar", files={"file": ("notes.txt", b"not image", "text/plain")}),
        "头像上传非图片 → 41500",
        415,
        41500,
    )
    expect(
        owner.post("/api/users/me/avatar", files={"file": ("fake.jpg", b"not a jpeg", "image/jpeg")}),
        "头像上传伪装图片（魔数不符）→ 41500",
        415,
        41500,
    )
    pub = expect(guest.get("/api/users/" + o_user), "公开主页头像已更新", 200, 0)
    check(pub["avatarUrl"] == av2["avatarUrl"] and pub["nickname"] == "拾光测试主", "公开资料同步新昵称/头像")
    check(pub["bio"] == "记录日常与山海", "公开资料同步简介")

    # ---------------------------------------------------------------- 3. 上传与校验
    section("3. 上传校验 / 默认值 / 文件落盘")
    # 3.1 非法上传
    expect(upload_file(owner, "notes.txt", content=file_bytes("notes.txt"), visibility="PUBLIC"), "上传 txt → 41500", 415, 41500)
    expect(upload_file(owner, "evil.svg", content=file_bytes("evil.svg"), mime="image/png", visibility="PUBLIC"), "上传 svg（伪装 png）→ 41500", 415, 41500)
    expect(upload_file(owner, "fake.jpg", content=file_bytes("fake.jpg"), visibility="PUBLIC"), "上传假 jpg（魔数不符）→ 41500", 415, 41500)
    expect(upload_file(owner, "sunset.jpg", content=file_bytes("sunset.jpg"), mime="text/plain", visibility="PUBLIC"), "上传 jpg 声明 text/plain → 41500", 415, 41500)
    expect(upload_file(owner, "sunset.jpg", mime="image/jpeg", visibility=None), "上传缺少 visibility → 40001", 400, 40001)
    expect(upload_file(owner, "sunset.jpg", mime="image/jpeg", visibility="FRIEND"), "上传非法 visibility → 40001", 400, 40001)
    expect(upload_file(owner, "sunset.jpg", mime="image/jpeg", visibility="PUBLIC", title="x" * 101), "标题超过 100 字 → 40001", 400, 40001)
    expect(upload_file(owner, "sunset.jpg", mime="image/jpeg", visibility="PUBLIC", description="x" * 501), "描述超过 500 字 → 40001", 400, 40001)
    expect(
        owner.post("/api/media", files={"visibility": (None, "PUBLIC")}, timeout=30),
        "上传缺少 file → 40001",
        400,
        40001,
    )
    expect(upload_file(owner, "empty.png", content=b"", visibility="PUBLIC"), "上传空文件 → 400", 400, 40001)
    expect(upload_file(guest, "sunset.jpg", mime="image/jpeg", visibility="PUBLIC"), "游客上传素材 → 40100", 401, 40100)
    injected_media = expect(
        upload_file(
            owner,
            "sunset.jpg",
            content=file_bytes("sunset.jpg") + b"x",
            mime="image/jpeg",
            visibility="PUBLIC",
            extra={"user_id": str(stranger_id)},
        ),
        "user_id 表单注入（应忽略）→ 200",
        200,
        0,
    )
    check(injected_media["owner"]["id"] == owner_id, "上传归属由登录用户决定（忽略传入 user_id）")
    expect(owner.delete(f"/api/media/{injected_media['id']}"), "清理归属测试图", 200, 0)

    # 3.2 超过图片上限（IMAGE_MAX_BYTES，默认 20MiB）→ 41300
    if ctx["large_upload"]:
        huge = b"\x89PNG\r\n\x1a\n" + b"\x00" * (int(env("IMAGE_MAX_BYTES", "20971520")) + 1 - 8)
        expect(
            upload_file(owner, "huge.png", content=huge, mime="image/png", visibility="PUBLIC", timeout=300),
            "图片超过上限 → 41300",
            413,
            41300,
        )

    # 3.3 正式素材
    sections_start = len(RESULTS)
    img_public = expect(
        upload_file(owner, "sunset.jpg", visibility="PUBLIC", title="海边日落", description="金色时刻"),
        "上传公开图片 sunset.jpg",
        200,
        0,
    )
    check(img_public["mediaType"] == "IMAGE" and img_public["mimeType"] == "image/jpeg", "图片类型/MIME 正确")
    check(img_public["visibility"] == "PUBLIC", "可见范围 PUBLIC 生效")
    check(img_public["title"] == "海边日落" and img_public["description"] == "金色时刻", "标题/描述正确")
    check(img_public["fileSize"] == len(file_bytes("sunset.jpg")), "fileSize 与原文件一致")
    check(img_public["owner"]["id"] == owner_id, "owner 为上传者")
    check("storageKey" not in img_public and "storage_key" not in img_public and "avatarPath" not in json.dumps(img_public), "响应不泄露磁盘路径")
    check(img_public["originalName"] == "sunset.jpg", "originalName 保留原始文件名")
    check(img_public["streamUrl"] == f"/api/media/{img_public['id']}/stream" and img_public["downloadUrl"] == f"/api/media/{img_public['id']}/download", "返回 streamUrl/downloadUrl")
    row = db_query("SELECT storage_key, user_id FROM media WHERE id=%s", (img_public["id"],))[0]
    check(row["user_id"] == owner_id, "数据库 media.user_id=owner")
    disk_path = UPLOAD_DIR / row["storage_key"]
    check(disk_path.exists() and disk_path.read_bytes() == file_bytes("sunset.jpg"), "落盘文件内容与原图一致", str(disk_path))

    img_friends = expect(
        upload_file(owner, "friends-only.png", visibility="FRIENDS", title="只给好友", description="friends only"),
        "上传仅好友可见图片",
        200,
        0,
    )
    img_private = expect(
        upload_file(owner, "private-note.png", visibility="PRIVATE", title="只给自己", description="private note"),
        "上传私密图片",
        200,
        0,
    )
    img_default = expect(
        upload_file(owner, "mountain.png", visibility="PUBLIC", title="   "),
        "上传未填标题（空白）→ 使用原文件名",
        200,
        0,
    )
    check(img_default["title"] == "mountain", "默认标题=去扩展名文件名", img_default["title"])
    check(img_default["description"] == "", "未填描述默认为空串", repr(img_default["description"]))
    vid_public = expect(
        upload_file(owner, "demo.webm", visibility="PUBLIC", title="山间短片", description="webm demo"),
        "上传公开视频 demo.webm",
        200,
        0,
    )
    check(vid_public["mediaType"] == "VIDEO" and vid_public["mimeType"] == "video/webm", "视频类型/MIME 正确")
    check(vid_public["fileSize"] == len(file_bytes("demo.webm")), "视频大小正确")
    stored = db_query("SELECT storage_key FROM media WHERE id=%s", (vid_public["id"],))[0]["storage_key"]
    check(stored.endswith(".webm") and str(owner_id) in stored, "视频存储 key 含 userId+uuid 扩展名", stored)

    # 3.4 其他类型（gif/webp）也能上传
    gif = expect(upload_file(owner, "sample.gif", visibility="PUBLIC", title="动图"), "上传 GIF", 200, 0)
    webp = expect(upload_file(owner, "sample.webp", visibility="PUBLIC", title="WebP 图"), "上传 WebP", 200, 0)
    check(gif["mimeType"] == "image/gif" and webp["mimeType"] == "image/webp", "GIF/WebP MIME 正确")
    # 记录这些新增公开素材；后续矩阵断言需要包含它们
    all_owner_expected_public = [img_public, img_default, vid_public, gif, webp]
    private_media = img_private
    friends_media = img_friends

    # 3.5 原文件名清理（路径穿越）
    special = expect(
        upload_file(owner, "../../evil.jpg", content=file_bytes("sunset.jpg"), mime="image/jpeg", visibility="PUBLIC", title="路径穿越名"),
        "带路径的文件名可安全处理（只取 basename/清理）",
        200,
        0,
    )
    check(".." not in special["originalName"] and "/" not in special["originalName"] and "\\" not in special["originalName"], "originalName 已清理路径部分", special["originalName"])
    check(db_query("SELECT storage_key FROM media WHERE id=%s", (special["id"],))[0]["storage_key"].startswith(f"{owner_id}/"), "存储 key 与原始文件名无关")
    expect(owner.delete(f"/api/media/{special['id']}"), "删除路径穿越测试素材", 200, 0)

    # ---------------------------------------------------------------- 4. 权限矩阵
    section("4. 三档权限矩阵（列表 / 详情 / stream / download / 管理）")

    ids = {
        "public": img_public["id"],
        "friends": img_friends["id"],
        "private": img_private["id"],
        "default_public": img_default["id"],
        "video": vid_public["id"],
        "gif": gif["id"],
        "webp": webp["id"],
    }
    ctx["media_ids"] = ids
    ctx["media_payloads"] = {
        "public": img_public,
        "friends": img_friends,
        "private": img_private,
        "default_public": img_default,
        "video": vid_public,
        "gif": gif,
        "webp": webp,
    }

    def item_ids(list_data):
        return [item["id"] for item in list_data["items"]]

    # 游客列表
    guest_list = expect(guest.get(f"/api/users/{o_user}/media?size=50"), "游客：拉取公开素材列表", 200, 0)
    guest_ids = item_ids(guest_list)
    expected_public_ids = {ids["public"], ids["default_public"], ids["video"], ids["gif"], ids["webp"]}
    check(set(guest_ids) == expected_public_ids, "游客列表仅包含 5 条 PUBLIC 素材", str(guest_ids))
    check(guest_list["total"] == 5 and guest_list["page"] == 1 and guest_list["size"] == 50, "列表分页元数据正确")
    check(all(i["visibility"] == "PUBLIC" for i in guest_list["items"]), "游客列表项 visibility 均为 PUBLIC")
    check(ids["friends"] not in guest_ids and ids["private"] not in guest_ids, "游客列表不含 FRIENDS/PRIVATE")

    # 排序 & 类型筛选
    newest = expect(guest.get(f"/api/users/{o_user}/media?sort=NEWEST&size=50"), "游客按 NEWEST 排序", 200, 0)
    newest_ids = item_ids(newest)
    check(newest_ids == sorted(newest_ids, reverse=True), "NEWEST 列表按 id 倒序（同秒上传顺序一致）", str(newest_ids))
    oldest = expect(guest.get(f"/api/users/{o_user}/media?sort=OLDEST&size=50"), "游客按 OLDEST 排序", 200, 0)
    oldest_ids = item_ids(oldest)
    check(oldest_ids == list(reversed(newest_ids)), "OLDEST 与 NEWEST 顺序互为逆序", str(oldest_ids))
    imgs = expect(guest.get(f"/api/users/{o_user}/media?type=IMAGE&size=50"), "按 type=IMAGE 筛选", 200, 0)
    vids = expect(guest.get(f"/api/users/{o_user}/media?type=VIDEO&size=50"), "按 type=VIDEO 筛选", 200, 0)
    check(all(i["mediaType"] == "IMAGE" for i in imgs["items"]) and len(imgs["items"]) == 4, "IMAGE 筛选返回 4 条公开图片", str(len(imgs["items"])))
    check(item_ids(vids) == [ids["video"]], "VIDEO 筛选仅返回 1 条公开视频", str(item_ids(vids)))
    page1 = expect(guest.get(f"/api/users/{o_user}/media?size=2&page=1"), "分页 size=2 page=1", 200, 0)
    page2 = expect(guest.get(f"/api/users/{o_user}/media?size=2&page=2"), "分页 size=2 page=2", 200, 0)
    check(len(page1["items"]) == 2 and len(page2["items"]) == 2 and page1["totalPages"] == 3, "分页大小/totalPages 正确")
    check(page1["items"][0]["id"] != page2["items"][0]["id"], "不同页返回不同数据")
    empty_page = expect(guest.get(f"/api/users/{o_user}/media?page=99"), "超出页码返回空数组", 200, 0)
    check(empty_page["items"] == [] and empty_page["total"] == 5, "超页返回空 items + 正确 total")
    expect(guest.get(f"/api/users/{o_user}/media?type=BAD"), "非法 type → 40001", 400, 40001)
    expect(guest.get(f"/api/users/{o_user}/media?sort=BAD"), "非法 sort → 40001", 400, 40001)
    expect(guest.get(f"/api/users/{o_user}/media?size=51"), "size>50 → 40001", 400, 40001)
    expect(guest.get(f"/api/users/{o_user}/media?page=0"), "page=0 → 40001", 400, 40001)

    # 游客详情/stream/download
    expect(guest.get(f"/api/media/{ids['public']}"), "游客可看 PUBLIC 详情", 200, 0)
    expect(guest.get(f"/api/media/{ids['friends']}"), "游客看 FRIENDS 详情 → 40100", 401, 40100)
    expect(guest.get(f"/api/media/{ids['private']}"), "游客看 PRIVATE 详情 → 40100", 401, 40100)
    for label in ("friends", "private"):
        expect(guest.get(f"/api/media/{ids[label]}/stream"), f"游客看 {label} stream → 40100", 401, 40100)
        expect(guest.get(f"/api/media/{ids[label]}/download"), f"游客下载 {label} → 40100", 401, 40100)
        expect(guest.patch(f"/api/media/{ids[label]}", json={"title": "x", "description": "", "visibility": "PUBLIC"}), f"游客改 {label} → 40100", 401, 40100)
        expect(guest.delete(f"/api/media/{ids[label]}"), f"游客删 {label} → 40100", 401, 40100)

    # 游客 stream/download 公开内容
    r = guest.get(f"/api/media/{ids['public']}/stream")
    check(r.status_code == 200 and r.content == file_bytes("sunset.jpg") and r.headers.get("Content-Type", "").startswith("image/jpeg"), "游客 stream 公开图片内容一致")
    check(r.headers.get("Accept-Ranges") == "bytes", "stream 响应含 Accept-Ranges: bytes")
    check(r.headers.get("X-Content-Type-Options") == "nosniff", "stream 响应含 nosniff")
    r = guest.get(f"/api/media/{ids['public']}/download")
    check(r.status_code == 200 and r.content == file_bytes("sunset.jpg"), "游客下载公开图片内容一致")
    cd = r.headers.get("Content-Disposition", "")
    check("attachment" in cd and "sunset.jpg" in cd, "下载响应 Content-Disposition attachment 含原名", cd)
    # Range
    r = guest.get(f"/api/media/{ids['video']}/stream", headers={"Range": "bytes=0-99"})
    check(r.status_code == 206 and len(r.content) == 100, "视频 Range bytes=0-99 → 206 且长度 100", f"{r.status_code}/{len(r.content)}")
    check(r.headers.get("Content-Range") == f"bytes 0-99/{len(file_bytes('demo.webm'))}", "206 Content-Range 正确", r.headers.get("Content-Range", ""))
    r = guest.get(f"/api/media/{ids['video']}/stream", headers={"Range": "bytes=-50"})
    check(r.status_code == 206 and len(r.content) == 50 and r.content == file_bytes("demo.webm")[-50:], "Range suffix bytes=-50 返回末尾 50 字节")
    r = guest.get(f"/api/media/{ids['video']}/stream", headers={"Range": "bytes=999999999-"})
    check(r.status_code == 416, "不可满足 Range → 416", str(r.status_code))

    # 非好友（stranger）
    stranger.token = stranger.user["accessToken"] if "accessToken" in stranger.user else stranger.token
    stranger_list = expect(stranger.get(f"/api/users/{o_user}/media?size=50"), "非好友：列表", 200, 0)
    check(set(item_ids(stranger_list)) == expected_public_ids, "非好友列表 = 仅 PUBLIC（5 条）", str(item_ids(stranger_list)))
    expect(stranger.get(f"/api/media/{ids['friends']}"), "非好友看 FRIENDS 详情 → 40301", 403, 40301)
    expect(stranger.get(f"/api/media/{ids['private']}"), "非好友看 PRIVATE 详情 → 40301", 403, 40301)
    expect(stranger.get(f"/api/media/{ids['friends']}/stream"), "非好友 FRIENDS stream → 40301", 403, 40301)
    expect(stranger.get(f"/api/media/{ids['private']}/download"), "非好友 PRIVATE download → 40301", 403, 40301)
    expect(stranger.patch(f"/api/media/{ids['public']}", json={"title": "hijack", "description": "", "visibility": "PUBLIC"}), "非好友改他人公开素材 → 40302", 403, 40302)
    expect(stranger.delete(f"/api/media/{ids['public']}"), "非好友删他人公开素材 → 40302", 403, 40302)
    expect(stranger.get(f"/api/media/{ids['public']}"), "非好友可看 PUBLIC 详情", 200, 0)
    sp = expect(stranger.get(f"/api/users/{o_user}"), "非好友查看公开主页", 200, 0)
    check(sp["isSelf"] is False and sp["isFriend"] is False, "非好友主页 isFriend=false")

    # 建立好友关系（SQL 直接写入双向两行，第 2 期接口之前的权限前置条件）
    db_exec(
        "INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (%s,%s,NOW()), (%s,%s,NOW())",
        (owner_id, friend_id, friend_id, owner_id),
    )
    ctx["friend_relation_created"] = True

    friend_list = expect(friend.get(f"/api/users/{o_user}/media?size=50"), "好友：列表", 200, 0)
    expected_friend_ids = expected_public_ids | {ids["friends"]}
    check(set(item_ids(friend_list)) == expected_friend_ids, "好友列表 = PUBLIC + FRIENDS（6 条，不含 PRIVATE）", str(item_ids(friend_list)))
    check(ids["private"] not in item_ids(friend_list), "好友列表不含 PRIVATE")
    expect(friend.get(f"/api/media/{ids['friends']}"), "好友可看 FRIENDS 详情", 200, 0)
    expect(friend.get(f"/api/media/{ids['private']}"), "好友看 PRIVATE 详情 → 40301", 403, 40301)
    expect(friend.get(f"/api/media/{ids['friends']}/stream"), "好友 FRIENDS stream 200", 200)
    r = friend.get(f"/api/media/{ids['friends']}/download")
    check(r.status_code == 200 and r.content == file_bytes("friends-only.png"), "好友可下载 FRIENDS 原图")
    expect(friend.get(f"/api/media/{ids['private']}/stream"), "好友 PRIVATE stream → 40301", 403, 40301)
    expect(friend.get(f"/api/media/{ids['private']}/download"), "好友 PRIVATE download → 40301", 403, 40301)
    expect(friend.patch(f"/api/media/{ids['public']}", json={"title": "hijack", "description": "", "visibility": "PUBLIC"}), "好友改他人素材 → 40302", 403, 40302)
    expect(friend.delete(f"/api/media/{ids['public']}"), "好友删他人素材 → 40302", 403, 40302)
    fp = expect(friend.get(f"/api/users/{o_user}"), "好友查看主页 isFriend=true", 200, 0)
    check(fp["isSelf"] is False and fp["isFriend"] is True, "好友主页 isFriend=true")
    check(fp["avatarUrl"] == av2["avatarUrl"], "公开主页头像 URL 一致")

    # 本人列表：全部
    own_list = expect(owner.get(f"/api/users/{o_user}/media?size=50"), "本人：列表全部 7 条", 200, 0)
    check(set(item_ids(own_list)) == expected_public_ids | {ids["friends"], ids["private"]}, "本人列表包含 PUBLIC/FRIENDS/PRIVATE 共 7 条", str(item_ids(own_list)))
    check(own_list["total"] == 7, "本人 total=7")
    for label in ("public", "friends", "private", "video", "gif", "webp"):
        expect(owner.get(f"/api/media/{ids[label]}"), f"本人可看 {label} 详情", 200, 0)
        r = owner.get(f"/api/media/{ids[label]}/stream")
        check(r.status_code == 200, f"本人可 stream {label}")
    r = owner.get(f"/api/media/{ids['private']}/download")
    check(r.status_code == 200 and r.content == file_bytes("private-note.png"), "本人可下载 PRIVATE 原图")

    # 解除好友 → 立即失效
    db_exec("DELETE FROM friend_relation WHERE (user_id=%s AND friend_id=%s) OR (user_id=%s AND friend_id=%s)", (owner_id, friend_id, friend_id, owner_id))
    ctx["friend_relation_created"] = False
    friend_list_after = expect(friend.get(f"/api/users/{o_user}/media?size=50"), "解除好友后：好友列表", 200, 0)
    check(set(item_ids(friend_list_after)) == expected_public_ids, "解除好友后好友列表立即缩为仅 PUBLIC", str(item_ids(friend_list_after)))
    expect(friend.get(f"/api/media/{ids['friends']}"), "解除好友后看 FRIENDS 详情 → 40301", 403, 40301)
    expect(friend.get(f"/api/media/{ids['friends']}/stream"), "解除好友后 FRIENDS stream → 40301", 403, 40301)
    expect(friend.get(f"/api/media/{ids['friends']}/download"), "解除好友后 FRIENDS download → 40301", 403, 40301)
    fp2 = expect(friend.get(f"/api/users/{o_user}"), "解除好友后主页 isFriend=false", 200, 0)
    check(fp2["isFriend"] is False, "解除好友后 isFriend=false")
    # 恢复好友（供后续操作 / 直观验证）
    db_exec(
        "INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (%s,%s,NOW()), (%s,%s,NOW())",
        (owner_id, friend_id, friend_id, owner_id),
    )
    ctx["friend_relation_created"] = True

    # 未授权/不存在 ID
    expect(guest.get("/api/media/999999999"), "不存在素材详情 → 40402", 404, 40402)
    expect(owner.get("/api/media/999999999"), "本人访问不存在素材 → 40402", 404, 40402)
    expect(guest.get("/api/media/not-a-number"), "非法素材 ID → 400", 400)

    # 静态路径不可达（文件不在静态目录直出）
    storage_key = db_query("SELECT storage_key FROM media WHERE id=%s", (ids["private"],))[0]["storage_key"]
    for url in (f"/uploads/{storage_key}", f"/uploads/media/{storage_key}", f"/media/{storage_key}", f"/{storage_key}"):
        rr = guest.get(url)
        check(rr.status_code != 200 or rr.content != file_bytes("private-note.png"), f"静态直链不可读取私密文件 {url}", f"HTTP {rr.status_code}")

    # ---------------------------------------------------------------- 5. 编辑 / 删除
    section("5. 标题/描述/可见范围编辑 · 删除 · 越权修改")

    # 非法 PATCH 输入
    expect(owner.patch(f"/api/media/{ids['public']}", json={"title": "", "description": "", "visibility": "PUBLIC"}), "PATCH 空标题 → 40001", 400, 40001)
    expect(owner.patch(f"/api/media/{ids['public']}", json={"title": "ok", "description": "", "visibility": "NOPE"}), "PATCH 非法可见范围 → 40001", 400, 40001)
    expect(owner.patch(f"/api/media/{ids['public']}", json={"title": "ok", "visibility": "PUBLIC"}), "PATCH 缺 description → 40001", 400, 40001)
    expect(owner.patch(f"/api/media/{ids['public']}", json={"title": "x" * 101, "description": "", "visibility": "PUBLIC"}), "PATCH 标题超 100 → 40001", 400, 40001)
    expect(owner.patch(f"/api/media/{ids['public']}", json={"title": "ok", "description": "x" * 501, "visibility": "PUBLIC"}), "PATCH 描述超 500 → 40001", 400, 40001)

    # 将 public 素材改为 FRIENDS，验证立即生效
    patched = expect(
        owner.patch(f"/api/media/{ids['public']}", json={"title": "海边日落 · 改", "description": "更新后的描述", "visibility": "FRIENDS"}),
        "PATCH 修改标题/描述/可见范围 → 200",
        200,
        0,
    )
    check(patched["title"] == "海边日落 · 改" and patched["description"] == "更新后的描述" and patched["visibility"] == "FRIENDS", "PATCH 返回更新后的字段")
    expect(guest.get(f"/api/media/{ids['public']}"), "改为 FRIENDS 后游客看详情 → 40100", 401, 40100)
    expect(stranger.get(f"/api/media/{ids['public']}"), "改为 FRIENDS 后非好友看详情 → 40301", 403, 40301)
    expect(friend.get(f"/api/media/{ids['public']}"), "改为 FRIENDS 后好友看详情 → 200", 200, 0)
    gl2 = expect(guest.get(f"/api/users/{o_user}/media?size=50"), "改为 FRIENDS 后游客列表", 200, 0)
    check(ids["public"] not in item_ids(gl2), "改为 FRIENDS 后从游客列表消失")
    fl2 = expect(friend.get(f"/api/users/{o_user}/media?size=50"), "改为 FRIENDS 后好友列表", 200, 0)
    check(ids["public"] in item_ids(fl2), "改为 FRIENDS 后仍在好友列表")

    # 改回 PUBLIC
    patched = expect(
        owner.patch(f"/api/media/{ids['public']}", json={"title": "海边日落", "description": "金色时刻", "visibility": "PUBLIC"}),
        "PATCH 恢复 PUBLIC",
        200,
        0,
    )
    check(patched["visibility"] == "PUBLIC", "恢复 PUBLIC 成功")
    expect(guest.get(f"/api/media/{ids['public']}"), "恢复 PUBLIC 后游客可看", 200, 0)

    # 设置 private 素材为 FRIENDS；随后删除它，验证列表、文件、404
    expect(
        owner.patch(f"/api/media/{ids['private']}", json={"title": "临时好友可见", "description": "", "visibility": "FRIENDS"}),
        "PATCH 私密 → FRIENDS",
        200,
        0,
    )
    expect(friend.get(f"/api/media/{ids['private']}"), "改 FRIENDS 后好友可看原私密", 200, 0)
    delete_target_id = ids["private"]
    storage_private = db_query("SELECT storage_key FROM media WHERE id=%s", (delete_target_id,))[0]["storage_key"]
    deleted = expect(owner.delete(f"/api/media/{delete_target_id}"), "DELETE 自己的素材 → 200", 200, 0)
    check(deleted["id"] == delete_target_id, "DELETE 返回被删 id")
    expect(owner.get(f"/api/media/{delete_target_id}"), "删除后再 GET → 40402", 404, 40402)
    expect(guest.get(f"/api/media/{delete_target_id}/stream"), "删除后 stream → 40402", 404, 40402)
    expect(owner.delete(f"/api/media/{delete_target_id}"), "重复 DELETE → 40402", 404, 40402)
    check(not (UPLOAD_DIR / storage_private).exists(), "删除素材后磁盘文件同步删除")
    own_after = expect(owner.get(f"/api/users/{o_user}/media?size=50"), "删除后本人列表", 200, 0)
    check(delete_target_id not in item_ids(own_after) and own_after["total"] == 6, "删除后列表 total=6 且不含被删项", str(own_after["total"]))
    # 将剩余 media ids 更新到 ctx 供后续清理
    ids.pop("private", None)

    # ---------------------------------------------------------------- 6. 认证生命周期
    section("6. 刷新轮换 / 退出 / 改密 / 重置密码 / 邮箱枚举")
    # 刷新：login_client 会话
    old_refresh = login_client.s.cookies.get("refresh_token")
    old_access = login_client.token
    resp = login_client.post("/api/auth/refresh", auth=False)
    refreshed = expect(resp, "POST /api/auth/refresh 刷新成功", 200, 0)
    check(refreshed["accessToken"] != old_access, "刷新返回新的 accessToken")
    new_refresh = login_client.s.cookies.get("refresh_token")
    check(new_refresh and new_refresh != old_refresh, "Refresh Token 已轮换")
    login_client.token = refreshed["accessToken"]
    expect(login_client.get("/api/users/me"), "刷新后的 Access Token 可用", 200, 0)

    # 旧 Refresh Token 重用 → 40103
    r_old = requests.post(BASE + "/api/auth/refresh", headers={"Cookie": f"refresh_token={old_refresh}"}, timeout=30)
    check(r_old.status_code == 401 and r_old.json().get("code") == 40103, "旧 Refresh Token 重用 → 40103", f"{r_old.status_code} {r_old.text[:120]}")
    r_no = requests.post(BASE + "/api/auth/refresh", timeout=30)
    check(r_no.status_code == 401 and r_no.json().get("code") == 40103, "无 Refresh Cookie → 40103")

    # 访问令牌无效/过期
    r_bad = requests.get(BASE + "/api/users/me", headers={"Authorization": "Bearer not.a.jwt"}, timeout=30)
    check(r_bad.status_code == 401 and r_bad.json().get("code") == 40102, "篡改 Access Token → 40102", f"{r_bad.status_code} {r_bad.text[:120]}")
    r_tampered = requests.get(BASE + "/api/users/me", headers={"Authorization": "Bearer " + old_access[:-2] + "xx"}, timeout=30)
    check(r_tampered.status_code == 401 and r_tampered.json().get("code") in (40101, 40102), "签名损坏的 Access Token → 40101/40102")

    # 退出：当前 login_client
    out = expect(login_client.post("/api/auth/logout", auth=False), "POST /api/auth/logout → 200", 200, 0)
    check(login_client.s.cookies.get("refresh_token") is None, "退出后客户端 refresh Cookie 已清除")
    r = requests.post(BASE + "/api/auth/refresh", headers={"Cookie": f"refresh_token={new_refresh}"}, timeout=30)
    check(r.status_code == 401 and r.json().get("code") == 40103, "退出后原 Refresh Token → 40103", f"{r.status_code} {r.text[:120]}")

    # M-02：退出后 token_version+1，所有旧 Access 立即 40102；其他会话可用有效 Refresh 恢复
    for label, old_tok in (("退出会话旧 Access", refreshed["accessToken"]), ("其他会话(owner)旧 Access", owner.token)):
        rr = requests.get(BASE + "/api/users/me", headers={"Authorization": "Bearer " + old_tok}, timeout=30)
        check(
            rr.status_code == 401 and rr.json().get("code") == 40102,
            f"退出后{label} → 40102",
            f"{rr.status_code} {rr.text[:160]}",
        )
    restored = expect(owner.post("/api/auth/refresh", auth=False), "退出后其他会话 owner 用有效 Refresh 恢复", 200, 0)
    owner.token = restored["accessToken"]
    expect(owner.get("/api/users/me"), "owner 恢复后的新版本 Access 可访问", 200, 0)

    # 改密（用 stranger，避免影响 owner 的主页/权限测试）
    stranger_old_refresh = stranger.s.cookies.get("refresh_token")
    stranger_old_access = stranger.token
    # 确保 stranger 已登录客户端（原有 token 仍在）
    expect(
        stranger.post("/api/auth/password/change", json={"oldPassword": "WrongOld123", "newPassword": "Smoke@NewPass456"}),
        "改密：旧密码错误 → 40012",
        400,
        40012,
    )
    expect(
        stranger.post("/api/auth/password/change", json={"oldPassword": "Smoke@Pass123", "newPassword": "Smoke@Pass123"}),
        "改密：新旧密码相同 → 40001",
        400,
        40001,
    )
    expect(
        stranger.post("/api/auth/password/change", json={"oldPassword": "Smoke@Pass123", "newPassword": "Smoke@NewPass456"}),
        "改密成功 → 200",
        200,
        0,
    )
    # 所有旧 Refresh 被撤销：改密前捕获的旧 Refresh Token 必须失效；旧 Access 也立即 40102
    r_str_old = requests.post(BASE + "/api/auth/refresh", headers={"Cookie": f"refresh_token={stranger_old_refresh}"}, timeout=30)
    check(r_str_old.status_code == 401 and r_str_old.json().get("code") == 40103, "改密后旧 Refresh Token 失效 → 40103", f"{r_str_old.status_code} {r_str_old.text[:120]}")
    r_str_old_access = requests.get(BASE + "/api/users/me", headers={"Authorization": "Bearer " + stranger_old_access}, timeout=30)
    check(
        r_str_old_access.status_code == 401 and r_str_old_access.json().get("code") == 40102,
        "改密后旧 Access Token 立即 40102",
        f"{r_str_old_access.status_code} {r_str_old_access.text[:160]}",
    )
    r_str_ref = stranger.post("/api/auth/refresh", auth=False)
    check(r_str_ref.status_code == 401 and r_str_ref.json().get("code") == 40103, "改密后当前会话已清除 Cookie（refresh → 40103）")
    # 登录旧密码失败、新密码成功
    expect(guest.post("/api/auth/login", json={"username": str_username, "password": "Smoke@Pass123"}), "改密后旧密码登录 → 40110", 401, 40110)
    c_new = Client()
    aug = expect(c_new.post("/api/auth/login", json={"username": str_username, "password": "Smoke@NewPass456"}), "改密后新密码登录成功", 200, 0)
    stranger_new = c_new

    # 重置密码（用 friend；先测未注册邮箱防枚举）
    ghost_email = f"qa{ctx['run']}.ghost@example.test"
    ctx["emails"].add(ghost_email)
    offset = log_size()
    r = guest.post("/api/auth/email-code", json={"email": ghost_email, "purpose": "RESET_PASSWORD"})
    check(r.status_code == 200 and r.json().get("code") == 0, "未注册邮箱请求重置码仍返回成功（防枚举）", r.text[:150])
    time.sleep(0.5)
    check(f"email={ghost_email}" not in log_chunk(offset), "未注册邮箱不会真实发送验证码邮件/日志")

    f_email = f"qa{ctx['run']}.f@example.test"
    friend_old_refresh = friend.s.cookies.get("refresh_token")
    friend_old_access = friend.token
    reset_code, _, _ = request_code(guest, f_email, "RESET_PASSWORD")
    expect(
        guest.post("/api/auth/password/reset", json={"email": f_email, "emailCode": "000000" if reset_code != "000000" else "111111", "newPassword": "Smoke@Reset789"}),
        "重置密码：错误验证码 → 40010",
        400,
        40010,
    )
    expect(
        guest.post("/api/auth/password/reset", json={"email": f_email, "emailCode": reset_code, "newPassword": "Smoke@Reset789"}),
        "重置密码成功 → 200",
        200,
        0,
    )
    expect(guest.post("/api/auth/login", json={"username": f"{ctx['prefix']}{ctx['run']}f", "password": "Smoke@Pass123"}), "重置后旧密码登录 → 40110", 401, 40110)
    f_new = Client()
    f_auth = expect(f_new.post("/api/auth/login", json={"username": f"{ctx['prefix']}{ctx['run']}f", "password": "Smoke@Reset789"}), "重置后新密码登录成功", 200, 0)
    f_new.token = f_auth["accessToken"]
    f_new.user = f_auth["user"]
    check(f_new.user["id"] == friend_id, "重置密码后登录为同一用户")

    # 密码重置后旧 Refresh / 旧 Access 失效
    r_old_f = requests.post(BASE + "/api/auth/refresh", headers={"Cookie": f"refresh_token={friend_old_refresh}"}, timeout=30)
    check(r_old_f.status_code == 401 and r_old_f.json().get("code") == 40103, "重置密码后旧 Refresh Token 失效 → 40103", f"{r_old_f.status_code} {r_old_f.text[:120]}")
    r_old_f_access = requests.get(BASE + "/api/users/me", headers={"Authorization": "Bearer " + friend_old_access}, timeout=30)
    check(
        r_old_f_access.status_code == 401 and r_old_f_access.json().get("code") == 40102,
        "重置密码后旧 Access Token 立即 40102",
        f"{r_old_f_access.status_code} {r_old_f_access.text[:160]}",
    )

    # 最终删除所有测试数据（cleanup 在 finally 中执行；此处仅校验清理前媒体计数）
    ctx["final_users"] = {"owner": owner, "friend": friend, "stranger": stranger, "stranger_new": stranger_new, "friend_new": f_new}
    print("\n主体测试全部通过。", flush=True)


# --------------------------------------------------------------------------- cleanup
def cleanup(ctx, keep: bool):
    if keep:
        print(f"\n[keep] 测试账号保留：{ctx.get('owner_username')} / {ctx.get('prefix')}{ctx.get('run')}f / {ctx.get('prefix')}{ctx.get('run')}s")
        return
    try:
        conn = db_conn()
        try:
            with conn.cursor() as cur:
                ids = tuple(ctx.get("user_ids", []))
                if not ids:
                    return
                marks = ",".join(["%s"] * len(ids))
                # 收集并删除上传文件
                cur.execute(f"SELECT storage_key FROM media WHERE user_id IN ({marks})", ids)
                keys = [r["storage_key"] for r in cur.fetchall()]
                cur.execute(f"SELECT avatar_path FROM `user` WHERE id IN ({marks})", ids)
                avatars = [r["avatar_path"] for r in cur.fetchall() if r["avatar_path"]]
                for key in keys + avatars:
                    try:
                        p = (UPLOAD_DIR / key).resolve()
                        if str(p).startswith(str(UPLOAD_DIR.resolve())) and p.is_file():
                            p.unlink()
                    except OSError:
                        pass
                cur.execute(f"DELETE FROM media WHERE user_id IN ({marks})", ids)
                cur.execute(f"DELETE FROM friend_relation WHERE user_id IN ({marks}) OR friend_id IN ({marks})", ids + ids)
                cur.execute(f"DELETE FROM friend_apply WHERE from_user_id IN ({marks}) OR to_user_id IN ({marks})", ids + ids)
                cur.execute(f"DELETE FROM user_refresh_token WHERE user_id IN ({marks})", ids)
                emails = tuple(ctx.get("emails", []))
                if emails:
                    emarks = ",".join(["%s"] * len(emails))
                    cur.execute(f"DELETE FROM email_verification_code WHERE email IN ({emarks})", emails)
                cur.execute(f"DELETE FROM `user` WHERE id IN ({marks})", ids)
                print(f"\n[cleanup] 已清理 {len(ids)} 个测试用户、{len(keys)} 个素材文件、{len(avatars)} 个头像文件。")
        finally:
            conn.close()
    except Exception as exc:
        print(f"\n[cleanup][WARN] 清理测试数据失败：{exc}")


# --------------------------------------------------------------------------- main
def main():
    global BASE, LOG_PATH
    parser = argparse.ArgumentParser(description="半亩 第 1 期 API 验收脚本")
    parser.add_argument("--base-url", default=os.environ.get("API_BASE", "http://127.0.0.1:8080"))
    parser.add_argument("--log", default=os.environ.get("BACKEND_LOG", str(ROOT / "backend" / "logs" / "aaalife-backend.log")))
    parser.add_argument("--keep", action="store_true", help="保留测试数据（默认自动清理）")
    parser.add_argument("--no-large-upload", action="store_true", help="跳过 51MiB 大文件上传测试")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "api-phase1-report.json"))
    args = parser.parse_args()

    BASE = args.base_url.rstrip("/")
    LOG_PATH = Path(args.log)
    if not LOG_PATH.is_absolute():
        LOG_PATH = ROOT / LOG_PATH
    if not LOG_PATH.exists():
        print(f"[FATAL] 后端日志不存在：{LOG_PATH}（请在启动后端并产生日志后运行）")
        return 2
    try:
        requests.get(BASE + "/api/meta/upload-rules", timeout=5)
    except Exception as exc:
        print(f"[FATAL] 后端不可达：{BASE} ({exc})")
        return 2

    run = str(int(time.time()))[-7:]
    ctx = {
        "run": run,
        "prefix": "qa",
        "emails": set(),
        "user_ids": set(),
        "large_upload": not args.no_large_upload,
        "owner_username": f"qa{run}o",
        "owner_email": f"qa{run}o@example.test",
    }
    ctx["emails"].add(ctx["owner_email"])
    ctx["emails"].add(f"qa{run}.f@example.test")
    ctx["emails"].add(f"qa{run}.s@example.test")
    ctx["emails"].add(f"qa{run}.dupuser@example.test")

    guest = Client()
    owner = Client()
    ctx.update({"guest": guest, "owner": owner})

    print(f"半亩 API 验收开始：base={BASE} log={LOG_PATH} run={run}")
    failed = False
    error_text = ""
    try:
        suite(ctx)
    except TestFailure as exc:
        failed = True
        error_text = str(exc)
        print(f"\n[ABORT] 测试失败并中止：{exc}")
    except Exception:
        failed = True
        error_text = "unexpected exception"
        traceback.print_exc()
    finally:
        try:
            cleanup(ctx, args.keep)
        except Exception as exc:  # cleanup 内已捕获大部分；这里仅兜底
            print("cleanup exception:", exc)

    report_dir = Path(args.report).parent
    report_dir.mkdir(parents=True, exist_ok=True)
    passed = sum(1 for r in RESULTS if r["ok"])
    summary = {
        "base": BASE,
        "run": run,
        "failed": failed,
        "error": error_text,
        "passed": passed,
        "total": len(RESULTS),
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "results": RESULTS,
    }
    Path(args.report).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n" + "=" * 78)
    print(f"结果：{passed}/{len(RESULTS)} 通过，失败={'是' if failed else '否'}；报告：{args.report}")
    print("=" * 78)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

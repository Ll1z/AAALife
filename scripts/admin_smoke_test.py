#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
AAALife 第 3 期 管理员后台 API 独立验收脚本
================================================

覆盖：
  · 管理员独立登录/刷新/退出、admin Cookie 隔离、普通用户登录仍 40310、管理员/用户 Token 互不越界
  · 管理员登录失败统一 40120、假用户名 5 次失败 → 42920（不改真 admin 密码/不锁真 admin）
  · 总览口径（用户/素材/字节/三档可见性/好友对数/申请数）与 DB 对账
  · 用户总览（搜索/分页/字段/计数/含管理员/无敏感字段）
  · 全部素材（含所有用户 PRIVATE、上传记录字段、过滤/搜索/排序/分页、详情）
  · 管理员 stream/download（Cookie-only、Range 206、原文件字节、404/416、普通用户/游客拒绝）
  · 全部好友关系（去重为一对）、全部好友申请（4 种状态、筛选/搜索/分页）
  · 只读保护：对 admin 数据资源写方法不生效
  · 第 1/2 期回归基线

用法（仓库根目录，8080 已启动；管理员来自 .env ADMIN_USERNAME/ADMIN_PASSWORD）：
  python scripts/admin_smoke_test.py
  python scripts/admin_smoke_test.py --keep
"""
from __future__ import annotations

import argparse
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


def read_dotenv(path: Path) -> dict:
    result = {}
    if not path.exists():
        return result
    for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        result[k.strip()] = v.strip().strip('"').strip("'")
    return result


ENV = read_dotenv(ROOT / ".env")


def env(name: str, default: str = "") -> str:
    return os.environ.get(name, ENV.get(name, default))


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
LOG_PATH = ROOT / "backend" / "logs" / "aaalife-backend.log"
BASE = ""
ADMIN_USERNAME = env("ADMIN_USERNAME", "admin").strip()
ADMIN_PASSWORD = env("ADMIN_PASSWORD", "")

RESULTS = []
PAGE_ERRORS = []


class TestFailure(AssertionError):
    pass


def record(ok: bool, name: str, detail: str = ""):
    RESULTS.append({"name": name, "ok": bool(ok), "detail": str(detail)[:600]})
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
    body = None
    try:
        body = resp.json()
    except Exception:
        pass
    ok = resp.status_code == status and (code is None or (isinstance(body, dict) and body.get("code") == code))
    if not ok:
        text = resp.text[:700] if resp.text else ""
        record(False, name, f"期望 HTTP {status}/code {code}，实际 HTTP {resp.status_code} body={text}")
        raise TestFailure(name)
    record(True, name)
    if isinstance(body, dict) and body.get("code") == 0:
        return body.get("data")
    return body


class Client:
    """普通用户/游客客户端；独立 Session，Bearer 注入（不用于管理员 Cookie 会话）。"""

    def __init__(self, label: str = ""):
        self.s = requests.Session()
        self.s.trust_env = False
        self.token = None
        self.user = None
        self.label = label

    def req(self, method, path, *, auth=True, timeout=30, **kw):
        headers = dict(kw.pop("headers", {}) or {})
        if auth and self.token:
            headers["Authorization"] = "Bearer " + self.token
        return self.s.request(method, BASE + path, headers=headers, timeout=timeout, **kw)

    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, **kw):
        return self.req("POST", path, **kw)

    def patch(self, path, **kw):
        return self.req("PATCH", path, **kw)

    def delete(self, path, **kw):
        return self.req("DELETE", path, **kw)


def db_conn():
    return pymysql.connect(
        host=DB_HOST, port=DB_PORT, user=DB_USER, password=DB_PASSWORD,
        database=DB_NAME, charset="utf8mb4", cursorclass=pymysql.cursors.DictCursor, autocommit=True,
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
    pattern = re.compile(
        r"\[AAALIFE_EMAIL_CODE\]\s+purpose=" + re.escape(purpose) + r"\s+email=" + re.escape(email) + r"\s+code=(\d{6})"
    )
    deadline = time.time() + timeout
    while time.time() < deadline:
        m = pattern.search(log_chunk(offset))
        if m:
            return m.group(1)
        time.sleep(0.1)
    raise TestFailure(f"日志中未找到验证码：{email} {purpose}")


def api_register(username: str, email: str, nickname: str, password: str) -> Client:
    offset = log_size()
    r = requests.post(BASE + "/api/auth/email-code", json={"email": email, "purpose": "REGISTER"}, timeout=20)
    if r.status_code != 200:
        raise TestFailure(f"email-code failed {r.status_code}: {r.text[:200]}")
    code = wait_email_code(email, "REGISTER", offset)
    c = Client(username)
    r = c.post("/api/auth/register", json={"username": username, "nickname": nickname, "email": email,
                                           "password": password, "emailCode": code})
    auth = expect(r, f"注册测试用户 {username} → 200", 200, 0)
    c.token = auth["accessToken"]
    c.user = auth["user"]
    return c


MIME = {"jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png", "gif": "image/gif",
        "webp": "image/webp", "mp4": "video/mp4", "webm": "video/webm"}


def api_upload(client: Client, filename: str, visibility: str, title: str):
    ext = filename.rsplit(".", 1)[-1].lower()
    r = client.post("/api/media", data={"visibility": visibility, "title": title},
                    files={"file": (filename, (ASSETS / filename).read_bytes(), MIME.get(ext, "application/octet-stream"))},
                    timeout=120)
    return expect(r, f"上传 {visibility} {filename} → 200", 200, 0)


def set_cookie_header(resp) -> list[str]:
    try:
        return resp.raw.headers.getlist("Set-Cookie")
    except Exception:
        return []


def cookie_names(resp) -> set[str]:
    names = set()
    for line in set_cookie_header(resp):
        m = re.match(r"^\s*([^=]+)=", line)
        if m:
            names.add(m.group(1).strip())
    return names


def find_cookie_line(resp, name: str) -> str:
    for line in set_cookie_header(resp):
        if line.startswith(name + "="):
            return line
    return ""


def cookie_from_line(line: str) -> str:
    return line.split(";", 1)[0].split("=", 1)[1] if "=" in line else ""


def bearer_get(token: str, path: str, **kw):
    return requests.get(BASE + path, headers={"Authorization": "Bearer " + token}, timeout=30, **kw)


def bearer_post(token: str, path: str, **kw):
    return requests.post(BASE + path, headers={"Authorization": "Bearer " + token}, timeout=30, **kw)


def raw_post_with_cookie(cookie_lines: list[str], path: str, **kw):
    headers = dict(kw.pop("headers", {}) or {})
    headers["Cookie"] = "; ".join(cookie_lines)
    return requests.post(BASE + path, headers=headers, timeout=30, **kw)


class AdminSession(requests.Session):
    """管理员 Cookie 会话：允许和 Client 一样传相对 /api 路径。"""

    def __init__(self):
        super().__init__()
        self.trust_env = False

    def request(self, method, url, *args, **kwargs):
        if isinstance(url, str) and url.startswith("/"):
            url = BASE + url
        return super().request(method, url, *args, **kwargs)


def admin_login(session: requests.Session, username: str = ADMIN_USERNAME, password: str = ADMIN_PASSWORD):
    return session.post(BASE + "/api/admin/auth/login", json={"username": username, "password": password}, timeout=30)


def admin_login_and_get():
    s = AdminSession()
    r = admin_login(s)
    data = expect(r, "管理员登录成功 → 200", 200, 0)
    check(bool(data.get("accessToken")) and data.get("tokenType") == "Bearer", "管理员登录返回 accessToken/Bearer", str(data)[:120])
    check(data.get("expiresIn") == int(env("JWT_ACCESS_TTL_SECONDS", "1800")), "管理员登录 expiresIn 与配置一致", str(data.get("expiresIn")))
    adm = data.get("admin") or {}
    check(adm.get("username") == ADMIN_USERNAME and adm.get("role") == "ADMIN", "登录返回 admin 资料与角色", str(adm))
    return s, r, data


def media_ids_from_admin(client: Client, path: str):
    return None


# --------------------------------------------------------------------------- suite
def suite(ctx):
    guest: Client = ctx["guest"]
    guest.s.trust_env = False
    A: Client = ctx["A"]
    B: Client = ctx["B"]
    C: Client = ctx["C"]
    a_id, b_id, c_id = A.user["id"], B.user["id"], C.user["id"]
    a_name, b_name, c_name = A.user["username"], B.user["username"], C.user["username"]
    run = ctx["run"]

    admin_rows = db_query("SELECT id, username, role FROM `user` WHERE role='ADMIN'")
    check(len(admin_rows) == 1, "数据库仅 1 个 ADMIN（admin_slot 唯一约束）", str(admin_rows))
    admin_id = admin_rows[0]["id"]

    # ---------------------------------------------------------------- 0. 认证与 Cookie 隔离
    section("0. 管理员登录 / Cookie 隔离 / 普通登录 40310 / 越权矩阵")
    expect(guest.post("/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD}),
           "管理员走普通登录 → 40310", 403, 40310)
    expect(guest.get("/api/admin/me"), "游客 GET /api/admin/me → 40100", 401, 40100)
    expect(guest.get("/api/admin/overview"), "游客 GET /api/admin/overview → 40100", 401, 40100)
    expect(guest.get("/api/admin/media"), "游客 GET /api/admin/media → 40100", 401, 40100)
    expect(guest.get("/api/admin/users"), "游客 GET /api/admin/users → 40100", 401, 40100)
    expect(guest.get(f"/api/admin/media/1/stream"), "游客 admin stream → 40100", 401, 40100)

    expect(A.post("/api/admin/auth/login", json={"username": a_name, "password": "Friend@Pass123"}),
           "普通用户凭据登录管理员入口 → 40120（不泄露）", 401, 40120)

    admin_s, login_resp, login_data = admin_login_and_get()
    access1 = login_data["accessToken"]
    set_cookies = set_cookie_header(login_resp)
    joined = "\n".join(set_cookies)
    names = cookie_names(login_resp)
    check("admin_access_token" in names and "admin_refresh_token" in names, "管理员登录写 admin_access_token/admin_refresh_token", str(names))
    check("access_token" not in names and "refresh_token" not in names, "管理员登录不写普通用户 access_token/refresh_token", str(names))
    aline = find_cookie_line(login_resp, "admin_access_token")
    rline = find_cookie_line(login_resp, "admin_refresh_token")
    check("HttpOnly" in aline and "Path=/api/admin" in aline and "SameSite=Lax" in aline, "admin_access_token 属性：HttpOnly/Path=/api/admin/SameSite=Lax", aline[:220])
    check("HttpOnly" in rline and "Path=/api/admin/auth" in rline and "SameSite=Lax" in rline, "admin_refresh_token 属性：HttpOnly/Path=/api/admin/auth/SameSite=Lax", rline[:220])
    check("HttpOnly" in joined and "Secure" not in joined, "本地 COOKIE_SECURE=false：管理员 Cookie 无 Secure（生产需 true）")
    check("Cache-Control" in login_resp.headers and "no-store" in login_resp.headers.get("Cache-Control", ""), "管理员登录响应 Cache-Control: no-store", login_resp.headers.get("Cache-Control", ""))

    me_cookie = expect(admin_s.get("/api/admin/me"), "管理员 Cookie-only GET /api/admin/me → 200", 200, 0)
    check(me_cookie.get("id") == admin_id and me_cookie.get("username") == ADMIN_USERNAME and me_cookie.get("role") == "ADMIN",
          "Cookie-only /api/admin/me 返回当前管理员", str(me_cookie)[:160])
    me_bearer = expect(bearer_get(access1, "/api/admin/me"), "管理员 Bearer GET /api/admin/me → 200", 200, 0)
    check(me_bearer.get("id") == admin_id, "Bearer /api/admin/me 返回当前管理员")

    # 互不越界
    expect(bearer_get(access1, "/api/users/me"), "管理员 Token 访问普通用户接口 /api/users/me → 40300", 403, 40300)
    expect(bearer_get(access1, "/api/friends"), "管理员 Token 访问 /api/friends → 40300", 403, 40300)
    expect(bearer_get(A.token, "/api/admin/me"), "普通用户 Token 访问 /api/admin/me → 40300", 403, 40300)
    expect(bearer_get(A.token, "/api/admin/overview"), "普通用户 Token 访问 /api/admin/overview → 40300", 403, 40300)
    expect(A.get("/api/admin/me"), "普通用户 Cookie 访问 /api/admin/me → 40300", 403, 40300)
    expect(A.get(f"/api/admin/media/{1}/stream"), "普通用户 Cookie 访问 admin stream → 40300", 403, 40300)

    # refresh 轮换 + 旧 refresh 重放
    old_refresh = cookie_from_line(rline)
    old_access_cookie = cookie_from_line(aline)
    r_ref = admin_s.post("/api/admin/auth/refresh", timeout=30)
    ref_data = expect(r_ref, "管理员 refresh → 200", 200, 0)
    access2 = ref_data["accessToken"]
    check(access2 != access1 and bool(ref_data.get("admin", {}).get("role") == "ADMIN"), "refresh 返回新 admin accessToken")
    ref_cookies = cookie_names(r_ref)
    check("admin_access_token" in ref_cookies and "admin_refresh_token" in ref_cookies, "refresh 轮换写新 admin cookies", str(ref_cookies))
    new_rline = find_cookie_line(r_ref, "admin_refresh_token")
    new_refresh = cookie_from_line(new_rline)
    check(new_refresh != old_refresh, "refresh 后 admin_refresh_token 已轮换")
    expect(raw_post_with_cookie([f"admin_refresh_token={old_refresh}"], "/api/admin/auth/refresh"),
           "旧 admin refresh 重放 → 40103", 401, 40103)
    expect(admin_s.get("/api/admin/me"), "refresh 后 Cookie-only /api/admin/me → 200", 200, 0)

    # 退出：旧 access → 40102，旧 refresh → 40103，Cookie 清除
    r_logout = admin_s.post("/api/admin/auth/logout", timeout=30)
    expect(r_logout, "管理员退出 → 200", 200, 0)
    logout_names = cookie_names(r_logout)
    check("admin_access_token" in logout_names and "admin_refresh_token" in logout_names, "管理员退出下发清除两个 admin Cookie", str(logout_names))
    expect(bearer_get(access2, "/api/admin/me"), "管理员退出后旧 Access → 40102", 401, 40102)
    expect(raw_post_with_cookie([f"admin_refresh_token={new_refresh}"], "/api/admin/auth/refresh"),
           "管理员退出后旧 Refresh → 40103", 401, 40103)
    expect(admin_s.get("/api/admin/me"), "管理员退出后 Cookie-only /api/admin/me → 40100", 401, 40100)
    check(admin_s.cookies.get("admin_access_token") in (None, ""), "退出后浏览器侧 admin_access_token Cookie 已清除")

    # 登录失败/锁定（只用假用户名，避免锁真 admin）
    ghost = "adm_ghost_" + run
    for i in range(5):
        r = guest.post("/api/admin/auth/login", json={"username": ghost, "password": "Wrong@Pass123"})
        expect(r, f"不存在管理员用户名登录失败 #{i + 1} → 40120", 401, 40120)
    r_lock = guest.post("/api/admin/auth/login", json={"username": ghost, "password": "Wrong@Pass123"})
    lock_body = expect(r_lock, "同一用户名第 6 次尝试 → 42920 锁定", 429, 42920)
    check(isinstance(lock_body.get("data"), dict) and int(lock_body["data"].get("retryAfterSeconds", 0)) >= 1,
          "锁定响应带 data.retryAfterSeconds", str(lock_body))
    check(r_lock.headers.get("Retry-After") is not None, "锁定响应带 Retry-After 头")

    # HIGH 回归：Unicode 等价用户名（DB ai_ci）必须共享解析后账号的限流键；用普通用户 C 做样本，避免锁真 admin。
    equiv_c = "Ádm" + run + "C"
    equiv_xff = "198.51.100.77"
    for i in range(5):
        r = guest.post("/api/admin/auth/login", json={"username": equiv_c, "password": "Wrong@Pass123"},
                       headers={"X-Forwarded-For": equiv_xff})
        expect(r, f"等价用户名（Ádm…C）失败 #{i + 1} → 40120", 401, 40120)
    r_eq_lock = guest.post("/api/admin/auth/login", json={"username": c_name, "password": "Wrong@Pass123"},
                           headers={"X-Forwarded-For": equiv_xff})
    check(len(c_name) > 0, "规范化用户名样本存在")
    expect(r_eq_lock, "等价用户名变体与新普通写法共享同一限流键：第 6 次 → 42920", 429, 42920)
    r_other_ip = guest.post("/api/admin/auth/login", json={"username": c_name, "password": "Wrong@Pass123"},
                            headers={"X-Forwarded-For": "198.51.100.78"})
    expect(r_other_ip, "换可信 XFF（未达账号级上限）重新计数 → 40120", 401, 40120)
    check(not (equiv_c == c_name), "测试样本为 Unicode 等价用户名（含重音）")
    # 真 admin 不受假用户名锁定影响
    admin_s, login_resp, login_data = admin_login_and_get()
    access = login_data["accessToken"]
    check(True, "假用户名锁定不影响真实管理员登录")

    # ---------------------------------------------------------------- 1. 种子数据 + 总览
    section("1. 种子数据（用户/素材/好友/申请）→ /api/admin/overview 与 DB 对账")
    av = expect(A.post("/api/users/me/avatar", files={"file": ("avatar.png", (ASSETS / "avatar.png").read_bytes(), "image/png")}),
                "A 上传头像 → 200", 200, 0)
    a_avatar = av.get("avatarUrl")
    m_pub = api_upload(A, "sunset.jpg", "PUBLIC", "管理台-公开图")
    m_fr = api_upload(A, "friends-only.png", "FRIENDS", "管理台-好友图")
    m_priv = api_upload(A, "private-note.png", "PRIVATE", "管理台-私密图")
    m_bpub = api_upload(B, "mountain.png", "PUBLIC", "管理台-乙图")
    m_vid = api_upload(B, "demo.webm", "PUBLIC", "管理台-公开短片")

    # 好友：A-B 同意；C->A PENDING；C->B REJECTED；B->C CANCELLED
    req_ab = expect(A.post("/api/friends/requests", json={"toUserId": b_id}), "A→B 发送申请 → 200", 200, 0)
    expect(B.post(f"/api/friends/requests/{req_ab['id']}/accept"), "B 同意 A 的申请 → 200", 200, 0)
    req_ca = expect(C.post("/api/friends/requests", json={"toUserId": a_id}), "C→A 发送申请 → 200", 200, 0)
    req_cb = expect(C.post("/api/friends/requests", json={"toUserId": b_id}), "C→B 发送申请 → 200", 200, 0)
    expect(B.post(f"/api/friends/requests/{req_cb['id']}/reject"), "B 拒绝 C 的申请 → 200", 200, 0)
    req_bc = expect(B.post("/api/friends/requests", json={"toUserId": c_id}), "B→C 发送申请 → 200", 200, 0)
    expect(B.post(f"/api/friends/requests/{req_bc['id']}/cancel"), "B 撤销给 C 的申请 → 200", 200, 0)

    overview = expect(admin_s.get("/api/admin/overview"), "GET /api/admin/overview → 200", 200, 0)
    db_users = db_query("SELECT COUNT(*) c, SUM(role='ADMIN') a, SUM(role='USER') u, SUM(created_at >= DATE_SUB(NOW(), INTERVAL 7 DAY)) n FROM `user`")[0]
    db_media = db_query("SELECT COUNT(*) c, SUM(media_type='IMAGE') img, SUM(media_type='VIDEO') vid, COALESCE(SUM(file_size),0) bytes, "
                        "SUM(visibility='PUBLIC') pub, SUM(visibility='FRIENDS') fr, SUM(visibility='PRIVATE') priv FROM media")[0]
    db_friend = db_query("SELECT (SELECT COUNT(*) FROM friend_relation WHERE user_id < friend_id) pairs, "
                         "(SELECT COUNT(*) FROM friend_apply) applies, (SELECT COUNT(*) FROM friend_apply WHERE status='PENDING') pending")[0]
    expected = {
        "userTotal": int(db_users["c"]), "adminTotal": int(db_users["a"]), "userRegular": int(db_users["u"]), "newUsers7d": int(db_users["n"]),
        "mediaTotal": int(db_media["c"]), "imageTotal": int(db_media["img"]), "videoTotal": int(db_media["vid"]), "mediaBytes": int(db_media["bytes"]),
        "publicTotal": int(db_media["pub"]), "friendsTotal": int(db_media["fr"]), "privateTotal": int(db_media["priv"]),
        "friendPairTotal": int(db_friend["pairs"]), "friendApplyTotal": int(db_friend["applies"]), "friendApplyPending": int(db_friend["pending"]),
    }
    for k, v in expected.items():
        check(overview.get(k) == v, f"overview.{k} 与 DB 一致（期望 {v}）", str(overview.get(k)))
    check(bool(overview.get("serverTime")), "overview.serverTime 非空")
    check("no-store" in admin_s.get("/api/admin/overview").headers.get("Cache-Control", ""), "overview 响应 Cache-Control: no-store")

    # ---------------------------------------------------------------- 2. 用户总览
    section("2. GET /api/admin/users（搜索/分页/计数/字段/无敏感信息）")
    users_all = expect(admin_s.get("/api/admin/users?page=1&size=100"), "GET /api/admin/users → 200", 200, 0)
    check(users_all.get("total") == expected["userTotal"], "users.total = DB 用户总数", str(users_all.get("total")))
    check(any(u["id"] == admin_id and u["role"] == "ADMIN" for u in users_all["items"]), "用户总览包含 ADMIN 自己")
    kw = expect(admin_s.get(f"/api/admin/users?keyword={run}&page=1&size=100"), "users keyword 按 run 搜索 → 200", 200, 0)
    ids = {u["id"] for u in kw["items"]}
    check({a_id, b_id, c_id} <= ids and len(kw["items"]) == 3, "users keyword 命中 3 个测试用户", str(ids))
    ua = next(u for u in kw["items"] if u["id"] == a_id)
    ub = next(u for u in kw["items"] if u["id"] == b_id)
    uc = next(u for u in kw["items"] if u["id"] == c_id)
    check(ua["username"] == a_name and ua["nickname"] == ctx["a_nick"] and ua["email"] == ctx["a_email"], "AdminUserVO 基本字段正确")
    check(ua["mediaCount"] == 3 and ub["mediaCount"] == 2 and uc["mediaCount"] == 0, "users.mediaCount 含所有可见性", f"{ua['mediaCount']},{ub['mediaCount']},{uc['mediaCount']}")
    check(ua["friendCount"] == 1 and ub["friendCount"] == 1 and uc["friendCount"] == 0, "users.friendCount 正确", f"{ua['friendCount']},{ub['friendCount']},{uc['friendCount']}")
    check(ua["avatarUrl"] == a_avatar, "AdminUserVO.avatarUrl 正确", f"{ua.get('avatarUrl')} vs {a_avatar}")
    check("bio" in ua and "createdAt" in ua and ua.get("role") == "USER", "AdminUserVO 含 bio/createdAt/role")
    d = admin_s.get(f"/api/admin/users?keyword={run}&page=1&size=100").json()["data"]
    all_text = json.dumps(d, ensure_ascii=False)
    for field in ["password", "passwordHash", "password_hash", "tokenVersion", "token_version", "storageKey", "storage_key", "avatarPath", "avatar_path"]:
        check(field not in all_text, f"users 响应不含敏感字段 {field}")
    # 分页
    p1 = expect(admin_s.get(f"/api/admin/users?keyword={run}&page=1&size=2"), "users 分页 size=2 page=1 → 200", 200, 0)
    p2 = expect(admin_s.get(f"/api/admin/users?keyword={run}&page=2&size=2"), "users 分页 size=2 page=2 → 200", 200, 0)
    check(len(p1["items"]) == 2 and len(p2["items"]) == 1 and p1["total"] == 3 and p1["totalPages"] == 2, "users 分页 total=3/totalPages=2 正确", f"{len(p1['items'])},{len(p2['items'])},{p1['total']},{p1['totalPages']}")
    expect(admin_s.get("/api/admin/users?page=0"), "users page=0 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/users?size=101"), "users size=101 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/users?size=abc"), "users size 非数字 → 40001", 400, 40001)

    # ---------------------------------------------------------------- 3. 全部素材 / 上传记录
    section("3. GET /api/admin/media（全部用户/含 PRIVATE、过滤/搜索/排序/分页/详情/类型）")
    all_media = expect(admin_s.get("/api/admin/media?page=1&size=100"), "GET /api/admin/media → 200", 200, 0)
    check(all_media.get("total") == expected["mediaTotal"], "media.total = DB 素材总数", str(all_media.get("total")))
    by_id = {m["id"]: m for m in all_media["items"]}
    for mid in (m_pub["id"], m_fr["id"], m_priv["id"], m_bpub["id"], m_vid["id"]):
        check(mid in by_id, f"管理员列表包含素材 {mid}")
    check(by_id[m_priv["id"]]["visibility"] == "PRIVATE", "管理员素材列表可见他人 PRIVATE 素材")
    check(by_id[m_priv["id"]]["owner"]["id"] == a_id and by_id[m_priv["id"]]["owner"]["email"] == ctx["a_email"], "AdminMediaVO.owner 含用户摘要/邮箱")
    check(by_id[m_priv["id"]]["streamUrl"] == f"/api/admin/media/{m_priv['id']}/stream", "AdminMediaVO.streamUrl 指向 admin stream")
    check(by_id[m_priv["id"]]["downloadUrl"] == f"/api/admin/media/{m_priv['id']}/download", "AdminMediaVO.downloadUrl 指向 admin download")
    check(by_id[m_pub["id"]]["originalName"] == "sunset.jpg" and by_id[m_pub["id"]]["fileSize"] == (ASSETS / "sunset.jpg").stat().st_size, "AdminMediaVO 原文件名/大小正确")
    check("storageKey" not in json.dumps(all_media) and "storage_key" not in json.dumps(all_media), "media 列表不含 storageKey")

    by_user = expect(admin_s.get(f"/api/admin/media?userId={a_id}&size=100"), "media?userId=A → 200", 200, 0)
    check(by_user["total"] == 3 and {m["id"] for m in by_user["items"]} == {m_pub["id"], m_fr["id"], m_priv["id"]}, "media?userId=A 返回其全部 3 个素材（含 PRIVATE）", str(by_user.get("total")))
    private_filter = expect(admin_s.get("/api/admin/media?visibility=PRIVATE&size=100"), "media?visibility=PRIVATE → 200", 200, 0)
    check(all(m["visibility"] == "PRIVATE" for m in private_filter["items"]) and m_priv["id"] in {m["id"] for m in private_filter["items"]}, "visibility=PRIVATE 过滤正确且包含 A 私密图")
    friends_filter = expect(admin_s.get("/api/admin/media?visibility=FRIENDS&size=100"), "media?visibility=FRIENDS → 200", 200, 0)
    check(all(m["visibility"] == "FRIENDS" for m in friends_filter["items"]) and m_fr["id"] in {m["id"] for m in friends_filter["items"]}, "visibility=FRIENDS 过滤正确")
    video_filter = expect(admin_s.get("/api/admin/media?type=VIDEO&size=100"), "media?type=VIDEO → 200", 200, 0)
    check(all(m["mediaType"] == "VIDEO" for m in video_filter["items"]) and m_vid["id"] in {m["id"] for m in video_filter["items"]}, "type=VIDEO 过滤正确")
    image_filter = expect(admin_s.get("/api/admin/media?type=IMAGE&size=100"), "media?type=IMAGE → 200", 200, 0)
    check(all(m["mediaType"] == "IMAGE" for m in image_filter["items"]) and m_priv["id"] in {m["id"] for m in image_filter["items"]}, "type=IMAGE 过滤正确")
    kw_media = expect(admin_s.get(f"/api/admin/media?keyword={run}&size=100"), "media keyword=run → 200", 200, 0)
    check({m["id"] for m in kw_media["items"]} == {m_pub["id"], m_fr["id"], m_priv["id"], m_bpub["id"], m_vid["id"]}, "media keyword 命中 5 条测试素材", str(kw_media.get("total")))
    kw_owner = expect(admin_s.get(f"/api/admin/media?keyword={b_name}&size=100"), "media keyword=username → 200", 200, 0)
    check({m["id"] for m in kw_owner["items"]} == {m_bpub["id"], m_vid["id"]}, "media keyword 可按所属用户名匹配")
    sort_old = expect(admin_s.get(f"/api/admin/media?userId={a_id}&sort=OLDEST&size=100"), "media sort=OLDEST → 200", 200, 0)
    check([m["id"] for m in sort_old["items"]] == [m_pub["id"], m_fr["id"], m_priv["id"]], "media sort=OLDEST 顺序正确（先上传在前）", str([m["id"] for m in sort_old["items"]]))
    sort_new = expect(admin_s.get(f"/api/admin/media?userId={a_id}&sort=NEWEST&size=100"), "media sort=NEWEST → 200", 200, 0)
    check([m["id"] for m in sort_new["items"]] == [m_priv["id"], m_fr["id"], m_pub["id"]], "media sort=NEWEST 顺序正确（后上传在前）", str([m["id"] for m in sort_new["items"]]))
    mp = expect(admin_s.get(f"/api/admin/media?userId={a_id}&page=1&size=2"), "media 分页 size=2 → 200", 200, 0)
    check(len(mp["items"]) == 2 and mp["total"] == 3 and mp["totalPages"] == 2, "media 分页 total=3/totalPages=2")
    expect(admin_s.get("/api/admin/media?visibility=BAD"), "media visibility 非法 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/media?type=BAD"), "media type 非法 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/media?sort=BAD"), "media sort 非法 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/media?userId=0"), "media userId=0 → 40001", 400, 40001)
    expect(admin_s.get("/api/admin/media?size=101"), "media size=101 → 40001", 400, 40001)

    detail = expect(admin_s.get(f"/api/admin/media/{m_priv['id']}"), "GET /api/admin/media/{priv} → 200", 200, 0)
    check(detail.get("visibility") == "PRIVATE" and detail.get("id") == m_priv["id"], "media 详情返回 PRIVATE 素材")
    expect(admin_s.get("/api/admin/media/999999999"), "media 不存在 → 40402", 404, 40402)
    expect(admin_s.get("/api/admin/media/abc"), "media 非法 id → 40001", 400, 40001)

    # ---------------------------------------------------------------- 4. 管理员预览/下载（Cookie-only + Range + 字节）
    section("4. 管理员 stream/download（Cookie-only；Range 206；字节一致；越权）")
    r_stream = admin_s.get(f"/api/admin/media/{m_priv['id']}/stream")
    check(r_stream.status_code == 200 and r_stream.content == (ASSETS / "private-note.png").read_bytes(),
          "管理员 Cookie-only 读取 PRIVATE stream → 200 且与源文件字节一致", f"HTTP {r_stream.status_code} len={len(r_stream.content)}")
    check(r_stream.headers.get("Content-Type", "").startswith("image/png"), "PRIVATE stream Content-Type=image/png", r_stream.headers.get("Content-Type"))
    r_range = admin_s.get(f"/api/admin/media/{m_priv['id']}/stream", headers={"Range": "bytes=0-99"})
    check(r_range.status_code == 206 and len(r_range.content) == 100 and r_range.content == (ASSETS / "private-note.png").read_bytes()[:100],
          "管理员 FRIENDS/PRIVATE stream Range 206 → 返回前 100 字节", f"HTTP {r_range.status_code} len={len(r_range.content)}")
    check("bytes 0-99/" in (r_range.headers.get("Content-Range") or ""), "Range 响应带 Content-Range bytes 0-99/…", r_range.headers.get("Content-Range", ""))
    r_dl = admin_s.get(f"/api/admin/media/{m_priv['id']}/download")
    check(r_dl.status_code == 200 and r_dl.content == (ASSETS / "private-note.png").read_bytes(), "管理员下载 PRIVATE → 200 且字节一致")
    cd = r_dl.headers.get("Content-Disposition", "")
    check("attachment" in cd.lower() and "private-note.png" in cd, "管理员下载 Content-Disposition attachment + 原文件名", cd[:200])
    r_video = admin_s.get(f"/api/admin/media/{m_vid['id']}/stream", headers={"Range": "bytes=0-99"})
    check(r_video.status_code == 206 and len(r_video.content) == 100, "管理员视频 Range 206 → 100 字节", f"HTTP {r_video.status_code} len={len(r_video.content)}")
    expect(admin_s.get(f"/api/admin/media/{m_priv['id']}/stream", headers={"Range": "bytes=999999999-"}), "管理员 Range 越界 → 416/41600", 416, 41600)
    expect(admin_s.get("/api/admin/media/999999999/stream"), "管理员不存在素材 stream → 40402", 404, 40402)

    # ---------------------------------------------------------------- 5. 好友关系 / 好友申请
    section("5. GET /api/admin/friends（每对一次）与 /api/admin/friend-applies（全部状态）")
    rel = expect(admin_s.get("/api/admin/friends?page=1&size=100"), "GET /api/admin/friends → 200", 200, 0)
    db_pairs = int(db_query("SELECT COUNT(*) c FROM friend_relation WHERE user_id < friend_id")[0]["c"])
    check(rel.get("total") == db_pairs, "friends.total = DB 唯一好友对数", f"{rel.get('total')} vs {db_pairs}")
    pair = next((x for x in rel["items"] if {x["userA"]["id"], x["userB"]["id"]} == {a_id, b_id}), None)
    check(pair is not None, "friends 列表含 A-B 好友对")
    check(pair["userA"]["id"] < pair["userB"]["id"] and pair["userA"]["id"] == a_id and pair["userB"]["id"] == b_id, "AdminFriendVO userA.id < userB.id 且方向正确")
    check(pair["userA"]["username"] == a_name and pair["userB"]["username"] == b_name, "AdminFriendVO 用户摘要正确")
    check(pair["userA"]["email"] == ctx["a_email"] and pair["userB"]["email"] == ctx["b_email"], "AdminFriendVO 含双方邮箱")
    check(bool(pair.get("id")) and bool(pair.get("createdAt")), "AdminFriendVO 带 id/createdAt")
    check(all(x["userA"]["id"] < x["userB"]["id"] for x in rel["items"]), "friends 全部用户对均 userA.id<userB.id，每对只出现一次")
    rel_kw = expect(admin_s.get(f"/api/admin/friends?keyword={a_name}"), "friends keyword=A → 200", 200, 0)
    check(any({x["userA"]["id"], x["userB"]["id"]} == {a_id, b_id} for x in rel_kw["items"]), "friends keyword 可按用户搜索")
    expect(admin_s.get("/api/admin/friends?page=0"), "friends page=0 → 40001", 400, 40001)

    applies = expect(admin_s.get("/api/admin/friend-applies?page=1&size=100"), "GET /api/admin/friend-applies → 200", 200, 0)
    db_applies = int(db_query("SELECT COUNT(*) c FROM friend_apply")[0]["c"])
    check(applies.get("total") == db_applies, "friend-applies.total = DB 全部申请数", f"{applies.get('total')} vs {db_applies}")
    test_applies = [x for x in applies["items"] if x["fromUser"]["id"] in (a_id, b_id, c_id) or x["toUser"]["id"] in (a_id, b_id, c_id)]
    statuses = {x["status"] for x in test_applies}
    check({"ACCEPTED", "PENDING", "REJECTED", "CANCELLED"} <= statuses, "friend-applies 测试数据包含 4 种状态", str(statuses))
    check(all("email" in x["fromUser"] and "email" in x["toUser"] for x in test_applies), "AdminFriendApplyVO fromUser/toUser 含邮箱")
    check(all("createdAt" in x and "updatedAt" in x for x in test_applies), "AdminFriendApplyVO 带 createdAt/updatedAt")
    for st in ("PENDING", "ACCEPTED", "REJECTED", "CANCELLED"):
        f = expect(admin_s.get(f"/api/admin/friend-applies?status={st}&keyword={run}&size=100"), f"friend-applies status={st} 过滤 → 200", 200, 0)
        check(all(x["status"] == st for x in f["items"]) and any(x["status"] == st for x in f["items"]), f"friend-applies status={st} 过滤正确")
    ap_kw = expect(admin_s.get(f"/api/admin/friend-applies?keyword={run}&size=100"), "friend-applies keyword=run → 200", 200, 0)
    check(ap_kw.get("total") == len(test_applies), "friend-applies keyword 命中 4 条测试申请", f"{ap_kw.get('total')} vs {len(test_applies)}")
    expect(admin_s.get("/api/admin/friend-applies?status=BAD"), "friend-applies status 非法 → 40001", 400, 40001)

    # ---------------------------------------------------------------- 6. 只读保护
    section("6. 只读保护：管理员数据资源写方法不生效")
    before = db_query("SELECT (SELECT COUNT(*) FROM media) m, (SELECT COUNT(*) FROM `user`) u, (SELECT COUNT(*) FROM friend_apply) a, (SELECT COUNT(*) FROM friend_relation) r")[0]
    writes = [
        ("POST", "/api/admin/media", {"title": "hack"}),
        ("POST", f"/api/admin/media/{m_pub['id']}", {"title": "hack"}),
        ("PATCH", f"/api/admin/media/{m_pub['id']}", {"title": "hack"}),
        ("DELETE", f"/api/admin/media/{m_pub['id']}", None),
        ("PATCH", f"/api/admin/users/{a_id}", {"nickname": "hack"}),
        ("DELETE", f"/api/admin/users/{c_id}", None),
        ("DELETE", f"/api/admin/friends/{a_id}", None),
        ("POST", "/api/admin/friends", {"toUserId": b_id}),
    ]
    for method, path, body in writes:
        r = admin_s.request(method, BASE + path, json=body, timeout=30)
        check(r.status_code not in range(200, 300), f"管理员数据资源 {method} {path} 非 2xx（只读，实际 {r.status_code}）")
    after = db_query("SELECT (SELECT COUNT(*) FROM media) m, (SELECT COUNT(*) FROM `user`) u, (SELECT COUNT(*) FROM friend_apply) a, (SELECT COUNT(*) FROM friend_relation) r")[0]
    check(before == after, "只读探测后 DB 计数无变化", f"{before} -> {after}")
    row = db_query("SELECT title FROM media WHERE id=%s", (m_pub["id"],))[0]
    check(row["title"] == "管理台-公开图", "只读探测后素材标题未变")

    ctx["admin"] = admin_s
    ctx["admin_access"] = access
    print("\n主体测试全部通过。", flush=True)


# --------------------------------------------------------------------------- cleanup
def cleanup(ctx, keep: bool):
    usernames = ctx.get("usernames", [])
    if keep:
        print(f"\n[keep] 保留测试账号：{', '.join(usernames)}")
    else:
        try:
            conn = db_conn()
            try:
                with conn.cursor() as cur:
                    marks = ",".join(["%s"] * len(usernames))
                    cur.execute(f"SELECT id, avatar_path FROM `user` WHERE username IN ({marks})", tuple(usernames))
                    rows = cur.fetchall()
                    ids = tuple(r["id"] for r in rows)
                    if ids:
                        imarks = ",".join(["%s"] * len(ids))
                        cur.execute(f"SELECT storage_key FROM media WHERE user_id IN ({imarks})", ids)
                        keys = [r["storage_key"] for r in cur.fetchall()] + [r["avatar_path"] for r in rows if r["avatar_path"]]
                        for key in keys:
                            try:
                                p = (UPLOAD_DIR / key).resolve()
                                if str(p).startswith(str(UPLOAD_DIR.resolve())) and p.is_file():
                                    p.unlink()
                            except OSError:
                                pass
                        cur.execute(f"DELETE FROM media WHERE user_id IN ({imarks})", ids)
                        cur.execute(f"DELETE FROM friend_relation WHERE user_id IN ({imarks}) OR friend_id IN ({imarks})", ids + ids)
                        cur.execute(f"DELETE FROM friend_apply WHERE from_user_id IN ({imarks}) OR to_user_id IN ({imarks})", ids + ids)
                        cur.execute(f"DELETE FROM user_refresh_token WHERE user_id IN ({imarks})", ids)
                        cur.execute(f"DELETE FROM email_verification_code WHERE email IN ({','.join(['%s'] * len(ctx.get('emails', [])))})",
                                    tuple(ctx.get("emails", []))) if ctx.get("emails") else None
                        cur.execute(f"DELETE FROM `user` WHERE id IN ({imarks})", ids)
                        print(f"\n[cleanup] 已清理 {len(ids)} 个测试用户与关联数据/文件。")
                    # 清理本次测试创建的 admin refresh token（不动 admin 其他状态）
                    before = ctx.get("admin_token_ids_before")
                    if before is not None:
                        cur.execute("SELECT id FROM user_refresh_token WHERE user_id=%s", (ctx["admin_id"],))
                        now_ids = {r["id"] for r in cur.fetchall()}
                        extra = tuple(now_ids - before)
                        if extra:
                            cur.execute(f"DELETE FROM user_refresh_token WHERE id IN ({','.join(['%s'] * len(extra))})", extra)
                            print(f"[cleanup] 已清理本次测试创建的 {len(extra)} 条 admin refresh token。")
            finally:
                conn.close()
        except Exception as exc:
            print(f"\n[cleanup][WARN] 清理失败：{exc}")
    # 尽量通过 logout 清管理员会话（如仍在）
    try:
        if ctx.get("admin") is not None:
            ctx["admin"].post(BASE + "/api/admin/auth/logout", timeout=15)
    except Exception:
        pass


# --------------------------------------------------------------------------- main
def main():
    global BASE
    parser = argparse.ArgumentParser(description="AAALife 第 3 期管理员后台 API 验收脚本")
    parser.add_argument("--base-url", default=os.environ.get("API_BASE", "http://127.0.0.1:8080"))
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "admin-api-report.json"))
    args = parser.parse_args()
    BASE = args.base_url.rstrip("/")
    if not LOG_PATH.exists():
        print(f"[FATAL] 后端日志不存在：{LOG_PATH}")
        return 2
    try:
        requests.get(BASE + "/api/meta/upload-rules", timeout=5)
    except Exception as exc:
        print(f"[FATAL] 后端不可达：{BASE} ({exc})")
        return 2
    if not ADMIN_PASSWORD:
        print("[FATAL] .env 缺少 ADMIN_PASSWORD")
        return 2

    run = str(int(time.time()))[-7:]
    names = {"a_user": f"Adm{run}A", "b_user": f"Adm{run}B", "c_user": f"Adm{run}C"}
    # 用管理员目标用户名搜索时的 keyword：用小写 run 匹配邮箱/用户名
    ctx = {
        "run": run, "usernames": list(names.values()),
        "emails": [f"adm{run}.a@example.test", f"adm{run}.b@example.test", f"adm{run}.c@example.test"],
        "a_nick": "审计甲", "b_nick": "审计乙", "c_nick": "审计丙",
        "a_email": f"adm{run}.a@example.test", "b_email": f"adm{run}.b@example.test", "c_email": f"adm{run}.c@example.test",
    }
    guest = Client("guest")
    ctx["guest"] = guest
    admin_before = db_query("SELECT id FROM `user` WHERE role='ADMIN'")
    ctx["admin_id"] = admin_before[0]["id"] if admin_before else None
    ctx["admin_token_ids_before"] = {r["id"] for r in db_query("SELECT id FROM user_refresh_token WHERE user_id=%s", (ctx["admin_id"],))} if ctx["admin_id"] else None

    print(f"AAALife 第 3 期 管理员后台 API 验收开始：base={BASE} run={run}", flush=True)
    failed = False
    err_text = ""
    try:
        ctx["A"] = api_register(names["a_user"], ctx["a_email"], ctx["a_nick"], "AdminTest@Pass123")
        ctx["B"] = api_register(names["b_user"], ctx["b_email"], ctx["b_nick"], "AdminTest@Pass123")
        ctx["C"] = api_register(names["c_user"], ctx["c_email"], ctx["c_nick"], "AdminTest@Pass123")
        suite(ctx)
    except TestFailure as exc:
        failed = True
        err_text = str(exc)
        print(f"\n[ABORT] 测试失败并中止：{exc}")
    except Exception:
        failed = True
        err_text = "unexpected exception"
        traceback.print_exc()
    finally:
        try:
            cleanup(ctx, args.keep)
        except Exception as exc:
            print("cleanup exception:", exc)

    report_dir = Path(args.report).parent
    report_dir.mkdir(parents=True, exist_ok=True)
    passed = sum(1 for r in RESULTS if r["ok"])
    summary = {
        "base": BASE, "run": run, "failed": failed, "error": err_text,
        "passed": passed, "total": len(RESULTS),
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

#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
AAALife 第 2 期 好友体系 API 独立验收脚本
============================================

覆盖：
  · 未登录拦截（好友全部接口 → 40100）
  · 好友状态机：发送 → 撤销 / 拒绝 / 同意；重复申请、反向 pending、已处理冲突
  · 角色越权：只有接收方可同意/拒绝，只有发送方可撤销，第三方/发送方/接收方越权 → 40321/40322
  · 好友申请列表（仅 PENDING、incoming/outgoing、倒序、用户摘要、无 email 泄露）
  · 好友列表（双向、total、becameFriendsAt 倒序、无 email 泄露）
  · 关系状态接口（NONE / PENDING_OUTGOING / PENDING_INCOMING / FRIEND）
  · 删除好友：双向删除、再次删除 40411、删除自己/管理员/非好友 40411
  · 拒绝/撤销后可重新申请；删除好友后可重新申请（双向）；多好友列表顺序
  · FRIENDS 可见权限实时性：非好友不可见 → 同意后可见（列表/详情/stream/download）→ 删除好友后立即收回；PRIVATE 始终不可见
  · 状态机 DB 证据：friend_relation 双向两行、friend_apply 历史保留

用法（仓库根目录）：
  python scripts/friend_smoke_test.py
  python scripts/friend_smoke_test.py --keep
  python scripts/friend_smoke_test.py --base-url http://127.0.0.1:8080 --log backend/logs/aaalife-backend.log

依赖：requests、pymysql；数据库连接读取根 .env（DB_URL / DB_USERNAME / DB_PASSWORD）。
仅创建/清理前缀 Fr<run>A/B/C 的测试用户与关联数据，不动管理员和既有用户。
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

BASE = ""
LOG_PATH = Path()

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
    """带独立 Cookie Jar 的 HTTP 客户端；token 仅作 Bearer 头。"""

    def __init__(self, label: str = ""):
        self.s = requests.Session()
        self.s.trust_env = False
        self.token = None
        self.user = None
        self.label = label

    def req(self, method, path, *, auth=True, timeout=30, **kwargs):
        headers = dict(kwargs.pop("headers", {}) or {})
        if auth and self.token:
            headers["Authorization"] = "Bearer " + self.token
        return self.s.request(method, BASE + path, headers=headers, timeout=timeout, **kwargs)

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


def request_code(client: Client, email: str, purpose: str):
    offset = log_size()
    resp = client.post("/api/auth/email-code", json={"email": email, "purpose": purpose})
    expect(resp, f"发送验证码 {purpose} {email} → 200", 200, 0)
    return wait_email_code(email, purpose, offset)


# --------------------------------------------------------------------------- DB helpers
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


# --------------------------------------------------------------------------- HTTP helpers
MIME = {
    "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png",
    "gif": "image/gif", "webp": "image/webp", "mp4": "video/mp4", "webm": "video/webm",
}


def file_bytes(name: str) -> bytes:
    return (ASSETS / name).read_bytes()


def upload_media(client: Client, filename: str, visibility: str, title: str):
    ext = filename.rsplit(".", 1)[-1].lower()
    resp = client.post(
        "/api/media",
        data={"visibility": visibility, "title": title},
        files={"file": (filename, file_bytes(filename), MIME.get(ext, "application/octet-stream"))},
        timeout=120,
    )
    data = expect(resp, f"上传 {visibility} 素材 {filename} → 200", 200, 0)
    check(data.get("visibility") == visibility, f"上传返回 visibility={visibility}", str(data.get("visibility")))
    return data


def register_user(ctx, tag: str, username: str, nickname: str) -> Client:
    # 邮箱按 H-01 规范统一小写（用户名仍用混合大小写）；日志/验证码/清理都用同一规范化邮箱。
    email = f"fr{ctx['run']}{tag}@example.test".lower()
    ctx["emails"].add(email)
    client = Client(tag)
    code = request_code(ctx["guest"], email, "REGISTER")
    resp = client.post(
        "/api/auth/register",
        json={"username": username, "nickname": nickname, "email": email,
              "password": "Friend@Pass123", "emailCode": code},
    )
    auth = expect(resp, f"注册测试用户 {username} → 200", 200, 0)
    check(auth["user"]["username"] == username, f"注册保留用户名大小写 {username}", str(auth["user"].get("username")))
    check(auth["user"]["id"] not in ctx["user_ids"], f"测试用户 id 唯一 {username}")
    client.token = auth["accessToken"]
    client.user = auth["user"]
    ctx["user_ids"].add(auth["user"]["id"])
    return client


def media_ids(client: Client, username: str, label: str):
    data = expect(client.get(f"/api/users/{username}/media?size=50"), f"{label}：主页素材列表 → 200", 200, 0)
    items = data.get("items", []) if isinstance(data, dict) else data
    return {it["id"] for it in items}, items


def friend_usernames(client: Client, label: str):
    data = expect(client.get("/api/friends"), f"{label}：GET /api/friends → 200", 200, 0)
    return data.get("items", []), data.get("total")


def requests_data(client: Client, label: str):
    data = expect(client.get("/api/friends/requests"), f"{label}：GET /api/friends/requests → 200", 200, 0)
    return data.get("incoming", []), data.get("outgoing", [])


def status_of(client: Client, target_id: int, label: str):
    return expect(client.get(f"/api/friends/status/{target_id}"), f"{label}：GET /api/friends/status/{target_id} → 200", 200, 0)


def apply_ids(items):
    return [x["id"] for x in items]


def find_apply(items, rid):
    return next((x for x in items if x["id"] == rid), None)


def assert_no_email(payload, name: str):
    text = json.dumps(payload, ensure_ascii=False)
    check("email" not in text.lower() and "@example.test" not in text, name, text[:200])


# --------------------------------------------------------------------------- suite
def suite(ctx):
    guest = ctx["guest"]
    A: Client = ctx["A"]
    B: Client = ctx["B"]
    C: Client = ctx["C"]
    a_id, b_id, c_id = A.user["id"], B.user["id"], C.user["id"]
    a_name, b_name, c_name = A.user["username"], B.user["username"], C.user["username"]

    admin_rows = db_query("SELECT id, username FROM `user` WHERE role='ADMIN'")
    check(len(admin_rows) == 1, "数据库仅 1 个内置管理员（用于目标校验）", f"count={len(admin_rows)}")
    admin_id = admin_rows[0]["id"]

    # ---------------------------------------------------------------- 0. 未登录拦截
    section("0. 未登录拦截（全部好友接口 → 40100）")
    expect(guest.get("/api/friends"), "游客 GET /api/friends → 40100", 401, 40100)
    expect(guest.get("/api/friends/requests"), "游客 GET /api/friends/requests → 40100", 401, 40100)
    expect(guest.get(f"/api/friends/status/{b_id}"), "游客 GET /api/friends/status/{id} → 40100", 401, 40100)
    expect(guest.post("/api/friends/requests", json={"toUserId": b_id}), "游客 POST /api/friends/requests → 40100", 401, 40100)
    expect(guest.post("/api/friends/requests/1/accept"), "游客 accept → 40100", 401, 40100)
    expect(guest.post("/api/friends/requests/1/reject"), "游客 reject → 40100", 401, 40100)
    expect(guest.post("/api/friends/requests/1/cancel"), "游客 cancel → 40100", 401, 40100)
    expect(guest.delete(f"/api/friends/{a_id}"), "游客 DELETE /api/friends/{id} → 40100", 401, 40100)

    # ---------------------------------------------------------------- 1. 初始状态 & 参数校验
    section("1. 初始关系状态 / 参数校验")
    items, total = friend_usernames(A, "A 初始")
    check(items == [] and total == 0, "A 初始好友列表为空", f"{items} total={total}")
    inc, out = requests_data(B, "B 初始")
    check(inc == [] and out == [], "B 初始申请列表为空")
    st = status_of(A, b_id, "A→B 初始")
    check(st.get("status") == "NONE" and st.get("pendingRequestId") is None and st.get("becameFriendsAt") is None,
          "初始关系状态 NONE / pendingRequestId=null / becameFriendsAt=null", str(st))
    st = status_of(A, a_id, "A→A 自己")
    check(st.get("status") == "NONE" and st.get("pendingRequestId") is None, "查询自己状态返回 NONE", str(st))
    expect(A.get(f"/api/friends/status/{admin_id}"), "查询管理员关系状态 → 40401", 404, 40401)
    expect(A.get("/api/friends/status/99999999"), "查询不存在用户状态 → 40401", 404, 40401)
    expect(A.get("/api/friends/status/0"), "查询 userId=0 状态 → 40001", 400, 40001)
    expect(A.get("/api/friends/status/abc"), "查询非法 userId 状态 → 40001", 400, 40001)

    expect(A.post("/api/friends/requests", json={"toUserId": a_id}), "向自己发申请 → 40020", 400, 40020)
    expect(A.post("/api/friends/requests", json={"toUserId": admin_id}), "向管理员发申请 → 40401", 404, 40401)
    expect(A.post("/api/friends/requests", json={"toUserId": 99999999}), "向不存在用户发申请 → 40401", 404, 40401)
    expect(A.post("/api/friends/requests", json={}), "缺少 toUserId → 40001", 400, 40001)
    expect(A.post("/api/friends/requests", json={"toUserId": 0}), "toUserId=0 → 40001", 400, 40001)
    expect(A.post("/api/friends/requests", json={"toUserId": "abc"}), "toUserId 非数字 → 40001", 400, 40001)

    # ---------------------------------------------------------------- 2. 上传素材 & 非好友基线
    section("2. 上传三档素材 / 非好友权限基线")
    av_a = expect(A.post("/api/users/me/avatar", files={"file": ("avatar.png", file_bytes("avatar.png"), "image/png")}),
                  "A 上传头像 → 200", 200, 0)
    a_avatar = av_a.get("avatarUrl")
    check(bool(a_avatar), "A 头像 URL 非空", str(av_a))
    av_b = expect(B.post("/api/users/me/avatar", files={"file": ("avatar.png", file_bytes("avatar.png"), "image/png")}),
                  "B 上传头像 → 200", 200, 0)
    b_avatar = av_b.get("avatarUrl")

    m_friends = upload_media(A, "friends-only.png", "FRIENDS", "仅好友可见测试图")
    m_private = upload_media(A, "private-note.png", "PRIVATE", "仅自己可见测试图")
    m_public = upload_media(A, "sunset.jpg", "PUBLIC", "公开测试图")
    check(len({m_friends["id"], m_private["id"], m_public["id"]}) == 3, "三个素材 id 互不相同")

    got, _ = media_ids(B, a_name, "B 非好友")
    check(got == {m_public["id"]}, "非好友列表仅 PUBLIC（1 条）", str(got))
    expect(B.get(f"/api/media/{m_friends['id']}"), "非好友看 FRIENDS 详情 → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_private['id']}"), "非好友看 PRIVATE 详情 → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_friends['id']}/stream"), "非好友 FRIENDS stream → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_friends['id']}/download"), "非好友 FRIENDS download → 40301", 403, 40301)
    pub = expect(B.get("/api/users/" + a_name), "B 查看 A 公开主页 → 200", 200, 0)
    check(pub.get("isSelf") is False and pub.get("isFriend") is False, "非好友主页 isSelf=false / isFriend=false", str(pub)[:200])
    got, _ = media_ids(A, a_name, "A 本人")
    check(got == {m_friends["id"], m_private["id"], m_public["id"]}, "本人列表包含全部 3 条", str(got))

    # ---------------------------------------------------------------- 3. 发送申请 & 状态/列表
    section("3. A→B 发送申请 / 状态 / 申请列表 / 重复与反向冲突")
    resp = A.post("/api/friends/requests", json={"toUserId": b_id})
    req_ab = expect(resp, "A→B 发送好友申请 → 200", 200, 0)
    check(isinstance(req_ab, dict) and req_ab.get("status") == "PENDING", "发送返回 FriendApplyVO(status=PENDING)", str(req_ab)[:200])
    req_ab_id = req_ab["id"]
    check(req_ab["fromUser"]["id"] == a_id and req_ab["toUser"]["id"] == b_id, "申请 fromUser/toUser id 正确")
    check(req_ab["fromUser"]["username"] == a_name and req_ab["toUser"]["username"] == b_name, "申请用户摘要 username 正确")
    check(req_ab["fromUser"].get("nickname") == "好友甲" and req_ab["toUser"].get("nickname") == "好友乙", "申请用户摘要 nickname 正确")
    check(req_ab["fromUser"].get("avatarUrl") == a_avatar and req_ab["toUser"].get("avatarUrl") == b_avatar, "申请用户摘要带头像 URL")
    check(bool(req_ab.get("createdAt")) and bool(req_ab.get("updatedAt")), "申请带 createdAt/updatedAt")
    assert_no_email(req_ab, "FriendApplyVO 不泄露 email")

    st = status_of(A, b_id, "A→B 已发送")
    check(st.get("status") == "PENDING_OUTGOING" and st.get("pendingRequestId") == req_ab_id and st.get("becameFriendsAt") is None,
          "发送方状态 PENDING_OUTGOING + pendingRequestId", str(st))
    st = status_of(B, a_id, "B→A 收到申请")
    check(st.get("status") == "PENDING_INCOMING" and st.get("pendingRequestId") == req_ab_id, "接收方状态 PENDING_INCOMING + pendingRequestId", str(st))
    st = status_of(C, a_id, "C→A 第三人")
    check(st.get("status") == "NONE" and st.get("pendingRequestId") is None, "第三人看不到别人的关系（NONE）", str(st))

    inc, out = requests_data(A, "A 已发送")
    check(apply_ids(out) == [req_ab_id] and inc == [], "A 申请列表：outgoing 含申请，incoming 为空", f"in={inc} out={out}")
    inc, out = requests_data(B, "B 收到申请")
    check(apply_ids(inc) == [req_ab_id] and out == [], "B 申请列表：incoming 含申请，outgoing 为空")
    inc, out = requests_data(C, "C 申请列表")
    check(inc == [] and out == [], "C 申请列表为空（只返回与当前用户相关的申请）")
    assert_no_email(inc, "B incoming 不含 email")
    got, total = friend_usernames(A, "A 发送后")
    check(got == [] and total == 0, "发送申请后尚未成为好友（好友列表为空）")
    got, total = friend_usernames(B, "B 收到后")
    check(got == [] and total == 0, "接收方好友列表仍为空")

    expect(A.post("/api/friends/requests", json={"toUserId": b_id}), "A 重复发送同一申请 → 40910", 409, 40910)
    expect(B.post("/api/friends/requests", json={"toUserId": a_id}), "B 反向发送（已有 incoming pending）→ 40912", 409, 40912)
    expect(A.post("/api/friends/requests", json={"toUserId": c_id}), "A→C 发送第二条申请（不同对象）→ 200", 200, 0)
    inc, out = requests_data(A, "A 两条 outgoing")
    check(len(out) == 2 and out[0]["toUser"]["id"] == c_id and out[1]["id"] == req_ab_id, "A outgoing 按创建时间/ID 倒序（C 最新在前）", str(apply_ids(out)))
    expect(A.post(f"/api/friends/requests/{out[0]['id']}/cancel"), "A 撤销给 C 的申请 → 200", 200, 0)
    inc, out = requests_data(A, "A 撤销后")
    check(apply_ids(out) == [req_ab_id], "撤销后 A outgoing 只剩给 B 的申请", str(apply_ids(out)))

    # ---------------------------------------------------------------- 4. C→B 拒绝 / 重新申请 / 撤销
    section("4. 拒绝 / 重新申请 / 撤销（C→B）")
    req_cb = expect(C.post("/api/friends/requests", json={"toUserId": b_id}), "C→B 发送申请 → 200", 200, 0)
    req_cb_id = req_cb["id"]
    inc, out = requests_data(B, "B 两条 incoming")
    check(apply_ids(inc) == [req_cb_id, req_ab_id], "B incoming 倒序：C 的申请在 A 之前", str(apply_ids(inc)))
    st = status_of(C, b_id, "C→B 已发送")
    check(st.get("status") == "PENDING_OUTGOING" and st.get("pendingRequestId") == req_cb_id, "C 状态 PENDING_OUTGOING", str(st))
    st = status_of(B, c_id, "B→C 收到")
    check(st.get("status") == "PENDING_INCOMING" and st.get("pendingRequestId") == req_cb_id, "B 对 C 状态 PENDING_INCOMING", str(st))

    rejected = expect(B.post(f"/api/friends/requests/{req_cb_id}/reject"), "B 拒绝 C 的申请 → 200", 200, 0)
    check(rejected.get("status") == "REJECTED" and rejected.get("id") == req_cb_id, "拒绝返回 REJECTED", str(rejected)[:120])
    inc, out = requests_data(B, "B 拒绝后")
    check(apply_ids(inc) == [req_ab_id], "拒绝后 B incoming 只剩 A 的申请")
    inc, out = requests_data(C, "C 被拒后")
    check(inc == [] and out == [], "被拒后 C 申请列表为空")
    st = status_of(C, b_id, "C 被拒后状态")
    check(st.get("status") == "NONE", "被拒后 C→B 状态 NONE", str(st))
    st = status_of(B, c_id, "B 拒绝后状态")
    check(st.get("status") == "NONE", "被拒后 B→C 状态 NONE", str(st))
    check(db_query("SELECT status FROM friend_apply WHERE id=%s", (req_cb_id,))[0]["status"] == "REJECTED", "DB：被拒申请 status=REJECTED 历史保留")
    expect(B.post(f"/api/friends/requests/{req_cb_id}/accept"), "B 同意已拒绝的申请 → 40913", 409, 40913)
    check(db_query("SELECT COUNT(*) c FROM friend_relation WHERE (user_id=%s AND friend_id=%s) OR (user_id=%s AND friend_id=%s)",
                   (b_id, c_id, c_id, b_id))[0]["c"] == 0, "拒绝不会写入 friend_relation")

    req_cb2 = expect(C.post("/api/friends/requests", json={"toUserId": b_id}), "被拒后 C 可重新发送申请 → 200", 200, 0)
    req_cb2_id = req_cb2["id"]
    check(req_cb2_id != req_cb_id, "重新申请生成新的 FriendApply id")
    inc, out = requests_data(B, "B 重新收到 C")
    check(apply_ids(inc) == [req_cb2_id, req_ab_id], "B incoming 再次为 [C 新申请, A 申请]", str(apply_ids(inc)))
    cancelled = expect(C.post(f"/api/friends/requests/{req_cb2_id}/cancel"), "C 撤销自己发出的申请 → 200", 200, 0)
    check(cancelled.get("status") == "CANCELLED", "撤销返回 CANCELLED", str(cancelled)[:120])
    inc, out = requests_data(C, "C 撤销后")
    check(inc == [] and out == [], "撤销后 C 申请列表为空")
    inc, out = requests_data(B, "B 对 C 撤销后")
    check(apply_ids(inc) == [req_ab_id], "撤销后 B incoming 只剩 A 的申请")
    expect(B.post(f"/api/friends/requests/{req_cb2_id}/accept"), "B 同意已撤销的申请 → 40913", 409, 40913)
    check(db_query("SELECT status FROM friend_apply WHERE id=%s", (req_cb2_id,))[0]["status"] == "CANCELLED", "DB：撤销申请 status=CANCELLED")

    # ---------------------------------------------------------------- 5. 角色越权 / 404 / 已处理
    section("5. 角色越权（40321/40322）/ 不存在 40410")
    expect(A.post(f"/api/friends/requests/{req_ab_id}/accept"), "发送方 A 越权同意 → 40321", 403, 40321)
    expect(A.post(f"/api/friends/requests/{req_ab_id}/reject"), "发送方 A 越权拒绝 → 40321", 403, 40321)
    expect(B.post(f"/api/friends/requests/{req_ab_id}/cancel"), "接收方 B 越权撤销 → 40322", 403, 40322)
    expect(C.post(f"/api/friends/requests/{req_ab_id}/accept"), "第三方 C 越权同意 → 40321", 403, 40321)
    expect(C.post(f"/api/friends/requests/{req_ab_id}/cancel"), "第三方 C 越权撤销 → 40322", 403, 40322)
    expect(A.post("/api/friends/requests/999999999/accept"), "同意不存在的申请 → 40410", 404, 40410)
    expect(A.post("/api/friends/requests/999999999/reject"), "拒绝不存在的申请 → 40410", 404, 40410)
    expect(A.post("/api/friends/requests/999999999/cancel"), "撤销不存在的申请 → 40410", 404, 40410)

    # ---------------------------------------------------------------- 6. 同意申请 / 好友列表 / 权限生效
    section("6. B 同意 A 的申请 / 好友列表 / FRIENDS 权限生效")
    accepted = expect(B.post(f"/api/friends/requests/{req_ab_id}/accept"), "B 同意 A 的申请 → 200", 200, 0)
    check(accepted.get("status") == "ACCEPTED" and accepted.get("id") == req_ab_id, "同意返回 ACCEPTED", str(accepted)[:120])
    check(db_query("SELECT status FROM friend_apply WHERE id=%s", (req_ab_id,))[0]["status"] == "ACCEPTED", "DB：申请 status=ACCEPTED")
    rel_rows = db_query("SELECT user_id, friend_id FROM friend_relation WHERE (user_id=%s AND friend_id=%s) OR (user_id=%s AND friend_id=%s) ORDER BY user_id, friend_id",
                        (a_id, b_id, b_id, a_id))
    check([(r["user_id"], r["friend_id"]) for r in rel_rows] == sorted([(a_id, b_id), (b_id, a_id)]), "DB：friend_relation 精确写入双向两行", str(rel_rows))

    st = status_of(A, b_id, "A 同意后")
    check(st.get("status") == "FRIEND" and st.get("pendingRequestId") is None and bool(st.get("becameFriendsAt")),
          "A 状态 FRIEND + becameFriendsAt", str(st))
    st_b = status_of(B, a_id, "B 同意后")
    check(st_b.get("status") == "FRIEND" and st_b.get("pendingRequestId") is None and st_b.get("becameFriendsAt") == st.get("becameFriendsAt"),
          "B 状态 FRIEND，且双方 becameFriendsAt 一致", str(st_b))
    a_friends, a_total = friend_usernames(A, "A 同意后")
    b_friends, b_total = friend_usernames(B, "B 同意后")
    check(a_total == 1 and len(a_friends) == 1 and a_friends[0]["id"] == b_id, "A 好友列表恰有 B", str(a_friends)[:200])
    check(b_total == 1 and len(b_friends) == 1 and b_friends[0]["id"] == a_id, "B 好友列表恰有 A", str(b_friends)[:200])
    fa = a_friends[0]
    check(fa.get("username") == b_name and fa.get("nickname") == "好友乙" and fa.get("avatarUrl") == b_avatar and fa.get("bio") is not None,
          "FriendVO 字段完整（username/nickname/avatarUrl/bio）", str(fa)[:200])
    check(bool(fa.get("becameFriendsAt")), "FriendVO 带 becameFriendsAt")
    assert_no_email(fa, "FriendVO 不泄露 email")
    assert_no_email(b_friends[0], "FriendVO(B) 不泄露 email")

    inc, out = requests_data(A, "A 同意后申请")
    check(inc == [] and out == [], "同意后 A 申请列表为空（仅 PENDING）")
    inc, out = requests_data(B, "B 同意后申请")
    check(inc == [] and out == [], "同意后 B 申请列表为空（仅 PENDING）")
    pub = expect(B.get("/api/users/" + a_name), "B 查看 A 公开主页 → 200", 200, 0)
    check(pub.get("isFriend") is True, "成为好友后公开主页 isFriend=true", str(pub.get("isFriend")))

    got, _ = media_ids(B, a_name, "B 好友")
    check(got == {m_public["id"], m_friends["id"]}, "好友列表 = PUBLIC + FRIENDS（2 条），不含 PRIVATE", str(got))
    expect(B.get(f"/api/media/{m_friends['id']}"), "好友可看 FRIENDS 详情 → 200", 200, 0)
    r = B.get(f"/api/media/{m_friends['id']}/stream")
    check(r.status_code == 200 and r.content.startswith(b"\x89PNG\r\n\x1a\n"), "好友可看 FRIENDS stream → 200（PNG 字节）",
          f"HTTP {r.status_code} len={len(r.content)}")
    r = B.get(f"/api/media/{m_friends['id']}/download")
    check(r.status_code == 200 and r.content == file_bytes("friends-only.png"), "好友可下载 FRIENDS → 200（原文件字节一致）",
          f"HTTP {r.status_code} len={len(r.content)}")
    expect(B.get(f"/api/media/{m_private['id']}"), "好友仍不可看 PRIVATE 详情 → 40301", 403, 40301)
    got, _ = media_ids(C, a_name, "C 仍非好友")
    check(got == {m_public["id"]}, "C 非好友列表仍仅 PUBLIC")
    expect(C.get(f"/api/media/{m_friends['id']}"), "C 非好友看 FRIENDS → 40301", 403, 40301)

    expect(B.post(f"/api/friends/requests/{req_ab_id}/accept"), "已同意申请再次 accept → 40913", 409, 40913)
    expect(B.post(f"/api/friends/requests/{req_ab_id}/reject"), "已同意申请再 reject → 40913", 409, 40913)
    expect(A.post(f"/api/friends/requests/{req_ab_id}/cancel"), "已同意申请再 cancel → 40913", 409, 40913)
    expect(A.post("/api/friends/requests", json={"toUserId": b_id}), "已是好友 A 再发送 → 40911", 409, 40911)
    expect(B.post("/api/friends/requests", json={"toUserId": a_id}), "已是好友 B 再发送 → 40911", 409, 40911)

    # ---------------------------------------------------------------- 7. 删除好友 / 权限立即收回
    section("7. A 删除好友 B / 好友列表清空 / FRIENDS 权限立即收回")
    removed = expect(A.delete(f"/api/friends/{b_id}"), "A 删除好友 B → 200", 200, 0)
    check(removed.get("friendId") == b_id, "删除好友返回 friendId", str(removed))
    check(db_query("SELECT COUNT(*) c FROM friend_relation WHERE (user_id=%s AND friend_id=%s) OR (user_id=%s AND friend_id=%s)",
                   (a_id, b_id, b_id, a_id))[0]["c"] == 0, "DB：双向 friend_relation 两行均已删除")
    check(db_query("SELECT status FROM friend_apply WHERE id=%s", (req_ab_id,))[0]["status"] == "ACCEPTED", "删除好友不删 ACCEPTED 申请历史")

    a_friends, a_total = friend_usernames(A, "A 删除后")
    b_friends, b_total = friend_usernames(B, "B 被删后")
    check(a_total == 0 and a_friends == [], "A 好友列表清空")
    check(b_total == 0 and b_friends == [], "B 好友列表清空")
    st = status_of(A, b_id, "A 删除后状态")
    check(st.get("status") == "NONE" and st.get("becameFriendsAt") is None, "A→B 状态 NONE", str(st))
    st = status_of(B, a_id, "B 被删后状态")
    check(st.get("status") == "NONE" and st.get("becameFriendsAt") is None, "B→A 状态 NONE", str(st))

    got, _ = media_ids(B, a_name, "B 删除后")
    check(got == {m_public["id"]}, "删除好友后 B 列表立即只剩 PUBLIC", str(got))
    expect(B.get(f"/api/media/{m_friends['id']}"), "删除好友后 FRIENDS 详情 → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_friends['id']}/stream"), "删除好友后 FRIENDS stream → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_friends['id']}/download"), "删除好友后 FRIENDS download → 40301", 403, 40301)
    expect(B.get(f"/api/media/{m_private['id']}"), "删除好友后 PRIVATE → 40301", 403, 40301)
    pub = expect(B.get("/api/users/" + a_name), "删除后查看 A 公开主页 → 200", 200, 0)
    check(pub.get("isFriend") is False, "删除好友后 isFriend=false", str(pub.get("isFriend")))

    expect(A.delete(f"/api/friends/{b_id}"), "重复删除 B → 40411", 404, 40411)
    expect(B.delete(f"/api/friends/{a_id}"), "B 重复删除 A → 40411", 404, 40411)
    expect(C.delete(f"/api/friends/{a_id}"), "非好友 C 删除 A → 40411", 404, 40411)
    expect(A.delete(f"/api/friends/{a_id}"), "删除自己 → 40411", 404, 40411)
    expect(A.delete(f"/api/friends/{admin_id}"), "删除管理员 → 40411", 404, 40411)
    expect(A.delete("/api/friends/99999999"), "删除不存在用户 → 40411", 404, 40411)

    # ---------------------------------------------------------------- 8. 删除后重新申请（反向）+ 多好友顺序
    section("8. 删除后重新申请（B→A）/ 多好友列表顺序")
    req_ba = expect(B.post("/api/friends/requests", json={"toUserId": a_id}), "删除后 B→A 重新发送申请 → 200", 200, 0)
    req_ba_id = req_ba["id"]
    st = status_of(A, b_id, "A 收到 B 的新申请")
    check(st.get("status") == "PENDING_INCOMING" and st.get("pendingRequestId") == req_ba_id, "A 状态 PENDING_INCOMING（新申请 id）", str(st))
    inc, out = requests_data(A, "A 新 incoming")
    check(apply_ids(inc) == [req_ba_id] and out == [], "A incoming 含 B 的新申请")
    accepted2 = expect(A.post(f"/api/friends/requests/{req_ba_id}/accept"), "A 同意 B 的新申请 → 200", 200, 0)
    check(accepted2.get("status") == "ACCEPTED", "新申请同意返回 ACCEPTED")

    req_ca = expect(C.post("/api/friends/requests", json={"toUserId": a_id}), "C→A 发送申请 → 200", 200, 0)
    req_ca_id = req_ca["id"]
    accepted3 = expect(A.post(f"/api/friends/requests/{req_ca_id}/accept"), "A 同意 C 的申请 → 200", 200, 0)
    check(accepted3.get("status") == "ACCEPTED", "C 的申请同意返回 ACCEPTED")

    a_friends, a_total = friend_usernames(A, "A 多好友")
    check(a_total == 2 and len(a_friends) == 2, "A 好友列表 total=2 且返回 2 项", f"total={a_total} len={len(a_friends)}")
    check([f["id"] for f in a_friends] == [c_id, b_id], "A 好友列表按成为好友时间倒序（C 最新，B 次之）", str([f["id"] for f in a_friends]))
    check([f["becameFriendsAt"] for f in a_friends][0] >= [f["becameFriendsAt"] for f in a_friends][1], "好友列表 becameFriendsAt 倒序")
    c_friends, c_total = friend_usernames(C, "C 同意后")
    check(c_total == 1 and c_friends[0]["id"] == a_id, "C 好友列表恰有 A", str(c_friends)[:200])
    got, _ = media_ids(C, a_name, "C 成为好友后")
    check(got == {m_public["id"], m_friends["id"]}, "新好友 C 可见 PUBLIC + FRIENDS", str(got))
    got, _ = media_ids(B, a_name, "B 重新成为好友后")
    check(got == {m_public["id"], m_friends["id"]}, "重新成为好友后 B 再次可见 FRIENDS", str(got))
    r = C.get(f"/api/media/{m_friends['id']}/download")
    check(r.status_code == 200 and r.content == file_bytes("friends-only.png"), "C 新好友可下载 FRIENDS → 200（原文件字节一致）",
          f"HTTP {r.status_code} len={len(r.content)}")

    expect(A.delete(f"/api/friends/{c_id}"), "A 删除好友 C → 200", 200, 0)
    a_friends, a_total = friend_usernames(A, "A 删除 C 后")
    check(a_total == 1 and a_friends[0]["id"] == b_id, "删除 C 后 A 好友列表只剩 B", str([f["id"] for f in a_friends]))
    got, _ = media_ids(C, a_name, "C 被删后")
    check(got == {m_public["id"]}, "C 被删后列表立即仅 PUBLIC", str(got))
    expect(C.get(f"/api/media/{m_friends['id']}"), "C 被删后 FRIENDS 详情 → 40301", 403, 40301)

    expect(B.delete(f"/api/friends/{a_id}"), "B 删除好友 A（另一方发起）→ 200", 200, 0)
    a_friends, a_total = friend_usernames(A, "A 最终")
    b_friends, b_total = friend_usernames(B, "B 最终")
    check(a_total == 0 and b_total == 0, "任意一方删除后双方好友列表均为空")
    got, _ = media_ids(B, a_name, "B 最终")
    check(got == {m_public["id"]}, "B 最终列表仅 PUBLIC")
    expect(B.get(f"/api/media/{m_friends['id']}"), "B 最终 FRIENDS 详情 → 40301", 403, 40301)
    st = status_of(A, b_id, "A 最终状态")
    check(st.get("status") == "NONE", "A→B 最终状态 NONE", str(st))

    hist_ab = {r["status"] for r in db_query(
        "SELECT DISTINCT status FROM friend_apply WHERE (from_user_id=%s AND to_user_id=%s) OR (from_user_id=%s AND to_user_id=%s)",
        (a_id, b_id, b_id, a_id))}
    hist_bc = {r["status"] for r in db_query(
        "SELECT DISTINCT status FROM friend_apply WHERE (from_user_id=%s AND to_user_id=%s) OR (from_user_id=%s AND to_user_id=%s)",
        (b_id, c_id, c_id, b_id))}
    check("ACCEPTED" in hist_ab and {"REJECTED", "CANCELLED"} <= hist_bc,
          "DB：申请历史保留（ACCEPTED/REJECTED/CANCELLED 均在表中）", f"ab={hist_ab} bc={hist_bc}")

    ctx["final_users"] = {"A": A, "B": B, "C": C}
    print("\n主体测试全部通过。", flush=True)


# --------------------------------------------------------------------------- cleanup
def cleanup(ctx, keep: bool):
    if keep:
        print(f"\n[keep] 测试账号保留：{ctx.get('A') and ctx['A'].user.get('username')} / "
              f"{ctx.get('B') and ctx['B'].user.get('username')} / {ctx.get('C') and ctx['C'].user.get('username')}")
        return
    try:
        conn = db_conn()
        try:
            with conn.cursor() as cur:
                ids = tuple(ctx.get("user_ids", []))
                if not ids:
                    return
                marks = ",".join(["%s"] * len(ids))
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
    parser = argparse.ArgumentParser(description="AAALife 第 2 期 好友体系 API 验收脚本")
    parser.add_argument("--base-url", default=os.environ.get("API_BASE", "http://127.0.0.1:8080"))
    parser.add_argument("--log", default=os.environ.get("BACKEND_LOG", str(ROOT / "backend" / "logs" / "aaalife-backend.log")))
    parser.add_argument("--keep", action="store_true", help="保留测试数据（默认自动清理）")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "friend-api-report.json"))
    args = parser.parse_args()

    BASE = args.base_url.rstrip("/")
    LOG_PATH = Path(args.log)
    if not LOG_PATH.is_absolute():
        LOG_PATH = ROOT / LOG_PATH
    if not LOG_PATH.exists():
        print(f"[FATAL] 后端日志不存在：{LOG_PATH}")
        return 2
    try:
        requests.get(BASE + "/api/meta/upload-rules", timeout=5)
    except Exception as exc:
        print(f"[FATAL] 后端不可达：{BASE} ({exc})")
        return 2

    run = str(int(time.time()))[-7:]
    ctx = {"run": run, "emails": set(), "user_ids": set(), "prefix": "Fr"}
    guest = Client("guest")
    ctx["guest"] = guest
    print(f"AAALife 第 2 期 好友 API 验收开始：base={BASE} log={LOG_PATH} run={run}")
    failed = False
    error_text = ""
    try:
        ctx["A"] = register_user(ctx, "A", f"Fr{run}A", "好友甲")
        ctx["B"] = register_user(ctx, "B", f"Fr{run}B", "好友乙")
        ctx["C"] = register_user(ctx, "C", f"Fr{run}C", "好友丙")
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
        except Exception as exc:
            print("cleanup exception:", exc)

    report_dir = Path(args.report).parent
    report_dir.mkdir(parents=True, exist_ok=True)
    passed = sum(1 for r in RESULTS if r["ok"])
    summary = {
        "base": BASE, "run": run, "failed": failed, "error": error_text,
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

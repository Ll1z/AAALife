#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
AAALife 第 2 期 · 独立浏览器 E2E 验收（Playwright / Chromium）
==============================================================

真实前端（Vite dev + 真实后端 8080 + MySQL + 日志取码）验证好友体系：
  · 游客主页无加好友按钮；B 登录后从 A 主页「加好友」→ 已发送申请 → 可撤销
  · 登录用户顶部「好友」/ 用户菜单「好友管理」入口；/friends Tab 与 ?tab=requests
  · A 在好友申请里「同意」→ 好友列表出现 B；B 刷新 A 主页：好友 chip + FRIENDS 素材可见
  · B 在主页「删除好友」二次确认（文案含“仅好友可见”）→ FRIENDS 素材立即消失
  · B 再次申请 → A 在 B 主页直接「同意申请」→ 同意后 B 的 FRIENDS 素材立即出现
  · A 在 /friends 好友列表删除 B → B 刷新 A 主页 FRIENDS 消失；A 好友列表空态
  · B 申请 → A「拒绝」；B 再申请 → B 在 /friends 发出申请里「撤销申请」
  · 409 冲突：A 已在别处同意，B 旧页面点「撤销申请」→ 服务端 message + 自动刷新为 FRIEND + 素材出现
  · 游客访问 /friends → /login?redirect=/friends；登录 C 后回跳 /friends，空态
  · 移动端 390×844 /friends 无横向溢出；全流程无未捕获页面 JS 异常

测试账号 `E2e<run>FA/FB/FC`（混合大小写）、邮箱小写，结束时清理。
用法（仓库根目录，8080 + 5173 已启动）：
  python scripts/e2e_friends_phase2.py
  python scripts/e2e_friends_phase2.py --keep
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
from urllib.parse import unquote

import pymysql
import requests
from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "test-assets"
SHOTS = ROOT / "test-results" / "e2e-friends-shots"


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

API = os.environ.get("API_BASE", "http://127.0.0.1:8080").rstrip("/")
WEB = os.environ.get("WEB_BASE", "http://127.0.0.1:5173").rstrip("/")

RESULTS = []
PAGE_ERRORS = []
CONSOLE_ERRORS = []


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


def wait_email_code(email: str, purpose: str, offset: int, timeout=20.0) -> str:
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


def db_conn():
    return pymysql.connect(
        host=DB_HOST, port=DB_PORT, user=DB_USER, password=DB_PASSWORD,
        database=DB_NAME, charset="utf8mb4", cursorclass=pymysql.cursors.DictCursor, autocommit=True,
    )


def cleanup(usernames, emails, keep: bool):
    if keep:
        print(f"\n[keep] 保留测试账号：{', '.join(usernames)}")
        return
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            marks = ",".join(["%s"] * len(usernames))
            cur.execute(f"SELECT id, avatar_path FROM `user` WHERE username IN ({marks})", tuple(usernames))
            rows = cur.fetchall()
            ids = tuple(r["id"] for r in rows)
            if not ids:
                print("\n[cleanup] 没有剩余测试用户。")
                return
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
            if emails:
                emarks = ",".join(["%s"] * len(emails))
                cur.execute(f"DELETE FROM email_verification_code WHERE email IN ({emarks})", tuple(emails))
            cur.execute(f"DELETE FROM `user` WHERE id IN ({imarks})", ids)
            print(f"\n[cleanup] 已清理 {len(ids)} 个测试用户、{len(keys)} 个文件。")
    finally:
        conn.close()


# --------------------------------------------------------------------------- API setup
class ApiSession:
    def __init__(self, token=None, user=None):
        # 每个用户独立 Session：避免共享 Cookie 导致 Authorization 与 Cookie 身份不一致
        self.s = requests.Session()
        self.s.trust_env = False
        self.token = token
        self.user = user

    def req(self, method, path, **kw):
        headers = dict(kw.pop("headers", {}) or {})
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        kw.setdefault("timeout", 30)
        return self.s.request(method, API + path, headers=headers, **kw)

    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, **kw):
        return self.req("POST", path, **kw)

    def delete(self, path, **kw):
        return self.req("DELETE", path, **kw)


def api_register(username: str, email: str, nickname: str, password: str) -> ApiSession:
    session = requests.Session()
    session.trust_env = False
    offset = log_size()
    r = session.post(API + "/api/auth/email-code", json={"email": email, "purpose": "REGISTER"}, timeout=20)
    if r.status_code != 200:
        raise TestFailure(f"api register email-code failed {r.status_code}: {r.text[:200]}")
    code = wait_email_code(email, "REGISTER", offset)
    r = session.post(
        API + "/api/auth/register",
        json={"username": username, "nickname": nickname, "email": email, "password": password, "emailCode": code},
        timeout=20,
    )
    if r.status_code != 200:
        raise TestFailure(f"api register failed {r.status_code}: {r.text[:300]}")
    data = r.json()["data"]
    return ApiSession(data["accessToken"], data["user"])


def api_upload(client: ApiSession, filename: str, visibility: str, title: str):
    ext = filename.rsplit(".", 1)[-1].lower()
    mime = {"jpg": "image/jpeg", "png": "image/png", "webp": "image/webp", "gif": "image/gif"}.get(ext, "application/octet-stream")
    r = client.post(
        "/api/media",
        data={"visibility": visibility, "title": title},
        files={"file": (filename, (ASSETS / filename).read_bytes(), mime)},
        timeout=120,
    )
    if r.status_code != 200:
        raise TestFailure(f"api upload {filename} failed {r.status_code}: {r.text[:300]}")
    return r.json()["data"]


def api_avatar(client: ApiSession):
    r = client.post("/api/users/me/avatar", files={"file": ("avatar.png", (ASSETS / "avatar.png").read_bytes(), "image/png")}, timeout=30)
    if r.status_code != 200:
        raise TestFailure(f"api avatar failed {r.status_code}: {r.text[:300]}")
    return r.json()["data"]


# --------------------------------------------------------------------------- browser helpers
def shot(page, name: str, full=True):
    SHOTS.mkdir(parents=True, exist_ok=True)
    path = SHOTS / name
    page.wait_for_timeout(300)
    page.screenshot(path=str(path), full_page=full)
    return str(path.relative_to(ROOT))


def attach_error_collectors(page, label: str):
    def on_pageerror(err):
        PAGE_ERRORS.append(f"{label}: {err}")

    def on_console(msg):
        if msg.type == "error":
            CONSOLE_ERRORS.append(f"{label}: {msg.text[:300]}")

    page.on("pageerror", on_pageerror)
    page.on("console", on_console)


def ui_login(page, username: str, password: str, expected_re: str | None = None):
    page.goto(WEB + "/login", wait_until="domcontentloaded")
    panel = page.locator("#auth-panel-login")
    expect(panel).to_be_visible(timeout=15000)
    panel.locator('input[name="username"]').fill(username)
    panel.locator('input[name="password"]').fill(password)
    panel.get_by_role("button", name=re.compile("进入我的拾光集")).click()
    pattern = expected_re or (r"/u/" + re.escape(username))
    page.wait_for_url(re.compile(pattern), timeout=20000)
    expect(page.locator(".site-header")).to_be_visible(timeout=15000)


def toast_contains(page, text: str, timeout=10000):
    expect(page.locator(".el-message").filter(has_text=text).last).to_be_visible(timeout=timeout)


def titles_of(page):
    return [t.strip() for t in page.locator("article.media-card .media-card__title").all_text_contents()]


def confirm_dialog(page, expected_button: str):
    mbox = page.locator(".el-message-box")
    expect(mbox).to_be_visible(timeout=10000)
    return mbox


def confirm_delete_friend(page):
    mbox = confirm_dialog(page, "删除好友")
    text = mbox.inner_text()
    check("仅好友可见" in text, "删除好友二次确认明确提示“仅好友可见”影响", text[:200])
    shot(page, "friend-06-delete-confirm.png", full=False)
    mbox.locator(".el-message-box__btns button").filter(has_text="删除好友").click()
    expect(mbox).to_be_hidden(timeout=10000)


# --------------------------------------------------------------------------- suite
def run_suite(br, state):
    run = state["run"]
    a_user, b_user, c_user = state["a_user"], state["b_user"], state["c_user"]
    a_email, b_email, c_email = state["a_email"], state["b_email"], state["c_email"]
    password = state["password"]
    a_nick, b_nick, c_nick = "好友甲", "好友乙", "好友丙"

    # ---------------- API 准备：3 用户 + 头像 + A/B 的素材 ----------------
    section("0. API 准备：注册 A/B/C（混合大小写用户名）、头像、三档素材")
    a_api = api_register(a_user, a_email, a_nick, password)
    b_api = api_register(b_user, b_email, b_nick, password)
    c_api = api_register(c_user, c_email, c_nick, password)
    a_id, b_id, c_id = a_api.user["id"], b_api.user["id"], c_api.user["id"]
    check(a_api.user["username"] == a_user, "A 注册保留混合大小写用户名")
    api_avatar(a_api)
    api_avatar(b_api)
    api_upload(a_api, "sunset.jpg", "PUBLIC", "甲·公开日常")
    api_upload(a_api, "friends-only.png", "FRIENDS", "甲·仅好友可见")
    api_upload(a_api, "private-note.png", "PRIVATE", "甲·私密手记")
    api_upload(b_api, "mountain.png", "PUBLIC", "乙·公开日常")
    api_upload(b_api, "friends-only.png", "FRIENDS", "乙·仅好友可见")
    check(True, "A/B 各上传了 PUBLIC/FRIENDS（A 另有 PRIVATE）素材")

    a_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    b_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    c_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    a_page = a_ctx.new_page()
    b_page = b_ctx.new_page()
    c_page = c_ctx.new_page()
    for pg, label in ((a_page, "A"), (b_page, "B"), (c_page, "C")):
        attach_error_collectors(pg, label)

    # ---------------- 1. 游客视角 & B 登录后加好友 ----------------
    section("1. 游客主页无加好友；B 登录 → A 主页加好友 → PENDING_OUTGOING")
    c_page.goto(f"{WEB}/u/{a_user}", wait_until="domcontentloaded")
    expect(c_page.locator("#profile-display-name")).to_contain_text(a_nick, timeout=15000)
    expect(c_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(titles_of(c_page) == ["甲·公开日常"], "游客只能看到 A 的 PUBLIC 素材", str(titles_of(c_page)))
    check(c_page.locator(".hero-actions--friend").count() == 0, "游客主页不显示好友操作区")
    check(c_page.locator(".header-friends").count() == 0, "游客不显示顶部「好友」入口")
    check(c_page.get_by_text("登录 / 注册").count() >= 1, "游客主页显示登录/注册入口")
    shot(c_page, "friend-01-guest-profile.png")

    ui_login(b_page, b_user, password)
    check(b_page.url.endswith(f"/u/{b_user}"), "B 登录后进入自己的主页", b_page.url)
    b_page.goto(f"{WEB}/u/{a_user}", wait_until="domcontentloaded")
    expect(b_page.locator("#profile-display-name")).to_contain_text(a_nick, timeout=15000)
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(b_page.locator(".hero-actions--friend").count() == 1, "登录用户查看他人主页显示好友操作区")
    check(b_page.locator(".header-friends").count() == 1, "登录用户顶部显示「好友」入口")
    shot(b_page, "friend-02-b-profile-not-friend.png")

    b_page.get_by_role("button", name="加好友", exact=True).click()
    toast_contains(b_page, "好友申请已发送")
    expect(b_page.get_by_role("button", name="撤销申请", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.get_by_text("已发送好友申请", exact=True)).to_be_visible(timeout=10000)
    check(b_page.get_by_role("button", name="加好友", exact=True).count() == 0, "发送申请后「加好友」变为 PENDING_OUTGOING 状态")
    expect(b_page.locator("article.media-card")).to_have_count(1, timeout=10000)
    shot(b_page, "friend-03-b-request-sent.png")

    st = b_api.get(f"/api/friends/status/{a_id}").json()["data"]
    check(st["status"] == "PENDING_OUTGOING" and st.get("pendingRequestId"), "API：B→A 状态 PENDING_OUTGOING 且带 pendingRequestId", str(st))
    inc = a_api.get("/api/friends/requests").json()["data"]["incoming"]
    check(len(inc) == 1 and inc[0]["fromUser"]["id"] == b_id and inc[0]["toUser"]["id"] == a_id,
          "API：A 收到 B 的 incoming 申请", str(inc)[:160])
    a_accept_req_id = inc[0]["id"]

    # ---------------- 2. A 登录 → 入口 / 好友申请 → 同意 ----------------
    section("2. A 登录 → 头部入口/用户菜单 → /friends 申请 Tab → 同意 → 好友列表")
    ui_login(a_page, a_user, password)
    check(a_page.url.endswith(f"/u/{a_user}"), "A 登录后进入自己的主页", a_page.url)
    check(a_page.locator(".hero-actions--friend").count() == 0 and a_page.get_by_role("button", name="加好友", exact=True).count() == 0,
          "本人主页不显示加好友操作")
    expect(a_page.locator(".header-friends")).to_be_visible(timeout=10000)
    check(a_page.locator(".header-friends").inner_text().strip() == "好友", "顶部导航显示「好友」")

    a_page.get_by_role("button", name="打开用户菜单").click()
    friends_menu = a_page.get_by_text("好友管理", exact=True)
    expect(friends_menu).to_be_visible(timeout=8000)
    check(True, "用户菜单包含「好友管理」入口")
    friends_menu.click()
    a_page.wait_for_url(re.compile(r"/friends"), timeout=15000)
    expect(a_page.locator("#friends-page-title")).to_be_visible(timeout=15000)
    expect(a_page.locator("#friends-tab-friends")).to_have_attribute("aria-selected", "true")
    expect(a_page.locator(".friends-state-card").filter(has_text="还没有好友")).to_be_visible(timeout=15000)
    shot(a_page, "friend-04-a-friends-empty.png")

    a_page.locator("#friends-tab-requests").click()
    expect(a_page.locator("#friends-panel-requests")).to_be_visible(timeout=10000)
    expect(a_page.locator("#friends-tab-requests")).to_have_attribute("aria-selected", "true")
    expect(a_page.locator("#friends-tab-friends")).to_have_attribute("aria-selected", "false")
    check("tab=requests" in a_page.url, "切换申请 Tab 同步 ?tab=requests", a_page.url)
    in_card = a_page.locator(".request-card--incoming").filter(has_text=b_nick)
    expect(in_card).to_be_visible(timeout=15000)
    check(f"@{b_user}" in in_card.inner_text(), "申请卡片显示 B 的 @username", in_card.inner_text()[:160])
    shot(a_page, "friend-05-a-request-incoming.png")

    in_card.get_by_role("button", name="同意", exact=True).click()
    toast_contains(a_page, "已同意好友申请")
    expect(a_page.locator(".request-card--incoming").filter(has_text=b_nick)).to_have_count(0, timeout=15000)
    expect(a_page.locator(".friends-state-card").filter(has_text="暂时没有待处理的好友申请")).to_be_visible(timeout=15000)

    a_page.locator("#friends-tab-friends").click()
    expect(a_page.locator("#friends-panel-friends")).to_be_visible(timeout=10000)
    expect(a_page.locator("#friends-tab-friends")).to_have_attribute("aria-selected", "true")
    expect(a_page.locator("#friends-tab-requests")).to_have_attribute("aria-selected", "false")
    friend_card = a_page.locator(".friend-card").filter(has_text=b_nick)
    expect(friend_card).to_be_visible(timeout=15000)
    check(f"@{b_user}" in friend_card.inner_text(), "好友卡片显示 B 的 @username", friend_card.inner_text()[:200])
    check("成为好友于" in friend_card.inner_text(), "好友卡片显示成为好友时间")
    shot(a_page, "friend-06-a-friend-list.png")

    # 移动端 /friends 无横向溢出（此时有 1 位好友）
    a_page.set_viewport_size({"width": 390, "height": 844})
    a_page.wait_for_timeout(500)
    overflow = a_page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
    check(overflow <= 1, "移动端 390px /friends 无横向溢出", str(overflow))
    expect(friend_card).to_be_visible(timeout=5000)
    check(a_page.locator(".header-friends").is_visible(), "移动端仍显示「好友」入口")
    shot(a_page, "friend-07-friends-mobile.png")
    a_page.set_viewport_size({"width": 1440, "height": 960})
    a_page.wait_for_timeout(300)

    # ---------------- 3. B 刷新 A 主页：好友 chip + FRIENDS 可见 ----------------
    section("3. B 刷新 A 主页 → 好友 chip → FRIENDS 素材出现 → 主页删除好友 → 素材消失")
    b_page.reload(wait_until="domcontentloaded")
    expect(b_page.locator("#profile-display-name")).to_contain_text(a_nick, timeout=15000)
    expect(b_page.get_by_role("button", name="删除好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator(".friend-chip")).to_contain_text("好友", timeout=10000)
    expect(b_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(b_page)) == {"甲·公开日常", "甲·仅好友可见"}, "成为好友后 B 可见 A 的 PUBLIC + FRIENDS（2 条）", str(titles_of(b_page)))
    check("甲·私密手记" not in titles_of(b_page), "好友仍不可见 A 的 PRIVATE 素材")
    expect(b_page.get_by_text("已是好友", exact=True)).to_be_visible(timeout=5000)
    shot(b_page, "friend-08-b-friend-view.png")

    b_page.get_by_role("button", name="删除好友", exact=True).click()
    confirm_delete_friend(b_page)
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(titles_of(b_page) == ["甲·公开日常"], "主页删除好友后 FRIENDS 素材立即消失，仅剩 PUBLIC", str(titles_of(b_page)))
    check(b_page.locator(".friend-chip").count() == 0, "删除好友后「好友」chip 消失")
    shot(b_page, "friend-09-b-after-remove.png")
    st = b_api.get(f"/api/friends/status/{a_id}").json()["data"]
    check(st["status"] == "NONE", "API：主页删除好友后 B→A 状态 NONE", str(st))

    # ---------------- 4. 再申请：A 在 B 的主页直接同意（incoming） ----------------
    section("4. B 再次申请 → A 在 B 主页看到「同意申请/拒绝申请」→ 同意 → B 的 FRIENDS 立即出现")
    b_page.get_by_role("button", name="加好友", exact=True).click()
    expect(b_page.get_by_role("button", name="撤销申请", exact=True)).to_be_visible(timeout=15000)
    a_page.goto(f"{WEB}/u/{b_user}", wait_until="domcontentloaded")
    expect(a_page.locator("#profile-display-name")).to_contain_text(b_nick, timeout=15000)
    expect(a_page.get_by_role("button", name="同意申请", exact=True)).to_be_visible(timeout=15000)
    expect(a_page.get_by_role("button", name="拒绝申请", exact=True)).to_be_visible(timeout=10000)
    expect(a_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(titles_of(a_page) == ["乙·公开日常"], "A 尚未同意时只能看到 B 的 PUBLIC", str(titles_of(a_page)))
    shot(a_page, "friend-10-a-incoming-profile.png")

    a_page.get_by_role("button", name="同意申请", exact=True).click()
    toast_contains(a_page, "已同意好友申请")
    expect(a_page.get_by_role("button", name="删除好友", exact=True)).to_be_visible(timeout=15000)
    expect(a_page.locator(".friend-chip")).to_contain_text("好友", timeout=10000)
    expect(a_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(a_page)) == {"乙·公开日常", "乙·仅好友可见"}, "主页同意申请后 B 的 FRIENDS 素材立即出现", str(titles_of(a_page)))
    shot(a_page, "friend-11-a-accepted-profile.png")

    b_page.reload(wait_until="domcontentloaded")
    expect(b_page.get_by_role("button", name="删除好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(b_page)) == {"甲·公开日常", "甲·仅好友可见"}, "B 刷新后再次可见 A 的 FRIENDS", str(titles_of(b_page)))

    # ---------------- 5. A 在好友管理页删除 B → B FRIENDS 再次消失 ----------------
    section("5. A 在 /friends 好友列表删除 B → B 刷新后 FRIENDS 消失，A 好友列表空态")
    a_page.locator(".header-friends").click()
    a_page.wait_for_url(re.compile(r"/friends"), timeout=15000)
    expect(a_page.locator("#friends-tab-friends")).to_have_attribute("aria-selected", "true")
    friend_card2 = a_page.locator(".friend-card").filter(has_text=b_nick)
    expect(friend_card2).to_be_visible(timeout=15000)
    shot(a_page, "friend-12-a-friend-list-with-b.png")
    friend_card2.get_by_role("button", name="删除好友", exact=True).click()
    confirm_delete_friend(a_page)
    expect(a_page.locator(".friend-card").filter(has_text=b_nick)).to_have_count(0, timeout=15000)
    expect(a_page.locator(".friends-state-card").filter(has_text="还没有好友")).to_be_visible(timeout=15000)
    check(True, "好友管理页删除成功并回到空态")
    shot(a_page, "friend-13-a-friends-empty-again.png")

    b_page.reload(wait_until="domcontentloaded")
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(titles_of(b_page) == ["甲·公开日常"], "好友管理页删除后 B 刷新 A 主页 FRIENDS 立即消失", str(titles_of(b_page)))

    # ---------------- 6. 拒绝流程 ----------------
    section("6. B 申请 → A 在 /friends 拒绝 → 不建立好友")
    b_page.get_by_role("button", name="加好友", exact=True).click()
    expect(b_page.get_by_role("button", name="撤销申请", exact=True)).to_be_visible(timeout=15000)
    a_page.goto(f"{WEB}/friends?tab=requests", wait_until="domcontentloaded")
    expect(a_page.locator("#friends-panel-requests")).to_be_visible(timeout=10000)
    reject_card = a_page.locator(".request-card--incoming").filter(has_text=b_nick)
    expect(reject_card).to_be_visible(timeout=15000)
    shot(a_page, "friend-14-a-request-to-reject.png")
    reject_card.get_by_role("button", name="拒绝", exact=True).click()
    toast_contains(a_page, "已拒绝好友申请")
    expect(a_page.locator(".request-card--incoming").filter(has_text=b_nick)).to_have_count(0, timeout=15000)
    expect(a_page.locator(".friends-state-card").filter(has_text="暂时没有待处理的好友申请")).to_be_visible(timeout=15000)
    b_page.reload(wait_until="domcontentloaded")
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(True, "拒绝后 B 主页回到「加好友」，仍只能看 PUBLIC")

    # ---------------- 7. 撤销流程 ----------------
    section("7. B 申请 → B 在 /friends 发出申请里撤销")
    b_page.get_by_role("button", name="加好友", exact=True).click()
    expect(b_page.get_by_role("button", name="撤销申请", exact=True)).to_be_visible(timeout=15000)
    b_page.goto(f"{WEB}/friends?tab=requests", wait_until="domcontentloaded")
    expect(b_page.locator("#friends-panel-requests")).to_be_visible(timeout=15000)
    out_card = b_page.locator(".request-card--outgoing").filter(has_text=a_nick)
    expect(out_card).to_be_visible(timeout=15000)
    shot(b_page, "friend-15-b-outgoing-request.png")
    out_card.get_by_role("button", name="撤销申请", exact=True).click()
    toast_contains(b_page, "已撤销好友申请")
    expect(b_page.locator(".request-card--outgoing").filter(has_text=a_nick)).to_have_count(0, timeout=15000)
    expect(b_page.locator(".friends-state-card").filter(has_text="暂时没有待处理的好友申请")).to_be_visible(timeout=15000)
    check(True, "B 撤销申请成功，申请 Tab 空态")
    a_page.reload(wait_until="domcontentloaded")
    expect(a_page.locator("#friends-panel-requests")).to_be_visible(timeout=15000)
    expect(a_page.locator(".request-card--incoming").filter(has_text=b_nick)).to_have_count(0, timeout=15000)
    check(True, "A 刷新好友申请后已看不到被撤销的申请")

    # ---------------- 8. 409 冲突：旧页面撤销 → 已处理，自动刷新为 FRIEND ----------------
    section("8. 409 冲突：A 在别处已同意，B 旧页面点「撤销申请」→ 提示并刷新为 FRIEND + FRIENDS 素材")
    b_page.goto(f"{WEB}/u/{a_user}", wait_until="domcontentloaded")
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)
    b_page.get_by_role("button", name="加好友", exact=True).click()
    expect(b_page.get_by_role("button", name="撤销申请", exact=True)).to_be_visible(timeout=15000)
    pending = b_api.get("/api/friends/requests").json()["data"]["outgoing"]
    if len(pending) != 1:
        raise TestFailure(f"B outgoing 应恰有 1 条 pending，实际 {pending}")
    rid = pending[0]["id"]
    r = a_api.post(f"/api/friends/requests/{rid}/accept")
    if r.status_code != 200:
        raise TestFailure(f"A API 接受申请失败 {r.status_code}: {r.text[:200]}")
    check(r.json()["data"]["status"] == "ACCEPTED", "A 已通过 API 接受 B 的申请（B 页面状态已过期）")

    b_page.get_by_role("button", name="撤销申请", exact=True).click()
    toast_contains(b_page, "已处理或已撤销", timeout=12000)
    expect(b_page.get_by_role("button", name="删除好友", exact=True)).to_be_visible(timeout=15000)
    expect(b_page.locator(".friend-chip")).to_contain_text("好友", timeout=10000)
    expect(b_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(b_page)) == {"甲·公开日常", "甲·仅好友可见"}, "409 后自动刷新为 FRIEND 并加载 FRIENDS 素材", str(titles_of(b_page)))
    shot(b_page, "friend-16-b-after-409-refresh.png")

    # 收尾：B 主页删除好友
    b_page.get_by_role("button", name="删除好友", exact=True).click()
    confirm_delete_friend(b_page)
    expect(b_page.get_by_role("button", name="加好友", exact=True)).to_be_visible(timeout=15000)

    # ---------------- 9. 游客访问 /friends → 登录回跳；C 空态 ----------------
    section("9. 游客访问 /friends → 登录回跳；C 登录后好友/申请空态")
    c_page.goto(f"{WEB}/friends?tab=requests", wait_until="domcontentloaded")
    c_page.wait_for_url(re.compile(r"/login"), timeout=15000)
    decoded = unquote(c_page.url)
    check("/login" in decoded and "redirect=/friends" in decoded and "tab=requests" in decoded,
          "游客访问 /friends?tab=requests 被重定向到登录页并携带 redirect", c_page.url)
    expect(c_page.locator("#auth-panel-login")).to_be_visible(timeout=15000)
    shot(c_page, "friend-17-guest-friends-redirect.png")

    panel = c_page.locator("#auth-panel-login")
    panel.locator('input[name="username"]').fill(c_user)
    panel.locator('input[name="password"]').fill(password)
    panel.get_by_role("button", name=re.compile("进入我的拾光集")).click()
    c_page.wait_for_url(re.compile(r"/friends"), timeout=20000)
    expect(c_page.locator("#friends-page-title")).to_be_visible(timeout=15000)
    expect(c_page.locator("#friends-panel-requests")).to_be_visible(timeout=15000)
    expect(c_page.locator(".friends-state-card").filter(has_text="暂时没有待处理的好友申请")).to_be_visible(timeout=15000)
    c_page.locator("#friends-tab-friends").click()
    expect(c_page.locator(".friends-state-card").filter(has_text="还没有好友")).to_be_visible(timeout=15000)
    check("tab=requests" not in c_page.url, "切回我的好友后去掉 tab=requests", c_page.url)
    check(c_page.locator(".header-friends").is_visible(), "C 登录后显示顶部「好友」入口")
    shot(c_page, "friend-18-c-empty-friends.png")

    # 页内错误收集
    check(len(PAGE_ERRORS) == 0, "全流程无未捕获的页面 JS 异常", "; ".join(PAGE_ERRORS[:3]))
    check(True, f"完成 {len(RESULTS)} 项浏览器验收断言")


def main():
    parser = argparse.ArgumentParser(description="AAALife 第 2 期好友体系浏览器 E2E")
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "e2e-friends-report.json"))
    args = parser.parse_args()

    run = str(int(time.time()))[-7:]
    state = {
        "run": run,
        "a_user": f"E2e{run}FA",
        "a_email": f"e2e{run}.fa@example.test",
        "b_user": f"E2e{run}FB",
        "b_email": f"e2e{run}.fb@example.test",
        "c_user": f"E2e{run}FC",
        "c_email": f"e2e{run}.fc@example.test",
        "password": "Friends@Pass123",
    }
    emails = [state["a_email"], state["b_email"], state["c_email"]]
    usernames = [state["a_user"], state["b_user"], state["c_user"]]

    print(f"AAALife 第 2 期好友浏览器 E2E 开始：WEB={WEB} API={API} run={run}", flush=True)
    failed = False
    err_text = ""
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True, args=["--no-proxy-server"])
            try:
                run_suite(browser, state)
            finally:
                try:
                    browser.close()
                except Exception:
                    pass
    except TestFailure as exc:
        failed = True
        err_text = str(exc)
        print(f"\n[ABORT] 浏览器验收失败：{exc}")
    except Exception:
        failed = True
        err_text = "unexpected exception"
        traceback.print_exc()
    finally:
        try:
            cleanup(usernames, emails, args.keep)
        except Exception as exc:
            print("cleanup exception:", exc)

    report_dir = Path(args.report).parent
    report_dir.mkdir(parents=True, exist_ok=True)
    summary = {
        "run": run, "web": WEB, "api": API, "failed": failed, "error": err_text,
        "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS),
        "pageErrors": PAGE_ERRORS, "consoleErrors": CONSOLE_ERRORS,
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"), "results": RESULTS,
    }
    Path(args.report).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n" + "=" * 78)
    print(f"结果：{summary['passed']}/{summary['total']} 通过，失败={'是' if failed else '否'}；报告：{args.report}")
    if PAGE_ERRORS:
        print("page errors:", PAGE_ERRORS[:5])
    if CONSOLE_ERRORS:
        print(f"console errors: {len(CONSOLE_ERRORS)} 条（详见报告 consoleErrors）")
    print("=" * 78)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

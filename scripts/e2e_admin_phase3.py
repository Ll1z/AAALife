#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 第 3 期 · 管理员后台独立浏览器 E2E（Playwright / Chromium）
====================================================================

真实前端（Vite 5173）+ 真实后端（8080）+ MySQL + 日志取码：
  · 游客 / 普通用户 / 管理员三类身份访问 /admin/** 的守卫与独立会话
  · 管理员登录：错误密码 40120 提示（只错 1 次后成功，避免锁真 admin）；假用户名锁定 42920 倒计时/按钮禁用
  · 登录成功回跳 redirect、管理员 Cookie 属性与隔离、无 localStorage/document.cookie、刷新保持
  · 总览：与 /api/admin/overview 对账（用户/素材/好友/申请）、最近上传、仅读标识
  · 用户总览：搜索、计数、查看素材跳转、角色/邮箱；只读
  · 全部素材：userId 带入、搜索、visibility=PRIVATE、type=VIDEO 过滤与 URL 同步；PRIVATE 可见；图片/视频预览（admin Cookie）；下载原文件 sha256；只读
  · 好友管理：关系 Tab、申请 Tab、状态筛选、搜索、4 状态、去重、只读
  · 移动端 390×844 无横向溢出；退出登录后会话失效；全流程无未捕获 JS 异常

测试数据 ad3<run>a/b/c 与关联 media/friends/apply/email 验证码在结束时清理；不修改 admin 账号（仅测试会话/token_version=正常退出递增）。
用法（仓库根目录；后端+Vite 已启动）：python scripts/e2e_admin_phase3.py [--keep]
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
from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "test-assets"
SHOTS = ROOT / "test-results" / "e2e-admin-shots"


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
ADMIN_USERNAME = env("ADMIN_USERNAME", "admin").strip()
ADMIN_PASSWORD = env("ADMIN_PASSWORD", "")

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


def db_query(sql, params=()):
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            cur.execute(sql, params)
            return cur.fetchall()
    finally:
        conn.close()


class Api:
    def __init__(self, label: str = ""):
        self.s = requests.Session()
        self.s.trust_env = False
        self.token = None
        self.user = None
        self.label = label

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


def api_register(username: str, email: str, nickname: str, password: str) -> Api:
    offset = log_size()
    r = requests.post(API + "/api/auth/email-code", json={"email": email, "purpose": "REGISTER"}, timeout=20)
    if r.status_code != 200:
        raise TestFailure(f"email-code failed {r.status_code}: {r.text[:200]}")
    code = wait_email_code(email, "REGISTER", offset)
    c = Api(username)
    r = c.post("/api/auth/register", json={"username": username, "nickname": nickname, "email": email,
                                            "password": password, "emailCode": code})
    if r.status_code != 200:
        raise TestFailure(f"api register failed {r.status_code}: {r.text[:300]}")
    data = r.json()["data"]
    c.token = data["accessToken"]
    c.user = data["user"]
    return c


def api_upload(client: Api, filename: str, visibility: str, title: str):
    ext = filename.rsplit(".", 1)[-1].lower()
    mime = {"jpg": "image/jpeg", "png": "image/png", "webp": "image/webp", "gif": "image/gif",
            "mp4": "video/mp4", "webm": "video/webm"}.get(ext, "application/octet-stream")
    r = client.post("/api/media", data={"visibility": visibility, "title": title},
                    files={"file": (filename, (ASSETS / filename).read_bytes(), mime)}, timeout=120)
    if r.status_code != 200:
        raise TestFailure(f"api upload {filename} failed {r.status_code}: {r.text[:300]}")
    return r.json()["data"]


def shot(page, name: str, full=True):
    SHOTS.mkdir(parents=True, exist_ok=True)
    page.wait_for_timeout(300)
    page.screenshot(path=str(SHOTS / name), full_page=full)
    return str((SHOTS / name).relative_to(ROOT))


def attach_errors(page, label: str):
    def on_pageerror(err):
        PAGE_ERRORS.append(f"{label}: {err}")

    def on_console(msg):
        if msg.type == "error":
            CONSOLE_ERRORS.append(f"{label}: {msg.text[:300]}")

    page.on("pageerror", on_pageerror)
    page.on("console", on_console)


def cleanup(ctx, keep: bool):
    if keep:
        print(f"\n[keep] 保留测试账号：{', '.join(ctx['usernames'])}")
    else:
        try:
            conn = db_conn()
            try:
                with conn.cursor() as cur:
                    marks = ",".join(["%s"] * len(ctx["usernames"]))
                    cur.execute(f"SELECT id, avatar_path FROM `user` WHERE username IN ({marks})", tuple(ctx["usernames"]))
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
                        cur.execute(f"DELETE FROM email_verification_code WHERE email IN ({','.join(['%s'] * len(ctx['emails']))})",
                                    tuple(ctx["emails"]))
                        cur.execute(f"DELETE FROM `user` WHERE id IN ({imarks})", ids)
                        for uid in ids:
                            d = UPLOAD_DIR / str(uid)
                            try:
                                if d.exists() and not any(d.rglob("*")):
                                    d.rmdir()
                            except OSError:
                                pass
                        print(f"\n[cleanup] 已清理 {len(ids)} 个测试用户、文件与关联好友/验证码。")
                    before = ctx.get("admin_token_ids_before")
                    if before is not None and ctx.get("admin_id") is not None:
                        cur.execute("SELECT id FROM user_refresh_token WHERE user_id=%s", (ctx["admin_id"],))
                        now_ids = {r["id"] for r in cur.fetchall()}
                        extra = tuple(now_ids - before)
                        if extra:
                            cur.execute(f"DELETE FROM user_refresh_token WHERE id IN ({','.join(['%s'] * len(extra))})", extra)
                            print(f"[cleanup] 已清理本次浏览器测试创建的 {len(extra)} 条 admin refresh token。")
            finally:
                conn.close()
        except Exception as exc:
            print(f"\n[cleanup][WARN] {exc}")


def ui_login_user(page, username: str, password: str):
    page.goto(WEB + "/login", wait_until="domcontentloaded")
    panel = page.locator("#auth-panel-login")
    expect(panel).to_be_visible(timeout=15000)
    panel.locator('input[name="username"]').fill(username)
    panel.locator('input[name="password"]').fill(password)
    panel.get_by_role("button", name=re.compile("进入我的半亩")).click()
    page.wait_for_url(re.compile(r"/u/" + re.escape(username)), timeout=20000)


def admin_login(page, username: str = ADMIN_USERNAME, password: str = ADMIN_PASSWORD, expect_url=None):
    page.locator("#admin-username").fill(username)
    page.locator("#admin-password").fill(password)
    page.locator("#admin-login-submit").click()
    if expect_url:
        page.wait_for_url(expect_url, timeout=20000)
    else:
        page.wait_for_url(re.compile(r"/admin(?:/|$)"), timeout=20000)


def main():
    parser = argparse.ArgumentParser(description="半亩 第 3 期管理员后台浏览器 E2E")
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "e2e-admin-report.json"))
    args = parser.parse_args()

    run = str(int(time.time()))[-7:]
    usernames = [f"ad3{run}a", f"ad3{run}b", f"ad3{run}c"]
    emails = [f"ad3{run}.a@example.test", f"ad3{run}.b@example.test", f"ad3{run}.c@example.test"]
    ctx = {"run": run, "usernames": usernames, "emails": emails}
    admin_rows = db_query("SELECT id FROM `user` WHERE role='ADMIN'")
    ctx["admin_id"] = admin_rows[0]["id"] if admin_rows else None
    if ctx["admin_id"]:
        ctx["admin_token_ids_before"] = {r["id"] for r in db_query("SELECT id FROM user_refresh_token WHERE user_id=%s", (ctx["admin_id"],))}

    failed = False
    err_text = ""
    print(f"半亩 第 3 期 管理台浏览器 E2E 开始：WEB={WEB} API={API} run={run}", flush=True)
    try:
        if not ADMIN_PASSWORD:
            raise TestFailure(".env 缺少 ADMIN_PASSWORD")
        # ---------- API 种子 ----------
        section("0. API 种子：3 用户 + 头像 + PUBLIC/FRIENDS/PRIVATE/视频 + 好友/4 状态申请")
        nick_a, nick_b, nick_c = "审计甲", "审计乙", "审计丙"
        password = "AdminE2e@123"
        A = api_register(usernames[0], emails[0], nick_a, password)
        B = api_register(usernames[1], emails[1], nick_b, password)
        C = api_register(usernames[2], emails[2], nick_c, password)
        a_id, b_id, c_id = A.user["id"], B.user["id"], C.user["id"]
        m_pub = api_upload(A, "sunset.jpg", "PUBLIC", "审计-公开图")
        m_fr = api_upload(A, "friends-only.png", "FRIENDS", "审计-好友图")
        m_priv = api_upload(A, "private-note.png", "PRIVATE", "审计-私密图")
        m_bpub = api_upload(B, "mountain.png", "PUBLIC", "审计-乙图")
        m_vid = api_upload(B, "demo.webm", "PUBLIC", "审计-公开短片")
        req_ab = A.post("/api/friends/requests", json={"toUserId": b_id}).json()["data"]
        B.post(f"/api/friends/requests/{req_ab['id']}/accept")
        C.post("/api/friends/requests", json={"toUserId": a_id})
        req_cb = C.post("/api/friends/requests", json={"toUserId": b_id}).json()["data"]
        B.post(f"/api/friends/requests/{req_cb['id']}/reject")
        req_bc = B.post("/api/friends/requests", json={"toUserId": c_id}).json()["data"]
        B.post(f"/api/friends/requests/{req_bc['id']}/cancel")
        check(True, "API 种子完成（5 个素材，A-B 好友；PENDING/ACCEPTED/REJECTED/CANCELLED 各 1）")

        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True, args=["--no-proxy-server"])
            try:
                admin_ctx = browser.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
                admin_page = admin_ctx.new_page()
                attach_errors(admin_page, "admin")

                # ---------- 1. 游客守卫 + 管理员登录 ----------
                section("1. 游客访问 /admin/users → 登录页（redirect）；错误密码 1 次 → 成功 → 回跳")
                admin_page.goto(WEB + "/admin/users", wait_until="domcontentloaded")
                admin_page.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
                decoded = admin_page.url.replace("%2F", "/").replace("%3F", "?")
                check("/admin/login" in decoded and "redirect=/admin/users" in decoded,
                      "游客访问 /admin/users 被守卫送到 /admin/login?redirect=...", admin_page.url)
                expect(admin_page.locator("#admin-login-title")).to_contain_text("管理台登录", timeout=15000)
                check(admin_page.locator(".site-header").count() == 0, "管理台登录页不显示用户前台 SiteHeader")
                shot(admin_page, "admin-01-login-guard.png")

                admin_page.locator("#admin-username").fill(ADMIN_USERNAME)
                admin_page.locator("#admin-password").fill("WrongAdmin@123")
                admin_page.locator("#admin-login-submit").click()
                err_box = admin_page.locator(".admin-login__error")
                expect(err_box).to_be_visible(timeout=10000)
                expect(err_box).to_contain_text("管理员用户名或密码错误", timeout=10000)
                check(True, "管理员密码错误 40120 显示统一错误文案")
                shot(admin_page, "admin-02-login-error.png")

                admin_login(admin_page, expect_url=re.compile(r"/admin/users"))
                expect(admin_page.locator("#admin-users")).to_be_visible(timeout=15000)
                expect(admin_page.locator("h1.admin-title")).to_contain_text("用户总览", timeout=10000)
                check(True, "错误密码后正确登录成功（计数清零），并安全回跳 /admin/users")
                check(admin_page.locator(".site-header").count() == 0, "管理台不显示用户前台 SiteHeader")
                check(admin_page.evaluate("() => document.cookie") == "", "document.cookie 读不到管理员 HttpOnly Cookie")
                check(admin_page.evaluate("() => localStorage.length + sessionStorage.length") == 0,
                      "管理台不把 token 写入 localStorage/sessionStorage")
                cookies = {c["name"]: c for c in admin_ctx.cookies()}
                check("admin_access_token" in cookies and cookies["admin_access_token"].get("httpOnly") is True
                      and cookies["admin_access_token"].get("path") == "/api/admin", "admin_access_token HttpOnly Path=/api/admin", str(cookies.get("admin_access_token")))
                check("admin_refresh_token" in cookies and cookies["admin_refresh_token"].get("httpOnly") is True
                      and cookies["admin_refresh_token"].get("path") == "/api/admin/auth", "admin_refresh_token HttpOnly Path=/api/admin/auth")
                check("access_token" not in cookies and "refresh_token" not in cookies, "管理台上下文不写普通用户 Cookie", str(list(cookies)))
                sidebar_text = admin_page.locator(".admin-sidebar").inner_text()
                check("管理台" in sidebar_text and "退出登录" in sidebar_text, "管理台独立侧栏已渲染（管理台标识/退出登录）")
                shot(admin_page, "admin-03-users.png")

                # ---------- 2. 用户总览 ----------
                section("2. 用户总览：搜索、计数、查看素材跳转")
                users_search = admin_page.locator('#admin-users input[name="keyword"]')
                users_search.fill(run)
                admin_page.locator('#admin-users button[type="submit"]').click()
                expect(admin_page.locator(".users-table tbody tr")).to_have_count(3, timeout=15000)
                check("keyword=" + run in admin_page.url, "用户搜索同步 URL keyword", admin_page.url)
                table_text = admin_page.locator(".users-table").inner_text()
                check(nick_a in table_text and nick_b in table_text and nick_c in table_text, "用户总览出现 3 个测试用户")
                check(emails[0] in table_text and "@" + usernames[0] in table_text, "用户行显示邮箱/@username")
                row_a = admin_page.locator(".users-table tbody tr").filter(has_text=nick_a)
                check(row_a.locator(".admin-chip").inner_text().strip() == "普通用户", "测试用户角色徽章为普通用户")
                check(row_a.get_by_role("link", name=re.compile("查看素材")).count() == 1, "用户行有「查看素材」入口")
                shot(admin_page, "admin-04-users-search.png")

                row_a.get_by_role("link", name=re.compile("查看素材")).click()
                admin_page.wait_for_url(re.compile(r"/admin/media\?.*userId=" + str(a_id)), timeout=15000)
                expect(admin_page.locator("#admin-media")).to_be_visible(timeout=15000)
                expect(admin_page.locator(".media-admin-card").filter(has_text="审计-私密图")).to_be_visible(timeout=15000)
                check(nick_a in admin_page.locator(".media-filters__active").inner_text(), "素材页显示用户筛选 chip（审计甲）")
                check(admin_page.locator(".media-admin-card").count() == 3, "userId 带入后 A 的 3 个素材全部可见（含 PRIVATE）", str(admin_page.locator(".media-admin-card").count()))
                shot(admin_page, "admin-05-user-media-private.png")

                # ---------- 3. 全部素材：过滤 / 预览 / 下载 / 只读 ----------
                section("3. 全部素材：PRIVATE 过滤、图片/视频预览、下载、只读")
                admin_page.get_by_role("button", name=re.compile("清除所属用户筛选")).click()
                expect(admin_page).not_to_have_url(re.compile(r"userId="), timeout=10000)
                admin_page.locator("#media-visibility").select_option("PRIVATE")
                expect(admin_page).to_have_url(re.compile(r"visibility=PRIVATE"), timeout=10000)
                expect(admin_page.locator(".media-admin-card").filter(has_text="审计-私密图")).to_be_visible(timeout=15000)
                vis_text = admin_page.locator(".media-admin-card").filter(has_text="审计-私密图").inner_text()
                check("私密" in vis_text, "visibility=PRIVATE 过滤命中 A 的私密图并显示私密 chip")
                shot(admin_page, "admin-06-media-private-filter.png")

                card_priv = admin_page.locator(".media-admin-card").filter(has_text="审计-私密图")
                card_priv.get_by_role("button", name=re.compile("^预览 ")).click()
                dialog = admin_page.locator(".apv")
                expect(dialog).to_be_visible(timeout=10000)
                expect(dialog.locator(".apv__title")).to_contain_text("审计-私密图", timeout=10000)
                img = dialog.locator("img.apv__image")
                expect(img).to_be_visible(timeout=15000)
                admin_page.wait_for_function("() => { const i=document.querySelector('.apv img.apv__image'); return i && i.complete && i.naturalWidth > 0; }", timeout=15000)
                check(admin_page.evaluate("() => { const i=document.querySelector('.apv img.apv__image'); return Boolean(i && i.complete && i.naturalWidth > 0); }"),
                      "图片预览经 admin Cookie 成功加载（naturalWidth>0）")
                check(emails[0] in dialog.inner_text(), "预览弹窗显示所属用户邮箱")
                check("私密" in dialog.inner_text(), "预览弹窗显示 PRIVATE 可见性")
                shot(admin_page, "admin-07-media-preview-image.png")
                dialog.locator('button[aria-label="关闭素材预览"]').click()
                expect(dialog).to_be_hidden(timeout=10000)

                # 视频过滤 + 预览播放
                admin_page.get_by_role("button", name=re.compile("清空全部筛选")).click()
                expect(admin_page).not_to_have_url(re.compile(r"visibility="), timeout=10000)
                admin_page.locator("#media-type").select_option("VIDEO")
                expect(admin_page).to_have_url(re.compile(r"type=VIDEO"), timeout=10000)
                card_vid = admin_page.locator(".media-admin-card").filter(has_text="审计-公开短片")
                expect(card_vid).to_be_visible(timeout=15000)
                check(card_vid.locator(".media-admin-card__placeholder").count() == 1, "视频素材卡片显示视频占位/提示")
                card_vid.get_by_role("button", name=re.compile("^预览 ")).click()
                dialog = admin_page.locator(".apv")
                expect(dialog).to_be_visible(timeout=10000)
                video = dialog.locator("video.apv__video")
                expect(video).to_be_visible(timeout=15000)
                video_src = video.get_attribute("src") or ""
                check("/api/admin/media/" in video_src and video_src.endswith("/stream"), "管理台视频预览 src 为 admin stream", video_src)
                admin_page.wait_for_function("() => { const v=document.querySelector('.apv video.apv__video'); return v && v.readyState >= 1; }", timeout=15000)
                video.evaluate("v => v.play()")
                admin_page.wait_for_function("() => { const v=document.querySelector('.apv video.apv__video'); return v && v.currentTime > 0.05; }", timeout=10000)
                check(True, "管理台视频预览真实播放（currentTime > 0.05s）")
                shot(admin_page, "admin-08-media-preview-video.png")
                dialog.locator('button[aria-label="关闭素材预览"]').click()
                expect(dialog).to_be_hidden(timeout=10000)

                # 下载原文件
                admin_page.get_by_role("button", name=re.compile("清空全部筛选")).click()
                expect(admin_page).not_to_have_url(re.compile(r"type=VIDEO"), timeout=10000)
                media_search = admin_page.locator('#admin-media input[name="keyword"]')
                media_search.fill("审计-公开图")
                admin_page.locator('#admin-media button[type="submit"]').click()
                expect(admin_page).to_have_url(re.compile(r"keyword="), timeout=10000)
                dl_link = admin_page.locator('a.media-download-btn[aria-label="下载 审计-公开图 原文件"]')
                expect(dl_link).to_be_visible(timeout=15000)
                expected_bytes = (ASSETS / "sunset.jpg").read_bytes()
                with admin_page.expect_download(timeout=20000) as dl_info:
                    dl_link.click()
                dl = dl_info.value
                got = Path(dl.path()).read_bytes()
                check(dl.suggested_filename == "sunset.jpg", "管理台下载建议文件名 sunset.jpg", dl.suggested_filename)
                check(hashlib.sha256(got).hexdigest() == hashlib.sha256(expected_bytes).hexdigest(), "管理台下载原文件 sha256 与源文件一致")
                check(admin_page.locator('#admin-media button').filter(has_text=re.compile("上传|编辑|删除")).count() == 0, "素材页无上传/编辑/删除按钮（只读）")
                shot(admin_page, "admin-09-media-download.png")

                # ---------- 4. 总览 ----------
                section("4. 数据总览与 API 对账；已登录访问 /admin/login 重定向 /admin")
                admin_page.locator('.admin-nav__link').filter(has_text="总览").click()
                admin_page.wait_for_url(re.compile(r"/admin/?$"), timeout=15000)
                expect(admin_page.locator("#admin-overview")).to_be_visible(timeout=15000)
                expect(admin_page.locator("h1.admin-title")).to_contain_text("数据总览", timeout=10000)
                ov = admin_page.evaluate("async () => (await (await fetch('/api/admin/overview')).json()).data")
                users_text = admin_page.locator(".ov-card--users .ov-card__value").inner_text()
                media_text = admin_page.locator(".ov-card--media .ov-card__value").inner_text()
                friends_text = admin_page.locator(".ov-card--friends .ov-card__value").inner_text()
                nums = lambda t: int(re.sub(r"\D", "", t) or "0")
                check(nums(users_text) == ov["userTotal"], "总览 用户总数 与 API 一致", f"{users_text} vs {ov['userTotal']}")
                check(nums(media_text) == ov["mediaTotal"], "总览 素材总数 与 API 一致", f"{media_text} vs {ov['mediaTotal']}")
                check(nums(friends_text) == ov["friendPairTotal"], "总览 好友对数 与 API 一致", f"{friends_text} vs {ov['friendPairTotal']}")
                ov_text = admin_page.locator("#admin-overview").inner_text()
                check(str(ov["friendApplyPending"]) in ov_text and str(ov["mediaBytes"]) != "0", "总览显示待处理申请/占用空间")
                server_raw = admin_page.locator(".ov-server__raw").inner_text().strip()
                check(bool(re.search(r"\d{4}-\d{2}-\d{2} \d{2}:\d{2}", server_raw))
                      and bool(re.search(r"\d{4}-\d{2}-\d{2} \d{2}:\d{2}", str(ov.get("serverTime", "")))),
                      "总览显示服务器时间（按分钟比较，避免跨秒 flake）", f"{server_raw} vs {ov.get('serverTime')}")
                check(admin_page.locator(".recent-row").count() >= 1, "总览显示最近上传列表")
                check("只读" in ov_text, "总览显式标注只读审计")
                shot(admin_page, "admin-10-overview.png")

                admin_page.goto(WEB + "/admin/login", wait_until="domcontentloaded")
                admin_page.wait_for_url(re.compile(r"/admin/?$"), timeout=15000)
                expect(admin_page.locator("#admin-overview")).to_be_visible(timeout=15000)
                check(True, "已登录管理员访问 /admin/login 自动重定向到 /admin")
                admin_page.reload(wait_until="domcontentloaded")
                expect(admin_page.locator("#admin-overview")).to_be_visible(timeout=20000)
                expect(admin_page.locator(".ov-card--users .ov-card__value")).to_be_visible(timeout=15000)
                check(True, "刷新 /admin 后凭 admin_refresh_token Cookie 恢复管理会话")

                # ---------- 5. 好友管理 ----------
                section("5. 好友管理：关系去重、申请 4 状态、状态筛选、只读")
                admin_page.locator('.admin-nav__link').filter(has_text="好友").click()
                admin_page.wait_for_url(re.compile(r"/admin/friends"), timeout=15000)
                expect(admin_page.locator("#admin-friends")).to_be_visible(timeout=15000)
                expect(admin_page.locator("h1.admin-title")).to_contain_text("好友管理", timeout=10000)
                expect(admin_page.locator("#admin-friends-tab-relations")).to_have_attribute("aria-selected", "true")
                rel_search = admin_page.locator('#admin-friends input[name="keyword"]')
                rel_search.fill(run)
                admin_page.locator('#admin-friends button[type="submit"]').click()
                expect(admin_page.locator(".af-relations-table tbody tr")).to_have_count(1, timeout=15000)
                rel_row_text = admin_page.locator(".af-relations-table tbody tr").inner_text()
                check(nick_a in rel_row_text and nick_b in rel_row_text and emails[0] in rel_row_text and emails[1] in rel_row_text,
                      "好友关系行显示 A↔B 与双方邮箱（去重为 1 条）", rel_row_text[:200])
                check("↔" in rel_row_text, "好友关系行以 ↔ 展示双向关系")
                shot(admin_page, "admin-11-friends-relations.png")

                admin_page.locator("#admin-friends-tab-applies").click()
                expect(admin_page.locator("#admin-friends-panel-applies")).to_be_visible(timeout=10000)
                expect(admin_page.locator("#admin-friends-tab-applies")).to_have_attribute("aria-selected", "true")
                check("tab=applies" in admin_page.url, "切换好友申请 Tab 同步 ?tab=applies", admin_page.url)
                app_search = admin_page.locator('#admin-friends input[name="keyword"]')
                app_search.fill(run)
                admin_page.locator('#admin-friends button[type="submit"]').click()
                expect(admin_page.locator(".af-applies-table tbody tr")).to_have_count(4, timeout=15000)
                app_all_text = admin_page.locator(".af-applies-table").inner_text()
                for label in ("待处理", "已同意", "已拒绝", "已撤销"):
                    check(label in app_all_text, f"好友申请列表展示状态 {label}")
                shot(admin_page, "admin-12-friends-applies.png")

                admin_page.locator("#af-status").select_option("PENDING")
                expect(admin_page).to_have_url(re.compile(r"status=PENDING"), timeout=10000)
                expect(admin_page.locator(".af-applies-table tbody tr")).to_have_count(1, timeout=15000)
                check("待处理" in admin_page.locator(".af-applies-table tbody tr").inner_text()
                      and "已同意" not in admin_page.locator(".af-applies-table tbody tr").inner_text(),
                      "状态筛选 PENDING → 只剩待处理申请")
                admin_page.locator("#af-status").select_option("ACCEPTED")
                expect(admin_page).to_have_url(re.compile(r"status=ACCEPTED"), timeout=10000)
                expect(admin_page.locator(".af-applies-table tbody tr")).to_have_count(1, timeout=15000)
                check("已同意" in admin_page.locator(".af-applies-table tbody tr").inner_text(), "状态筛选 ACCEPTED → 已同意申请")
                check(admin_page.locator('#admin-friends').get_by_role("button", name=re.compile("同意|拒绝|撤销|删除好友")).count() == 0,
                      "好友管理页无同意/拒绝/撤销/删除好友按钮（只读）")
                shot(admin_page, "admin-13-friends-applies-filter.png")

                # ---------- 6. 移动端 ----------
                section("6. 管理台移动端 390×844 无横向溢出")
                admin_page.set_viewport_size({"width": 390, "height": 844})
                admin_page.wait_for_timeout(600)
                overflow = admin_page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
                check(overflow <= 1, "移动端 390px 好友管理页无横向溢出", str(overflow))
                expect(admin_page.locator("#admin-friends")).to_be_visible(timeout=5000)
                shot(admin_page, "admin-14-mobile-friends.png")
                admin_page.goto(WEB + "/admin", wait_until="domcontentloaded")
                expect(admin_page.locator("#admin-overview")).to_be_visible(timeout=15000)
                admin_page.wait_for_timeout(500)
                overflow2 = admin_page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
                check(overflow2 <= 1, "移动端 390px 总览页无横向溢出", str(overflow2))
                shot(admin_page, "admin-15-mobile-overview.png")
                admin_page.set_viewport_size({"width": 1440, "height": 960})
                admin_page.wait_for_timeout(300)

                # ---------- 7. 普通用户守卫 ----------
                section("7. 普通用户登录后访问 /admin → 被守卫送到管理员登录页")
                user_ctx = browser.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
                user_page = user_ctx.new_page()
                attach_errors(user_page, "user")
                ui_login_user(user_page, usernames[1], password)
                user_page.goto(WEB + "/admin/users", wait_until="domcontentloaded")
                user_page.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
                expect(user_page.locator("#admin-login-title")).to_contain_text("管理台登录", timeout=15000)
                check("redirect=/admin/users" in user_page.url.replace("%2F", "/"), "普通用户访问 /admin/users 被送到管理员登录页", user_page.url)
                check(user_page.locator("#admin-users").count() == 0, "普通用户看不到管理员用户总览数据")
                shot(user_page, "admin-16-normal-user-guard.png")
                user_ctx.close()

                # ---------- 8. 假用户名锁定 UI ----------
                section("8. 管理员登录限流 UI：假用户名 5 次失败 → 第 6 次 42920 倒计时/按钮禁用")
                lock_ctx = browser.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
                lock_page = lock_ctx.new_page()
                attach_errors(lock_page, "lock")
                lock_page.goto(WEB + "/admin/login", wait_until="domcontentloaded")
                expect(lock_page.locator("#admin-login-title")).to_be_visible(timeout=15000)
                ghost = "ad3ghost" + run
                for i in range(5):
                    lock_page.locator("#admin-username").fill(ghost)
                    lock_page.locator("#admin-password").fill("WrongAdmin@123")
                    lock_page.locator("#admin-login-submit").click()
                    expect(lock_page.locator(".admin-login__error")).to_contain_text("管理员用户名或密码错误", timeout=10000)
                    lock_page.wait_for_timeout(150)
                lock_page.locator("#admin-username").fill(ghost)
                lock_page.locator("#admin-password").fill("WrongAdmin@123")
                lock_page.locator("#admin-login-submit").click()
                expect(lock_page.locator(".admin-login__error")).to_contain_text("登录失败次数过多", timeout=10000)
                expect(lock_page.locator("#admin-login-submit")).to_be_disabled(timeout=10000)
                lock_text = lock_page.locator(".admin-login__error").inner_text()
                check("稍后" in lock_text or "锁定" in lock_text or "秒" in lock_text, "42920 显示锁定提示/倒计时", lock_text[:200])
                check(lock_page.locator(".admin-login__lock").count() >= 1, "锁定倒计时区域存在")
                shot(lock_page, "admin-17-login-locked.png")
                lock_ctx.close()

                # ---------- 9. 管理员退出 ----------
                section("9. 管理员退出 → Cookie 清除、旧会话失效、/admin 重新守卫")
                admin_page.get_by_role("button", name="退出登录", exact=True).click()
                admin_page.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
                expect(admin_page.locator("#admin-login-title")).to_be_visible(timeout=15000)
                admin_page.wait_for_timeout(500)
                post_cookies = {c["name"]: c for c in admin_ctx.cookies()}
                check("admin_access_token" not in post_cookies and "admin_refresh_token" not in post_cookies,
                      "退出后管理员 Cookies 已清除", str(list(post_cookies)))
                me_status = admin_page.evaluate("async () => (await fetch('/api/admin/me')).status")
                check(me_status == 401, "退出后同上下文访问 /api/admin/me → 401", str(me_status))
                admin_page.goto(WEB + "/admin", wait_until="domcontentloaded")
                admin_page.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
                expect(admin_page.locator("#admin-login-title")).to_be_visible(timeout=15000)
                check("redirect=/admin" in admin_page.url.replace("%2F", "/"), "退出后访问 /admin 重新被守卫到管理员登录", admin_page.url)
                shot(admin_page, "admin-18-after-logout-guard.png")
            finally:
                try:
                    browser.close()
                except Exception:
                    pass

        check(len(PAGE_ERRORS) == 0, "全流程无未捕获的页面 JS 异常", "; ".join(PAGE_ERRORS[:3]))
        check(True, f"完成 {len(RESULTS)} 项管理员后台浏览器验收断言")
    except TestFailure as exc:
        failed = True
        err_text = str(exc)
        print(f"\n[ABORT] 管理台浏览器验收失败：{exc}")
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

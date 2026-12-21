#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
AAALife 第 1 期 · 独立浏览器 E2E 验收（Playwright / Chromium）
===============================================================

从干净数据库出发，走真实前端（Vite dev + 真实后端 + MySQL + 日志取码）：
  注册 → 编辑资料/头像 → 批量上传（逐条选可见范围）→ 筛选/排序 → 游客视角 →
  好友视角（SQL 建立 friend_relation）→ 非好友视角 → 解除好友 →
  编辑素材/快速改权限（游客列表同步变化）→ 图片/视频预览与视频真实播放 →
  下载 sha256 校验 → 删除二次确认 → 刷新保持登录 → 退出/重新登录 →
  移动端 390×844 响应式（2 列、无横向溢出）→ 404 / 重置密码页。

独立于 frontend-dev 自己的 E2E 脚本；测试数据 `e2e<run>` 前缀，结束后清理。

用法（在仓库根目录，服务已启动：后端 8080 + Vite dev 5173）：
  python scripts/e2e_browser_phase1.py
  python scripts/e2e_browser_phase1.py --keep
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
SHOTS = ROOT / "test-results" / "e2e-browser-shots"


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
        host=DB_HOST,
        port=DB_PORT,
        user=DB_USER,
        password=DB_PASSWORD,
        database=DB_NAME,
        charset="utf8mb4",
        cursorclass=pymysql.cursors.DictCursor,
        autocommit=True,
    )


def db_exec(sql, params=()):
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            cur.execute(sql, params)
            return cur.rowcount
    finally:
        conn.close()


def api_register(username: str, email: str, nickname: str, password: str):
    """通过真实 API 注册辅助账号（验证码仍从后端日志取）；返回 user dict。"""
    offset = log_size()
    r = requests.post(API + "/api/auth/email-code", json={"email": email, "purpose": "REGISTER"}, timeout=20)
    if r.status_code != 200:
        raise TestFailure(f"api register email-code failed {r.status_code}: {r.text[:200]}")
    code = wait_email_code(email, "REGISTER", offset)
    r = requests.post(
        API + "/api/auth/register",
        json={
            "username": username,
            "nickname": nickname,
            "email": email,
            "password": password,
            "emailCode": code,
        },
        timeout=20,
    )
    if r.status_code != 200:
        raise TestFailure(f"api register failed {r.status_code}: {r.text[:300]}")
    return r.json()["data"]["user"]


def shot(page, name: str, full=True):
    SHOTS.mkdir(parents=True, exist_ok=True)
    path = SHOTS / name
    page.wait_for_timeout(350)
    page.screenshot(path=str(path), full_page=full)
    return str(path.relative_to(ROOT))


def fetch_from_page(page, path: str, method="GET", body=None):
    """在页面上下文里用同源 fetch（自动携带 HttpOnly Cookie），返回 status/code/json。"""
    return page.evaluate(
        """async ({path, method, body}) => {
            const init = { method, headers: {} };
            if (body !== null) { init.headers['Content-Type'] = 'application/json'; init.body = JSON.stringify(body); }
            try {
                const r = await fetch(path, init);
                let j = null;
                try { j = await r.json(); } catch (e) {}
                return { status: r.status, code: j ? j.code : null, body: j };
            } catch (e) {
                return { status: 0, code: null, error: String(e) };
            }
        }""",
        {"path": path, "method": method, "body": body},
    )


def attach_error_collectors(page, label: str):
    def on_pageerror(err):
        PAGE_ERRORS.append(f"{label}: {err}")

    def on_console(msg):
        if msg.type == "error":
            CONSOLE_ERRORS.append(f"{label}: {msg.text[:300]}")

    page.on("pageerror", on_pageerror)
    page.on("console", on_console)


def titles_of(page):
    return [t.strip() for t in page.locator("article.media-card .media-card__title").all_text_contents()]


def poll_until(fn, timeout=15.0, interval=0.2, message=""):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = fn()
            if last:
                return last
        except Exception as exc:  # DOM 切换期间可容忍瞬态异常
            last = exc
        time.sleep(interval)
    raise TestFailure(f"等待超时：{message}；最后结果={last!r}")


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


def run_suite(br, state):
    run = state["run"]
    owner_user = state["owner_user"]
    owner_email = state["owner_email"]
    friend_user = state["friend_user"]
    friend_email = state["friend_email"]
    stranger_user = state["stranger_user"]
    stranger_email = state["stranger_email"]
    password = state["password"]

    # ============================================================ 1. 注册
    section("1. 打开登录页 → 注册（邮箱验证码从日志读取）→ 自动进入自己主页")
    owner_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    owner_page = owner_ctx.new_page()
    attach_error_collectors(owner_page, "owner")
    owner_page.goto(WEB + "/", wait_until="domcontentloaded")
    owner_page.wait_for_url(re.compile(r"/login"))
    expect(owner_page.locator("#auth-tab-login")).to_be_visible(timeout=15000)
    check(owner_page.url.endswith("/login"), "未登录访问 / 自动到登录页", owner_page.url)
    shot(owner_page, "ind01-login-desktop.png")

    owner_page.goto(WEB + "/login?tab=register", wait_until="domcontentloaded")
    reg_panel = owner_page.locator("#auth-panel-register")
    expect(reg_panel).to_be_visible(timeout=15000)
    reg_panel.locator('input[name="username"]').fill(owner_user)
    reg_panel.locator('input[name="nickname"]').fill("小满")
    reg_panel.locator('input[name="email"]').fill(owner_email)

    # 先点一次发送（验证码通过日志取得）
    offset = log_size()
    reg_panel.locator("button.send-code-btn").click()
    code = wait_email_code(owner_email, "REGISTER", offset, timeout=20)
    check(re.fullmatch(r"\d{6}", code) is not None, "注册页发送验证码并从日志取到 6 位码", code)
    reg_panel.locator('input[name="emailCode"]').fill(code)
    reg_panel.locator('input[name="password"]').fill(password)
    reg_panel.locator('input[name="confirmPassword"]').fill(password)
    shot(owner_page, "ind02-register-filled.png")

    reg_panel.get_by_role("button", name=re.compile("注册并进入拾光集")).click()
    owner_page.wait_for_url(re.compile(r"/u/" + re.escape(owner_user)), timeout=20000)
    expect(owner_page.locator("#profile-display-name")).to_contain_text("小满", timeout=15000)
    expect(owner_page.locator(".hero-bio")).to_be_visible(timeout=15000)
    check(owner_page.url.endswith(f"/u/{owner_user}"), "注册成功后自动跳转到本人主页（大小写保留）", owner_page.url)
    check(owner_page.locator(".hero-handle").inner_text().strip() == f"@{owner_user}", "主页 @username 保留注册时的大小写", owner_page.locator(".hero-handle").inner_text())
    check(owner_page.get_by_role("button", name="上传作品", exact=True).is_visible(), "本人主页显示「上传作品」按钮")
    check(owner_page.locator(".media-card").count() == 0, "新用户主页为空态")
    shot(owner_page, "ind03-own-home-empty.png")

    # Token 不落 Web Storage；Cookie HttpOnly
    cookies = owner_ctx.cookies()
    ck = {c["name"]: c for c in cookies}
    check("access_token" in ck and ck["access_token"].get("httpOnly") is True, "access_token Cookie 为 HttpOnly")
    check("refresh_token" in ck and ck["refresh_token"].get("httpOnly") is True, "refresh_token Cookie 为 HttpOnly")
    check(ck["refresh_token"].get("path") == "/api/auth", "refresh_token Cookie Path=/api/auth", str(ck["refresh_token"].get("path")))
    check(ck["access_token"].get("path") == "/api", "access_token Cookie Path=/api", str(ck["access_token"].get("path")))
    check(owner_page.evaluate("() => document.cookie") == "", "document.cookie 读不到 HttpOnly Token")
    check(owner_page.evaluate("() => localStorage.length + sessionStorage.length") == 0, "localStorage/sessionStorage 不存 Token")

    # ============================================================ 2. 资料 / 头像
    section("2. 编辑资料 → 上传头像")
    owner_page.get_by_role("button", name="编辑资料", exact=True).click()
    pdialog = owner_page.locator(".el-dialog").filter(has_text="编辑个人资料")
    expect(pdialog).to_be_visible(timeout=10000)
    pdialog.locator('input[name="nickname"]').fill("小满的拾光")
    pdialog.locator('textarea[name="bio"]').fill("把日子过成喜欢的样子。")
    pdialog.get_by_role("button", name=re.compile("保存修改")).click()
    expect(pdialog).to_be_hidden(timeout=10000)
    expect(owner_page.locator("#profile-display-name")).to_contain_text("小满的拾光", timeout=10000)
    expect(owner_page.locator(".hero-bio")).to_contain_text("把日子过成喜欢的样子。", timeout=10000)
    check(True, "编辑昵称与简介成功并立即反映在主页")

    avatar_input = owner_page.locator('.avatar-wrap input[type="file"]')
    avatar_input.set_input_files(str(ASSETS / "avatar.png"))
    expect(owner_page.locator('.avatar-wrap img[src*="/avatar?v="]')).to_have_count(1, timeout=15000)
    avatar_src = owner_page.locator('.avatar-wrap img').first.get_attribute("src")
    check(avatar_src and "/api/users/" in avatar_src and "/avatar?v=" in avatar_src, "头像上传成功，URL 带版本参数", str(avatar_src))
    shot(owner_page, "ind04-profile-edited-avatar.png")

    # ============================================================ 3. 批量上传
    section("3. 批量上传 4 个文件（2 图公开 / 1 图仅好友 / 1 图私密 / 1 视频公开）")
    owner_page.get_by_role("button", name="上传作品", exact=True).click()
    udialog = owner_page.locator(".el-dialog").filter(has_text="添一份新的拾光")
    expect(udialog).to_be_visible(timeout=10000)
    file_input = udialog.locator('input[type="file"]')
    expect(file_input).to_be_attached(timeout=15000)
    file_input.set_input_files(
        [
            str(ASSETS / "sunset.jpg"),
            str(ASSETS / "friends-only.png"),
            str(ASSETS / "private-note.png"),
            str(ASSETS / "demo.webm"),
        ]
    )
    expect(udialog.locator(".upload-item")).to_have_count(4, timeout=15000)
    check(udialog.locator(".upload-item").count() == 4, "多选 4 个文件后上传队列 4 项")
    shot(owner_page, "ind05-upload-items-unset.png", full=False)

    # 未选可见范围时，开始上传按钮禁用（必须逐条选择）
    start_btn = udialog.get_by_role("button", name=re.compile("开始上传"))
    check(start_btn.is_disabled(), "未选择可见范围时「开始上传」禁用")

    def item_by_name(name):
        return udialog.locator(".upload-item").filter(has_text=name)

    # 逐条选择可见范围 + 标题/描述
    item_by_name("sunset.jpg").locator('[role="radiogroup"] button').filter(has_text="公开").click()
    item_by_name("friends-only.png").locator('[role="radiogroup"] button').filter(has_text="仅好友").click()
    item_by_name("private-note.png").locator('[role="radiogroup"] button').filter(has_text="仅自己").click()
    item_by_name("demo.webm").locator('[role="radiogroup"] button').filter(has_text="公开").click()

    item_by_name("sunset.jpg").locator('input[aria-label^="标题："]').fill("海边日落")
    item_by_name("sunset.jpg").locator('input[aria-label^="描述："]').fill("金色时刻")
    item_by_name("friends-only.png").locator('input[aria-label^="标题："]').fill("只给好友")
    item_by_name("private-note.png").locator('input[aria-label^="标题："]').fill("私密手记")
    item_by_name("demo.webm").locator('input[aria-label^="标题："]').fill("山间短片")
    item_by_name("demo.webm").locator('input[aria-label^="描述："]').fill("一段小短片")

    start_btn = udialog.get_by_role("button", name=re.compile("开始上传"))
    check(start_btn.is_enabled(), "逐条选择可见范围后「开始上传」可用")
    shot(owner_page, "ind06-upload-ready.png", full=False)
    start_btn.click()
    expect(udialog.locator(".upload-footer__stats")).to_contain_text("成功", timeout=60000)
    poll_until(lambda: "成功 4" in (udialog.locator(".upload-footer__stats").inner_text() or ""), timeout=60, message="上传成功计数")
    shot(owner_page, "ind07-upload-success.png", full=False)
    # 点击「完成」关闭
    udialog.get_by_role("button", name=re.compile("^完成$")).click()
    expect(udialog).to_be_hidden(timeout=10000)
    expect(owner_page.locator("article.media-card")).to_have_count(4, timeout=20000)
    check(True, "上传成功并关闭弹窗后，列表显示 4 件素材")
    shot(owner_page, "ind08-own-gallery-4items.png")

    # 从当前登录态同源 GET 自己的列表，拿到 id 映射（Bearer 不需要，Cookie 自动带）
    own_res = owner_page.evaluate("async () => (await (await fetch('/api/users/' + encodeURIComponent(location.pathname.split('/').pop()) + '/media?size=50')).json())")
    own_items = own_res["data"]["items"]
    check(len(own_items) == 4, "当前会话拉取本人列表为 4 件", str(len(own_items)))
    by_title = {i["title"]: i for i in own_items}
    for expected_title in ("海边日落", "只给好友", "私密手记", "山间短片"):
        check(expected_title in by_title, f"列表中包含素材「{expected_title}」")
    public_ids = {by_title["海边日落"]["id"], by_title["山间短片"]["id"]}
    friends_id = by_title["只给好友"]["id"]
    private_id = by_title["私密手记"]["id"]
    sunset_id = by_title["海边日落"]["id"]
    video_id = by_title["山间短片"]["id"]
    state["ids"] = {"sunset": sunset_id, "friends": friends_id, "private": private_id, "video": video_id}

    # 默认标题/可见范围（从接口确认）
    check(by_title["只给好友"]["visibility"] == "FRIENDS", "「只给好友」visibility=FRIENDS")
    check(by_title["私密手记"]["visibility"] == "PRIVATE", "「私密手记」visibility=PRIVATE")
    check(by_title["海边日落"]["visibility"] == "PUBLIC" and by_title["山间短片"]["visibility"] == "PUBLIC", "公开素材 visibility=PUBLIC")

    # ============================================================ 4. 筛选 / 排序
    section("4. 类型筛选 / 上传时间排序 / 网格列数")
    type_group = owner_page.locator('.segmented[aria-label="按素材类型筛选"]')
    sort_group = owner_page.locator('.segmented[aria-label="素材排序方式"]')

    type_group.get_by_role("button", name="图片").click()
    expect(owner_page.locator("article.media-card")).to_have_count(3, timeout=10000)
    check(set(titles_of(owner_page)) == {"海边日落", "只给好友", "私密手记"}, "按「图片」筛选 → 3 件图片")

    type_group.get_by_role("button", name="视频").click()
    expect(owner_page.locator("article.media-card")).to_have_count(1, timeout=10000)
    check(titles_of(owner_page) == ["山间短片"], "按「视频」筛选 → 1 件视频")

    type_group.get_by_role("button", name="全部").click()
    expect(owner_page.locator("article.media-card")).to_have_count(4, timeout=10000)

    newest_titles = titles_of(owner_page)
    sort_group.get_by_role("button", name="最早上传").click()
    oldest_titles = poll_until(
        lambda: (lambda t: t if t == list(reversed(newest_titles)) else None)(titles_of(owner_page)),
        timeout=10,
        message="OLDEST 排序应反转 NEWEST",
    )
    check(oldest_titles == list(reversed(newest_titles)), "切换「最早上传」后顺序与「最新上传」相反", f"{newest_titles} vs {oldest_titles}")
    sort_group.get_by_role("button", name="最新上传").click()
    poll_until(lambda: titles_of(owner_page) == newest_titles, timeout=10, message="恢复 NEWEST")
    check(True, "切回「最新上传」恢复倒序")

    cols_desktop = owner_page.locator(".media-grid").evaluate(
        "el => getComputedStyle(el).gridTemplateColumns.split(' ').filter(Boolean).length"
    )
    check(cols_desktop >= 3, "桌面 1440 宽网格为多列（>=3）", str(cols_desktop))

    # ============================================================ 5. 游客视角
    section("5. 游客视角：仅 PUBLIC、无本人控件、直接访问非公开接口被拒")
    guest_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    guest_page = guest_ctx.new_page()
    attach_error_collectors(guest_page, "guest")
    guest_page.goto(f"{WEB}/u/{owner_user.lower()}", wait_until="domcontentloaded")
    expect(guest_page.locator("#profile-display-name")).to_contain_text("小满的拾光", timeout=15000)
    check(guest_page.locator(".hero-handle").inner_text().strip() == f"@{owner_user}", "游客用小写主页路径也能访问并显示注册时大小写", guest_page.locator(".hero-handle").inner_text())
    expect(guest_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    guest_titles = titles_of(guest_page)
    check(set(guest_titles) == {"海边日落", "山间短片"}, "游客主页只显示 2 件 PUBLIC 素材", str(guest_titles))
    check(guest_page.locator('button[aria-label^="编辑 "]').count() == 0, "游客不显示编辑按钮")
    check(guest_page.locator('button[aria-label^="删除 "]').count() == 0, "游客不显示删除按钮")
    check(guest_page.locator(".visibility-chip").count() == 0, "游客不显示可见范围切换控件")
    check(not guest_page.get_by_role("button", name="上传作品", exact=True).is_visible(), "游客不显示上传按钮")
    check(guest_page.get_by_text("登录 / 注册").count() >= 1, "游客页面显示「登录 / 注册」入口")
    shot(guest_page, "ind09-guest-profile.png")

    # 游客直接调用接口：非公开详情 401；公开详情 200
    r_friend = fetch_from_page(guest_page, f"/api/media/{friends_id}")
    check(r_friend["status"] == 401 and r_friend["code"] == 40100, "游客直接 GET 仅好友素材 → 40100", str(r_friend)[:120])
    r_private = fetch_from_page(guest_page, f"/api/media/{private_id}")
    check(r_private["status"] == 401 and r_private["code"] == 40100, "游客直接 GET 私密素材 → 40100", str(r_private)[:120])
    r_public = fetch_from_page(guest_page, f"/api/media/{sunset_id}")
    check(r_public["status"] == 200 and r_public["code"] == 0, "游客 GET 公开素材详情 → 200")

    # 游客保存截图：不持久化刷新后仍为公开内容
    guest_page.reload(wait_until="domcontentloaded")
    expect(guest_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(guest_page.locator(".visibility-chip").count() == 0, "游客刷新后仍为游客视角")

    # 游客移动端
    guest_page.set_viewport_size({"width": 390, "height": 844})
    guest_page.wait_for_timeout(500)
    overflow_guest = guest_page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
    check(overflow_guest <= 1, "游客移动端 390px 无横向溢出", str(overflow_guest))
    cols_guest_mobile = guest_page.locator(".media-grid").evaluate(
        "el => getComputedStyle(el).gridTemplateColumns.split(' ').filter(Boolean).length"
    )
    check(cols_guest_mobile == 2, "游客移动端网格为 2 列", str(cols_guest_mobile))
    shot(guest_page, "ind10-guest-mobile.png")
    guest_page.set_viewport_size({"width": 1440, "height": 960})

    # ============================================================ 6. 好友 / 非好友
    section("6. 好友（SQL 建关系）→ 3 件；非好友 → 2 件；解除好友立即失效")
    friend_user_info = api_register(friend_user, friend_email, "阿周", password)
    stranger_user_info = api_register(stranger_user, stranger_email, "路人甲", password)
    state["friend_id"] = friend_user_info["id"]
    state["stranger_id"] = stranger_user_info["id"]
    owner_id = own_items[0]["owner"]["id"]

    db_exec(
        "INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (%s,%s,NOW()), (%s,%s,NOW())",
        (owner_id, friend_user_info["id"], friend_user_info["id"], owner_id),
    )

    def login_ui(ctx, page, username):
        page.goto(WEB + "/login", wait_until="domcontentloaded")
        panel = page.locator("#auth-panel-login")
        expect(panel).to_be_visible(timeout=15000)
        panel.locator('input[name="username"]').fill(username)
        panel.locator('input[name="password"]').fill(password)
        panel.get_by_role("button", name=re.compile("进入我的拾光集")).click()
        page.wait_for_url(re.compile(r"/u/" + re.escape(username)), timeout=20000)
        expect(page.locator("#profile-display-name")).to_be_visible(timeout=15000)

    friend_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    friend_page = friend_ctx.new_page()
    attach_error_collectors(friend_page, "friend")
    login_ui(friend_ctx, friend_page, friend_user)
    friend_page.goto(f"{WEB}/u/{owner_user}", wait_until="domcontentloaded")
    expect(friend_page.locator("article.media-card")).to_have_count(3, timeout=15000)
    friend_titles = titles_of(friend_page)
    check(set(friend_titles) == {"海边日落", "只给好友", "山间短片"}, "好友主页可见 PUBLIC + FRIENDS（3 件），不见私密", str(friend_titles))
    # 第 2 期顶部导航也有「好友」文字，这里限定到主页的 friend-chip，避免误匹配导航链接
    check(friend_page.locator(".friend-chip").count() == 1 and friend_page.locator(".friend-chip").inner_text().strip() == "好友",
          "好友主页显示「好友」标识")
    check(friend_page.locator('button[aria-label^="编辑 "]').count() == 0, "好友视角不显示编辑/删除/可见范围控件")
    check(friend_page.locator(".visibility-chip").count() == 0, "好友视角不显示可见范围控件")
    shot(friend_page, "ind11-friend-profile.png")
    r_f = fetch_from_page(friend_page, f"/api/media/{friends_id}")
    check(r_f["status"] == 200 and r_f["code"] == 0, "好友 GET 仅好友素材 → 200")
    r_fp = fetch_from_page(friend_page, f"/api/media/{private_id}")
    check(r_fp["status"] == 403 and r_fp["code"] == 40301, "好友 GET 私密素材 → 40301", str(r_fp)[:120])
    r_fpatch = fetch_from_page(
        friend_page,
        f"/api/media/{sunset_id}",
        method="PATCH",
        body={"title": "hijack", "description": "", "visibility": "PUBLIC"},
    )
    check(r_fpatch["status"] == 403 and r_fpatch["code"] == 40302, "好友 PATCH 他人素材 → 40302", str(r_fpatch)[:120])

    stranger_ctx = br.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
    stranger_page = stranger_ctx.new_page()
    attach_error_collectors(stranger_page, "stranger")
    login_ui(stranger_ctx, stranger_page, stranger_user)
    stranger_page.goto(f"{WEB}/u/{owner_user}", wait_until="domcontentloaded")
    expect(stranger_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    stranger_titles = titles_of(stranger_page)
    check(set(stranger_titles) == {"海边日落", "山间短片"}, "非好友登录用户只看到 2 件 PUBLIC", str(stranger_titles))
    check(stranger_page.locator('button[aria-label^="编辑 "]').count() == 0, "非好友视角无编辑控件")
    r_sf = fetch_from_page(stranger_page, f"/api/media/{friends_id}")
    check(r_sf["status"] == 403 and r_sf["code"] == 40301, "非好友 GET 仅好友素材 → 40301", str(r_sf)[:120])
    r_sp = fetch_from_page(stranger_page, f"/api/media/{private_id}")
    check(r_sp["status"] == 403 and r_sp["code"] == 40301, "非好友 GET 私密素材 → 40301", str(r_sp)[:120])
    r_spatch = fetch_from_page(
        stranger_page,
        f"/api/media/{sunset_id}",
        method="PATCH",
        body={"title": "hijack", "description": "", "visibility": "PUBLIC"},
    )
    check(r_spatch["status"] == 403 and r_spatch["code"] == 40302, "非好友 PATCH 他人素材 → 40302", str(r_spatch)[:120])
    shot(stranger_page, "ind12-stranger-profile.png")

    # 解除好友 → 立即失效
    db_exec("DELETE FROM friend_relation WHERE (user_id=%s AND friend_id=%s) OR (user_id=%s AND friend_id=%s)",
            (owner_id, friend_user_info["id"], friend_user_info["id"], owner_id))
    friend_page.reload(wait_until="domcontentloaded")
    expect(friend_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(friend_page)) == {"海边日落", "山间短片"}, "解除好友后列表立即退回 2 件 PUBLIC")
    r_f2 = fetch_from_page(friend_page, f"/api/media/{friends_id}")
    check(r_f2["status"] == 403 and r_f2["code"] == 40301, "解除好友后 GET 仅好友素材 → 40301")
    check(friend_page.locator(".friend-chip").count() == 0, "解除好友后不再显示「好友」标识")
    friend_page.screenshot(path=str(SHOTS / "ind13-friend-removed.png"), full_page=True)

    # ============================================================ 7. 编辑 / 快速改权限
    section("7. 编辑标题/描述/可见范围 → 游客列表立即变化；快捷改回公开")
    owner_page.reload(wait_until="domcontentloaded")
    expect(owner_page.locator("article.media-card")).to_have_count(4, timeout=15000)
    check(True, "刷新页面后 Cookie 自动 refresh 恢复登录态（仍为本人 4 件）")

    sunset_card = owner_page.locator("article.media-card").filter(has_text="海边日落")
    sunset_card.locator('button[aria-label^="编辑 "]').click()
    edialog = owner_page.locator(".el-dialog").filter(has_text="编辑这份拾光")
    expect(edialog).to_be_visible(timeout=10000)
    edialog.locator('input[name="mediaTitle"]').fill("海边落日")
    edialog.locator('textarea[name="mediaDescription"]').fill("更新后的描述")
    edialog.locator('[role="radiogroup"] button').filter(has_text="仅好友").click()
    shot(owner_page, "ind14-edit-media-dialog.png", full=False)
    edialog.get_by_role("button", name=re.compile("保存修改")).click()
    expect(edialog).to_be_hidden(timeout=10000)
    expect(owner_page.locator("article.media-card").filter(has_text="海边落日")).to_have_count(1, timeout=10000)
    check(True, "编辑标题/描述/可见范围保存成功（卡片标题更新为「海边落日」）")
    sunset_card = owner_page.locator("article.media-card").filter(has_text="海边落日")
    expect(sunset_card.locator('button[aria-label^="可见范围：仅好友"]')).to_be_visible(timeout=10000)
    check(True, "编辑后可见范围立即显示为「仅好友」")
    shot(owner_page, "ind15-own-edited.png")

    # 游客刷新后：仅剩视频（原 2 件 PUBLIC 中「海边日落」已改为 FRIENDS）
    guest_page.goto(f"{WEB}/u/{owner_user}", wait_until="domcontentloaded")
    expect(guest_page.locator("article.media-card")).to_have_count(1, timeout=15000)
    check(titles_of(guest_page) == ["山间短片"], "「海边日落」改为仅好友后游客列表立即只剩视频", str(titles_of(guest_page)))

    # 快速改权限：仅好友 → 公开
    sunset_card.locator('button[aria-label^="可见范围："]').click()
    visible_menu = owner_page.locator(".el-dropdown-menu:visible")
    expect(visible_menu).to_be_visible(timeout=10000)
    menu_item = visible_menu.locator(".el-dropdown-menu__item").filter(has_text="所有人可见")
    expect(menu_item).to_have_count(1, timeout=10000)
    shot(owner_page, "ind16-visibility-dropdown.png", full=False)
    menu_item.click()
    expect(sunset_card.locator('button[aria-label^="可见范围：公开"]')).to_be_visible(timeout=10000)
    check(True, "快捷菜单把「海边落日」改回「公开」")
    guest_page.reload(wait_until="domcontentloaded")
    expect(guest_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(set(titles_of(guest_page)) == {"海边落日", "山间短片"}, "改回公开后游客列表恢复 2 件")

    # ============================================================ 8. 预览 / 视频 / 下载 / 删除
    section("8. 图片预览 / 视频播放 / 下载原文件 / 删除二次确认")
    sunset_card = owner_page.locator("article.media-card").filter(has_text="海边落日")
    sunset_card.locator('button[aria-label^="预览照片："]').click()
    pd = owner_page.locator(".preview-dialog")
    expect(pd).to_be_visible(timeout=10000)
    poll_until(
        lambda: pd.locator("img.preview__image").evaluate("img => img.complete && img.naturalWidth > 0"),
        timeout=10,
        message="图片预览 naturalWidth>0",
    )
    check(True, "图片预览打开且图片加载成功（naturalWidth>0）")
    check(pd.locator(".preview__title").inner_text().strip() == "海边落日", "预览弹窗标题为「海边落日」")
    check("下载原文件" in pd.inner_text(), "预览弹窗包含下载原文件按钮")
    shot(owner_page, "ind17-preview-image.png", full=False)
    owner_page.get_by_role("button", name="关闭预览").click()
    expect(pd).to_be_hidden(timeout=10000)

    video_card = owner_page.locator("article.media-card").filter(has_text="山间短片")
    video_card.locator('button[aria-label^="预览视频："]').click()
    expect(pd).to_be_visible(timeout=10000)
    pv = pd.locator("video.preview__video")
    expect(pv).to_be_visible(timeout=10000)
    vinfo = pv.evaluate(
        "v => ({controls: v.controls, playsInline: v.playsInline, src: v.getAttribute('src') || v.src, currentSrc: v.currentSrc})"
    )
    check(vinfo["controls"] is True and vinfo["playsInline"] is True, "视频预览使用原生 controls / playsInline", str(vinfo))
    check(
        "/api/media/" in (vinfo["src"] or "") and "/stream" in (vinfo["src"] or ""),
        "视频源为鉴权 stream 接口",
        str(vinfo.get("src")) + " currentSrc=" + str(vinfo.get("currentSrc")),
    )
    pv.evaluate("v => v.play()")
    poll_until(lambda: pv.evaluate("v => v.currentTime > 0.05"), timeout=10, message="视频真实播放 currentTime>0.05")
    check(True, "视频在预览弹窗中真实播放（currentTime > 0.05s）")
    shot(owner_page, "ind18-preview-video.png", full=False)
    owner_page.get_by_role("button", name="关闭预览").click()
    expect(pd).to_be_hidden(timeout=10000)
    check(pd.locator("video").count() == 0, "关闭预览后播放器被销毁（video 数量 0）")

    # 下载原文件并校验 sha256 / 文件名
    expected_bytes = (ASSETS / "sunset.jpg").read_bytes()
    expected_sha = hashlib.sha256(expected_bytes).hexdigest()
    with owner_page.expect_download(timeout=20000) as dl_info:
        owner_page.locator('button[aria-label="下载 sunset.jpg"]').click()
    dl = dl_info.value
    dl_path = dl.path()
    got_bytes = Path(dl_path).read_bytes()
    check(dl.suggested_filename == "sunset.jpg", "下载建议文件名为原始文件名 sunset.jpg", dl.suggested_filename)
    check(hashlib.sha256(got_bytes).hexdigest() == expected_sha, "下载文件 sha256 与源文件一致")
    check(True, "下载请求经过同源 Cookie 鉴权并成功取得原文件")

    # 删除私密素材（必须二次确认）
    private_card = owner_page.locator("article.media-card").filter(has_text="私密手记")
    private_card.locator('button[aria-label^="删除 "]').click()
    mbox = owner_page.locator(".el-message-box")
    expect(mbox).to_be_visible(timeout=10000)
    check("私密手记" in mbox.inner_text(), "删除前弹出二次确认并显示素材标题")
    shot(owner_page, "ind19-delete-confirm.png", full=False)
    mbox.locator(".el-message-box__btns button").filter(has_text="删除").click()
    expect(owner_page.locator("article.media-card")).to_have_count(3, timeout=15000)
    check(owner_page.locator("article.media-card").filter(has_text="私密手记").count() == 0, "删除确认后私密素材从列表消失")
    check(owner_page.locator("article.media-card").filter(has_text="海边落日").count() == 1, "其余素材不受删除影响")
    shot(owner_page, "ind20-after-delete.png")

    # ============================================================ 9. 退出 / 重新登录 / 移动端
    section("9. 退出登录 → 游客视角；重新登录；移动端 390×844 响应式；404 页面")
    owner_page.get_by_role("button", name="退出登录", exact=True).click()
    expect(owner_page.locator("article.media-card")).to_have_count(2, timeout=15000)
    check(not owner_page.get_by_role("button", name="上传作品", exact=True).is_visible(), "退出登录后上传控件消失")
    check(owner_page.get_by_text("登录 / 注册").count() >= 1, "退出后停留公开主页并显示登录入口")
    owner_page.goto(WEB + "/login", wait_until="domcontentloaded")
    panel = owner_page.locator("#auth-panel-login")
    expect(panel).to_be_visible(timeout=15000)
    panel.locator('input[name="username"]').fill(owner_user.lower())
    panel.locator('input[name="password"]').fill(password)
    panel.get_by_role("button", name=re.compile("进入我的拾光集")).click()
    owner_page.wait_for_url(re.compile(r"/u/" + re.escape(owner_user)), timeout=20000)
    expect(owner_page.locator("article.media-card")).to_have_count(3, timeout=15000)
    check(True, "退出后用不同大小写用户名登录成功，跳回保留原大小写的主页，列表恢复 3 件")

    owner_page.set_viewport_size({"width": 390, "height": 844})
    owner_page.wait_for_timeout(600)
    overflow = owner_page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
    check(overflow <= 1, "本人主页移动端 390px 无横向溢出", str(overflow))
    cols_mobile = owner_page.locator(".media-grid").evaluate(
        "el => getComputedStyle(el).gridTemplateColumns.split(' ').filter(Boolean).length"
    )
    check(cols_mobile == 2, "本人主页移动端网格为 2 列", str(cols_mobile))
    check(owner_page.get_by_role("button", name="上传作品", exact=True).is_visible(), "移动端本人仍可见上传入口")
    shot(owner_page, "ind21-own-mobile.png")
    owner_page.set_viewport_size({"width": 1440, "height": 960})

    # 404 / 重置密码页 / 404 路由
    guest_page.goto(f"{WEB}/u/zzz_no_such_{run}", wait_until="domcontentloaded")
    expect(guest_page.get_by_text("没有找到这位拾光者")).to_be_visible(timeout=15000)
    check(True, "访问不存在的主页显示「没有找到这位拾光者」404 态")
    shot(guest_page, "ind22-profile-not-found.png")

    guest_page.goto(f"{WEB}/reset-password", wait_until="domcontentloaded")
    expect(guest_page.get_by_text("找回你的拾光钥匙")).to_be_visible(timeout=15000)
    check(guest_page.locator('input[placeholder="name@example.com"]').count() >= 1, "找回密码页正常渲染（含邮箱输入）")
    shot(guest_page, "ind23-reset-password-page.png")

    guest_page.goto(f"{WEB}/this-route-does-not-exist-{run}", wait_until="domcontentloaded")
    expect(guest_page.get_by_text("这一页，走丢在风里了")).to_be_visible(timeout=15000)
    check(True, "未知路由显示 404 页面")
    shot(guest_page, "ind24-route-404.png")

    state["owner_ctx_closed"] = True

    # 页内错误收集
    check(len(PAGE_ERRORS) == 0, "全流程无未捕获的页面 JS 异常", "; ".join(PAGE_ERRORS[:3]))
    check(True, f"完成 {len(RESULTS)} 项浏览器验收断言")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "e2e-browser-report.json"))
    args = parser.parse_args()

    run = str(int(time.time()))[-7:]
    state = {
        "run": run,
        "owner_user": f"E2e{run}O",   # 混合大小写：验证注册保留大小写 + 登录/路径大小写不敏感
        "owner_email": f"e2e{run}.o@example.test",
        "friend_user": f"e2e{run}f",
        "friend_email": f"e2e{run}.f@example.test",
        "stranger_user": f"e2e{run}s",
        "stranger_email": f"e2e{run}.s@example.test",
        "password": "E2ePassw0rd!",
    }
    emails = [state["owner_email"], state["friend_email"], state["stranger_email"]]
    usernames = [state["owner_user"], state["friend_user"], state["stranger_user"]]

    print(f"AAALife 浏览器 E2E 开始：WEB={WEB} API={API} run={run}")
    failed = False
    err_text = ""
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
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
        "run": run,
        "web": WEB,
        "api": API,
        "failed": failed,
        "error": err_text,
        "passed": sum(1 for r in RESULTS if r["ok"]),
        "total": len(RESULTS),
        "pageErrors": PAGE_ERRORS,
        "consoleErrors": CONSOLE_ERRORS,
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "results": RESULTS,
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

#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 · Phase 4c 生产验收：应用内后台上传（无邮件；临时用户；Firefox）
====================================================================
真实 57MB 视频从 UI 开始上传 → 后台运行（最小化）→ 打开上传弹窗查看 → 关闭 →
SPA 切到 /friends（Dock 保持、上传继续）→ 上传结束（PENDING 处理中）→ 回本人主页 →
素材出现并可 READY；再上传一个小视频且停留在主页 → 不刷新自动出现新卡；清 Dock。
只清理本次临时用户；不动 admin/Ll1z/rrr 及现有素材（含用户新上传的 id39）。
"""
from __future__ import annotations

import json
import re
import sys
import time
import traceback
from pathlib import Path

import requests
from playwright.sync_api import expect, sync_playwright

sys.path.insert(0, r"F:\AAALife-dev")
from ssh_helper import run as ssh_run

BASE = "http://124.71.236.56"
ENV = {}
for line in open(r"F:\AAALife-dev\server.env", encoding="utf-8").read().splitlines():
    if "=" in line and not line.startswith("#"):
        k, v = line.split("=", 1); ENV[k.strip()] = v.strip()
ADMIN = ENV["ADMIN_USERNAME"]; APASS = ENV["ADMIN_PASSWORD"]
P4 = Path(r"F:\AAALife-dev\phase4-assets")
SHOTS = Path(r"F:\AAALife-dev\prod-shots-phase4c"); SHOTS.mkdir(parents=True, exist_ok=True)
REPORT = Path(r"F:\AAALife-dev\phase4c-prod-ui-report.json")
RUN = str(int(time.time()))[-6:]
UNAME = "p4cui" + RUN
EMAIL = UNAME + "@example.test"
RESULTS = []
PAGE_ERRORS = []


def check(ok, name, detail=""):
    RESULTS.append({"ok": bool(ok), "name": name, "detail": str(detail)[:700]})
    print(("PASS " if ok else "FAIL ") + name + (("  [" + str(detail)[:250] + "]") if not ok else ""), flush=True)
    if not ok:
        raise AssertionError(name + ": " + str(detail))


def sql(q):
    c, o, e = ssh_run("mysql -NBe \"" + q.replace('"', '\\"') + "\"", timeout=60)
    if c != 0:
        raise RuntimeError("SQL failed: " + e[:300])
    return o


def shot(page, name):
    page.wait_for_timeout(250)
    p = SHOTS / name
    page.screenshot(path=str(p), full_page=False)
    return str(p)


def main():
    uid = None
    try:
        sql("INSERT INTO media_share.user (username,nickname,email,password_hash,email_verified_at,avatar_path,bio,role,token_version,created_at,updated_at) "
            "SELECT '" + UNAME + "','后台验收', '" + EMAIL + "', password_hash, NOW(), NULL, '', 'USER', 0, NOW(), NOW() FROM media_share.user WHERE id=1;")
        uid = int(sql("SELECT id FROM media_share.user WHERE username='" + UNAME + "';").strip())
        print("temp user", uid, UNAME, flush=True)

        with sync_playwright() as p:
            b = p.firefox.launch(headless=True)
            ctx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            page = ctx.new_page(); page.on("pageerror", lambda e: PAGE_ERRORS.append(str(e)))
            posts = []
            page.on("response", lambda r: posts.append({"url": r.url, "status": r.status}) if "/api/media" in r.url and r.request.method == "POST" else None)

            page.goto(BASE + "/login", wait_until="networkidle")
            panel = page.locator("#auth-panel-login"); expect(panel).to_be_visible(timeout=15000)
            panel.locator('input[name="username"]').fill(UNAME); panel.locator('input[name="password"]').fill(APASS)
            panel.get_by_role("button", name=re.compile("进入我的半亩")).click()
            page.wait_for_url(re.compile(r"/u/" + re.escape(UNAME)), timeout=20000)
            expect(page.get_by_role("button", name="上传作品", exact=True)).to_be_visible(timeout=15000)

            # ---------- 1) open dialog, choose 57MB 12s video, start, background
            page.get_by_role("button", name="上传作品", exact=True).click()
            ud = page.locator(".el-dialog").filter(has_text="添一份新的拾光")
            expect(ud).to_be_visible(timeout=10000)
            ud.locator('input[type="file"]').set_input_files(str(P4 / "ui-1440p40-12s.mp4"))
            item = ud.locator(".upload-item").filter(has_text="ui-1440p40-12s.mp4")
            expect(item).to_be_visible(timeout=15000)
            item.locator('[role="radiogroup"] button').filter(has_text="公开").click()
            item.locator('input[aria-label^="标题："]').fill("第4c-后台上传")
            start = ud.get_by_role("button", name=re.compile("开始上传"))
            expect(start).to_be_enabled(timeout=10000)
            start.click()
            # uploading -> minimize via 后台运行
            expect(ud.locator(".upload-minimize-btn")).to_contain_text("后台运行", timeout=10000)
            ud.locator(".upload-minimize-btn").click()
            expect(ud).to_be_hidden(timeout=10000)
            dock = page.locator(".upload-dock")
            expect(dock).to_be_visible(timeout=10000)
            st0 = dock.get_attribute("data-upload-state")
            check(st0 == "uploading", "开始上传后关闭弹窗：Dock 显示 uploading（上传未中断）", st0)
            txt0 = dock.inner_text()
            check("正在后台上传" in txt0 and "1" in txt0, "Dock 显示「正在后台上传 1 / 1」", txt0[:100])
            check(dock.locator('[role="progressbar"]').count() == 1, "Dock 有 progressbar")
            check(page.locator(".el-overlay:visible").count() == 0, "最小化后无残留全屏遮罩（页面可继续用）")
            shot(page, "phase4c-01-dock-uploading.png")

            # reopen while uploading -> shows current progress, then minimize again
            dock.locator(".upload-dock__open").click()
            expect(ud).to_be_visible(timeout=10000)
            expect(ud.locator(".overall-progress")).to_be_visible(timeout=10000)
            check(ud.locator(".upload-item").count() == 1, "Dock 重开弹窗：上传会话未重置（1 个条目）")
            shot(page, "phase4c-02-dialog-reopened-uploading.png")
            ud.locator(".upload-minimize-btn").click()
            expect(ud).to_be_hidden(timeout=10000)
            expect(dock).to_be_visible(timeout=10000)
            check(dock.get_attribute("data-upload-state") == "uploading", "重开后再次后台运行：仍在上传", dock.get_attribute("data-upload-state"))

            # ---------- 2) SPA navigate to friends while upload continues
            page.locator("a.header-friends").click()
            page.wait_for_url(re.compile(r"/friends"), timeout=15000)
            expect(page.locator("#main-content")).to_be_visible(timeout=10000)
            expect(dock).to_be_visible(timeout=5000)
            page.wait_for_timeout(800)
            st_friends = dock.get_attribute("data-upload-state")
            check(st_friends in ("uploading", "processing"), "切到 /friends 后 Dock 保持且上传继续", st_friends)
            shot(page, "phase4c-03-friends-uploading.png")
            # wait HTTP upload done -> PENDING => processing state (or done if legacy)
            page.wait_for_function("() => { const d=document.querySelector('.upload-dock'); return d && ['processing','done'].includes(d.getAttribute('data-upload-state')); }", timeout=180000)
            st_done = dock.get_attribute("data-upload-state")
            check(st_done in ("processing", "done"), "在 /friends 期间上传结束：Dock 转为 processing/done", (st_done, dock.inner_text()[:100]))
            check(len(posts) == 1 and posts[0]["status"] == 200, "上传 POST /api/media 200 完成", posts)
            shot(page, "phase4c-04-friends-upload-finished.png")

            # ---------- 3) back to own profile (SPA); card appears; READY
            page.locator(f'a[href="/u/{UNAME}"]').first.click()
            page.wait_for_url(re.compile(r"/u/" + re.escape(UNAME)), timeout=15000)
            card = page.locator("article.media-card").filter(has_text="第4c-后台上传")
            expect(card).to_be_visible(timeout=20000)
            check(card.get_attribute("data-card-visual") == "cover" or "cover" in (card.locator("img").get_attribute("src") or ""), "回到主页：新素材卡出现且有封面", card.get_attribute("data-card-visual"))
            expect(card).to_have_attribute("data-process-status", "READY", timeout=180000)
            check(True, "回主页后新素材在页面自动变为 READY")
            # 4c 轮询：Dock 的处理中状态随 READY 自动转「上传完成」
            expect(dock).to_have_attribute("data-upload-state", "done", timeout=30000)
            check("上传完成" in dock.inner_text(), "后台轮询：Dock 从「正在处理」自动转为「上传完成」", dock.inner_text()[:100])
            shot(page, "phase4c-05-profile-ready.png")

            # ---------- 4) second upload, minimize and STAY on profile -> auto refresh
            before = page.locator("article.media-card").count()
            page.get_by_role("button", name="上传作品", exact=True).click()
            expect(ud).to_be_visible(timeout=10000)
            ud.locator('input[type="file"]').set_input_files(str(P4 / "mov-h264-1080p-6s.mov"))
            item2 = ud.locator(".upload-item").filter(has_text="mov-h264-1080p-6s.mov")
            expect(item2).to_be_visible(timeout=15000)
            item2.locator('[role="radiogroup"] button').filter(has_text="公开").click()
            item2.locator('input[aria-label^="标题："]').fill("第4c-自动刷新")
            ud.get_by_role("button", name=re.compile("开始上传")).click()
            expect(ud.locator(".upload-minimize-btn")).to_contain_text("后台运行", timeout=10000)
            ud.locator(".upload-minimize-btn").click()
            expect(ud).to_be_hidden(timeout=10000)
            expect(dock).to_be_visible(timeout=10000)
            # stay on profile: new card must appear without reload
            card2 = page.locator("article.media-card").filter(has_text="第4c-自动刷新")
            expect(card2).to_be_visible(timeout=90000)
            check(page.locator("article.media-card").count() == before + 1, "停留在本人主页上传完成：列表自动刷新出现新卡", (before, page.locator("article.media-card").count()))
            expect(dock).to_have_attribute("data-upload-state", "done", timeout=60000)
            check("上传完成" in dock.inner_text(), "第二次上传：Dock 处理中自动转「上传完成」", dock.inner_text()[:100])
            shot(page, "phase4c-06-profile-auto-refresh.png")
            dock.locator(".upload-dock__close").click()
            expect(dock).to_be_hidden(timeout=10000)
            check(True, "上传结束点 Dock 关闭：Dock 消失、会话清理")
            # confirm no beforeunload prompt after done: navigate SPA still works
            page.locator("a.header-friends").click(); page.wait_for_url(re.compile(r"/friends"), timeout=15000); page.wait_for_timeout(500)
            check(page.locator(".upload-dock").count() == 0, "关闭 Dock 后切换页面无残留 Dock")
            ctx.close(); b.close()

        check(len(PAGE_ERRORS) == 0, "后台上传生产 E2E 无未捕获 JS 异常", PAGE_ERRORS[:3])
        print("SUMMARY", sum(1 for r in RESULTS if r["ok"]), "/", len(RESULTS), flush=True)
    except Exception as exc:
        print("FAILED:", type(exc).__name__, exc, flush=True); traceback.print_exc(); raise
    finally:
        try:
            if uid:
                sql("DELETE FROM media_share.media WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user_refresh_token WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user WHERE id=" + str(uid) + " AND username='" + UNAME + "';")
                ssh_run("rm -rf '/opt/banmu/uploads/" + str(uid) + "'", timeout=20)
                print("cleanup temp user", uid, flush=True)
        except Exception as exc:
            print("cleanup error", repr(exc), flush=True)
        REPORT.write_text(json.dumps({"username": UNAME, "userId": uid, "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS), "results": RESULTS, "pageErrors": PAGE_ERRORS}, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)

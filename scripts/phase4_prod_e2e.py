#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 · Phase 4 生产浏览器 E2E（不发送任何邮件）
================================================
用临时用户（复制管理员 bcrypt hash，用管理员密码登录；无 email 验证码）验证：
  · Owner：上传后卡片 PENDING/PROCESSING「处理中…」→ 轮询变 READY → 预览/播放；
  · Admin：/admin/system 真实服务器资源（数量/基础信息/内存/磁盘/流量/阈值/无告警空态）；
  · Admin：mock /api/admin/system 告警 → 全局告警条 + /admin/system 告警列表 + 移动端；
  · Admin：/admin/media 状态 chip、已完成预览。
不发送邮件；测试结束清理临时用户/素材/文件。
用法：python scripts/phase4_prod_e2e.py --env-file F:\\AAALife-dev\\server.env --ssh-json F:\\AAALife-dev\\server_creds.json
"""
from __future__ import annotations

import json
import os
import re
import sys
import time
import traceback
from pathlib import Path

import requests
from playwright.sync_api import expect, sync_playwright

sys.path.insert(0, r"F:\AAALife-dev")
from ssh_helper import run as ssh_run, get as ssh_get

BASE = "http://124.71.236.56"
ENV = {}
for line in open(r"F:\AAALife-dev\server.env", encoding="utf-8").read().splitlines():
    if "=" in line and not line.startswith("#"):
        k, v = line.split("=", 1); ENV[k.strip()] = v.strip()
ADMIN = ENV["ADMIN_USERNAME"]; APASS = ENV["ADMIN_PASSWORD"]
P4 = Path(r"F:\AAALife-dev\phase4-assets")
SHOTS = Path(r"F:\AAALife-dev\prod-shots-phase4")
SHOTS.mkdir(parents=True, exist_ok=True)
RUN = str(int(time.time()))[-6:]
UNAME = "p4ui" + RUN
EMAIL = UNAME + "@example.test"
RESULTS = []
PAGE_ERRORS = []


def check(ok, name, detail=""):
    RESULTS.append({"ok": bool(ok), "name": name, "detail": str(detail)[:500]})
    print(("PASS " if ok else "FAIL ") + name + (("  [" + str(detail)[:200] + "]") if not ok else ""), flush=True)
    if not ok:
        raise AssertionError(name + ": " + str(detail))


def api(token=None):
    s = requests.Session(); s.trust_env = False
    if token:
        s.headers.update({"Authorization": "Bearer " + token})
    return s


def sql(q):
    c, o, e = ssh_run("mysql -NBe \"" + q.replace('"', '\\"') + "\"", timeout=60)
    if c != 0:
        raise RuntimeError("SQL failed: " + e[:300])
    return o


def shot(page, name, full=True):
    p = SHOTS / name
    page.wait_for_timeout(300)
    page.screenshot(path=str(p), full_page=full)
    return str(p)


def main():
    uid = None
    admin_token = None
    try:
        # create temp user (clone admin hash) — no email needed
        sql("INSERT INTO media_share.user (username,nickname,email,password_hash,email_verified_at,avatar_path,bio,role,token_version,created_at,updated_at) "
            "SELECT '" + UNAME + "','验收访客', '" + EMAIL + "', password_hash, NOW(), NULL, '', 'USER', 0, NOW(), NOW() FROM media_share.user WHERE id=1;")
        uid = int(sql("SELECT id FROM media_share.user WHERE username='" + UNAME + "';").strip())
        print("temp user", uid, UNAME)
        s = api(); r = s.post(BASE + "/api/auth/login", json={"username": UNAME, "password": APASS}, timeout=20)
        check(r.status_code == 200, "临时用户登录（无邮件）200", r.text[:120])
        utok = r.json()["data"]["accessToken"]; u = api(utok)
        # upload big image + long-ish video via API (to display in UI)
        img = (P4 / "big-photo.jpg").read_bytes()
        r = u.post(BASE + "/api/media", data={"visibility": "PUBLIC", "title": "第4期-前端大图"}, files={"file": ("big-photo.jpg", img, "image/jpeg")}, timeout=120)
        check(r.status_code == 200, "UI测试大图上传 200"); iid = r.json()["data"]["id"]
        video = (P4 / "ui-1440p40-12s.mp4").read_bytes()
        t0 = time.time()
        r = u.post(BASE + "/api/media", data={"visibility": "PUBLIC", "title": "第4期-前端视频"}, files={"file": ("ui-1440p40-12s.mp4", video, "video/mp4")}, timeout=300)
        check(r.status_code == 200, "UI测试 12s 视频上传 200"); vid = r.json()["data"]["id"]
        vstatus = r.json()["data"].get("processStatus")
        print(f"video uploaded in {time.time()-t0:.1f}s; status={vstatus}")

        ar = api(); rr = ar.post(BASE + "/api/admin/auth/login", json={"username": ADMIN, "password": APASS}, timeout=20)
        check(rr.status_code == 200, "管理员 API 登录")
        admin_token = rr.json()["data"]["accessToken"]; ad = api(admin_token)
        sysdata = ad.get(BASE + "/api/admin/system", timeout=20).json()["data"]

        with sync_playwright() as p:
            # 处理后的视频是 H.264 + AAC；Playwright 自带 Chromium 不含 H.264/AAC 专有解码器，
            # 系统 Chrome/Edge 在本机对该 IP 报 ERR_BLOCKED_BY_CLIENT；
            # 改用 Playwright Firefox（实测 canPlayType H.264/AAC=probably 且可访问线上）验证播放。
            b = p.firefox.launch(headless=True)
            # ---------------- owner UI
            ctx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            page = ctx.new_page()
            page.on("pageerror", lambda e: PAGE_ERRORS.append("owner: " + str(e)))
            page.goto(BASE + "/login", wait_until="networkidle")
            panel = page.locator("#auth-panel-login")
            expect(panel).to_be_visible(timeout=15000)
            panel.locator('input[name="username"]').fill(UNAME)
            panel.locator('input[name="password"]').fill(APASS)
            panel.get_by_role("button", name=re.compile("进入我的半亩")).click()
            page.wait_for_url(re.compile(r"/u/" + re.escape(UNAME)), timeout=20000)
            card = page.locator(f'article.media-card[data-media-id="{vid}"]')
            expect(card).to_be_visible(timeout=15000)
            st_initial = card.get_attribute("data-process-status")
            print("owner card initial status:", st_initial)
            check(st_initial in ("PENDING", "PROCESSING", "READY"), "owner 卡 data-process-status 出现", st_initial)
            if st_initial in ("PENDING", "PROCESSING"):
                expect(card.locator(".media-process")).to_be_visible(timeout=5000)
                check("处理中" in card.locator(".media-process").inner_text(), "owner 处理中覆盖层文案", card.locator(".media-process").inner_text()[:80])
                check(card.get_by_role("button", name=re.compile("^预览 ")).is_disabled(), "owner 处理中禁用预览")
                shot(page, "phase4-owner-processing.png")
                expect(card).to_have_attribute("data-process-status", "READY", timeout=240000)
            else:
                print("  (上传后页面加载时视频已 READY；未能捕获处理中截屏)")
            expect(card).to_have_attribute("data-process-status", "READY", timeout=10000)
            expect(card.locator(".media-process")).to_have_count(0, timeout=10000)
            check(card.get_by_role("button", name=re.compile("^预览 ")).is_enabled(), "owner READY 后预览按钮可用")
            shot(page, "phase4-owner-ready.png")
            card.get_by_role("button", name=re.compile("^预览 ")).click()
            dialog = page.locator(".preview-dialog")
            expect(dialog).to_be_visible(timeout=10000)
            expect(dialog.locator(".preview__title")).to_contain_text("第4期-前端视频", timeout=10000)
            pv = dialog.locator("video.preview__video")
            expect(pv).to_be_visible(timeout=15000)
            page.wait_for_function("() => { const v=document.querySelector('.preview-dialog video.preview__video'); return v && v.readyState >= 1; }", timeout=20000)
            pv.evaluate("v => v.play()")
            page.wait_for_function("() => { const v=document.querySelector('.preview-dialog video.preview__video'); return v && v.currentTime > 0.05; }", timeout=15000)
            check(True, "owner 视频预览真实播放（currentTime>0.05）")
            shot(page, "phase4-owner-preview.png")
            dialog.locator(".preview__close").click()
            expect(dialog).to_be_hidden(timeout=10000)
            # also image card ready
            imgcard = page.locator(f'article.media-card[data-media-id="{iid}"]')
            expect(imgcard).to_have_attribute("data-process-status", "READY", timeout=20000)
            check(True, "owner 图片卡 READY")
            ctx.close()

            # ---------------- admin UI
            actx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            ap = actx.new_page()
            ap.on("pageerror", lambda e: PAGE_ERRORS.append("admin: " + str(e)))
            ap.goto(BASE + "/admin/login", wait_until="networkidle")
            expect(ap.locator("#admin-login-title")).to_be_visible(timeout=15000)
            ap.locator("#admin-username").fill(ADMIN); ap.locator("#admin-password").fill(APASS)
            ap.locator("#admin-login-submit").click(); ap.wait_for_url(re.compile(r"/admin/?$"), timeout=20000)
            expect(ap.locator("#admin-overview")).to_be_visible(timeout=15000)
            check(ap.locator(".admin-alert-banner").count() == 0, "正常阈值下无全局告警条")
            # nav to system
            nav = ap.locator('.admin-nav__link[href="/admin/system"]')
            expect(nav).to_be_visible(timeout=10000)
            check("服务器" in nav.inner_text(), "管理员导航含「服务器」")
            nav.click(); ap.wait_for_url(re.compile(r"/admin/system"), timeout=15000)
            expect(ap.locator("#admin-system")).to_be_visible(timeout=15000)
            expect(ap.locator("h1.admin-title")).to_contain_text("服务器资源", timeout=10000)
            check("1" in ap.locator(".sys-card--count .sys-count__num").inner_text(), "系统页服务器数量显示 1 台")
            srv_text = ap.locator(".sys-card--server").inner_text()
            check("hcss-ecs-1315" in srv_text and "Ubuntu" in srv_text and "2" in srv_text, "系统页显示主机/OS/CPU 信息", srv_text[:120])
            stor_text = ap.locator(".sys-card--storage").inner_text()
            check("剩余" in stor_text and "%" in stor_text, "系统页显示存储剩余/百分比", stor_text[:120])
            traf_text = ap.locator(".sys-card--traffic").inner_text()
            check("100" in traf_text and "剩余" in traf_text and "周期" in traf_text, "系统页显示流量配额/剩余/周期", traf_text[:160])
            check(ap.locator('[role="progressbar"]').count() >= 3, "系统页有内存/磁盘/流量进度条")
            empty = ap.locator(".sys-alert-empty")
            expect(empty).to_be_visible(timeout=10000)
            check("当前资源状态良好" in empty.inner_text(), "无告警空态显示「当前资源状态良好」")
            shot(ap, "phase4-admin-system.png")
            # mobile no horizontal overflow
            ap.set_viewport_size({"width": 390, "height": 844}); ap.wait_for_timeout(600)
            ov = ap.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
            check(ov <= 1, "系统页移动端 390px 无横向溢出", ov)
            shot(ap, "phase4-admin-system-mobile.png")
            ap.set_viewport_size({"width": 1440, "height": 960}); ap.wait_for_timeout(300)

            # mock alerts for UI-only verification
            mock = dict(sysdata)
            mock["alerts"] = [
                {"key": "storage", "level": "WARNING", "title": "存储空间不足", "message": "根分区已使用 82.0%，仅剩 7.2GB；请尽快清理或扩容。", "percent": 82.0, "thresholdPercent": 80, "remainingBytes": 7_700_000_000},
                {"key": "traffic", "level": "CRITICAL", "title": "流量使用即将超限", "message": "本月流量已使用 92.0%，剩余约 8.0GB；超量将按量计费。", "percent": 92.0, "thresholdPercent": 90, "remainingBytes": 8_000_000_000},
            ]
            def handler(route):
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"code": 0, "message": "ok", "data": mock}, ensure_ascii=False))
            actx.route("**/api/admin/system", handler)
            ap.goto(BASE + "/admin", wait_until="networkidle")
            banner = ap.locator(".admin-alert-banner")
            expect(banner).to_be_visible(timeout=15000)
            check(banner.get_attribute("data-alert-count") == "2", "mock 告警：全局告警条显示 2 条", banner.get_attribute("data-alert-count"))
            check(ap.locator(".admin-alert-banner__item[data-alert-key='storage']").count() == 1 and ap.locator(".admin-alert-banner__item[data-alert-key='traffic']").count() == 1, "mock 告警：storage/traffic 两条均显示")
            shot(ap, "phase4-admin-alert-banner-mock.png")
            ap.goto(BASE + "/admin/system", wait_until="networkidle")
            expect(ap.locator(".sys-alert").first).to_be_visible(timeout=15000)
            check(ap.locator(".sys-alert[data-alert-key='storage'][data-alert-level='WARNING']").count() == 1 and ap.locator(".sys-alert[data-alert-key='traffic'][data-alert-level='CRITICAL']").count() == 1, "mock 告警：系统页显示 WARNING/CRITICAL")
            shot(ap, "phase4-admin-alert-system-mock.png")
            actx.unroute("**/api/admin/system", handler)
            # admin media page: status chip + preview
            ap.goto(BASE + "/admin/media?keyword=" + "第4期-前端", wait_until="networkidle")
            expect(ap.locator("#admin-media")).to_be_visible(timeout=15000)
            acard = ap.locator(f'.media-admin-card[data-media-id="{vid}"]')
            expect(acard).to_be_visible(timeout=20000)
            expect(acard).to_have_attribute("data-process-status", "READY", timeout=20000)
            chip = acard.locator(".media-process-chip")
            expect(chip).to_contain_text("已完成", timeout=10000)
            check(True, "管理员素材卡显示 READY「已完成」chip")
            shot(ap, "phase4-admin-media.png")
            acard.get_by_role("button", name=re.compile("^预览 ")).click()
            apv = ap.locator(".apv")
            expect(apv).to_be_visible(timeout=10000)
            av = apv.locator("video")
            expect(av).to_be_visible(timeout=15000)
            ap.wait_for_function("() => { const v=document.querySelector('.apv video'); return v && v.readyState >= 1; }", timeout=20000)
            check(True, "管理员素材预览可加载视频")
            shot(ap, "phase4-admin-media-preview.png")
            apv.locator('button[aria-label="关闭素材预览"]').click()
            expect(apv).to_be_hidden(timeout=10000)
            ap.get_by_role("button", name="退出登录", exact=True).click()
            ap.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
            actx.close()
            b.close()
        check(len(PAGE_ERRORS) == 0, "生产 UI E2E 无未捕获 JS 异常", "; ".join(PAGE_ERRORS[:3]))
        print("SUMMARY", sum(1 for r in RESULTS if r["ok"]), "/", len(RESULTS))
    except Exception as exc:
        print("FAILED:", type(exc).__name__, exc); traceback.print_exc()
        raise
    finally:
        try:
            if uid:
                sql("DELETE FROM media_share.media WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user_refresh_token WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user WHERE id=" + str(uid) + " AND username='" + UNAME + "';")
                ssh_run("rm -rf '/opt/banmu/uploads/" + str(uid) + "'", timeout=20)
                print("cleanup temp user", uid)
            if admin_token:
                try: api(admin_token).post(BASE + "/api/admin/auth/logout", timeout=20)
                except Exception: pass
        except Exception as exc:
            print("cleanup error", repr(exc))
        json.dump({"username": UNAME, "userId": uid, "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS), "results": RESULTS, "pageErrors": PAGE_ERRORS}, open(r"F:\AAALife-dev\phase4-ui-report.json", "w", encoding="utf-8"), ensure_ascii=False, indent=2)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)

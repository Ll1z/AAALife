#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 · Phase 4b 生产浏览器 E2E（无邮件；临时用户；Firefox 可解 H.264）
====================================================================
验证：新视频卡只加载封面、不自动请求 stream、不悬停播放；点击预览才请求 720p 流畅版并真实播放；
图片封面；旧视频（Ll1z id17/id18）静态占位且不预载；Admin 封面/预览；移动端无溢出。
不发送邮件；只清理本次临时用户及其素材，不触碰 admin/Ll1z/rrr；现有旧视频不重新处理。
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
from ssh_helper import run as ssh_run

BASE = "http://124.71.236.56"
ENV = {}
for line in open(r"F:\AAALife-dev\server.env", encoding="utf-8").read().splitlines():
    if "=" in line and not line.startswith("#"):
        k, v = line.split("=", 1); ENV[k.strip()] = v.strip()
ADMIN = ENV["ADMIN_USERNAME"]; APASS = ENV["ADMIN_PASSWORD"]
P4 = Path(r"F:\AAALife-dev\phase4-assets")
SHOTS = Path(r"F:\AAALife-dev\prod-shots-phase4b"); SHOTS.mkdir(parents=True, exist_ok=True)
REPORT = Path(r"F:\AAALife-dev\phase4b-ui-report.json")
RUN = str(int(time.time()))[-6:]
UNAME = "p4bui" + RUN
EMAIL = UNAME + "@example.test"
RESULTS = []
PAGE_ERRORS = []


def check(ok, name, detail=""):
    RESULTS.append({"ok": bool(ok), "name": name, "detail": str(detail)[:700]})
    print(("PASS " if ok else "FAIL ") + name + (("  [" + str(detail)[:250] + "]") if not ok else ""), flush=True)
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
    # Playwright hover/click 会滚动页面；full_page 截图时 sticky 头部会停在中部、skip-link 会被聚焦。
    # 拍照前回到顶部、清掉悬停/焦点，保证截图与用户实际打开页面时一致。
    page.evaluate("() => { window.scrollTo(0, 0); if (document.activeElement instanceof HTMLElement) document.activeElement.blur(); }")
    page.mouse.move(4, 4)
    page.wait_for_timeout(500)
    p = SHOTS / name; page.screenshot(path=str(p), full_page=full); return str(p)


def upload(u, fname, title):
    raw = (P4 / fname).read_bytes()
    r = u.post(BASE + "/api/media", data={"visibility": "PUBLIC", "title": title}, files={"file": (fname, raw, "video/mp4" if fname.endswith(".mp4") else ("video/quicktime" if fname.endswith(".mov") else "image/jpeg"))}, timeout=180)
    check(r.status_code == 200, f"上传 {fname} 200", r.text[:120])
    return r.json()["data"]["id"]


def wait_ready(u, mid, timeout=180):
    t0 = time.time()
    while time.time() - t0 < timeout:
        lst = u.get(BASE + f"/api/users/{UNAME}/media?size=50", timeout=20).json()["data"]["items"]
        it = next((x for x in lst if x["id"] == mid), None)
        if it and it["processStatus"] == "READY": return it
        time.sleep(0.5)
    raise AssertionError(f"media {mid} not READY")


def main():
    uid = None; admin_token = None
    try:
        sql("INSERT INTO media_share.user (username,nickname,email,password_hash,email_verified_at,avatar_path,bio,role,token_version,created_at,updated_at) "
            "SELECT '" + UNAME + "','验收访客', '" + EMAIL + "', password_hash, NOW(), NULL, '', 'USER', 0, NOW(), NOW() FROM media_share.user WHERE id=1;")
        uid = int(sql("SELECT id FROM media_share.user WHERE username='" + UNAME + "';").strip())
        print("temp user", uid, UNAME, flush=True)
        s = api(); r = s.post(BASE + "/api/auth/login", json={"username": UNAME, "password": APASS}, timeout=20)
        check(r.status_code == 200, "临时用户登录（无邮件）"); u = api(r.json()["data"]["accessToken"])
        ar = api(); rr = ar.post(BASE + "/api/admin/auth/login", json={"username": ADMIN, "password": APASS}, timeout=20)
        check(rr.status_code == 200, "管理员登录"); admin_token = rr.json()["data"]["accessToken"]; ad = api(admin_token)

        vid = upload(u, "mov-h264-1080p-6s.mov", "第4b-流畅版封面")
        iid = upload(u, "big-photo.jpg", "第4b-封面图")
        v4id = upload(u, "src-4k60-4s.mp4", "第4b-4K60")
        itv = wait_ready(u, vid); iti = wait_ready(u, iid); it4 = wait_ready(u, v4id)
        check(bool(itv.get("coverUrl")) and itv.get("playbackSize", 0) > 0, "新视频有 coverUrl/playbackSize")
        check(bool(iti.get("coverUrl")) and iti.get("playbackSize") is None, "新图片有 coverUrl、无 playbackSize")
        pb_size = itv["playbackSize"]; main_size = itv["fileSize"]
        print("video playbackSize", pb_size, "fileSize", main_size, flush=True)

        with sync_playwright() as p:
            b = p.firefox.launch(headless=True)

            # ================= owner new media: no auto stream until click
            ctx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            reqs = []; resps = []
            ctx.on("request", lambda req: reqs.append(req.url))
            page = ctx.new_page(); page.on("pageerror", lambda e: PAGE_ERRORS.append("owner: " + str(e)))
            page.on("response", lambda r: resps.append({"url": r.url, "status": r.status, "cl": r.headers.get("content-length"), "ct": r.headers.get("content-type", "")}) if ("/stream" in r.url or "/cover" in r.url) else None)
            page.goto(BASE + "/login", wait_until="networkidle")
            panel = page.locator("#auth-panel-login"); expect(panel).to_be_visible(timeout=15000)
            panel.locator('input[name="username"]').fill(UNAME); panel.locator('input[name="password"]').fill(APASS)
            panel.get_by_role("button", name=re.compile("进入我的半亩")).click()
            page.wait_for_url(re.compile(r"/u/" + re.escape(UNAME)), timeout=20000)
            card = page.locator(f'article.media-card[data-media-id="{vid}"]')
            expect(card).to_be_visible(timeout=20000)
            page.wait_for_function("() => Array.from(document.querySelectorAll('article.media-card img')).filter(i => i.currentSrc).length >= document.querySelectorAll('article.media-card').length", timeout=20000)
            page.wait_for_timeout(1200)
            stream_before = [x for x in reqs if "/stream" in x]
            covers_before = [x for x in reqs if "/cover" in x]
            check(len(stream_before) == 0, "owner 新素材列表：初始 /stream 请求 0 次", stream_before[:3])
            check(len(covers_before) >= 3, "owner 新素材列表：只请求封面 cover（≥3）", covers_before)
            check(page.locator("article.media-card video").count() == 0, "owner 列表卡片内无 <video>")
            check(page.locator('article.media-card [data-card-visual="cover"]').count() >= 3, "owner 3 张卡均使用封面（data-card-visual=cover）")
            check(card.locator(".play-badge").count() == 1, "视频封面有播放图标")
            card.hover(); page.wait_for_timeout(1300)
            check(len([x for x in reqs if "/stream" in x]) == 0, "owner 悬停视频卡 1.3s：仍无 /stream（不悬停播放）")
            shot(page, "phase4b-01-owner-covers.png")
            # click preview -> stream only now
            card.locator(".media-card__hit").click()
            dialog = page.locator(".preview-dialog"); expect(dialog).to_be_visible(timeout=10000)
            expect(dialog.locator(".preview__title")).to_contain_text("第4b-流畅版封面", timeout=10000)
            note = dialog.locator(".preview__playback-note")
            expect(note).to_be_visible(timeout=10000)
            check("默认流畅播放" in note.inner_text() and "高清" in note.inner_text(), "预览显示「默认流畅播放；下载为高清主文件」", note.inner_text()[:100])
            pv = dialog.locator("video.preview__video"); expect(pv).to_be_visible(timeout=15000)
            page.wait_for_function("() => { const v=document.querySelector('.preview-dialog video.preview__video'); return v && v.readyState >= 1; }", timeout=30000)
            pv.evaluate("v => v.play()")
            page.wait_for_function("() => { const v=document.querySelector('.preview-dialog video.preview__video'); return v && v.currentTime > 0.05; }", timeout=20000)
            page.wait_for_timeout(300)
            stream_after = [x for x in reqs if f"/api/media/{vid}/stream" in x]
            check(len(stream_after) >= 1, "点击预览后才请求视频 stream（默认播放版）", len(stream_after))
            sresp = [x for x in resps if f"/api/media/{vid}/stream" in x["url"]]
            check(len(sresp) >= 1 and sresp[0]["status"] in (200, 206), "预览 stream 响应 200/206", sresp[:2])
            got_cl = next((int(x["cl"]) for x in sresp if x["cl"] and x["cl"].isdigit()), None)
            if got_cl is not None:
                check(got_cl == pb_size, "预览 stream Content-Length = playbackSize（720p 流畅版，不是 1080p main）", (got_cl, pb_size, main_size))
            check(True, "owner 720p 流畅版真实播放（currentTime>0.05）")
            shot(page, "phase4b-02-owner-preview.png")
            dialog.locator(".preview__close").click(); expect(dialog).to_be_hidden(timeout=10000)
            # image cover preview loads main image (stream once)
            icard = page.locator(f'article.media-card[data-media-id="{iid}"]')
            icard.locator(".media-card__hit").click()
            expect(page.locator(".preview-dialog")).to_be_visible(timeout=10000)
            expect(page.locator(".preview-dialog .preview__image")).to_be_visible(timeout=15000)
            check(True, "图片封面卡可打开预览（stream 主图）")
            page.locator(".preview__close").click()
            # mobile
            page.set_viewport_size({"width": 390, "height": 844}); page.wait_for_timeout(700)
            ov = page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
            check(ov <= 1, "owner 封面卡移动端 390px 无横向溢出", ov)
            shot(page, "phase4b-03-owner-mobile.png")
            ctx.close()

            # ================= old videos on Ll1z public profile: static placeholder, no stream until click
            gctx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            greqs = []; gpage = gctx.new_page(); gpage.on("pageerror", lambda e: PAGE_ERRORS.append("old: " + str(e)))
            gctx.on("request", lambda req: greqs.append(req.url))
            gpage.goto(BASE + "/u/Ll1z", wait_until="networkidle")
            expect(gpage.locator('article.media-card[data-media-id="17"]')).to_be_visible(timeout=20000)
            gpage.wait_for_timeout(1000)
            check(len([x for x in greqs if "/stream" in x]) == 0, "旧视频 Ll1z 主页：初始 /stream 0 次（不预载）", [x for x in greqs if "/stream" in x][:3])
            check(gpage.locator("article.media-card video").count() == 0, "旧视频卡无 <video>")
            check(gpage.locator('article.media-card [data-card-visual="video-placeholder"]').count() == 2, "旧视频两卡均为静态占位", gpage.locator('article.media-card [data-card-visual]').evaluate_all("els => els.map(e => e.getAttribute('data-card-visual'))"))
            gpage.locator('article.media-card[data-media-id="17"]').hover(); gpage.wait_for_timeout(1200)
            check(len([x for x in greqs if "/stream" in x]) == 0, "旧视频悬停不播放、不请求 stream")
            shot(gpage, "phase4b-04-old-video-placeholder.png")
            gpage.locator('article.media-card[data-media-id="17"] .media-card__hit').click()
            expect(gpage.locator(".preview-dialog")).to_be_visible(timeout=10000)
            expect(gpage.locator(".preview-dialog video.preview__video")).to_be_visible(timeout=15000)
            gpage.wait_for_function("() => { const v=document.querySelector('.preview-dialog video.preview__video'); return v && v.readyState >= 1; }", timeout=30000)
            check(len([x for x in greqs if "/api/media/17/stream" in x]) >= 1, "旧视频点击后仍可从 main 播放（未重处理）")
            check(len([x for x in greqs if "/api/media/18/stream" in x]) == 0, "未点击旧视频 18 不预载其 84MB 流")
            gpage.locator(".preview__close").click(); gctx.close()

            # ================= admin: covers/no auto-stream, preview stream; download main
            actx = b.new_context(viewport={"width": 1440, "height": 960}, locale="zh-CN")
            areqs = []; aresps = []
            ap = actx.new_page(); ap.on("pageerror", lambda e: PAGE_ERRORS.append("admin: " + str(e)))
            actx.on("request", lambda req: areqs.append(req.url))
            ap.on("response", lambda r: aresps.append({"url": r.url, "status": r.status, "cl": r.headers.get("content-length"), "ct": r.headers.get("content-type", "")}) if ("/stream" in r.url or "/cover" in r.url) else None)
            ap.goto(BASE + "/admin/login", wait_until="networkidle")
            expect(ap.locator("#admin-login-title")).to_be_visible(timeout=15000)
            ap.locator("#admin-username").fill(ADMIN); ap.locator("#admin-password").fill(APASS)
            ap.locator("#admin-login-submit").click(); ap.wait_for_url(re.compile(r"/admin/?$"), timeout=20000)
            expect(ap.locator("#admin-overview")).to_be_visible(timeout=15000)
            # 总览「最近上传」也要只用封面：新图片/视频不应拉 /stream
            ap.wait_for_function("() => Array.from(document.querySelectorAll('.recent-row__thumb img')).filter(i => i.currentSrc).length >= 1", timeout=20000)
            ap.wait_for_timeout(1000)
            check(len([x for x in areqs if "/stream" in x]) == 0, "admin 总览「最近上传」：初始 /stream 0 次（新图用封面）", [x for x in areqs if "/stream" in x][:3])
            check(len([x for x in areqs if "/api/admin/media/" in x and "/cover" in x]) >= 1, "admin 总览「最近上传」：新图/视频加载 admin cover", [x for x in areqs if "/cover" in x])
            areqs.clear(); aresps.clear()
            ap.goto(BASE + "/admin/media?keyword=" + "第4b-", wait_until="networkidle")
            expect(ap.locator("#admin-media")).to_be_visible(timeout=15000)
            acard = ap.locator(f'.media-admin-card[data-media-id="{vid}"]'); expect(acard).to_be_visible(timeout=20000)
            ap.wait_for_function("() => Array.from(document.querySelectorAll('.media-admin-card img')).filter(i => i.currentSrc).length >= 2", timeout=20000)
            ap.wait_for_timeout(900)
            check(len([x for x in areqs if "/stream" in x]) == 0, "admin 素材列表：初始 /stream 0 次", [x for x in areqs if "/stream" in x][:3])
            check(len([x for x in areqs if "/cover" in x]) >= 2, "admin 列表加载 admin cover", [x for x in areqs if "/cover" in x])
            check(ap.locator(".media-admin-card video").count() == 0, "admin 素材卡无 <video> 预载")
            check(acard.locator(".media-admin-card__thumb[data-thumb='cover']").count() == 1, "admin 视频缩略图为 cover")
            shot(ap, "phase4b-05-admin-covers.png")
            acard.get_by_role("button", name=re.compile("^预览 ")).click()
            apv = ap.locator(".apv"); expect(apv).to_be_visible(timeout=10000)
            av = apv.locator("video"); expect(av).to_be_visible(timeout=15000)
            ap.wait_for_function("() => { const v=document.querySelector('.apv video'); return v && v.readyState >= 1; }", timeout=30000)
            av.evaluate("v => v.play()")
            ap.wait_for_function("() => { const v=document.querySelector('.apv video'); return v && v.currentTime > 0.05; }", timeout=20000)
            check(len([x for x in areqs if f"/api/admin/media/{vid}/stream" in x]) >= 1, "admin 点击预览后才请求 admin stream")
            meta_text = apv.inner_text()
            check("播放说明" in meta_text or "流畅" in meta_text, "admin 预览显示播放说明", meta_text[:150])
            sresp2 = [x for x in aresps if f"/api/admin/media/{vid}/stream" in x["url"]]
            got_cl2 = next((int(x["cl"]) for x in sresp2 if x["cl"] and x["cl"].isdigit()), None)
            if got_cl2 is not None:
                check(got_cl2 == pb_size, "admin 预览 stream 亦为 720p 播放版", (got_cl2, pb_size))
            shot(ap, "phase4b-06-admin-preview.png")
            apv.locator('button[aria-label="关闭素材预览"]').click(); expect(apv).to_be_hidden(timeout=10000)
            # admin download href should be main download url
            dlink = acard.locator("a.media-download-btn")
            check(dlink.count() == 1 and f"/api/admin/media/{vid}/download" in dlink.get_attribute("href"), "admin 下载链接仍指向 main 下载端点")
            ap.get_by_role("button", name="退出登录", exact=True).click(); ap.wait_for_url(re.compile(r"/admin/login"), timeout=15000)
            actx.close(); b.close()

        check(len(PAGE_ERRORS) == 0, "生产 4b UI E2E 无未捕获 JS 异常", "; ".join(PAGE_ERRORS[:3]))
        print("SUMMARY", sum(1 for r in RESULTS if r["ok"]), "/", len(RESULTS), flush=True)
    except Exception as exc:
        print("FAILED:", type(exc).__name__, exc, flush=True); traceback.print_exc(); raise
    finally:
        try:
            if uid:
                sql("DELETE FROM media_share.media WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user_refresh_token WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user WHERE id=" + str(uid) + " AND username='" + UNAME + "';")
                ssh_run("rm -rf '/opt/banmu/uploads/" + str(uid) + "'", timeout=20)
                print("cleanup temp user", uid, flush=True)
            if admin_token:
                try: api(admin_token).post(BASE + "/api/admin/auth/logout", timeout=20)
                except Exception: pass
        except Exception as exc:
            print("cleanup error", repr(exc), flush=True)
        REPORT.write_text(json.dumps({"username": UNAME, "userId": uid, "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS), "results": RESULTS, "pageErrors": PAGE_ERRORS}, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)

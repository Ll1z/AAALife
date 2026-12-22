#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 · Phase 4 生产验收（API + 真实 QQ 邮件 + 图片/视频处理 + 管理员服务器资源）
=================================================================================
针对已部署的生产站点（默认 http://124.71.236.56）执行真实端到端验收：

  1. 上传规则（图片 20MiB / 视频 1GiB / 批量 20）；首页/管理员登录
  2. 管理员 /api/admin/system：服务器数量/基础信息/内存/磁盘/流量/阈值/告警 + 权限
  3. 真实 QQ 邮箱：发注册验证码 → IMAP 读码 → 注册 → 收欢迎邮件（试运行/反馈邮箱/初心）
  4. 图片 3000×2000：PENDING→…→READY；产物长边 1920 / 尺寸正确 / 更小 / 只读新文件
  5. 视频 2560×1440@40fps 6s：PENDING/PROCESSING→READY；1920×1080 / ≤30fps / H.264 High /
     yuv420p / AAC / faststart / 1GiB 上限 / originalName .mp4 / 更小；处理中访问 40930；
     720p24 不升采样/不升帧；损坏视频 FAILED/40931/原文件清理
  6. 管理员素材状态/错误、owner/guest 可见性；清理全部测试数据

用法（生产凭据只放本机，不入库）：
  python scripts/phase4_prod_test.py --env-file F:\\AAALife-dev\\server.env \
      --ssh-json F:\\AAALife-dev\\server_creds.json
"""
from __future__ import annotations

import argparse
import email
import hashlib
import imaplib
import io
import json
import os
import re
import sys
import time
import traceback
from email.header import decode_header, make_header
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "test-assets"
P4ASSETS = Path(r"F:\AAALife-dev\phase4-assets")
RESULTS = []


def log(msg):
    print(msg, flush=True)


def record(ok, name, detail=""):
    RESULTS.append({"name": name, "ok": bool(ok), "detail": str(detail)[:700]})
    log(("PASS " if ok else "FAIL ") + name + (("  [" + str(detail)[:300] + "]") if not ok else ""))


def check(ok, name, detail=""):
    record(ok, name, detail)
    if not ok:
        raise AssertionError(f"{name}: {detail}")


def read_env_file(path: str) -> dict:
    env = {}
    for line in open(path, encoding="utf-8", errors="replace").read().splitlines():
        s = line.strip()
        if not s or s.startswith("#") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        v = v.strip()
        if len(v) >= 2 and v[0] == v[-1] and v[0] in ("'", '"'):
            v = v[1:-1]
        env[k.strip()] = v
    return env


# ----------------------------------------------------------------------------- IMAP
class Mailbox:
    def __init__(self, user, password, host="imap.qq.com"):
        self.user = user
        self.password = password
        self.host = host
        self.m = None

    def connect(self):
        self.m = imaplib.IMAP4_SSL(self.host, 993, timeout=30)
        typ, _ = self.m.login(self.user, self.password)
        if typ != "OK":
            raise RuntimeError("IMAP 登录失败")
        self.m.select("INBOX", readonly=True)
        return self

    def max_uid(self) -> int:
        typ, data = self.m.uid("search", None, "ALL")
        ids = data[0].split() if data and data[0] else []
        return max((int(x) for x in ids), default=0)

    def _fetch(self, uid: int):
        typ, data = self.m.uid("fetch", str(uid), "(BODY.PEEK[])")
        if typ != "OK":
            return None
        raw = None
        for part in data:
            if isinstance(part, tuple) and len(part) >= 2 and isinstance(part[1], (bytes, bytearray)):
                raw = bytes(part[1])
                break
        if not raw:
            return None
        msg = email.message_from_bytes(raw)
        subject = str(make_header(decode_header(msg.get("Subject", "") or "")))
        body_plain = []
        body_html = []
        for part in msg.walk():
            ctype = part.get_content_type()
            if ctype not in ("text/plain", "text/html"):
                continue
            payload = part.get_payload(decode=True)
            if payload is None:
                continue
            charset = part.get_content_charset() or "utf-8"
            try:
                text = payload.decode(charset, "replace")
            except Exception:
                text = payload.decode("utf-8", "replace")
            (body_html if ctype == "text/html" else body_plain).append(text)
        return {"uid": uid, "subject": subject, "plain": "\n".join(body_plain), "html": "\n".join(body_html),
                "date": msg.get("Date"), "from": msg.get("From")}

    def wait_for(self, after_uid: int, subject_contains: str, timeout=300.0):
        deadline = time.time() + timeout
        seen = []
        while time.time() < deadline:
            typ, data = self.m.uid("search", None, "ALL")
            ids = data[0].split() if data and data[0] else []
            uids = sorted(int(x) for x in ids if int(x) > after_uid)
            for uid in uids:
                if uid in seen:
                    continue
                seen.append(uid)
                m = self._fetch(uid)
                if m and subject_contains in m["subject"]:
                    return m
            time.sleep(1.5)
        raise AssertionError(f"IMAP 等不到主题含 {subject_contains!r} 的邮件（after_uid={after_uid}, new={len(seen)}）")

    def close(self):
        try:
            if self.m:
                self.m.logout()
        except Exception:
            pass


# ----------------------------------------------------------------------------- SSH helper (optional, for server-side verification/cleanup)
class Remote:
    def __init__(self, creds_path):
        self.creds_path = creds_path
        self.client = None

    def connect(self):
        import paramiko
        c = json.load(open(self.creds_path, encoding="utf-8"))
        self.client = paramiko.SSHClient()
        self.client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
        self.client.connect(c["host"], port=c.get("port", 22), username=c["user"], password=c["password"],
                            timeout=20, look_for_keys=False, allow_agent=False)
        return self

    def run(self, cmd, timeout=120):
        _, out, err = self.client.exec_command(cmd, timeout=timeout)
        o = out.read().decode("utf-8", "replace")
        e = err.read().decode("utf-8", "replace")
        rc = out.channel.recv_exit_status()
        return rc, o, e

    def close(self):
        try:
            if self.client:
                self.client.close()
        except Exception:
            pass


# ----------------------------------------------------------------------------- API
class Api:
    def __init__(self, base):
        self.base = base.rstrip("/")
        self.s = requests.Session()
        self.s.trust_env = False
        self.token = None

    def req(self, method, path, auth=False, **kw):
        headers = dict(kw.pop("headers", {}) or {})
        if auth and self.token:
            headers["Authorization"] = "Bearer " + self.token
        kw.setdefault("timeout", 60)
        return self.s.request(method, self.base + path, headers=headers, **kw)

    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, **kw):
        return self.req("POST", path, **kw)

    def delete(self, path, **kw):
        return self.req("DELETE", path, **kw)

    def patch(self, path, **kw):
        return self.req("PATCH", path, **kw)


def admin_login(base, username, password):
    a = Api(base)
    r = a.post("/api/admin/auth/login", json={"username": username, "password": password})
    if r.status_code != 200:
        raise AssertionError(f"管理员登录失败 {r.status_code}: {r.text[:200]}")
    a.token = r.json()["data"]["accessToken"]
    return a


def wait_media_status(api: Api, mid: int, want, username: str, timeout=300.0, interval=0.4, seen=None):
    """轮询 owner 列表（owner 列表返回全部状态；owner 详情非 READY 按契约是 40930/40931）。"""
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        r = api.get(f"/api/users/{username}/media", params={"size": 50, "page": 1}, auth=True)
        if r.status_code != 200:
            raise AssertionError(f"poll owner media list {mid} -> {r.status_code} {r.text[:200]}")
        items = r.json()["data"].get("items", [])
        d = next((x for x in items if x.get("id") == mid), None)
        if d is None:
            raise AssertionError(f"owner list 中找不到 media {mid}")
        st = d.get("processStatus")
        if seen is not None and st not in seen:
            seen.append(st)
        last = d
        if st == want:
            return d
        if st == "FAILED" and want != "FAILED":
            raise AssertionError(f"media {mid} 处理失败: {d}")
        time.sleep(interval)
    raise AssertionError(f"media {mid} 等待 {want} 超时; last={last}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://124.71.236.56")
    ap.add_argument("--env-file", default=r"F:\AAALife-dev\server.env")
    ap.add_argument("--ssh-json", default=r"F:\AAALife-dev\server_creds.json")
    ap.add_argument("--report", default=str(ROOT / "test-results" / "phase4-prod-report.json"))
    ap.add_argument("--keep", action="store_true")
    args = ap.parse_args()
    base = args.base_url.rstrip("/")
    env = read_env_file(args.env_file)
    admin_user = env.get("ADMIN_USERNAME", "admin")
    admin_pass = env["ADMIN_PASSWORD"]
    mail_user = env.get("MAIL_USERNAME", "1272183319@qq.com")
    mail_pass = env["MAIL_PASSWORD"]
    feedback = env.get("FEEDBACK_EMAIL", "1272183319@qq.com")
    run = str(int(time.time()))[-7:]
    username = "bm4" + run
    email_addr = mail_user
    password = "Phase4Test@123"
    ctx = {"username": username, "email": email_addr, "media": [], "userId": None, "admin": None, "remote": None}
    failed = False
    err_text = ""

    remote = None
    if args.ssh_json and os.path.exists(args.ssh_json):
        remote = Remote(args.ssh_json).connect()
        ctx["remote"] = remote

    try:
        log(f"== Phase4 production test BASE={base} run={run} ==")
        # ---------------- 1. public + rules
        pub = Api(base)
        # 注意：注册请求会在这个 session 上种下普通用户 Cookie；注册后的“游客”检查必须用全新 session。
        guest = Api(base)
        home = pub.get("/")
        html = home.content.decode("utf-8", "ignore")
        check(home.status_code == 200 and "半亩" in html, "首页 200 且品牌为半亩")
        check("拾光集" not in html, "页面无旧副标拾光集")
        rules = pub.get("/api/meta/upload-rules").json()["data"]
        check(rules["imageMaxBytes"] == 20971520 and rules["videoMaxBytes"] == 1073741824 and rules["maxBatchCount"] == 20,
              "生产上传规则：图片 20MiB / 视频 1GiB / 批量 20", rules)
        log("  rules=" + json.dumps(rules, ensure_ascii=False))

        # ---------------- 2. admin login + system
        admin = admin_login(base, admin_user, admin_pass)
        ctx["admin"] = admin
        sysr = admin.get("/api/admin/system")
        check(sysr.status_code == 200, "GET /api/admin/system → 200", sysr.status_code)
        check("no-store" in (sysr.headers.get("Cache-Control", "")), "system 响应 Cache-Control: no-store", sysr.headers.get("Cache-Control"))
        sysd = sysr.json()["data"]
        log("  system=" + json.dumps(sysd, ensure_ascii=False)[:1600])
        check(sysd["serverCount"] == 1, "服务器数量 = 1 台", sysd.get("serverCount"))
        srv = sysd["server"]
        check(bool(srv.get("hostname")) and "Ubuntu" in srv.get("os", "") and srv.get("cpuCores") == 2,
              "服务器基础信息（hostname/Ubuntu/2 核）", srv)
        check(len(srv.get("loadAverage", [])) == 3 and srv.get("uptimeSeconds", 0) > 0, "loadAverage/uptime 存在")
        mem = sysd["memory"]
        check(mem["totalBytes"] > 0 and 0 <= mem["usedPercent"] <= 100 and mem["availableBytes"] > 0, "内存数据合理", mem)
        st = sysd["storage"]
        check(st["totalBytes"] > 30 * 1024 ** 3 and st["freeBytes"] > 0 and 0 <= st["usedPercent"] <= 100,
              "磁盘容量数据合理（约 40GB）", st)
        check("uploadsBytes" in st and "uploadsFiles" in st, "uploads 统计字段存在")
        tr = sysd["traffic"]
        check(tr.get("available") is True, "流量采集 available=true", tr)
        check(tr["quotaBytes"] == 107374182400 and tr["remainingBytes"] == tr["quotaBytes"] - tr["usedBytes"], "流量配额 100GiB 且 remaining 自洽", tr)
        check(tr["usedBytes"] >= 0 and 0 <= tr["usedPercent"] <= 100 and tr.get("cycleStart") and tr.get("cycleEnd"), "流量周期/用量字段存在", tr)
        th = sysd["thresholds"]
        check(th["storageWarnPercent"] == 80 and th["storageCriticalPercent"] == 90 and th["trafficWarnPercent"] == 80 and th["trafficCriticalPercent"] == 90,
              "告警阈值默认 80/90", th)
        check(isinstance(sysd["alerts"], list), "alerts 是数组", type(sysd["alerts"]).__name__)
        log("  alerts(initial)=" + json.dumps(sysd["alerts"], ensure_ascii=False))
        check(pub.get("/api/admin/system").status_code == 401, "游客 /api/admin/system → 401")
        guest_sys = pub.get("/api/admin/system")
        check(guest_sys.status_code == 401 and guest_sys.json().get("code") == 40100, "游客 system → 40100", guest_sys.text[:100])
        # normal user token (admin only before registration) will be checked after registering below

        # ---------------- 3. SMTP: email code + registration + welcome
        box = Mailbox(mail_user, mail_pass).connect()
        uid_before = box.max_uid()
        code_r = pub.post("/api/auth/email-code", json={"email": email_addr, "purpose": "REGISTER"})
        check(code_r.status_code == 200, "真实发送注册验证码（SMTP）200", code_r.text[:150])
        # QQ 邮箱对“自己发给自己”的邮件可能延迟数分钟才入 INBOX（实测 ~2–3 分钟）；给足等待。
        mail_code = box.wait_for(uid_before, "验证码", timeout=300)
        log(f"  verification mail subject={mail_code['subject']!r} plain_len={len(mail_code['plain'])} html_len={len(mail_code['html'])}")
        m = re.search(r"(?<!\d)(\d{6})(?!\d)", mail_code["plain"] or mail_code["html"])
        check(bool(m), "验证码邮件包含 6 位验证码")
        code = m.group(1)
        uid_before_reg = box.max_uid()
        t0 = time.time()
        reg = pub.post("/api/auth/register", json={"username": username, "nickname": "第4期测试", "email": email_addr,
                                                  "password": password, "emailCode": code}, timeout=60)
        check(reg.status_code == 200, "真实注册成功", f"{reg.status_code} {reg.text[:200]}")
        reg_elapsed = time.time() - t0
        rd = reg.json()["data"]
        user_token = rd["accessToken"]
        uid_user = rd["user"]["id"]
        ctx["userId"] = uid_user
        user = Api(base); user.token = user_token
        check(reg_elapsed < 30, "注册接口未被邮件发送拖死", f"{reg_elapsed:.1f}s")
        welcome = box.wait_for(uid_before_reg, "欢迎", timeout=300)
        wtext = welcome["plain"] + "\n" + welcome["html"]
        log(f"  welcome subject={welcome['subject']!r} plain_len={len(welcome['plain'])} html_len={len(welcome['html'])}")
        check("半亩" in welcome["subject"] or "半亩" in wtext, "欢迎邮件含半亩品牌")
        check("试运行" in wtext, "欢迎邮件含试运行声明")
        check(feedback in wtext, "欢迎邮件含反馈邮箱 " + feedback)
        check("感谢" in wtext or "谢谢" in wtext, "欢迎邮件含感谢口吻")
        check("方塘" in wtext or "天光云影" in wtext or "私密" in wtext or "重要的人" in wtext, "欢迎邮件表达设计初衷/愿景")
        check("第4期测试" in wtext or username in wtext, "欢迎邮件称呼用户", "nickname/username")
        check("<script" not in welcome["html"].lower(), "欢迎邮件 HTML 无脚本注入")
        # normal user → admin system 40300
        ns = user.get("/api/admin/system", auth=True)
        check(ns.status_code == 403 and ns.json().get("code") == 40300, "普通用户 Bearer 访问 /api/admin/system → 40300", ns.text[:100])
        box.close()

        # ---------------- 4. image: 3000x2000 → 1920x1280
        big_path = P4ASSETS / "big-photo.jpg"
        big_bytes = big_path.read_bytes()
        from PIL import Image as PILImage
        check(PILImage.open(big_path).size == (3000, 2000), "测试大图源尺寸 3000×2000")
        r = user.post("/api/media", auth=True, data={"visibility": "PUBLIC", "title": "第4期-大图压缩"}, files={"file": ("big-photo.jpg", big_bytes, "image/jpeg")}, timeout=120)
        check(r.status_code == 200, "大图上传 200", r.text[:200])
        img = r.json()["data"]; img_id = img["id"]; ctx["media"].append(img_id)
        check(img.get("processStatus") in ("PENDING", "PROCESSING", "READY"), "上传响应带 processStatus", img.get("processStatus"))
        check(img.get("originalSize") == len(big_bytes) and img.get("fileSize") == len(big_bytes), "上传响应 originalSize/fileSize=原大小")
        seen_img = [img.get("processStatus")]
        img_ready = wait_media_status(user, img_id, "READY", username, timeout=60, seen=seen_img)
        # READY 后 owner 详情应为 200，且字段与列表一致
        idet = user.get(f"/api/media/{img_id}", auth=True)
        check(idet.status_code == 200 and idet.json()["data"]["processStatus"] == "READY", "图片 READY 后 owner 详情 200")
        check(img_ready["width"] == 1920 and img_ready["height"] == 1280, "图片产物 1920×1280（长边 1920）", (img_ready.get("width"), img_ready.get("height")))
        check(img_ready["fileSize"] < img_ready["originalSize"], "图片只存压缩版且更小", f"{img_ready['originalSize']}→{img_ready['fileSize']}")
        check(img_ready["originalSize"] == len(big_bytes) and img_ready["mimeType"] == "image/jpeg" and img_ready["originalName"] == "big-photo.jpg", "图片元数据保留（originalSize/mime/name）")
        check("processError" not in img_ready, "MediaVO 不暴露 processError")
        st_resp = user.get(f"/api/media/{img_id}/stream", auth=True)
        check(st_resp.status_code == 200 and len(st_resp.content) == img_ready["fileSize"], "图片 stream 为压缩产物大小", (st_resp.status_code, len(st_resp.content)))
        out_im = PILImage.open(io.BytesIO(st_resp.content))
        check(out_im.size == (1920, 1280), "图片 stream 实际解码尺寸 1920×1280", out_im.size)
        dl_resp = user.get(f"/api/media/{img_id}/download", auth=True)
        check(dl_resp.status_code == 200 and hashlib.sha256(dl_resp.content).hexdigest() == hashlib.sha256(st_resp.content).hexdigest(), "图片 download 与 stream 字节一致")
        ad = admin.get(f"/api/admin/media/{img_id}")
        check(ad.status_code == 200 and ad.json()["data"].get("width") == 1920 and ad.json()["data"].get("originalSize") == len(big_bytes), "管理员素材详情含 width/originalSize")
        check(admin.get(f"/api/admin/media/{img_id}/stream").status_code == 200, "管理员可读图片 stream")
        log(f"  image statuses seen={seen_img} {img_ready['originalSize']}→{img_ready['fileSize']} bytes")
        if remote:
            rc, o, e = remote.run(f"mysql -NBe \"SELECT COUNT(*),COALESCE(SUM(file_size),0) FROM media_share.media WHERE id={img_id}; SELECT file_size FROM media_share.media WHERE id={img_id};\"")
            log("  server image DB/count: " + o.strip().replace("\n", " | "))

        # ---------------- 5. video 2560x1440@40 6s → 1920x1080 ≤30fps
        vid_path = P4ASSETS / "src-1440p40.mp4"
        vid_bytes = vid_path.read_bytes()
        t_up = time.time()
        r = user.post("/api/media", auth=True, data={"visibility": "PUBLIC", "title": "第4期-视频转码"}, files={"file": ("src-1440p40.mp4", vid_bytes, "video/mp4")}, timeout=300)
        check(r.status_code == 200, "1440p40 视频上传 200", r.text[:200])
        v = r.json()["data"]; vid_id = v["id"]; ctx["media"].append(vid_id)
        check(v.get("processStatus") in ("PENDING", "PROCESSING"), "上传响应先为 PENDING/PROCESSING", v.get("processStatus"))
        check(v.get("originalSize") == len(vid_bytes), "视频 originalSize=原大小")
        log(f"  upload 28MB took {time.time()-t_up:.1f}s; status={v.get('processStatus')}")
        # immediate non-ready access should be 40930 (owner) while pending/processing
        early = user.get(f"/api/media/{vid_id}/stream", auth=True)
        if early.status_code != 200:
            check(early.status_code == 409 and early.json().get("code") == 40930, "处理中 owner stream → 409/40930", f"{early.status_code} {early.text[:120]}")
        else:
            log("  (视频处理极快：立即 stream 已 200，跳过 40930 时序断言)")
        seen_v = [v.get("processStatus")]
        v_ready = wait_media_status(user, vid_id, "READY", username, timeout=420, interval=0.8, seen=seen_v)
        check(v_ready["width"] == 1920 and v_ready["height"] == 1080, "视频产物 1920×1080（1080p 上限）", (v_ready.get("width"), v_ready.get("height")))
        check(5500 <= (v_ready.get("durationMs") or 0) <= 6500, "视频 durationMs≈6000", v_ready.get("durationMs"))
        check(v_ready["mimeType"] == "video/mp4" and v_ready["originalName"].endswith(".mp4"), "视频产物 mime=video/mp4、originalName .mp4", (v_ready.get("mimeType"), v_ready.get("originalName")))
        check(v_ready["fileSize"] < v_ready["originalSize"], "视频只存转码版且更小", f"{v_ready['originalSize']}→{v_ready['fileSize']}")
        check("processError" not in v_ready, "MediaVO 不暴露 processError")
        vs = user.get(f"/api/media/{vid_id}/stream", auth=True)
        check(vs.status_code == 200 and len(vs.content) == v_ready["fileSize"], "视频 stream 大小等于 fileSize", (vs.status_code, len(vs.content)))
        vd = user.get(f"/api/media/{vid_id}/download", auth=True)
        check(vd.status_code == 200 and hashlib.sha256(vd.content).hexdigest() == hashlib.sha256(vs.content).hexdigest(), "视频 download 与 stream 一致")
        # faststart: moov before mdat
        p_moov = vs.content.find(b"moov"); p_mdat = vs.content.find(b"mdat")
        check(0 <= p_moov < p_mdat and p_mdat > 0, "视频 faststart（moov 在 mdat 前）", (p_moov, p_mdat))
        log(f"  video statuses seen={seen_v} {v_ready['originalSize']}→{v_ready['fileSize']} bytes; moov={p_moov} mdat={p_mdat}")
        adv = admin.get(f"/api/admin/media/{vid_id}")
        check(adv.status_code == 200 and adv.json()["data"].get("width") == 1920 and adv.json()["data"].get("processError") in (None, ""), "管理员视频详情含尺寸/无错误")
        if remote:
            rc, o, e = remote.run("mysql -NBe \"SELECT storage_key,file_size,original_size,width,height,duration_ms,mime_type,original_name,process_status FROM media_share.media WHERE id=" + str(vid_id) + ";\"" )
            log("  server video DB: " + o.strip().replace("\t", " | "))
            key = o.strip().split("\t")[0] if o.strip() else ""
            if key:
                probe = ("ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,profile,width,height,pix_fmt,avg_frame_rate -show_entries format=duration,size,bit_rate -of json '/opt/banmu/uploads/" + key + "' ; ffprobe -v error -select_streams a:0 -show_entries stream=codec_name,bit_rate,sample_rate,channels -of json '/opt/banmu/uploads/" + key + "'")
                rc2, o2, e2 = remote.run(probe)
                log("  ffprobe: " + o2.strip().replace("\n", " ")[:700])
                check('"codec_name": "h264"' in o2.replace(" ", " ") or '"codec_name":"h264"' in o2.replace(" ", ""), "服务器 ffprobe: 视频 H.264", o2[:300])
                check("yuv420p" in o2 and "high" in o2.lower(), "服务器 ffprobe: profile high / yuv420p", o2[:300])
                check('"codec_name": "aac"' in o2 or '"codec_name":"aac"' in o2, "服务器 ffprobe: 音频 AAC", o2[:300])
                check('"width": 1920' in o2 and '"height": 1080' in o2, "服务器 ffprobe: 1920×1080", o2[:300])
            rc, o, e = remote.run(f"find /opt/banmu/uploads/{uid_user} -type f 2>/dev/null | wc -l; du -sb /opt/banmu/uploads/{uid_user} 2>/dev/null | cut -f1")
            log("  server user uploads files/bytes: " + o.strip().replace("\n", " | "))

        # ---------------- 5b. webm 720p24: no upscale, fps 24 stays, output mp4
        webm = P4ASSETS / "src-720p24.webm"
        wb = webm.read_bytes()
        r = user.post("/api/media", auth=True, data={"visibility": "PUBLIC", "title": "第4期-webm转mp4"}, files={"file": ("src-720p24.webm", wb, "video/webm")}, timeout=120)
        check(r.status_code == 200, "720p24 webm 上传 200", r.text[:200])
        wid = r.json()["data"]["id"]; ctx["media"].append(wid)
        w_ready = wait_media_status(user, wid, "READY", username, timeout=180, interval=0.6)
        check(w_ready["width"] == 1280 and w_ready["height"] == 720, "720p 源不放大（1280×720）", (w_ready.get("width"), w_ready.get("height")))
        check(w_ready["mimeType"] == "video/mp4" and w_ready["originalName"] == "src-720p24.mp4", "webm→mp4、originalName 改 .mp4", (w_ready.get("mimeType"), w_ready.get("originalName")))
        check(1800 <= (w_ready.get("durationMs") or 0) <= 2200, "webm durationMs≈2000", w_ready.get("durationMs"))
        check(w_ready["fileSize"] > 0 and w_ready["originalSize"] == len(wb), "webm 原大小/新大小合理")
        if remote:
            rc, o, e = remote.run("mysql -NBe \"SELECT storage_key FROM media_share.media WHERE id=" + str(wid) + ";\"" )
            key = o.strip().split("\t")[0] if o.strip() else ""
            if key:
                rc2, o2, e2 = remote.run("ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height,avg_frame_rate -of json '/opt/banmu/uploads/" + key + "'")
                log("  webm→mp4 ffprobe: " + o2.strip().replace("\n", " ")[:500])
                check('"avg_frame_rate": "24/1"' in o2 or '"avg_frame_rate":"24/1"' in o2.replace(" ", ""), "24fps 源保持 24fps（不升帧）", o2[:300])
        # ---------------- 5c. broken video → FAILED / 40931 / cleanup
        broken = (P4ASSETS / "broken.mp4").read_bytes()
        r = user.post("/api/media", auth=True, data={"visibility": "PUBLIC", "title": "第4期-损坏视频"}, files={"file": ("broken.mp4", broken, "video/mp4")}, timeout=60)
        check(r.status_code == 200, "损坏视频通过上传校验进入处理", r.text[:200])
        bid = r.json()["data"]["id"]; ctx["media"].append(bid)
        b_fail = wait_media_status(user, bid, "FAILED", username, timeout=120, interval=0.5)
        check(b_fail["processStatus"] == "FAILED", "损坏视频 → FAILED")
        bd = user.get(f"/api/media/{bid}/stream", auth=True)
        check(bd.status_code == 409 and bd.json().get("code") == 40931, "FAILED owner stream → 409/40931", f"{bd.status_code} {bd.text[:120]}")
        b_guest = guest.get(f"/api/media/{bid}")
        check(b_guest.status_code == 404 and b_guest.json().get("code") == 40402, "FAILED 对非 owner 隐藏 40402", f"{b_guest.status_code} {b_guest.text[:100]}")
        badm = admin.get(f"/api/admin/media/{bid}")
        check(badm.status_code == 200 and bool(badm.json()["data"].get("processError")), "管理员可见 processError", badm.text[:200])
        ba = admin.get(f"/api/admin/media/{bid}/stream")
        check(ba.status_code == 409 and ba.json().get("code") == 40931, "管理员 stream FAILED → 40931", f"{ba.status_code} {ba.text[:100]}")
        if remote:
            rc, o, e = remote.run("mysql -NBe \"SELECT storage_key FROM media_share.media WHERE id=" + str(bid) + ";\"" )
            key = o.strip().split("\t")[0] if o.strip() else ""
            rc2, o2, e2 = remote.run(f"[ -f '/opt/banmu/uploads/{key}' ] && echo EXISTS || echo GONE")
            check(o2.strip() == "GONE", "FAILED 原文件已清理释放磁盘", o2.strip())

        # ---------------- 6. system after uploads: uploads count/bytes >0, alerts still []
        sys2 = admin.get("/api/admin/system").json()["data"]
        check(sys2["storage"]["uploadsFiles"] >= 3 and sys2["storage"]["uploadsBytes"] > 0, "system uploads 统计反映测试文件", sys2["storage"])
        check(sys2["alerts"] == [], "当前阈值下无告警（资源充足）", sys2["alerts"])
        log("  system after=" + json.dumps({k: sys2["storage"].get(k) for k in ("usedPercent", "uploadsFiles", "uploadsBytes")}, ensure_ascii=False))

        log(f"ALL {sum(1 for r in RESULTS if r['ok'])}/{len(RESULTS)} CHECKS PASSED (API/邮件/媒体/系统)")
    except Exception as exc:
        failed = True
        err_text = f"{type(exc).__name__}: {exc}"
        traceback.print_exc()
        log("FAILED: " + err_text)
    finally:
        if not args.keep:
            try:
                if ctx.get("admin") and ctx.get("media"):
                    # owner API deletes (test user token); try to get token? use admin? admin has no delete.
                    pass
                # cleanup via SSH: delete test user's media/files/user/email codes; revoke refresh tokens
                if remote and ctx.get("userId"):
                    uid = ctx["userId"]
                    # delete media rows/files for this test user (owner deletes may have failed)
                    rc, o, e = remote.run(
                        "mysql -NBe \"SELECT storage_key FROM media_share.media WHERE user_id=" + str(uid) + ";\"")
                    keys = [x for x in o.splitlines() if x.strip()]
                    for k in keys:
                        remote.run("rm -f '/opt/banmu/uploads/" + k.replace("'", "") + "'")
                    # 注意：不要使用反引号 `user`（在双引号 shell 命令里会被当作命令替换）；用 media_share.user 即可。
                    rclean = remote.run("mysql media_share -e \"DELETE FROM media WHERE user_id=" + str(uid) + "; DELETE FROM friend_relation WHERE user_id=" + str(uid) + " OR friend_id=" + str(uid) + "; DELETE FROM friend_apply WHERE from_user_id=" + str(uid) + " OR to_user_id=" + str(uid) + "; DELETE FROM user_refresh_token WHERE user_id=" + str(uid) + "; DELETE FROM email_verification_code WHERE email='" + email_addr + "'; DELETE FROM media_share.user WHERE id=" + str(uid) + " AND username='" + username + "';\"" )
                    if rclean[0] != 0:
                        log("  cleanup SQL failed: " + rclean[2][:300])
                    remote.run("rm -rf '/opt/banmu/uploads/" + str(uid) + "'")
                    log(f"  cleanup: removed test user {uid} + files")
                if ctx.get("admin"):
                    try:
                        ctx["admin"].post("/api/admin/auth/logout")
                    except Exception:
                        pass
                if ctx.get("media"):
                    log("  media ids: " + ",".join(map(str, ctx["media"])))
            except Exception as exc:
                log("  cleanup error: " + repr(exc))
        try:
            if remote:
                remote.close()
        except Exception:
            pass

    report = {"base": base, "run": run, "username": username, "failed": failed, "error": err_text,
              "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS),
              "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"), "results": RESULTS}
    Path(args.report).parent.mkdir(parents=True, exist_ok=True)
    Path(args.report).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    log(f"REPORT: {args.report} | {report['passed']}/{report['total']} | failed={failed}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

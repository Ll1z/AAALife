#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
半亩 · Phase 4b 生产验收（无邮件；临时用户复制 admin bcrypt hash）
================================================================
验证：MOV/HEVC 上传、720p≈1.5Mbps 默认播放版、1080p/主文件下载、封面、
小视频不重编码（remux）与低码率 720p 复用 main、不预载相关 API 字段、
旧视频 id17/id18 未被改动（由外部基线核对）、FAILED 清理与 cover 权限。

不会发送任何邮件；只创建/清理本次临时用户及其素材，不触碰 admin/Ll1z/rrr。
用法：python scripts/phase4b_prod_test.py --env-file F:\\AAALife-dev\\server.env
"""
from __future__ import annotations

import hashlib
import io
import json
import os
import re
import sys
import time
import traceback
from pathlib import Path

import requests
from PIL import Image as PILImage

sys.path.insert(0, r"F:\AAALife-dev")
from ssh_helper import run as ssh_run

BASE = "http://124.71.236.56"
ENV = {}
for line in open(r"F:\AAALife-dev\server.env", encoding="utf-8").read().splitlines():
    if "=" in line and not line.startswith("#"):
        k, v = line.split("=", 1); ENV[k.strip()] = v.strip()
ADMIN = ENV["ADMIN_USERNAME"]; APASS = ENV["ADMIN_PASSWORD"]
P4 = Path(r"F:\AAALife-dev\phase4-assets")
REPORT = Path(r"F:\AAALife-dev\phase4b-prod-report.json")
RUN = str(int(time.time()))[-6:]
UNAME = "p4b" + RUN
EMAIL = UNAME + "@example.test"
RESULTS = []
EVIDENCE = {}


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

def sh(cmd, timeout=60):
    c, o, e = ssh_run(cmd, timeout=timeout)
    if c != 0:
        raise RuntimeError("SSH failed: " + (e or o)[:300])
    return o


def probe(key):
    """ffprobe main/playback on server; return dict."""
    p = "/opt/banmu/uploads/" + key
    out = sh("ffprobe -v error -show_entries format=duration,bit_rate,size -show_entries "
             "stream=codec_type,codec_name,profile,width,height,pix_fmt,avg_frame_rate,channels,sample_rate,bit_rate "
             "-of json '" + p + "'", timeout=30)
    data = json.loads(out)
    v = next((x for x in data.get("streams", []) if x.get("codec_type") == "video"), {})
    au = next((x for x in data.get("streams", []) if x.get("codec_type") == "audio"), None)
    f = data.get("format", {})
    return {"v": v, "audio": au, "duration": float(f.get("duration", 0)), "bit_rate": int(f.get("bit_rate", 0) or 0), "size": int(f.get("size", 0) or 0)}


def db_row(mid):
    cols = ["id", "user_id", "storage_key", "file_size", "original_size", "width", "height", "duration_ms",
            "mime_type", "original_name", "process_status", "playback_key", "playback_size", "playback_width",
            "playback_height", "cover_key", "cover_size", "cover_mime", "cover_width", "cover_height"]
    out = sql("SELECT " + ",".join(cols) + " FROM media_share.media WHERE id=" + str(mid) + ";").strip()
    vals = out.split("\t")
    d = dict(zip(cols, vals))
    for k in ["file_size", "original_size", "width", "height", "duration_ms", "playback_size", "playback_width", "playback_height", "cover_size", "cover_width", "cover_height"]:
        d[k] = None if d[k] == "NULL" else int(d[k])
    for k in ["storage_key", "mime_type", "original_name", "playback_key", "cover_key", "cover_mime"]:
        if d[k] == "NULL": d[k] = None
    return d


def wait_ready(u, mid, timeout=300):
    t0 = time.time(); last = None
    while time.time() - t0 < timeout:
        lst = u.get(BASE + f"/api/users/{UNAME}/media?size=50", timeout=20).json()["data"]["items"]
        it = next((x for x in lst if x["id"] == mid), None)
        if it:
            last = it.get("processStatus")
            if last == "READY": return it, time.time() - t0
            if last == "FAILED": raise AssertionError(f"media {mid} FAILED: {it}")
        time.sleep(0.5)
    raise AssertionError(f"media {mid} timeout status={last}")


def wait_status(u, mid, want, timeout=120):
    t0 = time.time()
    while time.time() - t0 < timeout:
        lst = u.get(BASE + f"/api/users/{UNAME}/media?size=50", timeout=20).json()["data"]["items"]
        it = next((x for x in lst if x["id"] == mid), None)
        if it and it.get("processStatus") == want: return it, time.time() - t0
        time.sleep(0.4)
    raise AssertionError(f"media {mid} wait {want} timeout")


def upload(u, fname, visibility="PUBLIC", title="", timeout=180):
    p = P4 / fname
    raw = p.read_bytes()
    ext = p.suffix.lower().lstrip(".")
    mime = {"mp4": "video/mp4", "mov": "video/quicktime", "jpg": "image/jpeg", "jpeg": "image/jpeg"}.get(ext, "application/octet-stream")
    t0 = time.time()
    r = u.post(BASE + "/api/media", data={"visibility": visibility, "title": title or fname}, files={"file": (fname, raw, mime)}, timeout=timeout)
    dt = time.time() - t0
    if r.status_code != 200:
        raise AssertionError(f"upload {fname} -> {r.status_code} {r.text[:200]}")
    return r.json()["data"], dt, len(raw)


def main():
    uid = None
    admin_token = None
    try:
        # rules
        g = api()
        rules = g.get(BASE + "/api/meta/upload-rules", timeout=20).json()["data"]
        check("mov" in rules["videoExtensions"], "上传规则：videoExtensions 含 mov", rules["videoExtensions"])
        check("video/quicktime" in rules["accept"], "上传规则：accept 含 video/quicktime", rules["accept"])
        check(rules["videoMaxBytes"] == 1073741824, "视频上限仍 1GiB", rules["videoMaxBytes"])
        EVIDENCE["rules"] = rules

        sql("INSERT INTO media_share.user (username,nickname,email,password_hash,email_verified_at,avatar_path,bio,role,token_version,created_at,updated_at) "
            "SELECT '" + UNAME + "','验收访客', '" + EMAIL + "', password_hash, NOW(), NULL, '', 'USER', 0, NOW(), NOW() FROM media_share.user WHERE id=1;")
        uid = int(sql("SELECT id FROM media_share.user WHERE username='" + UNAME + "';").strip())
        print("temp user", uid, UNAME, flush=True)

        su = api(); r = su.post(BASE + "/api/auth/login", json={"username": UNAME, "password": APASS}, timeout=20)
        check(r.status_code == 200, "临时用户登录（无邮件）200", r.text[:100])
        u = api(r.json()["data"]["accessToken"])
        sa = api(); r = sa.post(BASE + "/api/admin/auth/login", json={"username": ADMIN, "password": APASS}, timeout=20)
        check(r.status_code == 200, "管理员登录")
        admin_token = r.json()["data"]["accessToken"]; a = api(admin_token)

        # ---------------- uploads
        uploaded = {}
        for fname, vis, title in [
            ("mov-h264-1080p-6s.mov", "PUBLIC", "第4b-MOV-H264"),
            ("mov-hevc-10bit-1080p-4s.mov", "PRIVATE", "第4b-MOV-HEVC10"),
            ("small-720p-29fps-6s.mp4", "PUBLIC", "第4b-小720"),
            ("src-4k60-4s.mp4", "PUBLIC", "第4b-4K60"),
            ("big-photo.jpg", "PUBLIC", "第4b-封面图"),
        ]:
            d, dt, rawsize = upload(u, fname, vis, title)
            uploaded[fname] = {"id": d["id"], "upload_sec": round(dt, 2), "src_bytes": rawsize}
            check(d.get("processStatus") == "PENDING", f"{fname} 上传 200/PENDING（{dt:.1f}s）", d.get("processStatus"))
            print(f"  uploaded {fname} id={d['id']} {rawsize}B in {dt:.1f}s", flush=True)

        ready = {}
        for fname, info in uploaded.items():
            mid = info["id"]
            it, wait_s = wait_ready(u, mid, timeout=300)
            ready[fname] = {"id": mid, "wait_sec": round(wait_s, 2), "item": it}
            check(it["processStatus"] == "READY", f"{fname} READY（上传后等待 {wait_s:.1f}s）")
            print(f"  READY {fname} id={mid} after {wait_s:.1f}s", flush=True)

        # ---------------- MOV H.264: main=remux copy, playback 720p, cover; public
        mid = uploaded["mov-h264-1080p-6s.mov"]["id"]; row = db_row(mid); EVIDENCE["mov_h264"] = row
        check(row["mime_type"] == "video/mp4" and row["original_name"] == "mov-h264-1080p-6s.mp4", "MOV→MP4：mime/originalName 正确", (row["mime_type"], row["original_name"]))
        check(abs(row["file_size"] - 3108970) <= 3108970 * 0.05, "MOV H.264 合规：main 仅 remux（大小≈源 3.11MB，不重编码）", row["file_size"])
        check(row["width"] == 1920 and row["height"] == 1080, "MOV H264 main 仍 1920×1080", (row["width"], row["height"]))
        mainp = probe(row["storage_key"]); EVIDENCE["mov_h264_main_probe"] = mainp
        check(mainp["v"].get("codec_name") == "h264" and mainp["v"].get("pix_fmt") == "yuv420p", "MOV H264 main ffprobe h264/yuv420p", mainp["v"])
        check(mainp["v"].get("width") == 1920 and mainp["v"].get("height") == 1080, "MOV H264 main ffprobe 1920×1080")
        check(row["playback_key"] is not None and row["playback_size"] and row["playback_key"] != row["storage_key"], "MOV H264 生成独立 playback", (row["playback_key"], row["playback_size"]))
        check(row["playback_width"] == 1280 and row["playback_height"] == 720, "播放版 1280×720", (row["playback_width"], row["playback_height"]))
        pb = probe(row["playback_key"]); EVIDENCE["mov_h264_playback_probe"] = pb
        check(pb["v"].get("codec_name") == "h264" and pb["v"].get("width") == 1280 and pb["v"].get("height") == 720 and pb["v"].get("pix_fmt") == "yuv420p", "播放版 ffprobe h264 1280×720", pb["v"])
        check(pb["audio"] and pb["audio"].get("codec_name") == "aac", "播放版保留 AAC 音轨", pb["audio"])
        pb_bitrate = row["playback_size"] * 8 / (row["duration_ms"] / 1000.0)
        check(pb_bitrate <= 1_650_000, "播放版总码率 ≤1.65Mbps（目标≈1.5）", f"{pb_bitrate/1e6:.2f}Mbps size={row['playback_size']}")
        EVIDENCE["mov_h264_playback_bitrate"] = round(pb_bitrate / 1e6, 3)
        it = ready["mov-h264-1080p-6s.mov"]["item"]
        check(it.get("playbackSize") == row["playback_size"], "MediaVO.playbackSize = 播放版大小", (it.get("playbackSize"), row["playback_size"]))
        check(it.get("coverUrl") == f"/api/media/{mid}/cover", "MediaVO.coverUrl 正确", it.get("coverUrl"))
        # stream=playback, download=main
        rs = u.get(BASE + f"/api/media/{mid}/stream", timeout=60)
        check(rs.status_code == 200 and len(rs.content) == row["playback_size"], "stream 返回播放版（长度=playbackSize）", (rs.status_code, len(rs.content)))
        check("video/mp4" in rs.headers.get("Content-Type", ""), "stream Content-Type video/mp4", rs.headers.get("Content-Type"))
        rr = u.get(BASE + f"/api/media/{mid}/stream", headers={"Range": "bytes=0-1023"}, timeout=20)
        check(rr.status_code == 206 and len(rr.content) == 1024, "stream Range → 206/1024B", rr.status_code)
        rd = u.get(BASE + f"/api/media/{mid}/download", timeout=60)
        check(rd.status_code == 200 and len(rd.content) == row["file_size"], "download 返回 main（长度=fileSize）", (rd.status_code, len(rd.content)))
        check(hashlib.sha256(rs.content).hexdigest() != hashlib.sha256(rd.content).hexdigest(), "stream 与 download 是不同文件；stream 更小")
        # cover
        cv = u.get(BASE + it["coverUrl"], timeout=20); img = PILImage.open(io.BytesIO(cv.content))
        check(cv.status_code == 200 and cv.headers.get("Content-Type", "").startswith("image/jpeg"), "cover 200 image/jpeg")
        check(max(img.size) <= 640, "cover 长边 ≤640", img.size)
        check(len(cv.content) == row["cover_size"] and row["cover_mime"] == "image/jpeg", "cover 大小/mime 与 DB 一致", len(cv.content))
        check(img.size == (row["cover_width"], row["cover_height"]), "cover 尺寸与 DB 一致", img.size)
        gcv = g.get(BASE + it["coverUrl"], timeout=20)
        check(gcv.status_code == 200 and len(gcv.content) == row["cover_size"], "PUBLIC 封面游客可读")
        ad = a.get(BASE + f"/api/admin/media/{mid}", timeout=20).json()["data"]
        acv = a.get(BASE + ad.get("coverUrl", ""), timeout=20) if ad.get("coverUrl") else None
        check(ad.get("playbackSize") == row["playback_size"] and ad.get("coverUrl") == f"/api/admin/media/{mid}/cover", "Admin 详情含 playbackSize/coverUrl")
        check(acv is not None and acv.status_code == 200 and len(acv.content) == row["cover_size"], "Admin cover 200")
        check("no-store" in (acv.headers.get("Cache-Control", "").lower()), "Admin cover no-store", acv.headers.get("Cache-Control"))
        ars = a.get(BASE + f"/api/admin/media/{mid}/stream", timeout=60)
        check(ars.status_code == 200 and len(ars.content) == row["playback_size"], "Admin stream=播放版")
        EVIDENCE["mov_h264_cover"] = {"size": len(cv.content), "dims": img.size}

        # ---------------- HEVC 10-bit MOV (PRIVATE): transcode main, cover access private
        mid = uploaded["mov-hevc-10bit-1080p-4s.mov"]["id"]; row = db_row(mid); EVIDENCE["mov_hevc"] = row
        check(row["mime_type"] == "video/mp4" and row["original_name"] == "mov-hevc-10bit-1080p-4s.mp4", "HEVC MOV→MP4 mime/name")
        check(row["width"] == 1920 and row["height"] == 1080, "HEVC 10bit → 1080p main", (row["width"], row["height"]))
        mh = probe(row["storage_key"]); EVIDENCE["mov_hevc_main_probe"] = mh
        check(mh["v"].get("codec_name") == "h264" and mh["v"].get("pix_fmt") == "yuv420p", "HEVC 10bit → H.264 yuv420p 8bit", mh["v"])
        check(row["playback_key"] is not None and row["playback_size"] and row["playback_width"] == 1280 and row["playback_height"] == 720, "HEVC MOV 生成 720p 播放版")
        ph = probe(row["playback_key"]); EVIDENCE["mov_hevc_playback_probe"] = ph
        check(ph["v"].get("codec_name") == "h264" and ph["v"].get("width") == 1280 and ph["v"].get("height") == 720, "HEVC 播放版 720p h264")
        check(row["cover_key"] is not None, "HEVC 生成封面")
        it = ready["mov-hevc-10bit-1080p-4s.mov"]["item"]
        gd = g.get(BASE + f"/api/media/{mid}", timeout=20)
        # 游客访问 PRIVATE：先过可见性鉴权 → 40100（不是 40402；40402 仅用于“可见但未 READY 的非 owner”/不存在）
        check(gd.status_code == 401 and gd.json().get("code") == 40100, "PRIVATE 视频游客详情 401/40100", f"{gd.status_code} {gd.text[:100]}")
        gcv2 = g.get(BASE + it["coverUrl"], timeout=20)
        check(gcv2.status_code == 401 and gcv2.json().get("code") == 40100, "PRIVATE 封面游客 401/40100", f"{gcv2.status_code} {gcv2.text[:80]}")
        ocv = u.get(BASE + it["coverUrl"], timeout=20)
        check(ocv.status_code == 200 and len(ocv.content) == row["cover_size"], "PRIVATE 封面 owner 200")
        acv2 = a.get(BASE + f"/api/admin/media/{mid}/cover", timeout=20)
        check(acv2.status_code == 200, "PRIVATE 封面 admin 200")

        # ---------------- small compliant 720p: main remux (not inflated), playback reuse main
        mid = uploaded["small-720p-29fps-6s.mp4"]["id"]; row = db_row(mid); EVIDENCE["small_720p"] = row
        check(abs(row["file_size"] - 923401) <= 923401 * 0.05, "小 720p 合规：main 不重编码，≈源 923KB（未被撑大）", row["file_size"])
        check(row["file_size"] < 1_100_000, "小 720p main < 1.1MB", row["file_size"])
        check(row["playback_key"] == row["storage_key"] and row["playback_size"] == row["file_size"], "≤720p 且 ≤1.5Mbps：播放版复用 main（无额外编码/文件）", (row["playback_key"], row["playback_size"]))
        check(row["playback_width"] == 1280 and row["playback_height"] == 720, "复用播放版尺寸 1280×720")
        check(row["cover_key"] is not None and row["cover_size"] and row["cover_size"] < 200_000, "小 720p 仍有封面", row["cover_size"])
        it = ready["small-720p-29fps-6s.mp4"]["item"]
        check(it.get("playbackSize") == row["file_size"], "小 720p playbackSize = fileSize")
        rs = u.get(BASE + f"/api/media/{mid}/stream", timeout=30)
        check(rs.status_code == 200 and len(rs.content) == row["file_size"], "小 720p stream = main")
        # verify no separate playback file on disk
        pcount = sh("ls -1 '/opt/banmu/uploads/" + row["playback_key"].rsplit("/", 1)[0] + "' | grep -c '" + row["playback_key"].rsplit("/", 1)[1].rsplit(".", 1)[0] + "-playback' || true").strip()
        check(pcount == "0" or pcount == "", "小 720p 未生成额外 -playback 文件", pcount)

        # ---------------- 4K60 4s: main 1080p30 CRF25; playback 720p ≤1.65Mbps; cover
        mid = uploaded["src-4k60-4s.mp4"]["id"]; row = db_row(mid); EVIDENCE["4k60"] = row
        check(row["width"] == 1920 and row["height"] == 1080, "4K60 → main 1920×1080", (row["width"], row["height"]))
        m4 = probe(row["storage_key"]); EVIDENCE["4k60_main_probe"] = m4
        check(m4["v"].get("codec_name") == "h264" and m4["v"].get("codec_name") == "h264", "4K60 main h264")
        fps = m4["v"].get("avg_frame_rate", "0/1"); n, d = (fps.split("/") + ["1"])[:2]
        check(d != "0" and float(n) / float(d) <= 30.01, "4K60 main ≤30fps", fps)
        check(row["playback_width"] == 1280 and row["playback_height"] == 720 and row["playback_key"] != row["storage_key"], "4K60 生成 720p 播放版")
        pb4 = probe(row["playback_key"]); EVIDENCE["4k60_playback_probe"] = pb4
        check(pb4["v"].get("width") == 1280 and pb4["v"].get("height") == 720 and pb4["v"].get("codec_name") == "h264", "4K60 播放版 1280×720 h264", pb4["v"])
        b4 = row["playback_size"] * 8 / (row["duration_ms"] / 1000.0)
        check(b4 <= 1_650_000, "4K60 播放版总码率 ≤1.65Mbps", f"{b4/1e6:.2f}Mbps size={row['playback_size']}")
        EVIDENCE["4k60_playback_bitrate"] = round(b4 / 1e6, 3)
        EVIDENCE["4k60_main_bitrate"] = round(row["file_size"] * 8 / (row["duration_ms"] / 1000.0) / 1e6, 3)
        check(row["cover_key"] is not None, "4K60 生成封面")

        # ---------------- image cover
        mid = uploaded["big-photo.jpg"]["id"]; row = db_row(mid); EVIDENCE["image"] = row
        check(row["file_size"] == 158078, "图片 main 仍 1920 压缩 158078B", row["file_size"])
        check(row["cover_key"] is not None and row["cover_size"] and row["cover_size"] < row["file_size"], "图片生成更小封面（<main）", (row["cover_size"], row["file_size"]))
        check(row["playback_key"] is None and row["playback_size"] is None, "图片无 playback 字段")
        it = ready["big-photo.jpg"]["item"]
        check(it.get("coverUrl") == f"/api/media/{mid}/cover" and it.get("playbackSize") is None, "图片 coverUrl 有、playbackSize null")
        img = PILImage.open(io.BytesIO(g.get(BASE + it["coverUrl"], timeout=20).content))
        check(max(img.size) <= 640 and img.size == (row["cover_width"], row["cover_height"]), "图片封面 ≤640 尺寸正确", img.size)
        rstream = g.get(BASE + f"/api/media/{mid}/stream", timeout=20)
        check(rstream.status_code == 200 and len(rstream.content) == row["file_size"], "图片 stream 仍主文件")

        # ---------------- old videos untouched & no cover: id17/id18
        for oid in (17, 18):
            od = g.get(BASE + f"/api/media/{oid}", timeout=20)
            check(od.status_code == 200, f"旧视频 {oid} 公开详情 200")
            oj = od.json()["data"]
            check(oj.get("playbackSize") is None and oj.get("coverUrl") is None, f"旧视频 {oid} 无 playback/cover（未重处理）", (oj.get("playbackSize"), oj.get("coverUrl")))
            oc = g.get(BASE + f"/api/media/{oid}/cover", timeout=20)
            check(oc.status_code == 404 and oc.json().get("code") == 40404, f"旧视频 {oid} 无封面 → 40404", f"{oc.status_code} {oc.text[:80]}")
            rr = g.get(BASE + f"/api/media/{oid}/stream", headers={"Range": "bytes=0-1023"}, timeout=20)
            check(rr.status_code == 206 and len(rr.content) == 1024, f"旧视频 {oid} stream 仍可 Range 206")
            EVIDENCE[f"old_{oid}_detail"] = {k: oj.get(k) for k in ["fileSize", "originalSize", "width", "height", "durationMs", "processStatus", "playbackSize", "coverUrl"]}

        # ---------------- FAILED video: cover/stream errors & cleanup
        d, _, _ = upload(u, "broken.mp4", "PUBLIC", "第4b-损坏")
        bid = d["id"]; bit, bwait = wait_status(u, bid, "FAILED", timeout=90)
        check(bit.get("processStatus") == "FAILED", "损坏视频 FAILED")
        bc = u.get(BASE + f"/api/media/{bid}/cover", timeout=20)
        check(bc.status_code == 409 and bc.json().get("code") == 40931, "FAILED 视频 owner cover → 40931", f"{bc.status_code} {bc.text[:100]}")
        bgc = g.get(BASE + f"/api/media/{bid}/cover", timeout=20)
        check(bgc.status_code == 404 and bgc.json().get("code") == 40402, "FAILED 视频 guest cover → 40402")
        bac = a.get(BASE + f"/api/admin/media/{bid}/cover", timeout=20)
        check(bac.status_code == 409 and bac.json().get("code") == 40931, "FAILED 视频 admin cover → 40931")
        bkey = db_row(bid)["storage_key"]
        gone = sh(f"[ -e '/opt/banmu/uploads/{bkey}' ] || [ -e '/opt/banmu/uploads/{bkey.rsplit('.',1)[0]}-playback.mp4' ] || [ -e '/opt/banmu/uploads/{bkey.rsplit('.',1)[0]}-cover.jpg' ] && echo EXISTS || echo GONE").strip()
        check(gone == "GONE", "FAILED 素材/音频/封面产物均已清理", gone)

        # system resources no unexpected alerts; uploads stats >0
        sy = a.get(BASE + "/api/admin/system", timeout=20).json()["data"]
        check(sy["storage"]["uploadsFiles"] >= 8, "system uploads 统计计入新产物", sy["storage"])
        check(sy["alerts"] == [], "资源充足 alerts=[]")

        print("SUMMARY", sum(1 for x in RESULTS if x["ok"]), "/", len(RESULTS), flush=True)
    except Exception as exc:
        print("FAILED:", type(exc).__name__, exc, flush=True); traceback.print_exc()
        raise
    finally:
        try:
            if uid:
                sql("DELETE FROM media_share.media WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user_refresh_token WHERE user_id=" + str(uid) + "; DELETE FROM media_share.user WHERE id=" + str(uid) + " AND username='" + UNAME + "';")
                sh("rm -rf '/opt/banmu/uploads/" + str(uid) + "'")
                print("cleanup temp user", uid, flush=True)
            if admin_token:
                try: api(admin_token).post(BASE + "/api/admin/auth/logout", timeout=20)
                except Exception: pass
        except Exception as exc:
            print("cleanup error", repr(exc), flush=True)
        REPORT.write_text(json.dumps({"username": UNAME, "userId": uid, "results": RESULTS, "evidence": EVIDENCE,
                                      "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS)}, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)

#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
AAALife 第 1 期 · 安全整改回归测试
====================================

对应独立安全审查（test-results/security-review.md）：
  H-01  邮箱 utf8mb4_bin 精确匹配 + 重置密码只绑定库中 user.email：
        重音等价邮箱不能命中受害者 / 不能收码 / 不能重置。
  M-01  multipart 延迟解析 + 容器硬上限：
        匿名 24MiB multipart 在 401 之前不得把整包写到临时目录。
  M-02  Access Token token_version：
        退出 / 改密 / 重置后旧 Access 立即 40102；其他会话可用有效 Refresh 恢复；
        当前退出会话旧 Refresh 40103；改密/重置撤销全部 Refresh。

用法（仓库根目录；后端 8080 已启动）：
  python scripts/security_regression_test.py
  python scripts/security_regression_test.py --keep
"""
from __future__ import annotations

import argparse
import http.client
import json
import os
import re
import sys
import threading
import time
import traceback
from pathlib import Path
from urllib.parse import urlparse

import pymysql
import requests

ROOT = Path(__file__).resolve().parent.parent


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
TEMP_DIR = Path(env("MULTIPART_TEMP_DIR", "F:/AAALife-dev/multipart-tmp"))
if not TEMP_DIR.is_absolute():
    TEMP_DIR = (ROOT / "backend" / TEMP_DIR).resolve()
LOG_PATH = ROOT / "backend" / "logs" / "aaalife-backend.log"
API = os.environ.get("API_BASE", "http://127.0.0.1:8080").rstrip("/")
U = urlparse(API)
API_HOST = U.hostname or "127.0.0.1"
API_PORT = U.port or 80

RESULTS = []


class TestFailure(AssertionError):
    pass


def record(ok: bool, name: str, detail: str = ""):
    RESULTS.append({"name": name, "ok": bool(ok), "detail": str(detail)[:800]})
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f"  [{detail}]" if detail and not ok else ""), flush=True)


def check(cond, name: str, detail: str = ""):
    if not cond:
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


def wait_code(email: str, purpose: str, offset: int, timeout=20.0) -> str:
    pattern = re.compile(
        r"\[AAALIFE_EMAIL_CODE\]\s+purpose=" + re.escape(purpose) + r"\s+email=" + re.escape(email) + r"\s+code=(\d{6})"
    )
    deadline = time.time() + timeout
    while time.time() < deadline:
        m = pattern.search(log_chunk(offset))
        if m:
            return m.group(1)
        time.sleep(0.1)
    raise TestFailure(f"日志中未找到验证码：{email} / {purpose}")


def email_code_present(email: str, offset: int) -> bool:
    pat = re.compile(r"\[AAALIFE_EMAIL_CODE\]\s+purpose=RESET_PASSWORD\s+email=" + re.escape(email) + r"\s+code=\d{6}")
    return bool(pat.search(log_chunk(offset)))


class Client:
    def __init__(self):
        self.s = requests.Session()
        self.token = None

    def req(self, method, path, *, auth=True, timeout=30, **kw):
        headers = dict(kw.pop("headers", {}) or {})
        if auth and self.token:
            headers["Authorization"] = "Bearer " + self.token
        return self.s.request(method, API + path, headers=headers, timeout=timeout, **kw)

    def get(self, path, **kw):
        return self.req("GET", path, **kw)

    def post(self, path, **kw):
        return self.req("POST", path, **kw)


def jbody(r):
    try:
        return r.json()
    except Exception:
        return None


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


def register(client: Client, username: str, email: str, password: str, nickname: str = "安全回归") -> dict:
    off = log_size()
    r = client.post("/api/auth/email-code", json={"email": email, "purpose": "REGISTER"})
    check(r.status_code == 200 and jbody(r).get("code") == 0, f"发送注册码 {email}", r.text[:160])
    code = wait_code(email, "REGISTER", off)
    r = client.post(
        "/api/auth/register",
        json={"username": username, "nickname": nickname, "email": email, "password": password, "emailCode": code},
    )
    b = jbody(r) or {}
    check(r.status_code == 200 and b.get("code") == 0, f"注册 {username}", r.text[:200])
    data = b["data"]
    client.token = data["accessToken"]
    return data["user"]


def login(client: Client, username: str, password: str) -> dict:
    r = client.post("/api/auth/login", json={"username": username, "password": password})
    b = jbody(r) or {}
    if r.status_code != 200 or b.get("code") != 0:
        raise TestFailure(f"登录失败 username={username}: HTTP {r.status_code} {r.text[:200]}")
    client.token = b["data"]["accessToken"]
    return b["data"]


def access_status(token: str, path="/api/users/me"):
    """用裸 Authorization 头（不带 Cookie）验证签名 Access 是否仍被接受，返回 (status, code)。"""
    r = requests.get(API + path, headers={"Authorization": "Bearer " + token}, timeout=20)
    try:
        return r.status_code, r.json().get("code")
    except Exception:
        return r.status_code, None


def refresh_raw(refresh_token: str):
    return requests.post(API + "/api/auth/refresh", headers={"Cookie": "refresh_token=" + refresh_token}, timeout=20)


def temp_bytes() -> int:
    total = 0
    try:
        for name in os.listdir(TEMP_DIR):
            try:
                total += os.path.getsize(os.path.join(TEMP_DIR, name))
            except OSError:
                pass
    except OSError:
        pass
    return total


def suite(run):
    section("H-01 · 邮箱排序规则账号接管回归（重音等价邮箱）")
    victim_user = f"sec{run}v"
    victim_email = f"sec_\u00e1c{run}@example.test"   # 带重音 á
    attacker_email = f"sec_ac{run}@example.test"      # 无重音等价地址
    m_user = f"sec{run}m"
    m_email = f"sec{run}m@example.test"
    ctx = {"usernames": [victim_user, m_user], "emails": [victim_email, attacker_email, m_email]}

    c_victim = Client()
    register(c_victim, victim_user, victim_email, "SecVictim#Pass1")
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecVictim#Pass1"}, timeout=20)
    check(r.status_code == 200, "受害者注册后原密码可登录", r.text[:160])

    # 攻击者用无重音等价邮箱请求 RESET：应走未注册/影子码分支，不发真实验证码
    off = log_size()
    r = requests.post(API + "/api/auth/email-code", json={"email": attacker_email, "purpose": "RESET_PASSWORD"}, timeout=20)
    check(
        r.status_code == 200 and (jbody(r) or {}).get("code") == 0,
        "攻击者等价邮箱请求重置码仍返回中性 200（防枚举）",
        r.text[:160],
    )
    time.sleep(1.0)
    leaked = email_code_present(attacker_email, off)
    check(not leaked, "攻击者等价邮箱未收到 RESET 验证码（日志无 [AAALIFE_EMAIL_CODE] 记录）", "发现等价邮箱验证码日志")

    # 受害者仍可用原密码登录
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecVictim#Pass1"}, timeout=20)
    check(r.status_code == 200, "攻击者尝试后受害者原密码仍可登录（未被改密）", r.text[:160])

    # 受害者用精确邮箱请求 RESET：应 200 且日志取码（不被攻击者等价地址的冷却串扰成 429）
    off = log_size()
    r = requests.post(API + "/api/auth/email-code", json={"email": victim_email, "purpose": "RESET_PASSWORD"}, timeout=20)
    check(
        r.status_code == 200 and (jbody(r) or {}).get("code") == 0,
        "受害者精确邮箱可正常请求 RESET 码（未被等价地址冷却串扰）",
        r.text[:200],
    )
    victim_code = wait_code(victim_email, "RESET_PASSWORD", off)

    # 攻击者拿受害者码 + 自己的无重音邮箱尝试重置 → 应 40010，且受害者密码不变
    r = requests.post(
        API + "/api/auth/password/reset",
        json={"email": attacker_email, "emailCode": victim_code, "newPassword": "SecTakeover#Pass9"},
        timeout=20,
    )
    b = jbody(r) or {}
    check(r.status_code == 400 and b.get("code") == 40010, "攻击者用等价邮箱 + 受害者验证码重置 → 40010", f"{r.status_code} {r.text[:160]}")
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecVictim#Pass1"}, timeout=20)
    check(r.status_code == 200, "攻击失败后受害者原密码仍有效")
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecTakeover#Pass9"}, timeout=20)
    check(r.status_code == 401, "攻击者设置的新密码无法登录受害者账号", r.text[:120])

    # 合法找回密码流程仍可用
    r = requests.post(
        API + "/api/auth/password/reset",
        json={"email": victim_email, "emailCode": victim_code, "newPassword": "SecVictim#Pass2"},
        timeout=20,
    )
    check(r.status_code == 200 and (jbody(r) or {}).get("code") == 0, "受害者精确邮箱 + 正确验证码可重置密码", r.text[:200])
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecVictim#Pass2"}, timeout=20)
    check(r.status_code == 200, "受害者新密码可登录")
    r = requests.post(API + "/api/auth/login", json={"username": victim_user, "password": "SecVictim#Pass1"}, timeout=20)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40110, "受害者旧密码已失效 → 40110", r.text[:120])

    # =====================================================================
    section("M-02 · Access Token 版本吊销（退出 / 改密 / 重置）")
    c_a = Client()
    register(c_a, m_user, m_email, "SecToken#Pass1")
    a_old_access = c_a.token
    c_b = Client()
    login(c_b, m_user, "SecToken#Pass1")
    b_old_access = c_b.token
    a_refresh = c_a.s.cookies.get("refresh_token")
    b_refresh = c_b.s.cookies.get("refresh_token")
    check(bool(a_refresh) and bool(b_refresh), "两个独立会话均持有 refresh_token Cookie")
    check(access_status(a_old_access)[0] == 200 and access_status(b_old_access)[0] == 200, "退出前两个会话的 Access 均可访问")

    # —— 退出会话 A ——
    r = c_a.post("/api/auth/logout", auth=False)
    check(r.status_code == 200, "会话 A 退出登录 → 200")
    st, code = access_status(a_old_access)
    check(st == 401 and code == 40102, "退出后会话 A 旧 Access 立即 40102", f"{st}/{code}")
    st, code = access_status(b_old_access)
    check(st == 401 and code == 40102, "退出后会话 B 旧 Access 也立即 40102（token_version 递增）", f"{st}/{code}")
    r = refresh_raw(a_refresh)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40103, "退出后会话 A 旧 Refresh → 40103", f"{r.status_code} {r.text[:120]}")
    c_b.token = None
    r = c_b.post("/api/auth/refresh", auth=False)
    body = jbody(r) or {}
    check(r.status_code == 200 and body.get("code") == 0, "其他会话 B 使用仍有效 Refresh 可恢复", r.text[:160])
    c_b.token = body["data"]["accessToken"]
    b_new_access = c_b.token
    check(access_status(b_new_access)[0] == 200, "会话 B 刷新后的新版本 Access 可访问")
    b_refresh = c_b.s.cookies.get("refresh_token")

    # —— 修改密码（用会话 B 重新登录的 token）——
    r = c_b.post("/api/auth/password/change", json={"oldPassword": "SecToken#Pass1", "newPassword": "SecToken#Pass2"})
    check(r.status_code == 200 and (jbody(r) or {}).get("code") == 0, "修改密码成功 → 200", r.text[:200])
    st, code = access_status(b_new_access)
    check(st == 401 and code == 40102, "改密后旧 Access 立即 40102", f"{st}/{code}")
    r = refresh_raw(b_refresh)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40103, "改密后旧 Refresh → 40103", f"{r.status_code} {r.text[:120]}")
    r = requests.post(API + "/api/auth/login", json={"username": m_user, "password": "SecToken#Pass1"}, timeout=20)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40110, "改密后旧密码登录 → 40110")
    c_c = Client()
    login(c_c, m_user, "SecToken#Pass2")
    c_old_access = c_c.token
    c_refresh = c_c.s.cookies.get("refresh_token")
    check(access_status(c_old_access)[0] == 200, "改密后新密码可登录且 Access 可用")

    # —— 重置密码（用会话 C 的 email）——
    off = log_size()
    r = requests.post(API + "/api/auth/email-code", json={"email": m_email, "purpose": "RESET_PASSWORD"}, timeout=20)
    check(r.status_code == 200 and (jbody(r) or {}).get("code") == 0, "请求重置密码验证码 → 200", r.text[:160])
    reset_code = wait_code(m_email, "RESET_PASSWORD", off)
    r = requests.post(
        API + "/api/auth/password/reset",
        json={"email": m_email, "emailCode": reset_code, "newPassword": "SecToken#Pass3"},
        timeout=20,
    )
    check(r.status_code == 200 and (jbody(r) or {}).get("code") == 0, "重置密码成功 → 200", r.text[:200])
    st, code = access_status(c_old_access)
    check(st == 401 and code == 40102, "重置密码后旧 Access 立即 40102", f"{st}/{code}")
    r = refresh_raw(c_refresh)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40103, "重置密码后旧 Refresh → 40103", f"{r.status_code} {r.text[:120]}")
    r = requests.post(API + "/api/auth/login", json={"username": m_user, "password": "SecToken#Pass2"}, timeout=20)
    check(r.status_code == 401 and (jbody(r) or {}).get("code") == 40110, "重置后旧密码登录 → 40110")
    r = requests.post(API + "/api/auth/login", json={"username": m_user, "password": "SecToken#Pass3"}, timeout=20)
    check(r.status_code == 200, "重置后新密码可登录")

    # =====================================================================
    section("M-01 · 匿名 multipart 在鉴权前不得整包落盘")
    # 等临时目录归零（可能刚结束上一个测试）
    for _ in range(30):
        if temp_bytes() == 0:
            break
        time.sleep(0.2)
    baseline = temp_bytes()
    check(baseline == 0, "测试前 multipart 临时目录为空", f"{baseline} bytes")

    stop = {"v": False}
    peaks = {"bytes": 0, "files": 0}
    total_mb = 24
    boundary = "----aaalifehardening" + run
    head = (
        "--" + boundary + "\r\n"
        'Content-Disposition: form-data; name="file"; filename="big.png"\r\n'
        "Content-Type: image/png\r\n\r\n"
    ).encode("ascii")
    tail = ("\r\n--" + boundary + "--\r\n").encode("ascii")
    chunk = b"\x89PNG\r\n\x1a\n" + b"\x00" * (1024 * 1024 - 8)
    total_len = len(head) + total_mb * 1024 * 1024 + len(tail)

    def poll():
        while not stop["v"]:
            b = temp_bytes()
            n = 0
            try:
                n = len(os.listdir(TEMP_DIR))
            except OSError:
                pass
            if b > peaks["bytes"]:
                peaks["bytes"] = b
                peaks["files"] = n
            time.sleep(0.03)

    th = threading.Thread(target=poll, daemon=True)
    th.start()
    status = None
    code = None
    err = ""
    conn = http.client.HTTPConnection(API_HOST, API_PORT, timeout=60)
    try:
        conn.putrequest("POST", "/api/users/me/avatar")
        conn.putheader("Content-Type", "multipart/form-data; boundary=" + boundary)
        conn.putheader("Content-Length", str(total_len))
        conn.putheader("Accept", "application/json")
        conn.endheaders()
        conn.send(head)
        for i in range(total_mb):
            conn.send(chunk)
            time.sleep(0.03)
        conn.send(tail)
    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError) as ex:
        err = type(ex).__name__
    try:
        resp = conn.getresponse()
        raw = resp.read()
        status = resp.status
        try:
            code = (json.loads(raw.decode("utf-8", "replace")) or {}).get("code")
        except Exception:
            code = None
    except Exception as ex:
        err += "; getresponse:" + type(ex).__name__
    finally:
        try:
            conn.close()
        except Exception:
            pass
        stop["v"] = True
        th.join(timeout=2)
        time.sleep(0.8)
    after = temp_bytes()
    detail = f"HTTP={status} code={code} err={err} peak_temp={peaks['bytes']}B files={peaks['files']} after={after}B"
    check(
        peaks["bytes"] < 1024 * 1024,
        "匿名 24MiB multipart 在 401 前临时目录峰值 < 1MiB（不再整包落盘）",
        detail,
    )
    check(
        (status == 401 and code == 40100) or (err != "" and status is None),
        "匿名 multipart 被 401 拒绝（或连接在 401 时被提前关闭）",
        detail,
    )
    check(after < 1024 * 1024, "请求结束后临时目录已清空", f"after={after}B")
    # 服务仍健康
    r = requests.get(API + "/api/meta/upload-rules", timeout=20)
    check(r.status_code == 200, "测试后后端仍健康（/api/meta/upload-rules 200）")

    # 清理
    return ctx


def cleanup(ctx, keep: bool):
    if keep:
        print("\n[keep] 保留测试账号：", ctx["usernames"])
        return
    usernames = ctx["usernames"]
    emails = ctx["emails"]
    conn = db_conn()
    try:
        with conn.cursor() as cur:
            marks = ",".join(["%s"] * len(usernames))
            cur.execute(f"SELECT id FROM `user` WHERE username IN ({marks})", tuple(usernames))
            ids = tuple(r["id"] for r in cur.fetchall())
            if ids:
                imarks = ",".join(["%s"] * len(ids))
                cur.execute(f"SELECT storage_key FROM media WHERE user_id IN ({imarks})", ids)
                keys = [r["storage_key"] for r in cur.fetchall()]
                cur.execute(f"SELECT avatar_path FROM `user` WHERE id IN ({imarks})", ids)
                keys += [r["avatar_path"] for r in cur.fetchall() if r["avatar_path"]]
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
                cur.execute(f"DELETE FROM `user` WHERE id IN ({imarks})", ids)
            if emails:
                emarks = ",".join(["%s"] * len(emails))
                cur.execute(f"DELETE FROM email_verification_code WHERE email IN ({emarks})", tuple(emails))
            print(f"\n[cleanup] 已清理 {len(ids)} 个安全回归测试用户及关联数据/文件。")
    finally:
        conn.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--report", default=str(ROOT / "test-results" / "security-regression-report.json"))
    args = parser.parse_args()

    try:
        requests.get(API + "/api/meta/upload-rules", timeout=5)
    except Exception as exc:
        print(f"[FATAL] 后端不可达：{API} ({exc})")
        return 2

    run = str(int(time.time()))[-6:]
    print(f"安全整改回归开始：API={API} run={run} TEMP_DIR={TEMP_DIR}")
    failed = False
    err_text = ""
    ctx = {"usernames": [], "emails": []}
    try:
        # 预先登记（suite 内使用 run 约定）
        ctx["usernames"] = [f"sec{run}v", f"sec{run}m"]
        ctx["emails"] = [f"sec_\u00e1c{run}@example.test", f"sec_ac{run}@example.test", f"sec{run}m@example.test"]
        suite(run)
    except TestFailure as exc:
        failed = True
        err_text = str(exc)
        print(f"\n[ABORT] 安全回归失败：{exc}")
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
        "api": API,
        "run": run,
        "failed": failed,
        "error": err_text,
        "passed": sum(1 for r in RESULTS if r["ok"]),
        "total": len(RESULTS),
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "results": RESULTS,
    }
    Path(args.report).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n" + "=" * 78)
    print(f"结果：{summary['passed']}/{summary['total']} 通过，失败={'是' if failed else '否'}；报告：{args.report}")
    print("=" * 78)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

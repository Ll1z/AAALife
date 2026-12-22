#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
半亩（Banmu）原生部署运维 / 备份 / 整站迁移工具
=================================================
适用于 native 部署：Nginx + MySQL 8 + JDK 17 + systemd（本机 /opt/banmu）。
本脚本不依赖 Docker；只用 Python3 标准库 + mysql/mysqldump/tar/gzip/git/systemctl。

常用命令（root）：
  python3 /opt/banmu/ops/banmu_ops.py status
  python3 /opt/banmu/ops/banmu_ops.py backup [--with-config] [--keep-count 14] [--keep-days 30]
  python3 /opt/banmu/ops/banmu_ops.py export-migration [--allow-dirty]
  python3 /opt/banmu/ops/banmu_ops.py verify ARCHIVE
  python3 /opt/banmu/ops/banmu_ops.py restore ARCHIVE [--force] [--with-config] [--skip-config] [--skip-source] [--no-start]

备份 = backup.sql.gz + uploads.tar.gz + manifest.json + RESTORE.txt [+ config/]
迁移包 = 备份 + source.tar.gz + app.jar + frontend-dist.tar.gz + config/ + ops/banmu_ops.py
迁移包包含用户私密素材与（config/ 中）明文 .env；务必 600 权限、可信渠道保存。
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
import shutil
import socket
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

APP_DIR = Path(os.environ.get("BANMU_APP_DIR", "/opt/banmu"))
SERVICE = os.environ.get("BANMU_SERVICE", "banmu")
DB_NAME = os.environ.get("BANMU_DB_NAME", "media_share")
DB_USER = os.environ.get("BANMU_DB_USER", "media_app")
BACKUP_DIR = APP_DIR / "backups"
TABLES = ["user", "media", "friend_apply", "friend_relation", "user_refresh_token", "email_verification_code"]
NGINX_SITE = Path("/etc/nginx/sites-available/banmu")
NGINX_HEADERS = Path("/etc/nginx/snippets/banmu-security-headers.conf")
SYSTEMD_UNIT = Path("/etc/systemd/system/banmu.service")
FP_SCRIPT = Path(__file__).resolve()
SECRET_FILE_NAMES = {".env", "env.production"}


# ----------------------------------------------------------------------------- helpers
def utcnow() -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def utcstamp() -> str:
    return time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, *, input_bytes=None, capture=True, check=True, cwd=None):
    kwargs = {"input": input_bytes, "cwd": cwd}
    if capture:
        kwargs["stdout"] = subprocess.PIPE
        kwargs["stderr"] = subprocess.PIPE
    p = subprocess.run(cmd, **kwargs)
    if check and p.returncode != 0:
        err = (p.stderr or b"").decode("utf-8", "replace")[-1500:] if capture else ""
        raise RuntimeError(f"命令失败 ({p.returncode}): {' '.join(map(str, cmd[:4]))}… {err}")
    return p


def require_root():
    if os.geteuid() != 0:
        raise SystemExit("请用 root / sudo 运行本脚本（MySQL socket、systemd、/opt 权限）")


def need_cmd(*names):
    missing = [n for n in names if not shutil.which(n)]
    if missing:
        raise SystemExit("缺少命令: " + ", ".join(missing))


def file_info(path: Path, arcname: str) -> dict:
    return {"path": arcname, "bytes": path.stat().st_size, "sha256": sha256_file(path)}


def read_env(path: Path) -> dict:
    env = {}
    if not path.is_file():
        return env
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        s = line.strip()
        if not s or s.startswith("#") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        v = v.strip()
        if len(v) >= 2 and v[0] == v[-1] and v[0] in ("'", '"'):
            v = v[1:-1]
        env[k.strip()] = v
    return env


def db_counts() -> dict:
    counts = {}
    for t in TABLES:
        p = run(["mysql", "-NBe", f"SELECT COUNT(*) FROM `{DB_NAME}`.`{t}`"])
        counts[t] = int(p.stdout.decode().strip() or "0")
    return counts


def uploads_stats() -> tuple[int, int]:
    root = APP_DIR / "uploads"
    if not root.exists():
        return 0, 0
    n = b = 0
    for dp, _, fs in os.walk(root):
        for f in fs:
            p = Path(dp) / f
            if p.is_file() and not p.is_symlink():
                n += 1
                b += p.stat().st_size
    return n, b


def git_info() -> dict:
    src = APP_DIR / "source"
    out = {"gitCommit": None, "gitDirty": None}
    if not (src / ".git").exists():
        return out
    try:
        out["gitCommit"] = run(["git", "-C", str(src), "rev-parse", "HEAD"]).stdout.decode().strip()
        st = run(["git", "-C", str(src), "status", "--porcelain"]).stdout.decode().strip()
        out["gitDirty"] = bool(st)
    except Exception:
        pass
    return out


def make_tar_gz(tar_path: Path, items: list[tuple[Path, str]]):
    """items: (source path, arcname). Creates tar.gz at tar_path."""
    with tarfile.open(tar_path, "w:gz", format=tarfile.PAX_FORMAT) as tf:
        for src, arc in items:
            tf.add(str(src), arcname=arc, recursive=True)


def validate_tar(path: Path, allowed_prefixes=None) -> list[dict]:
    """Security validation before extraction. Rejects abs paths, .., links, devices."""
    members = []
    with tarfile.open(path, "r:*") as tf:
        for m in tf.getmembers():
            name = m.name.replace("\\", "/")
            parts = [p for p in name.split("/") if p not in ("", ".")]
            if name.startswith("/") or any(p == ".." for p in parts):
                raise RuntimeError(f"不安全 tar 路径: {m.name}")
            if not (m.isfile() or m.isdir()):
                raise RuntimeError(f"不安全 tar 成员类型: {m.name}")
            if allowed_prefixes and parts and parts[0] not in allowed_prefixes:
                raise RuntimeError(f"未允许的顶层路径: {m.name}")
            members.append({"name": name, "size": m.size, "isfile": m.isfile(), "isdir": m.isdir()})
    return members


def safe_extract(path: Path, dest: Path, allowed_prefixes=None):
    validate_tar(path, allowed_prefixes)
    with tarfile.open(path, "r:*") as tf:
        # 再逐成员验证，避免 TOCTOU 与绝对/越界路径；仅允许普通文件/目录
        for m in tf.getmembers():
            target = (dest / m.name).resolve()
            if not (str(target) == str(dest.resolve()) or str(target).startswith(str(dest.resolve()) + os.sep)):
                raise RuntimeError(f"tar 路径越界: {m.name}")
        tf.extractall(dest, filter="data") if sys.version_info >= (3, 12) else tf.extractall(dest)


def print_json(obj):
    print(json.dumps(obj, ensure_ascii=False, indent=2))


# ----------------------------------------------------------------------------- payload
def build_payload(stage: Path, *, with_config: bool, migration: bool, allow_dirty: bool = False) -> dict:
    """Fills stage dir. Returns manifest dict (not yet written)."""
    require_root()
    need_cmd("mysqldump", "mysql", "tar", "gzip")
    ts = utcnow()
    os.chmod(stage, 0o700)

    # 1) DB dump (consistent snapshot)
    dump = stage / "backup.sql.gz"
    dump_cmd = ["mysqldump", "--single-transaction", "--routines", "--triggers", "--hex-blob",
                "--no-tablespaces", "--set-gtid-purged=OFF", "--default-character-set=utf8mb4", DB_NAME]
    with gzip.open(dump, "wb", compresslevel=9) as gz:
        p = subprocess.Popen(dump_cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        shutil.copyfileobj(p.stdout, gz)
        err = p.stderr.read()
        rc = p.wait()
        if rc != 0:
            raise RuntimeError("mysqldump 失败: " + err.decode("utf-8", "replace")[-800:])
    counts = db_counts()

    # 2) uploads
    uploads = APP_DIR / "uploads"
    uploads.mkdir(parents=True, exist_ok=True)
    make_tar_gz(stage / "uploads.tar.gz", [(uploads, "uploads")])
    nfiles, nbytes = uploads_stats()

    # 3) optional config / migration artifacts
    if with_config or migration:
        cfg = stage / "config"
        cfg.mkdir(mode=0o700, exist_ok=True)
        env_file = APP_DIR / ".env"
        if env_file.is_file():
            shutil.copy2(env_file, cfg / "env.production")
            os.chmod(cfg / "env.production", 0o600)
        if NGINX_SITE.is_file():
            shutil.copy2(NGINX_SITE, cfg / "nginx-banmu.conf")
        if NGINX_HEADERS.is_file():
            shutil.copy2(NGINX_HEADERS, cfg / "nginx-security-headers.conf")
        if SYSTEMD_UNIT.is_file():
            shutil.copy2(SYSTEMD_UNIT, cfg / "banmu.service")

    if migration:
        src = APP_DIR / "source"
        gi = git_info()
        if not (src / ".git").exists():
            raise SystemExit("迁移导出需要 APP_DIR/source 为 git 仓库（用于 source.tar.gz）")
        if gi.get("gitDirty") and not allow_dirty:
            raise SystemExit("源码仓库有未提交改动；请先提交，或加 --allow-dirty（不推荐）")
        archive = stage / "source.tar.gz"
        p = run(["git", "-C", str(src), "archive", "--format=tar.gz", "-o", str(archive), "HEAD"])
        jar = APP_DIR / "backend" / "app.jar"
        if not jar.is_file():
            raise SystemExit("缺少 /opt/banmu/backend/app.jar，无法导出迁移包")
        shutil.copy2(jar, stage / "app.jar")
        web = APP_DIR / "web"
        if not web.is_dir():
            raise SystemExit("缺少 /opt/banmu/web，无法导出迁移包")
        make_tar_gz(stage / "frontend-dist.tar.gz", [(web, "web")])
        opdir = stage / "ops"
        opdir.mkdir(exist_ok=True)
        shutil.copy2(FP_SCRIPT, opdir / "banmu_ops.py")
        os.chmod(opdir / "banmu_ops.py", 0o755)

    # 4) RESTORE.txt
    kind = "migration" if migration else "backup"
    restore_lines = [
        "半亩（Banmu）原生部署恢复包",
        "==============================",
        f"生成时间(UTC): {ts}",
        f"包类型: {kind}（{'整站迁移包' if migration else '日常备份'}）",
        f"数据库: {DB_NAME}",
        f"用户数/素材数: {counts.get('user', 0)} / {counts.get('media', 0)}",
        f"uploads: {nfiles} 个文件 / {nbytes} 字节",
        "",
        "【恢复 / 迁移步骤（Ubuntu 24.04 + Nginx + MySQL 8 + JDK17 + systemd）】",
        "1. 新机安装基础环境：",
        "   apt-get update && apt-get install -y openjdk-17-jre-headless nginx mysql-server",
        "   （2GB 内存建议：fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile）",
        "2. 取得本包并校验：",
        "   sha256sum -c <archive>.sha256",
        "   sudo python3 ops/banmu_ops.py verify <archive>       # 或先把本脚本放到任意位置运行",
        "3. 在新机以 root 执行（默认 /opt/banmu；如包内有 config/，会还原 .env 与 Nginx/systemd 配置）：",
        "   sudo python3 ops/banmu_ops.py restore <archive>",
        "   已有非空数据库时默认拒绝；确认覆盖加 --force（会先自动 pre-restore 备份）。",
        "   restore 会：安全校验/解包 → 建库并导入 SQL → 还原 uploads →",
        "   按包内容还原 config / app.jar / web / source / ops → nginx -t → 启动 banmu → 健康检查。",
        "   常用选项：--skip-config（保留本机 .env/配置）、--skip-source、--no-start、--force。",
        "4. 若使用自己的配置：确保 /opt/banmu/.env 的 DB_PASSWORD 与 MySQL 中 media_app 用户一致；",
        "   MySQL 8 建库/建用户参考：",
        "     CREATE DATABASE IF NOT EXISTS media_share CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;",
        "     CREATE USER 'media_app'@'localhost' IDENTIFIED BY '<与 .env 相同>';",
        "     GRANT ALL PRIVILEGES ON media_share.* TO 'media_app'@'localhost';",
        "   restore 会优先使用包内 config/env.production 的 DB 凭据（或本机 .env）创建/更新 media_app 并授权。",
        "5. 启动后验证：systemctl status banmu nginx mysql；curl http://127.0.0.1/api/meta/upload-rules；",
        "   浏览器访问首页与 /admin/login；公网需放行 80/443；绑定域名后启用 HTTPS 并把 COOKIE_SECURE 改 true。",
        "6. 安全提示：本包（backup/migration）含用户私密素材与（config/ 中）明文密钥。",
        "   仅 root 可读（600），通过可信渠道传输；不要放公开仓库/网盘/聊天；恢复后及时改 root/DB/管理员口令。",
        "",
        "【日常备份（原生）】",
        "  sudo python3 /opt/banmu/ops/banmu_ops.py backup --with-config",
        "  → /opt/banmu/backups/banmu-backup-<UTC>.tar.gz + .sha256；立刻 scp 到服务器之外！",
        "【迁移导出（原生）】",
        "  sudo python3 /opt/banmu/ops/banmu_ops.py export-migration",
        "  → /opt/banmu/backups/banmu-migration-<UTC>.tar.gz（含 source + app.jar + web + DB + uploads + config）",
        "",
        "说明：原生部署工具不依赖 Docker；deploy/docker-compose 方案仍保留在仓库 deploy/。",
    ]
    (stage / "RESTORE.txt").write_text("\n".join(restore_lines) + "\n", encoding="utf-8")

    # 5) files manifest (all files in stage except manifest.json)
    files = []
    for dp, _, fs in os.walk(stage):
        for f in sorted(fs):
            p = Path(dp) / f
            rel = p.relative_to(stage).as_posix()
            if rel == "manifest.json":
                continue
            files.append(file_info(p, rel))
    files.sort(key=lambda x: x["path"])
    manifest = {
        "kind": "banmu-native-migration" if migration else "banmu-native-backup",
        "version": 1,
        "createdAt": ts,
        "hostname": socket.gethostname(),
        "runtime": "native: nginx + mysql8 + jdk17 + systemd",
        "app": "半亩 · 拾光集 (Banmu)",
        "appDir": str(APP_DIR),
        "database": DB_NAME,
        "dbUser": DB_USER,
        "counts": counts,
        "uploads": {"files": nfiles, "bytes": nbytes},
        **git_info(),
        "withConfig": bool(with_config or migration),
        "files": files,
    }
    (stage / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def pack_stage(stage: Path, out: Path) -> str:
    """Tar stage (including manifest) to out; write .sha256; 600 permissions."""
    os.chmod(stage, 0o700)
    with tarfile.open(out, "w:gz", format=tarfile.PAX_FORMAT) as tf:
        for p in sorted(stage.iterdir()):
            tf.add(str(p), arcname=p.name, recursive=True)
    os.chmod(out, 0o600)
    digest = sha256_file(out)
    side = Path(str(out) + ".sha256")
    side.write_text(f"{digest}  {out.name}\n", encoding="utf-8")
    os.chmod(side, 0o600)
    return digest


def prune_backups(keep_count: int, keep_days: int):
    files = sorted(BACKUP_DIR.glob("banmu-backup-*.tar.gz"), key=lambda p: p.stat().st_mtime, reverse=True)
    now = time.time()
    removed = []
    for i, f in enumerate(files):
        if i < keep_count and (now - f.stat().st_mtime) <= keep_days * 86400:
            continue
        cond_count = i >= keep_count
        cond_days = (now - f.stat().st_mtime) > keep_days * 86400
        if cond_count or cond_days:
            for p in (f, Path(str(f) + ".sha256")):
                if p.exists():
                    p.unlink()
            removed.append(f.name)
    return removed


# ----------------------------------------------------------------------------- commands
def cmd_status(args):
    out = {
        "appDir": str(APP_DIR), "utc": utcnow(), "hostname": socket.gethostname(),
        "git": git_info(), "counts": {}, "uploads": {}, "disk": {}, "services": {},
    }
    try:
        out["counts"] = db_counts()
    except Exception as e:
        out["countsError"] = str(e)
    n, b = uploads_stats()
    out["uploads"] = {"files": n, "bytes": b}
    try:
        st = os.statvfs(APP_DIR)
        out["disk"] = {"totalBytes": st.f_blocks * st.f_frsize, "freeBytes": st.f_bavail * st.f_frsize}
    except Exception:
        pass
    for svc in ("banmu", "nginx", "mysql"):
        p = subprocess.run(["systemctl", "is-active", svc], capture_output=True, text=True)
        out["services"][svc] = p.stdout.strip() or "unknown"
    backups = sorted(p.name for p in BACKUP_DIR.glob("banmu-*.tar.gz"))
    out["backups"] = backups[-8:]
    print_json(out)


def cmd_backup(args):
    require_root()
    need_cmd("mysqldump", "mysql", "tar")
    BACKUP_DIR.mkdir(parents=True, exist_ok=True)
    os.chmod(BACKUP_DIR, 0o700)
    stage = Path(tempfile.mkdtemp(prefix=".tmp-backup-", dir=str(BACKUP_DIR)))
    try:
        m = build_payload(stage, with_config=args.with_config, migration=False)
        out = BACKUP_DIR / f"banmu-backup-{utcstamp()}.tar.gz"
        digest = pack_stage(stage, out)
        removed = prune_backups(args.keep_count, args.keep_days)
        print(f"备份完成: {out}")
        print(f"sha256: {digest}")
        print(f"文件: {out}.sha256（请立刻复制到服务器之外！）")
        print(f"用户 {m['counts'].get('user',0)} / 素材 {m['counts'].get('media',0)} / uploads {m['uploads']['files']} 文件 {m['uploads']['bytes']} 字节")
        if removed:
            print("已按保留策略清理: " + ", ".join(removed))
    finally:
        shutil.rmtree(stage, ignore_errors=True)


def cmd_export(args):
    require_root()
    BACKUP_DIR.mkdir(parents=True, exist_ok=True)
    os.chmod(BACKUP_DIR, 0o700)
    stage = Path(tempfile.mkdtemp(prefix=".tmp-migration-", dir=str(BACKUP_DIR)))
    try:
        m = build_payload(stage, with_config=True, migration=True, allow_dirty=args.allow_dirty)
        out = BACKUP_DIR / f"banmu-migration-{utcstamp()}.tar.gz"
        digest = pack_stage(stage, out)
        print(f"迁移包完成: {out}")
        print(f"sha256: {digest}")
        print(f"文件: {out}.sha256")
        print(f"包含: DB 快照 + uploads + source.tar.gz + app.jar + web 构建 + config/ + ops/banmu_ops.py + manifest/RESTORE")
        print(f"用户 {m['counts'].get('user',0)} / 素材 {m['counts'].get('media',0)} / uploads {m['uploads']['files']} 文件 {m['uploads']['bytes']} 字节；git={m.get('gitCommit','')[:12]}")
        print("请立刻复制到旧服务器之外；迁移包含明文密钥/私密素材，权限 600，勿放公开位置。")
    finally:
        shutil.rmtree(stage, ignore_errors=True)


def load_manifest(path: Path) -> dict:
    with tarfile.open(path, "r:*") as tf:
        try:
            f = tf.extractfile("manifest.json")
            if f is None:
                raise KeyError
            return json.loads(f.read().decode("utf-8"))
        except KeyError:
            raise RuntimeError("归档缺少 manifest.json")


def verify_archive(archive: Path, quiet=False) -> dict:
    if not archive.is_file():
        raise SystemExit(f"找不到归档: {archive}")
    side = Path(str(archive) + ".sha256")
    if side.is_file():
        expected = side.read_text(encoding="utf-8").strip().split()[0]
        actual = sha256_file(archive)
        if expected != actual:
            raise RuntimeError("外层 sha256 校验失败（归档损坏或被篡改）")
    members = validate_tar(archive)
    allowed = {"manifest.json", "RESTORE.txt", "backup.sql.gz", "uploads.tar.gz", "config", "source.tar.gz",
               "app.jar", "frontend-dist.tar.gz", "ops"}
    tops = {m["name"].split("/")[0] for m in members}
    badtop = tops - allowed
    if badtop:
        raise RuntimeError("归档含未预期顶层项: " + ", ".join(sorted(badtop)))
    m = load_manifest(archive)
    with tempfile.TemporaryDirectory(prefix="banmu-verify-") as td:
        safe_extract(archive, Path(td))
        for ent in m.get("files", []):
            p = Path(td) / ent["path"]
            if not p.is_file():
                raise RuntimeError("manifest 列出的文件缺失: " + ent["path"])
            if p.stat().st_size != ent["bytes"] or sha256_file(p) != ent["sha256"]:
                raise RuntimeError("文件校验失败: " + ent["path"])
        for req in ("backup.sql.gz", "uploads.tar.gz", "manifest.json"):
            if not (Path(td) / req).is_file():
                raise RuntimeError("归档缺少必需文件: " + req)
        if m.get("kind") == "banmu-native-migration":
            for req in ("source.tar.gz", "app.jar", "frontend-dist.tar.gz"):
                if not (Path(td) / req).is_file():
                    raise RuntimeError("迁移包缺少: " + req)
    if not quiet:
        print(f"校验通过: {archive.name}")
        print(f"类型: {m.get('kind')} | 生成: {m.get('createdAt')} | 主机: {m.get('hostname')} | git: {(m.get('gitCommit') or '')[:12]}")
        print(f"counts: {m.get('counts')} | uploads: {m.get('uploads')}")
        print(f"files: {len(m.get('files', []))} 个；sha256 校验通过" + ("；manifest 逐文件校验通过" if side.is_file() else "（无 sidecar，已校验 manifest）"))
    return m


def cmd_verify(args):
    verify_archive(Path(args.archive))


def ensure_db_user(env_path: Path):
    env = read_env(env_path)
    password = env.get("DB_PASSWORD", "")
    user = env.get("DB_USERNAME", DB_USER) or DB_USER
    if not password:
        print("[warn] 未找到 DB_PASSWORD，跳过创建 MySQL 业务账号；请手动创建并授权")
        return
    sql = (
        f"CREATE USER IF NOT EXISTS '{user}'@'localhost' IDENTIFIED BY '{password}';\n"
        f"CREATE USER IF NOT EXISTS '{user}'@'127.0.0.1' IDENTIFIED BY '{password}';\n"
        f"ALTER USER '{user}'@'localhost' IDENTIFIED BY '{password}';\n"
        f"ALTER USER '{user}'@'127.0.0.1' IDENTIFIED BY '{password}';\n"
        f"GRANT ALL PRIVILEGES ON `{DB_NAME}`.* TO '{user}'@'localhost';\n"
        f"GRANT ALL PRIVILEGES ON `{DB_NAME}`.* TO '{user}'@'127.0.0.1';\nFLUSH PRIVILEGES;\n"
    )
    run(["mysql"], input_bytes=sql.encode("utf-8"))


def cmd_restore(args):
    require_root()
    need_cmd("mysql", "tar", "gzip", "systemctl")
    archive = Path(args.archive).resolve()
    m = verify_archive(archive, quiet=True)
    migration = m.get("kind") == "banmu-native-migration"
    stage = Path(tempfile.mkdtemp(prefix="banmu-restore-", dir="/tmp"))
    try:
        safe_extract(archive, stage)
        existing_users = 0
        try:
            existing_users = int(run(["mysql", "-NBe", f"SELECT COUNT(*) FROM `{DB_NAME}`.`user`"], check=False).stdout.decode().strip() or "0")
        except Exception:
            existing_users = 0
        if existing_users > 0 and not args.force:
            raise SystemExit(f"目标数据库已有 {existing_users} 个用户；默认拒绝覆盖。确认覆盖请加 --force（会先自动备份）。")
        if existing_users > 0 and args.force:
            print(f"目标非空（{existing_users} 用户）→ 先做 pre-restore 备份…")
            pre = Path(tempfile.mkdtemp(prefix=".tmp-pre-", dir=str(BACKUP_DIR))) if BACKUP_DIR.exists() else None
            if pre is None:
                BACKUP_DIR.mkdir(parents=True, exist_ok=True); os.chmod(BACKUP_DIR, 0o700)
                pre = Path(tempfile.mkdtemp(prefix=".tmp-pre-", dir=str(BACKUP_DIR)))
            try:
                build_payload(pre, with_config=True, migration=False)
                out = BACKUP_DIR / f"banmu-pre-restore-{utcstamp()}.tar.gz"
                pack_stage(pre, out)
                print("pre-restore 备份: " + str(out))
            finally:
                shutil.rmtree(pre, ignore_errors=True)

        # 1) stop app（--no-start 用于演练/只恢复文件，不碰当前运行中的服务）
        if not args.no_start:
            subprocess.run(["systemctl", "stop", SERVICE], check=False)

        # 2) config (before DB user creation)
        cfg_dir = stage / "config"
        if cfg_dir.is_dir() and not args.skip_config:
            if (cfg_dir / "env.production").is_file():
                shutil.copy2(cfg_dir / "env.production", APP_DIR / ".env")
                os.chmod(APP_DIR / ".env", 0o640)
                try:
                    shutil.chown(APP_DIR / ".env", "root", "banmu")
                except Exception:
                    pass
            if (cfg_dir / "nginx-banmu.conf").is_file():
                NGINX_SITE.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(cfg_dir / "nginx-banmu.conf", NGINX_SITE)
            if (cfg_dir / "nginx-security-headers.conf").is_file():
                NGINX_HEADERS.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(cfg_dir / "nginx-security-headers.conf", NGINX_HEADERS)
            if (cfg_dir / "banmu.service").is_file():
                shutil.copy2(cfg_dir / "banmu.service", SYSTEMD_UNIT)
        # DB user from restored/current env
        ensure_db_user(APP_DIR / ".env")

        # 3) DB import
        run(["mysql", "-e", f"CREATE DATABASE IF NOT EXISTS `{DB_NAME}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"])
        with gzip.open(stage / "backup.sql.gz", "rb") as gz:
            sql = gz.read()
        p = subprocess.run(["mysql", DB_NAME], input=sql, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if p.returncode != 0:
            raise RuntimeError("SQL 导入失败: " + p.stderr.decode("utf-8", "replace")[-800:])

        # 4) uploads: replace with restored content
        up_dir = APP_DIR / "uploads"
        if up_dir.exists():
            shutil.rmtree(up_dir)
        up_dir.mkdir(parents=True)
        safe_extract(stage / "uploads.tar.gz", APP_DIR)
        subprocess.run(["chown", "-R", "banmu:banmu", str(up_dir)], check=False)

        # 5) migration-only artifacts
        if migration:
            if not args.skip_source:
                jar_dst = APP_DIR / "backend" / "app.jar"
                jar_dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(stage / "app.jar", jar_dst)
                web_dir = APP_DIR / "web"
                if web_dir.exists():
                    shutil.rmtree(web_dir)
                safe_extract(stage / "frontend-dist.tar.gz", APP_DIR)
                src_dir = APP_DIR / "source"
                if src_dir.exists():
                    shutil.rmtree(src_dir)
                src_dir.mkdir(parents=True)
                safe_extract(stage / "source.tar.gz", src_dir)
            if (stage / "ops" / "banmu_ops.py").is_file():
                (APP_DIR / "ops").mkdir(parents=True, exist_ok=True)
                shutil.copy2(stage / "ops" / "banmu_ops.py", APP_DIR / "ops" / "banmu_ops.py")
                os.chmod(APP_DIR / "ops" / "banmu_ops.py", 0o755)
                if Path("/usr/local/bin/banmu-ops").exists() or Path("/usr/local/bin").is_dir():
                    try:
                        os.symlink(str(APP_DIR / "ops" / "banmu_ops.py"), "/usr/local/bin/banmu-ops")
                    except FileExistsError:
                        pass
        # 6) health / restart
        if not args.no_start:
            subprocess.run(["systemctl", "daemon-reload"], check=False)
            subprocess.run(["systemctl", "start", SERVICE], check=True)
            ok = False
            for _ in range(30):
                time.sleep(1)
                try:
                    r = subprocess.run(["curl", "-fsS", "-m", "3", "http://127.0.0.1:8080/api/meta/upload-rules"], capture_output=True)
                    if r.returncode == 0:
                        ok = True
                        break
                except Exception:
                    pass
            if not ok:
                raise RuntimeError("backend 健康检查未通过：systemctl status banmu；journalctl -u banmu -n 80")
            subprocess.run(["nginx", "-t"], check=True)
            subprocess.run(["systemctl", "reload", "nginx"], check=False)
        print("恢复完成。请验证：/api/meta/upload-rules、/admin/login、图片/视频预览；公网/HTTPS 配置见 RESTORE.txt。")
    finally:
        shutil.rmtree(stage, ignore_errors=True)


def cmd_restore_dry(args):
    m = verify_archive(Path(args.archive), quiet=True)
    print("dry-run 校验通过；未改动数据库/文件。")
    print_json({"kind": m.get("kind"), "counts": m.get("counts"), "uploads": m.get("uploads"), "withConfig": m.get("withConfig")})


def main():
    ap = argparse.ArgumentParser(description="半亩原生部署运维 / 备份 / 迁移工具")
    ap.add_argument("--app-dir", default=os.environ.get("BANMU_APP_DIR", "/opt/banmu"))
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("status", help="查看服务/DB 计数/磁盘/备份状态")
    p.set_defaults(func=cmd_status)
    p = sub.add_parser("backup", help="日常备份（DB+uploads+manifest）")
    p.add_argument("--with-config", action="store_true", help="一并包含 .env/Nginx/systemd 配置（含密钥）")
    p.add_argument("--keep-count", type=int, default=14)
    p.add_argument("--keep-days", type=int, default=30)
    p.set_defaults(func=cmd_backup)
    p = sub.add_parser("export-migration", help="整站迁移包（备份 + 源码 + jar + web + config）")
    p.add_argument("--allow-dirty", action="store_true")
    p.set_defaults(func=cmd_export)
    p = sub.add_parser("verify", help="校验归档 sha256/manifest/安全路径")
    p.add_argument("archive")
    p.set_defaults(func=cmd_verify)
    p = sub.add_parser("restore", help="在新机/回滚时恢复归档（默认拒绝覆盖非空库）")
    p.add_argument("archive")
    p.add_argument("--force", action="store_true", help="允许覆盖已有数据（先自动 pre-restore 备份）")
    p.add_argument("--skip-config", action="store_true", help="不还原 config/ 中的 .env/Nginx/systemd")
    p.add_argument("--with-config", action="store_true", help="强制还原配置（与 --skip-config 同时给时以还原为准的旧路径）")
    p.add_argument("--skip-source", action="store_true", help="迁移包只还原数据，不还原 source/app.jar/web")
    p.add_argument("--no-start", action="store_true", help="只恢复文件/DB，不启动服务")
    p.set_defaults(func=cmd_restore)
    p = sub.add_parser("verify-restore", help="只做 dry-run 校验（不改数据）")
    p.add_argument("archive")
    p.set_defaults(func=cmd_restore_dry)
    args = ap.parse_args()
    global APP_DIR, BACKUP_DIR
    APP_DIR = Path(args.app_dir)
    BACKUP_DIR = APP_DIR / "backups"
    args.func(args)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, SystemExit) as exc:
        if isinstance(exc, SystemExit):
            raise
        print("ERROR:", exc, file=sys.stderr)
        sys.exit(1)

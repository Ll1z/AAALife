#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AAALife 部署脚本 · 备份/迁移包 manifest、源码归档与安全解包工具（仅 Python 标准库）

子命令（由 deploy/*.sh 调用；也可单独运行 --help）：
  project-info   --repo DIR [--json]        读取 appVersion（backend/pom.xml）+ git commit/branch/dirty
  source-archive --repo DIR --out FILE --mode git-archive|worktree
                                            生成 source.tar.gz（排除 .env/deploy/data/backups/构建产物…）
  build          --kind backup|migration --workdir DIR ...  生成 manifest.json（含文件 sha256/size）
  verify         --workdir DIR [--expect-kind ...]  校验 manifest 与所有负载文件 sha256/大小
  summary        --workdir DIR [--shell]    输出摘要（--shell 供 bash eval）
  extract        --archive FILE --dest DIR --kind outer|uploads|source
                                            安全解包：拒绝绝对路径 / .. / 符号链接 / 设备文件

包内布局（formatVersion=1）：
  manifest.json
  backup.sql.gz
  uploads.tar.gz
  source.tar.gz        （仅 migration）
  config/.env.production, config/Caddyfile   （仅 --with-config）
  RESTORE.txt
"""

import argparse
import datetime
import gzip
import hashlib
import json
import os
import posixpath
import re
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import xml.etree.ElementTree as ET

FORMAT_VERSION = 1
DB_NAME = "media_share"
REQUIRED_ROW_TABLES = ["user", "media", "friend_apply", "friend_relation"]
ALL_ROW_TABLES = ["user", "user_refresh_token", "email_verification_code",
                  "media", "friend_apply", "friend_relation"]
CORE_PAYLOAD = ["backup.sql.gz", "uploads.tar.gz"]
OUTER_ALLOWED = {"manifest.json", "backup.sql.gz", "uploads.tar.gz", "source.tar.gz",
                 "RESTORE.txt", "config"}
CONFIG_ALLOWED = {"config/.env.production", "config/Caddyfile"}
SAFE_ROW_RE = re.compile(r"^[a-z_][a-z0-9_]*$")

# source-archive（worktree 模式）硬排除（不依赖 .gitignore，防止误把密钥/数据打进源码包）
HARD_EXCLUDE_PREFIXES = (
    ".git/", "deploy/data/", "deploy/backups/", "deploy/.restore-tmp/",
    "backend/target/", "backend/logs/", "backend/uploads/", "backend/.mvn/", "deploy/.mvn/",
    "frontend/node_modules/", "frontend/dist/", "frontend/.vite/",
    "node_modules/", "__pycache__/", "test-results/", ".pytest_cache/",
    "deploy/tools/__pycache__/", "deploy/lib/__pycache__/",
)
HARD_EXCLUDE_BASENAMES = {"node_modules", "__pycache__", ".pytest_cache"}
ENV_ALLOWED_NAMES = {".env.example", ".env.production.example"}


def eprint(*a):
    print(*a, file=sys.stderr)


def sha256_file(path, buf=1024 * 1024):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            b = fh.read(buf)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def utc_now():
    return datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)


def iso_utc(dt):
    return dt.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# ---------------------------------------------------------------------------
# project-info
# ---------------------------------------------------------------------------
def read_app_version(repo):
    pom = os.path.join(repo, "backend", "pom.xml")
    try:
        root = ET.parse(pom).getroot()
        for child in root:
            tag = child.tag.split("}")[-1]
            if tag == "version" and child.text and child.text.strip():
                return child.text.strip()
    except Exception:
        pass
    pkg = os.path.join(repo, "frontend", "package.json")
    try:
        with open(pkg, "r", encoding="utf-8") as fh:
            return str(json.load(fh).get("version") or "unknown")
    except Exception:
        return "unknown"


def git_out(repo, *args):
    try:
        p = subprocess.run(["git", "-C", repo] + list(args), stdout=subprocess.PIPE,
                           stderr=subprocess.DEVNULL, check=False)
    except OSError:
        return None
    if p.returncode != 0:
        return None
    return p.stdout.decode("utf-8", "replace").strip()


def collect_git_info(repo):
    inside = git_out(repo, "rev-parse", "--is-inside-work-tree")
    if inside != "true":
        return {"isRepo": False, "commit": None, "branch": None, "dirty": None}
    commit = git_out(repo, "rev-parse", "--verify", "HEAD")
    branch = git_out(repo, "rev-parse", "--abbrev-ref", "HEAD")
    status = git_out(repo, "status", "--porcelain")
    dirty = bool(status) if status is not None else None
    return {"isRepo": True, "commit": commit, "branch": branch, "dirty": dirty}


def cmd_project_info(args):
    info = collect_git_info(args.repo)
    dirty = {True: "true", False: "false", None: "unknown"}[info["dirty"]]
    out = {
        "appVersion": read_app_version(args.repo),
        "gitIsRepo": info["isRepo"],
        "gitCommit": info["commit"] or "",
        "gitBranch": info["branch"] or "",
        "gitDirty": dirty,
    }
    if args.json:
        print(json.dumps(out, ensure_ascii=False, indent=2))
        return 0
    for key, value in [
        ("APP_VERSION", out["appVersion"]),
        ("GIT_IS_REPO", "1" if info["isRepo"] else "0"),
        ("GIT_COMMIT", out["gitCommit"]),
        ("GIT_BRANCH", out["gitBranch"]),
        ("GIT_DIRTY", dirty),
    ]:
        print("%s=%s" % (key, shlex.quote(value)))
    return 0


# ---------------------------------------------------------------------------
# source-archive
# ---------------------------------------------------------------------------
def _source_excluded(rel):
    rel = rel.replace("\\", "/")
    if rel.startswith("/") or rel.startswith("../") or "/../" in rel or rel == "..":
        return True
    if rel == ".git" or rel.startswith(".git/"):
        return True
    base = posixpath.basename(rel)
    if base == ".env" or (base.startswith(".env.") and base not in ENV_ALLOWED_NAMES):
        return True
    if base == ".npmrc" and rel == "frontend/.npmrc":
        return True
    if base.endswith((".pyc", ".pyo")):
        return True
    if base in ("Thumbs.db", ".DS_Store"):
        return True
    for pref in HARD_EXCLUDE_PREFIXES:
        if rel == pref.rstrip("/") or rel.startswith(pref):
            return True
    parts = rel.split("/")
    if any(p in HARD_EXCLUDE_BASENAMES for p in parts[:-1]):
        return True
    if rel.startswith("backend/.mvn/"):
        return True
    if rel.startswith("frontend/node_modules/") or rel.startswith("frontend/dist/"):
        return True
    return False


def list_source_files(repo, mode):
    """返回排序后的相对路径列表（仅普通文件；拒绝符号链接）。"""
    files = []
    if mode == "worktree":
        inside = git_out(repo, "rev-parse", "--is-inside-work-tree")
        if inside == "true":
            p = subprocess.run(
                ["git", "-C", repo, "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            if p.returncode != 0:
                raise RuntimeError("git ls-files 失败: %s" % p.stderr.decode("utf-8", "replace").strip())
            names = [n for n in p.stdout.decode("utf-8", "surrogateescape").split("\0") if n]
        else:
            names = []
            for dirpath, dirnames, filenames in os.walk(repo):
                rel_dir = os.path.relpath(dirpath, repo)
                if rel_dir == ".":
                    rel_dir = ""
                dirnames[:] = [
                    d for d in dirnames
                    if not _source_excluded((rel_dir + "/" + d).lstrip("/") + "/")
                    and d not in (".git", "node_modules", "__pycache__")
                ]
                for fn in filenames:
                    names.append((rel_dir + "/" + fn).lstrip("/"))
        for rel in names:
            rel = rel.replace("\\", "/")
            if _source_excluded(rel):
                continue
            full = os.path.join(repo, rel)
            if os.path.islink(full):
                raise RuntimeError("源码包含符号链接，暂不支持自动归档（请移除或改用 git archive）: %s" % rel)
            if not os.path.exists(full):
                # 工作区已删除的 tracked 文件：跳过（源码包体现当前工作区）
                continue
            if not os.path.isfile(full):
                continue
            files.append(rel)
    else:
        raise ValueError("不支持的模式: %s" % mode)
    files = sorted(set(files))
    return files


def cmd_source_archive(args):
    repo = os.path.abspath(args.repo)
    out = os.path.abspath(args.out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    if args.mode == "git-archive":
        p = subprocess.run(["git", "-C", repo, "archive", "--format=tar", "HEAD"],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
        if p.returncode != 0:
            raise RuntimeError("git archive HEAD 失败: %s" % p.stderr.decode("utf-8", "replace").strip())
        raw = p.stdout
        # 固定 gzip mtime（mtime=0）便于相同 commit 产出稳定归档字节
        with open(out, "wb") as rawfh:
            with gzip.GzipFile(filename="", mode="wb", fileobj=rawfh, mtime=0, compresslevel=6) as gz:
                gz.write(raw)
        with tarfile.open(out, "r:gz") as tf:
            count = sum(1 for m in tf.getmembers() if m.isfile())
        print("source-archive: git-archive HEAD → %s（%d 个文件，sha256=%s）"
              % (out, count, sha256_file(out)), file=sys.stderr)
        return 0
    if args.mode == "worktree":
        files = list_source_files(repo, "worktree")
        with tarfile.open(out, "w:gz", compresslevel=6) as tf:
            for rel in files:
                full = os.path.join(repo, rel)
                ti = tf.gettarinfo(full, arcname=rel)
                ti.uid = 0
                ti.gid = 0
                ti.uname = "root"
                ti.gname = "root"
                ti.mode = ti.mode & 0o777
                with open(full, "rb") as fh:
                    tf.addfile(ti, fh)
        print("source-archive: worktree → %s（%d 个文件，sha256=%s）"
              % (out, len(files), sha256_file(out)), file=sys.stderr)
        return 0
    raise ValueError("不支持的模式: %s" % args.mode)


# ---------------------------------------------------------------------------
# manifest build / verify / summary
# ---------------------------------------------------------------------------
def _load_rowcounts(path):
    counts = {}
    with open(path, "r", encoding="utf-8") as fh:
        for lineno, line in enumerate(fh, 1):
            line = line.strip()
            if not line:
                continue
            parts = line.split("\t")
            if len(parts) != 2 or not SAFE_ROW_RE.match(parts[0]) or not parts[1].isdigit():
                raise ValueError("rowcounts 第 %d 行格式不合法（应为 table<TAB>count）: %r" % (lineno, line[:80]))
            counts[parts[0]] = int(parts[1])
    for t in REQUIRED_ROW_TABLES:
        if t not in counts:
            raise ValueError("rowcounts 缺少关键表 %s（需要 %s）" % (t, ", ".join(REQUIRED_ROW_TABLES)))
    return counts


def _workdir_payloads(workdir):
    items = []
    for dirpath, _dirnames, filenames in os.walk(workdir):
        for fn in filenames:
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, workdir).replace(os.sep, "/")
            if rel == "manifest.json":
                continue
            items.append(rel)
    return sorted(items)


def cmd_build(args):
    workdir = os.path.abspath(args.workdir)
    out = os.path.abspath(args.out) if args.out else os.path.join(workdir, "manifest.json")
    kind = args.kind
    now = utc_now()
    created_at = args.created_at or iso_utc(now)
    created_local = datetime.datetime.now().astimezone().replace(microsecond=0).isoformat()

    if kind == "migration":
        fmt = "aaalife-migration"
    elif kind == "backup":
        fmt = "aaalife-backup"
    else:
        raise ValueError("kind 必须是 backup 或 migration")

    payloads = _workdir_payloads(workdir)
    for req in CORE_PAYLOAD:
        if req not in payloads:
            raise ValueError("工作目录缺少必需负载 %s" % req)
    has_source = "source.tar.gz" in payloads
    if kind == "migration" and not has_source:
        raise ValueError("migration 包必须包含 source.tar.gz")
    if kind == "backup" and has_source:
        raise ValueError("backup 包不应包含 source.tar.gz（请使用 export-migration.sh）")
    if kind == "migration" and args.source_mode == "none":
        raise ValueError("migration 包的 --source-mode 不能为 none")
    if kind == "backup" and args.source_mode != "none":
        raise ValueError("backup 包的 --source-mode 必须为 none")

    config_files = [p for p in payloads if p.startswith("config/")]
    if config_files:
        missing = [p for p in sorted(CONFIG_ALLOWED) if p not in config_files]
        if missing:
            raise ValueError("--with-config 包缺少配置负载: %s" % ", ".join(missing))
    unknown_cfg = [p for p in config_files if p not in CONFIG_ALLOWED]
    if unknown_cfg:
        raise ValueError("config/ 下存在未知文件: %s" % ", ".join(unknown_cfg))
    include_config = bool(config_files)
    # 外层归档只会打入已知条目（见各脚本 ENTRIES）；工作目录里若有多余文件
    # （例如误放的 rowcounts.tsv），manifest.checksums 会登记它但归档里没有它，
    # 导致 import 校验失败。这里提前拒绝，避免生成“自相矛盾”的包。
    for rel in payloads:
        if rel in CORE_PAYLOAD or rel in ("source.tar.gz", "RESTORE.txt") or rel in CONFIG_ALLOWED:
            continue
        raise ValueError("工作目录存在未预期文件: %s（请移出 workdir；它会进 checksums 但不会进外层归档）" % rel)

    checksums = {}
    sizes = {}
    for rel in payloads:
        full = os.path.join(workdir, rel)
        checksums[rel] = sha256_file(full)
        sizes[rel] = os.path.getsize(full)

    rowcounts = _load_rowcounts(args.rowcounts)
    schema_path = os.path.abspath(args.schema_file)
    if not os.path.isfile(schema_path):
        raise ValueError("schema 文件不存在: %s" % schema_path)
    schema_sha = sha256_file(schema_path)

    dirty_map = {"true": True, "false": False, "unknown": None}
    if args.git_dirty not in dirty_map:
        raise ValueError("--git-dirty 只能是 true/false/unknown")
    git_dirty = dirty_map[args.git_dirty]
    git_commit = args.git_commit or None
    git_branch = args.git_branch or None
    if git_commit == "":
        git_commit = None
    if git_branch == "":
        git_branch = None

    source = None
    if has_source:
        source = {
            "file": "source.tar.gz",
            "mode": args.source_mode,
            "commit": git_commit,
            "dirty": git_dirty,
            "sha256": checksums["source.tar.gz"],
            "sizeBytes": sizes["source.tar.gz"],
        }

    config = {
        "included": include_config,
        "files": [
            {"path": rel, "sha256": checksums[rel], "sizeBytes": sizes[rel]}
            for rel in config_files
        ],
        "note": ("含明文 .env.production（数据库/JWT/管理员/SMTP 密钥）与 Caddyfile；"
                 "归档权限 600，请按密钥同等保管。") if include_config else "",
    }

    manifest = {
        "format": fmt,
        "formatVersion": FORMAT_VERSION,
        "kind": kind,
        "createdAt": created_at,
        "createdAtLocal": created_local,
        "appVersion": args.app_version,
        "generator": "deploy/export-migration.sh" if kind == "migration" else "deploy/backup.sh",
        "dbName": DB_NAME,
        "gitCommit": git_commit,
        "gitBranch": git_branch,
        "gitDirty": git_dirty,
        "sourceMode": args.source_mode,
        "includeConfig": include_config,
        "consistency": args.consistency,
        "database": {
            "name": DB_NAME,
            "dumpFile": "backup.sql.gz",
            "dumpSha256": checksums["backup.sql.gz"],
            "schemaFile": "sql/01_schema.sql",
            "schemaSha256": schema_sha,
            "rowCounts": rowcounts,
        },
        "uploads": {
            "file": "uploads.tar.gz",
            "fileCount": args.uploads_count,
            "totalBytes": args.uploads_bytes,
            "sha256": checksums["uploads.tar.gz"],
        },
        "source": source,
        "config": config,
        "checksums": checksums,
        "fileSizes": sizes,
        "restore": {
            "script": "deploy/import-migration.sh",
            "docs": "docs/14-部署与迁移.md",
            "notes": "新服务器先取得本工程（git clone 或解包 source.tar.gz），再运行 "
                     "sudo ./deploy/import-migration.sh --archive <本归档>；不要先对空库跑 up.sh。",
        },
    }
    tmp = out + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(manifest, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.replace(tmp, out)
    print("manifest 已生成: %s（kind=%s, files=%d, includeConfig=%s）"
          % (out, kind, len(payloads), str(include_config).lower()), file=sys.stderr)
    return 0


def load_manifest(workdir):
    path = os.path.join(workdir, "manifest.json")
    with open(path, "r", encoding="utf-8") as fh:
        return json.load(fh)


def verify_manifest(workdir, expect_kind=None):
    errors = []
    warnings = []
    try:
        m = load_manifest(workdir)
    except Exception as exc:
        return ["无法读取 manifest.json: %s" % exc], warnings
    if not isinstance(m, dict):
        return ["manifest.json 不是 JSON 对象"], warnings
    if m.get("formatVersion") != FORMAT_VERSION:
        errors.append("不支持的 manifest 格式版本: %r（本脚本支持 formatVersion=%d；"
                      "更高版本请使用更新的部署脚本）" % (m.get("formatVersion"), FORMAT_VERSION))
    kind = m.get("kind")
    if kind not in ("backup", "migration"):
        errors.append("manifest.kind 不合法: %r" % kind)
    if expect_kind and kind != expect_kind:
        errors.append("归档类型不符：期望 %s，实际 %s" % (expect_kind, kind))
    fmt = "aaalife-migration" if kind == "migration" else "aaalife-backup"
    if m.get("format") != fmt:
        errors.append("manifest.format 与 kind 不一致")
    if m.get("dbName") != DB_NAME or (m.get("database") or {}).get("name") != DB_NAME:
        errors.append("manifest 数据库名不是固定值 %s（本部署只支持 media_share）" % DB_NAME)

    for key in ("createdAt", "appVersion"):
        if not m.get(key):
            errors.append("manifest 缺少字段 %s" % key)

    db = m.get("database") or {}
    rc = db.get("rowCounts") or {}
    for t in REQUIRED_ROW_TABLES:
        if not isinstance(rc.get(t), int) or rc.get(t) < 0:
            errors.append("manifest.database.rowCounts 缺少/非法关键表 %s" % t)
    schema_sha = db.get("schemaSha256") or ""
    if not re.fullmatch(r"[0-9a-f]{64}", schema_sha):
        errors.append("manifest.database.schemaSha256 缺失或不是 sha256")

    upl = m.get("uploads") or {}
    if not isinstance(upl.get("fileCount"), int) or upl["fileCount"] < 0:
        errors.append("manifest.uploads.fileCount 缺失/非法")
    if not isinstance(upl.get("totalBytes"), int) or upl["totalBytes"] < 0:
        errors.append("manifest.uploads.totalBytes 缺失/非法")

    checksums = m.get("checksums")
    sizes = m.get("fileSizes") or {}
    if not isinstance(checksums, dict) or not checksums:
        errors.append("manifest.checksums 缺失")
        checksums = {}
    for required in CORE_PAYLOAD:
        if required not in checksums:
            errors.append("manifest.checksums 缺少必需负载 %s" % required)
    if kind == "migration":
        if "source.tar.gz" not in checksums:
            errors.append("migration 包缺少 source.tar.gz（可用 --skip-source 仅恢复数据）")
        src = m.get("source") or {}
        if src.get("mode") not in ("git-archive", "worktree"):
            errors.append("migration 包 source.mode 不合法: %r" % src.get("mode"))
    else:
        if "source.tar.gz" in checksums:
            errors.append("backup 包不应包含 source.tar.gz")

    include_config = bool(m.get("includeConfig"))
    if include_config:
        for cfg in sorted(CONFIG_ALLOWED):
            if cfg not in checksums:
                errors.append("includeConfig=true 但缺少 %s" % cfg)
    else:
        for cfg in CONFIG_ALLOWED:
            if cfg in checksums:
                errors.append("includeConfig=false 却包含 %s" % cfg)

    # 负载集合：manifest 之外的文件必须全部登记；登记的文件必须存在且 sha256/大小一致
    try:
        actual = _workdir_payloads(workdir)
    except OSError as exc:
        return errors + ["无法遍历工作目录: %s" % exc], warnings
    listed = set(checksums.keys())
    actual_set = set(actual)
    for missing in sorted(listed - actual_set):
        errors.append("manifest 登记的文件不存在: %s" % missing)
    for extra in sorted(actual_set - listed):
        errors.append("工作目录存在未登记在 manifest 中的文件: %s" % extra)
    for rel in sorted(listed & actual_set):
        full = os.path.join(workdir, rel)
        try:
            got = sha256_file(full)
            got_size = os.path.getsize(full)
        except OSError as exc:
            errors.append("无法读取 %s: %s" % (rel, exc))
            continue
        if checksums.get(rel) != got:
            errors.append("sha256 不匹配: %s（文件可能损坏/被篡改）" % rel)
        if rel in sizes and sizes[rel] != got_size:
            errors.append("大小不匹配: %s（manifest=%s，实际=%s）" % (rel, sizes[rel], got_size))
    return errors, warnings


def cmd_verify(args):
    errors, warnings = verify_manifest(args.workdir, args.expect_kind)
    for w in warnings:
        eprint("WARN  " + w)
    for e in errors:
        eprint("ERROR " + e)
    if errors:
        eprint("manifest/checksum 校验失败：%d 个错误。" % len(errors))
        return 1
    m = load_manifest(args.workdir)
    upl = m["uploads"]
    rc = m["database"]["rowCounts"]
    print("manifest 校验通过: kind=%s formatVersion=%s createdAt=%s commit=%s dirty=%s "
          "rowCounts(user=%s media=%s friend_apply=%s friend_relation=%s) uploads=%d files/%d bytes%s"
          % (m["kind"], m["formatVersion"], m["createdAt"], m.get("gitCommit") or "-",
             m.get("gitDirty"), rc.get("user"), rc.get("media"), rc.get("friend_apply"),
             rc.get("friend_relation"), upl["fileCount"], upl["totalBytes"],
             "（含配置）" if m.get("includeConfig") else ""))
    return 0


def cmd_summary(args):
    m = load_manifest(args.workdir)
    rc = (m.get("database") or {}).get("rowCounts") or {}
    dirty = {True: "true", False: "false", None: "unknown"}.get(m.get("gitDirty"), "unknown")
    out = {
        "MANIFEST_KIND": m.get("kind", ""),
        "MANIFEST_FORMAT_VERSION": str(m.get("formatVersion", "")),
        "MANIFEST_CREATED_AT": m.get("createdAt", ""),
        "MANIFEST_APP_VERSION": m.get("appVersion", ""),
        "MANIFEST_GIT_COMMIT": m.get("gitCommit") or "",
        "MANIFEST_GIT_BRANCH": m.get("gitBranch") or "",
        "MANIFEST_GIT_DIRTY": dirty,
        "MANIFEST_SOURCE_MODE": m.get("sourceMode") or "none",
        "MANIFEST_SOURCE_INCLUDED": "1" if m.get("source") else "0",
        "MANIFEST_INCLUDE_CONFIG": "1" if m.get("includeConfig") else "0",
        "MANIFEST_CONSISTENCY": m.get("consistency") or "unknown",
        "MANIFEST_DB_NAME": (m.get("database") or {}).get("name", ""),
        "MANIFEST_SCHEMA_SHA256": (m.get("database") or {}).get("schemaSha256", ""),
        "MANIFEST_UPLOADS_COUNT": str((m.get("uploads") or {}).get("fileCount", 0)),
        "MANIFEST_UPLOADS_BYTES": str((m.get("uploads") or {}).get("totalBytes", 0)),
    }
    for t in ALL_ROW_TABLES:
        if t in rc:
            out["MANIFEST_ROW_" + t.upper()] = str(rc[t])
    if args.json:
        print(json.dumps({"summary": out, "rowCounts": rc}, ensure_ascii=False, indent=2))
        return 0
    if args.shell:
        for k, v in out.items():
            print("%s=%s" % (k, shlex.quote(v)))
        return 0
    for k, v in out.items():
        print("%s=%s" % (k, v))
    return 0


# ---------------------------------------------------------------------------
# 安全解包
# ---------------------------------------------------------------------------
def _norm_tar_name(name):
    """规范化为 posix 相对路径；返回 '' 表示根目录项。非法直接抛 ValueError。"""
    if "\x00" in name or "\\" in name:
        raise ValueError("条目名含非法字符: %r" % name[:120])
    if name.startswith("/") or re.match(r"^[A-Za-z]:", name):
        raise ValueError("条目使用绝对路径: %r" % name[:120])
    if ".." in name.split("/"):
        raise ValueError("条目包含 '..'（路径穿越）: %r" % name[:120])
    while name.startswith("./"):
        name = name[2:]
    if name in ("", "."):
        return ""
    norm = posixpath.normpath(name)
    if norm == "." or norm == "":
        return ""
    if norm.startswith("/") or norm == ".." or norm.startswith("../"):
        raise ValueError("条目路径不合法: %r" % name[:120])
    return norm


def _safe_target(dest, rel):
    target = os.path.join(dest, rel) if rel else dest
    real_parent = os.path.realpath(os.path.dirname(target) if rel else dest)
    real_dest = os.path.realpath(dest)
    if real_parent != real_dest and not real_parent.startswith(real_dest + os.sep):
        raise ValueError("目标路径逃逸出解包目录: %r" % rel[:120])
    return target


def _validate_member(kind, rel):
    if kind == "outer":
        if rel == "":
            return
        top = rel.split("/")[0]
        if top not in OUTER_ALLOWED:
            raise ValueError("迁移包包含未知顶层条目: %r" % rel[:120])
        # config 目录条目本身（tar 会带 config/ 目录项）允许；其下只允许两个已知文件
        if top == "config" and rel != "config" and rel not in CONFIG_ALLOWED:
            raise ValueError("config/ 下存在未知文件: %r" % rel[:120])
    # uploads / source：允许任意相对路径（已排除绝对路径与 ..）


def cmd_extract(args):
    archive = os.path.abspath(args.archive)
    dest = os.path.abspath(args.dest)
    kind = args.kind
    if kind not in ("outer", "uploads", "source"):
        raise ValueError("--kind 必须是 outer/uploads/source")
    os.makedirs(dest, exist_ok=True)
    real_dest = os.path.realpath(dest)

    # 第一遍：完整校验所有条目（不写盘），任何可疑条目整包拒绝
    with tarfile.open(archive, "r:gz") as tf:
        members = tf.getmembers()
        plan = []
        for m in members:
            if m.issym() or m.islnk():
                raise ValueError("归档包含符号链接/硬链接，拒绝解包: %r" % m.name[:120])
            if not (m.isreg() or m.isdir()):
                raise ValueError("归档包含非普通文件条目（设备/FIFO 等），拒绝解包: %r" % m.name[:120])
            if m.size < 0:
                raise ValueError("条目大小非法: %r" % m.name[:120])
            rel = _norm_tar_name(m.name)
            _validate_member(kind, rel)
            plan.append((m, rel))

        extracted_files = 0
        extracted_bytes = 0
        dirs = []
        touched = []
        for m, rel in plan:
            if rel == "":
                continue
            target = _safe_target(dest, rel)
            if m.isdir():
                os.makedirs(target, exist_ok=True)
                dirs.append((target, rel))
                touched.append(target)
                continue
            if os.path.islink(target):
                raise ValueError("目标路径是符号链接，拒绝写入: %s" % rel)
            if os.path.isdir(target):
                raise ValueError("目标路径是目录，无法写文件: %s" % rel)
            parent = os.path.dirname(target)
            os.makedirs(parent, exist_ok=True)
            real_parent = os.path.realpath(parent)
            if real_parent != real_dest and not real_parent.startswith(real_dest + os.sep):
                raise ValueError("父目录逃逸出解包目录: %s" % rel)
            src = tf.extractfile(m)
            if src is None:
                raise ValueError("无法读取归档条目内容: %s" % rel)
            with open(target, "wb") as out:
                shutil.copyfileobj(src, out, 1024 * 1024)
            src.close()
            if kind == "outer":
                mode = 0o644 if rel == "RESTORE.txt" else 0o600
            elif kind == "uploads":
                mode = 0o640
            else:  # source：保留可执行位，去掉组/其他写位，确保属主可读写
                mode = (m.mode & 0o777) | 0o600
                mode &= ~0o022
            os.chmod(target, mode)
            try:
                os.utime(target, (m.mtime, m.mtime))
            except OSError:
                pass
            touched.append(target)
            extracted_files += 1
            extracted_bytes += m.size

        # 目录权限：source 755 / uploads 750 / outer 700；放在文件写完之后
        for target, rel in dirs:
            if kind == "outer":
                mode = 0o700
            elif kind == "uploads":
                mode = 0o750
            else:
                mode = 0o755
            try:
                os.chmod(target, mode)
            except OSError:
                pass
        # 父目录（归档里没有显式列出的）也按 kind 收紧/设置权限
        for target in touched:
            d = os.path.dirname(target)
            while d and d.startswith(real_dest) and d != real_dest:
                if kind == "outer":
                    mode = 0o700
                elif kind == "uploads":
                    mode = 0o750
                else:
                    mode = 0o755
                try:
                    os.chmod(d, mode)
                except OSError:
                    pass
                d = os.path.dirname(d)

    # source：若以 root 解包，把新增/覆盖文件归到仓库目录属主，避免留下 root 所有文件
    if kind == "source" and hasattr(os, "geteuid") and os.geteuid() == 0:
        try:
            st = os.stat(dest)
            uid, gid = st.st_uid, st.st_gid
        except OSError:
            uid = gid = None
        if uid is not None:
            # 只处理本次实际写入/创建的路径；不触碰 .env.production / deploy/data / backups
            paths = set()
            for m, rel in plan:
                if rel:
                    p = os.path.join(dest, rel)
                    # 连同父目录一起归属到仓库属主（新建的中间目录默认 root 所有，
                    # 若不 chown，非 root 的仓库使用者无法在新建目录下继续写文件）。
                    # 只包含被解包文件的祖先目录：deploy/data、.env.production 等不在其中。
                    while p and p != dest:
                        paths.add(p)
                        p = os.path.dirname(p)
            for p in paths:
                try:
                    os.chown(p, uid, gid)
                except OSError:
                    pass
    print("extract(%s): %d files, %d bytes → %s" % (kind, extracted_files, extracted_bytes, dest),
          file=sys.stderr)
    return 0


# ---------------------------------------------------------------------------
# tar-stats：统计 uploads.tar.gz 内普通文件数与字节数（manifest 的 uploads 口径）
# ---------------------------------------------------------------------------
def cmd_tar_stats(args):
    count = 0
    total = 0
    with tarfile.open(args.archive, "r:gz") as tf:
        for m in tf.getmembers():
            if m.isfile():
                count += 1
                total += m.size
    print("%d\t%d" % (count, total))
    return 0


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------
def build_parser():
    p = argparse.ArgumentParser(description="AAALife 备份/迁移 manifest 与解包工具")
    sub = p.add_subparsers(dest="cmd")

    sp = sub.add_parser("project-info")
    sp.add_argument("--repo", required=True)
    sp.add_argument("--json", action="store_true")
    sp.set_defaults(func=cmd_project_info)

    sp = sub.add_parser("source-archive")
    sp.add_argument("--repo", required=True)
    sp.add_argument("--out", required=True)
    sp.add_argument("--mode", choices=["git-archive", "worktree"], required=True)
    sp.set_defaults(func=cmd_source_archive)

    sp = sub.add_parser("build")
    sp.add_argument("--kind", choices=["backup", "migration"], required=True)
    sp.add_argument("--workdir", required=True)
    sp.add_argument("--out", default=None)
    sp.add_argument("--app-version", required=True)
    sp.add_argument("--git-commit", default="")
    sp.add_argument("--git-branch", default="")
    sp.add_argument("--git-dirty", default="unknown", choices=["true", "false", "unknown"])
    sp.add_argument("--source-mode", default="none", choices=["none", "git-archive", "worktree"])
    sp.add_argument("--rowcounts", required=True, help="TSV: table<TAB>count")
    sp.add_argument("--uploads-count", type=int, required=True)
    sp.add_argument("--uploads-bytes", type=int, required=True)
    sp.add_argument("--schema-file", required=True)
    sp.add_argument("--consistency", default="unknown", choices=["online", "quiesced", "unknown"])
    sp.add_argument("--created-at", default=None)
    sp.set_defaults(func=cmd_build)

    sp = sub.add_parser("verify")
    sp.add_argument("--workdir", required=True)
    sp.add_argument("--expect-kind", choices=["backup", "migration"], default=None)
    sp.set_defaults(func=cmd_verify)

    sp = sub.add_parser("summary")
    sp.add_argument("--workdir", required=True)
    sp.add_argument("--shell", action="store_true")
    sp.add_argument("--json", action="store_true")
    sp.set_defaults(func=cmd_summary)

    sp = sub.add_parser("extract")
    sp.add_argument("--archive", required=True)
    sp.add_argument("--dest", required=True)
    sp.add_argument("--kind", choices=["outer", "uploads", "source"], required=True)
    sp.set_defaults(func=cmd_extract)

    sp = sub.add_parser("tar-stats")
    sp.add_argument("--archive", required=True)
    sp.set_defaults(func=cmd_tar_stats)

    return p


def main(argv=None):
    p = build_parser()
    args = p.parse_args(argv)
    if not getattr(args, "func", None):
        p.print_help()
        return 2
    try:
        return args.func(args) or 0
    except (ValueError, RuntimeError, OSError) as exc:
        eprint("ERROR " + str(exc))
        return 1
    except tarfile.TarError as exc:
        eprint("ERROR 归档格式错误: %s" % exc)
        return 1
    except KeyboardInterrupt:
        eprint("已中断")
        return 130


if __name__ == "__main__":
    sys.exit(main())

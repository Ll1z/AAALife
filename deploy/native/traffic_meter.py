#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
半亩 · 本地网络流量计量（华为云 100GB 月度流量包辅助）
====================================================
数据源：/proc/net/dev 所有非 lo 接口的累计 tx 字节（出网；云流量包主要计出网）。
- 首次运行：若服务器本次启动时间 >= 流量周期开始，则把开机以来的 tx 计入本周期；
  否则从 0 开始（无法知道周期开始前的历史计数）；之后每分钟累计增量。
- 跨重启：状态保存 lastTxTotal；若当前计数 < 上次（重启清零）则把当前计数作为增量。
- 周期：默认 2026-12-22T13:00:00+08:00 → 2027-01-23T00:00:00+08:00；到期后自动按同样
  时长滚动到下一周期并清零（仅本地估算；**最终流量以华为云控制台为准**）。
- 输出 /opt/banmu/state/traffic.json 供后端 /api/admin/system 读取；权限 644（无敏感信息）。
- 每分钟由 banmu-traffic.timer 运行；也可手动 `python3 traffic_meter.py`。
"""
from __future__ import annotations

import json
import os
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

ENV_FILE = Path(os.environ.get("BANMU_ENV_FILE", "/opt/banmu/.env"))
STATE_FILE = Path("/opt/banmu/state/traffic.json")
TZ = timezone(timedelta(hours=8))


def read_env(path: Path) -> dict:
    env = {}
    if path.is_file():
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


def parse_iso(value: str, fallback: datetime) -> datetime:
    try:
        dt = datetime.fromisoformat(value)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=TZ)
        return dt.astimezone(TZ)
    except Exception:
        return fallback


def iso(dt: datetime) -> str:
    return dt.astimezone(TZ).replace(microsecond=0).isoformat()


def read_counters():
    rx = tx = 0
    interfaces = []
    try:
        lines = Path("/proc/net/dev").read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return 0, 0, []
    for line in lines:
        if ":" not in line:
            continue
        name, data = line.split(":", 1)
        name = name.strip()
        if name == "lo" or name.startswith(("veth", "docker", "br-")):
            continue
        parts = data.split()
        if len(parts) < 16:
            continue
        try:
            r = int(parts[0])
            t = int(parts[8])
        except ValueError:
            continue
        rx += r
        tx += t
        interfaces.append({"name": name, "rxBytes": r, "txBytes": t})
    return rx, tx, interfaces


def boot_time() -> datetime:
    try:
        uptime = float(Path("/proc/uptime").read_text().split()[0])
    except Exception:
        return datetime.now(TZ)
    return datetime.now(TZ) - timedelta(seconds=uptime)


def main():
    env = read_env(ENV_FILE)
    STATE_FILE = Path(os.environ.get("BANMU_TRAFFIC_STATE", env.get("TRAFFIC_STATE_FILE", "/opt/banmu/state/traffic.json")))
    now = datetime.now(TZ)
    quota = int(env.get("TRAFFIC_QUOTA_BYTES", "107374182400") or "107374182400")
    default_start = datetime(2026, 12, 22, 13, 0, 0, tzinfo=TZ)
    default_end = datetime(2027, 1, 23, 0, 0, 0, tzinfo=TZ)
    env_start = parse_iso(env.get("TRAFFIC_CYCLE_START", ""), default_start)
    env_end = parse_iso(env.get("TRAFFIC_CYCLE_END", ""), default_end)
    if env_end <= env_start:
        env_end = env_start + timedelta(days=31)

    rx_now, tx_now, interfaces = read_counters()
    state = {}
    if STATE_FILE.is_file():
        try:
            state = json.loads(STATE_FILE.read_text(encoding="utf-8"))
        except Exception:
            state = {}
    if state.get("version") != 1 or "lastTxTotal" not in state:
        state = {}

    if not state:
        cycle_start = env_start
        cycle_end = env_end
        # 服务器本次启动若发生在周期开始之后，开机以来的 tx 都属于本周期；否则仅从 0 起算。
        if boot_time() >= cycle_start:
            used_tx = tx_now
            rx_total = rx_now
        else:
            used_tx = 0
            rx_total = 0
        meter_started = now
        state = {
            "version": 1,
            "cycleStart": iso(cycle_start),
            "cycleEnd": iso(cycle_end),
            "quotaBytes": quota,
            "usedBytes": used_tx,
            "rxBytes": rx_total,
            "lastTxTotal": tx_now,
            "lastRxTotal": rx_now,
            "meterStartedAt": iso(meter_started),
        }
    else:
        cs = parse_iso(state.get("cycleStart", ""), env_start)
        ce = parse_iso(state.get("cycleEnd", ""), env_end)
        # 周期滚动：到期后按同样时长自动进入下一周期（仅本地估算）
        duration = ce - cs if ce > cs else timedelta(days=31)
        rolled = False
        while now >= ce:
            cs = ce
            ce = cs + duration
            rolled = True
        if rolled:
            state["usedBytes"] = 0
            state["rxBytes"] = 0
            state["cycleStart"] = iso(cs)
            state["cycleEnd"] = iso(ce)
            state["lastTxTotal"] = tx_now
            state["lastRxTotal"] = rx_now
        else:
            last_tx = int(state.get("lastTxTotal", tx_now))
            last_rx = int(state.get("lastRxTotal", rx_now))
            # 若计数回退（重启/接口变化），把当前值当作自上次采样后的增量
            delta_tx = tx_now - last_tx if tx_now >= last_tx else tx_now
            delta_rx = rx_now - last_rx if rx_now >= last_rx else rx_now
            state["usedBytes"] = int(state.get("usedBytes", 0)) + max(0, delta_tx)
            state["rxBytes"] = int(state.get("rxBytes", 0)) + max(0, delta_rx)
            state["lastTxTotal"] = tx_now
            state["lastRxTotal"] = rx_now
            state["cycleStart"] = iso(cs)
            state["cycleEnd"] = iso(ce)

    state["quotaBytes"] = quota
    state["usedBytes"] = max(0, int(state.get("usedBytes", 0)))
    state["remainingBytes"] = max(0, quota - int(state["usedBytes"]))
    state["usedPercent"] = round(min(100.0, state["usedBytes"] * 100.0 / quota), 1) if quota > 0 else 0.0
    state["measuredAt"] = iso(now)
    state["source"] = "local-net-counter"
    state["note"] = "本地网卡计数，自服务器本次启动/计时器启动起累计；实际流量与剩余以华为云控制台为准。"
    state["interfaces"] = interfaces
    # 周期配置变更提示：若 env 的 cycleEnd 比当前状态更晚，允许显式通过删除状态文件重置。
    STATE_FILE.parent.mkdir(parents=True, exist_ok=True)
    tmp = STATE_FILE.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.chmod(tmp, 0o644)
    os.replace(tmp, STATE_FILE)
    print(json.dumps({k: state[k] for k in ("cycleStart", "cycleEnd", "quotaBytes", "usedBytes", "remainingBytes", "usedPercent", "measuredAt")}, ensure_ascii=False))


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print("traffic_meter error:", type(exc).__name__, exc, file=sys.stderr)
        sys.exit(1)

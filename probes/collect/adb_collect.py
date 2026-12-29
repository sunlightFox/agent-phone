#!/usr/bin/env python3
"""Collect host-visible Android probe data through adb without fabricating guest state."""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from ipaddress import ip_address
from pathlib import Path
from typing import Callable, Optional, Sequence
from urllib.parse import urlparse


PERF_FIELDS = ["pair_id", "app_id", "side", "launch_type", "actor", "status", "measurement_complete", "duration_ms", "first_frame_ms", "frames_total", "frames_late", "scroll_seconds", "run_minutes", "crash_count", "anr_count", "order_index", "temp_c", "refresh_hz", "timestamp_iso", "failure_reason"]


def parse_launch_output(output: str) -> dict:
    status = re.search(r"(?m)^Status:\s*(\S+)", output)
    total = re.search(r"(?m)^TotalTime:\s*(\d+)", output)
    wait = re.search(r"(?m)^WaitTime:\s*(\d+)", output)
    raw_status = status.group(1).lower() if status else None
    duration = int(total.group(1)) if total else (int(wait.group(1)) if wait else None)
    if raw_status in {"timeout", "timed_out"}:
        result = "timeout"
    elif raw_status in {"ok", "success"} and duration is not None:
        result = "ok"
    else:
        result = "fail"
    missing = [name for name, found in (("Status", status), ("TotalTime/WaitTime", total or wait)) if not found]
    reason = None if result == "ok" else (";".join(missing) if missing else f"am_start_status={raw_status}")
    return {"status": result, "duration_ms": duration, "failure_reason": reason, "duration_source": "TotalTime" if total else "WaitTime" if wait else None}


def parse_gfxinfo(output: str) -> dict:
    total = re.search(r"(?im)^\s*Total frames rendered:\s*(\d+)", output)
    janky = re.search(r"(?im)^\s*Janky frames:\s*(\d+)", output)
    return {
        "frames_total": int(total.group(1)) if total else None,
        "frames_late": int(janky.group(1)) if janky else None,
        "source": "gfxinfo_janky",
        "frame_timeline_equivalent": False,
        "api_unavailable": [name for name, match in (("frames_total", total), ("frames_late", janky)) if not match],
    }


def _device_clock(output: str) -> Optional[datetime]:
    # Android date +%s,%z provides both the device epoch and its local offset.
    match = re.fullmatch(r"(\d+),([+-]\d{4})", output.strip())
    if match:
        try:
            offset = datetime.strptime(match.group(2), "%z").tzinfo
            return datetime.fromtimestamp(int(match.group(1)), offset)
        except (OverflowError, OSError, ValueError):
            pass
    return None


def _exit_timestamp(record: str, device_zone: Optional[timezone]) -> Optional[datetime]:
    match = re.search(
        r"(?i)\btimestamp\s*[=:]\s*(\d{13}|\d{10}|\d{4}-\d\d-\d\d[ T]\d\d:\d\d:\d\d"
        r"(?:\.\d+)?(?:Z|[+-]\d\d:?\d\d)?)(?=\s|[,)}]|$)", record)
    if not match:
        return None
    value = match.group(1)
    try:
        if value.isdigit():
            return datetime.fromtimestamp(int(value) / (1000 if len(value) == 13 else 1), timezone.utc)
        stamp = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if stamp.tzinfo is None:
            # dumpsys wall times are local to the device. Never assume the host zone.
            return stamp.replace(tzinfo=device_zone) if device_zone else None
        return stamp
    except (OverflowError, OSError, ValueError):
        return None


def parse_exit_info(output: str, run_minutes: Optional[float] = None, now: Optional[datetime] = None,
                    device_time: Optional[datetime] = None) -> dict:
    host_time = now or datetime.now(timezone.utc)
    end = device_time or host_time
    start = end - timedelta(minutes=run_minutes) if run_minutes is not None else None
    if device_time:
        skew = (device_time - host_time).total_seconds()
        note = f"Device clock end {end.isoformat()}, approximate device minus host clock skew {skew:+.3f}s."
    else:
        note = f"Host clock end {end.isoformat()}, device/host clock skew unknown. Device-local times without offset are unwindowed."

    # A timestamp belongs to one ApplicationExitInfo only. Some dumps omit headers.
    records = re.split(r"(?im)^\s*(?:Historical Process Exit\b|ApplicationExitInfo\b)", output)
    in_window, unwindowed = [], []
    timestamped = 0
    for record in records:
        reasons = list(re.finditer(r"(?i)\breason\s*[=:]\s*\(?(\d+|[A-Z_]+)", record))
        for index, reason in enumerate(reasons):
            # For flat dumps, consume only the timestamp preceding this reason.
            previous = reasons[index - 1].end() if index else 0
            entry = record if len(reasons) == 1 else record[previous:reason.start()]
            stamp = _exit_timestamp(entry, device_time.tzinfo if device_time else None)
            code = reason.group(1).upper()
            if stamp is None or start is None:
                unwindowed.append(code)
            else:
                timestamped += 1
                if start <= stamp <= end:
                    in_window.append(code)

    def counts(values: list[str]) -> tuple[int, int]:
        # ApplicationExitInfo.REASON_CRASH, REASON_CRASH_NATIVE and REASON_ANR.
        return (sum(code in {"4", "5", "CRASH", "CRASH_NATIVE", "NATIVE_CRASH"} for code in values),
                sum(code in {"6", "ANR"} for code in values))

    crashes, anrs = counts(in_window) if timestamped else (None, None)
    unknown_crashes, unknown_anrs = counts(unwindowed)
    if start is None:
        note += " No run_minutes window supplied."
    note += f" Visible history only, {len(unwindowed)} unwindowed entries excluded."
    return {
        "crash_count": crashes, "anr_count": anrs,
        "unwindowed_count": len(unwindowed), "unwindowed_crash_count": unknown_crashes,
        "unwindowed_anr_count": unknown_anrs, "evidence_note": note,
        "source": "adb_activity_exit_info_history" if timestamped or unwindowed else "adb_exit_info_unparsed",
        "api_unavailable": [] if timestamped else ["crash_count", "anr_count"],
    }


def _active_network_section(output: str, network_id: str) -> str:
    # Android uses both NetworkAgentInfo{network{101} ...} and [WIFI () - 101].
    # Stop before request capabilities or another agent, even if fields are missing.
    section = []
    for line in output.splitlines():
        header = re.match(r"(?i)^\s*(?:NetworkAgentInfo\b|(?:Network|netId)\b\s*[:={# ]*\d)", line)
        if header:
            if section:
                break
            identifier = re.search(r"(?i)\b(?:network|netId)\b\s*[:={# ]*(\d+)\b", line)
            if not identifier:
                identifier = re.search(r"(?i)NetworkAgentInfo\s*(?:\[[^]]*?-\s*|[:={# ]+)(\d+)\b", line)
            if identifier and identifier.group(1) == network_id:
                section.append(line)
        elif section:
            if re.match(r"(?i)^\s*(?:(?:Network\s*)?Requests?\b|NetworkAgentInfo\b|[A-Za-z ]+:\s*$)", line):
                break
            section.append(line)
    return "\n".join(section)


def _network_tokens(section: str, label: str, prefix: str) -> set[str]:
    # Inline nc{[ Transports: WIFI Capabilities: INTERNET&VALIDATED ... ]}.
    field = re.search(rf"\b{label}\s*[:=]\s*\[?([^\]\r\n}}]+?)(?=\s+\w+\s*[:=>]|[\]\r\n}}]|$)", section)
    if field:
        return {token.removeprefix(prefix) for token in re.findall(r"\b[A-Z][A-Z_0-9]*\b", field.group(1))}
    return set(re.findall(rf"\b{prefix}([A-Z_0-9]+)\b", section))


def parse_connectivity(output: str) -> dict:
    active = re.search(r"(?im)^[ \t]*Active default network\s*[:=][ \t]*(\d+)\b", output)
    network_id = active.group(1) if active else None
    section = _active_network_section(output, network_id) if network_id else ""
    transports = sorted(_network_tokens(section.upper(), "TRANSPORTS?", "TRANSPORT_"))
    capabilities = _network_tokens(section.upper(), "CAPABILITIES", "NET_CAPABILITY_")
    dns_match = re.search(r"(?i)\b(?:DnsAddresses|DNS servers?)\s*[:=]\s*\[?([^\]\r\n}]*)", section)
    dns = []
    if dns_match:
        for address in re.split(r"[,\s]+", dns_match.group(1)):
            try:
                dns.append(str(ip_address(address.lstrip("/"))))
            except ValueError:
                continue
    result = {
        "transports": transports or None,
        "dns_servers": dns or None,
        "validated": "VALIDATED" in capabilities if capabilities else None,
        "metered": "NOT_METERED" not in capabilities if capabilities else None,
        "roaming": "NOT_ROAMING" not in capabilities if capabilities else None,
        "vpn_active": ("VPN" in transports) if transports else None,
        "network_id": network_id,
    }
    result["api_unavailable"] = [field for field, value in result.items() if value is None] + [
        "private_dns_mode", "private_dns_hostname", "proxy", "dns_answers", "tls_version",
        "tls_cipher", "cert_sha256", "sni", "http_status", "server_observed_ip",
    ]
    return result


class AdbCollector:
    def __init__(self, runner: Callable[[list[str]], str]):
        self.runner = runner

    def call(self, *args: str) -> str:
        return self.runner(["adb", "shell", *args])

    def collect(self, kind: str, package: str, app_id: str, side: str, pair_id: str, endpoint_url: Optional[str] = None, order_index: Optional[int] = None, scroll_seconds: Optional[float] = None, run_minutes: Optional[float] = None, actor: Optional[str] = None) -> tuple[Optional[dict], Optional[dict]]:
        if actor not in {"manual", "agent"}:
            raise ValueError("--actor {manual,agent} is required for collection")
        if scroll_seconds is not None and scroll_seconds <= 0:
            raise ValueError("scroll_seconds must be positive")
        if run_minutes is not None and (not math.isfinite(run_minutes) or run_minutes <= 0):
            raise ValueError("run_minutes must be positive")
        host_time = datetime.now(timezone.utc)
        now = host_time.isoformat().replace("+00:00", "Z")
        common = {"pair_id": pair_id, "app_id": app_id, "side": side, "actor": actor, "timestamp_iso": now, "evidence_level": "L0_HOST", "guest_ownership": "unverified_by_adb" if side == "container" else "host_package"}
        if kind == "cold_launch":
            self.call("am", "force-stop", package)
            parsed = parse_launch_output(self.call("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", package))
            return ({**{field: None for field in PERF_FIELDS}, **common, **parsed, "launch_type": "cold_all", "measurement_complete": False, "first_frame_ms": None, "frames_total": None, "frames_late": None, "order_index": order_index, "source": "adb_am_start_W", "evidence_note": "am start -W measures system dispatch timing only; first-frame and interactive signals are unavailable", "api_unavailable": ["first_frame_ms", "frames_total", "frames_late", "scroll_seconds", "run_minutes", "crash_count", "anr_count"]}, None)
        if kind == "frames":
            parsed = parse_gfxinfo(self.call("dumpsys", "gfxinfo", package))
            row = {field: None for field in PERF_FIELDS}
            row.update({**common, "launch_type": "frame", "status": "ok" if parsed["frames_total"] is not None and parsed["frames_late"] is not None else "fail", "frames_total": parsed["frames_total"], "frames_late": parsed["frames_late"], "scroll_seconds": scroll_seconds, "order_index": order_index, "failure_reason": None if not parsed["api_unavailable"] else "missing:" + ",".join(parsed["api_unavailable"]), "source": parsed["source"], "evidence_note": "gfxinfo Janky frames is not FrameTimeline late-frame equivalent", "frame_timeline_equivalent": False})
            return row, None
        if kind == "crash_count":
            device_time = _device_clock(self.call("date", "+%s,%z"))
            parsed = parse_exit_info(self.call("dumpsys", "activity", "exit-info", package),
                                     run_minutes, host_time, device_time)
            failure = None
            if parsed["unwindowed_count"]:
                failure = "exit_info_unwindowed"
            elif parsed["api_unavailable"]:
                failure = "exit_info_unavailable"
            row = {field: None for field in PERF_FIELDS}
            row.update({**common, **parsed, "launch_type": "stability", "status": "fail" if failure else "ok",
                        "run_minutes": run_minutes, "order_index": order_index, "failure_reason": failure})
            return row, None
        if kind == "network":
            if not endpoint_url:
                raise ValueError("endpoint_url is required for network")
            host = urlparse(endpoint_url).hostname
            if urlparse(endpoint_url).scheme != "https" or not host:
                raise ValueError("endpoint_url must be HTTPS")
            parsed = parse_connectivity(self.call("dumpsys", "connectivity"))
            observation = {
                **common, **parsed, "probe_id": f"{pair_id}-{side}-adb", "endpoint_id": host,
                "dns_query_name": host, "dns_answers": None, "private_dns_mode": None,
                "private_dns_hostname": None, "proxy": None, "tls_version": None,
                "tls_cipher": None, "cert_sha256": None, "sni": None, "http_status": None,
                "server_observed_ip": None, "server_time_iso": None, "error": "endpoint_not_probed_via_adb",
                "nat_change_explained": False, "explanation_note": "", "source": "adb_dumpsys_connectivity",
                "evidence_note": "Partial connectivity observation only. No app HTTPS request. Cannot establish a paired verdict on its own.",
            }
            return None, observation
        raise ValueError("unknown kind")


def subprocess_runner(command: list[str]) -> str:
    result = subprocess.run(command, check=False, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return result.stdout + (f"\nADB_RETURN_CODE={result.returncode}" if result.returncode else "")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kind", choices=("cold_launch", "frames", "crash_count", "network"), required=True)
    parser.add_argument("--package", required=True)
    parser.add_argument("--app-id", required=True)
    parser.add_argument("--side", choices=("native", "container"), required=True)
    parser.add_argument("--actor", choices=("manual", "agent"), required=True, help="measurement actor; required for real collection")
    parser.add_argument("--pair-id", required=True)
    parser.add_argument("--endpoint-url")
    parser.add_argument("--order-index", type=int)
    parser.add_argument("--scroll-seconds", type=float)
    parser.add_argument("--run-minutes", type=float)
    parser.add_argument("--perf-csv", type=Path)
    parser.add_argument("--net-jsonl", type=Path)
    args = parser.parse_args(argv)
    try:
        perf, net = AdbCollector(subprocess_runner).collect(args.kind, args.package, args.app_id, args.side, args.pair_id, args.endpoint_url, args.order_index, args.scroll_seconds, args.run_minutes, args.actor)
    except (OSError, subprocess.CalledProcessError, ValueError) as exc:
        print(f"adb collection failed: {exc}", file=sys.stderr)
        return 2
    if perf is not None:
        path = args.perf_csv or Path("-")
        fields = PERF_FIELDS + ["source", "duration_source", "evidence_level", "guest_ownership", "evidence_note",
                                "frame_timeline_equivalent", "api_unavailable", "unwindowed_count",
                                "unwindowed_crash_count", "unwindowed_anr_count"]
        if str(path) == "-":
            writer = csv.DictWriter(sys.stdout, fieldnames=fields, extrasaction="ignore")
            writer.writeheader(); writer.writerow(perf)
        else:
            exists = path.exists() and path.stat().st_size > 0
            with path.open("a", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=fields, extrasaction="ignore")
                if not exists: writer.writeheader()
                writer.writerow(perf)
    if net is not None:
        line = json.dumps(net, sort_keys=True)
        if args.net_jsonl:
            with args.net_jsonl.open("a", encoding="utf-8") as handle: handle.write(line + "\n")
        else: print(line)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Combine existing performance and network probe verdicts with an evidence gate."""

from __future__ import annotations

import argparse
import json
import sys
from fractions import Fraction
from pathlib import Path
from typing import Any, Optional, Sequence

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "perf"))
sys.path.insert(0, str(ROOT / "net"))
import perf_probe
import net_probe


def read_meta(path: Optional[Path]) -> dict:
    if path is None:
        return {}
    with path.open(encoding="utf-8") as handle:
        value = json.load(handle)
    if not isinstance(value, dict):
        raise ValueError("meta JSON must be an object")
    return value


def build_report(perf_csv: Path, net_jsonl: Path, meta: dict) -> dict:
    perf_rows, perf_invalid = perf_probe.read_csv_rows(perf_csv)
    perf = perf_probe.build_report(perf_rows, perf_invalid, str(perf_csv))
    observations, servers, net_invalid = net_probe.read_jsonl(net_jsonl)
    network = net_probe.build_report(observations, servers, net_invalid, 60.0, str(net_jsonl))
    evidence = meta.get("evidence_level", meta.get("evidence", "UNKNOWN"))
    if not isinstance(evidence, str):
        evidence = "UNKNOWN"
    evidence = evidence.upper()
    is_l3 = evidence == "L3_XIAOMI14"
    if not is_l3:
        verdict, claim, code = "INSUFFICIENT_EVIDENCE", "NOT_CLAIMED", 2
    elif "FAIL" in (perf["overall_verdict"], network["overall_verdict"]):
        verdict, claim, code = "FAIL", "NOT_CLAIMED", 1
    elif perf["overall_verdict"] == "PASS" and network["overall_verdict"] in {"PASS", "PASS_WITH_EXPLAINED_EGRESS"}:
        verdict, claim, code = network["overall_verdict"], "CLAIMED", 0
    else:
        verdict, claim, code = "INSUFFICIENT_EVIDENCE", "NOT_CLAIMED", 2
    return {
        "evidence_level": evidence,
        "evidence_source": meta.get("source"),
        "device": meta.get("device"),
        "claim": claim,
        "redline_verdict": verdict,
        "exit_code": code,
        "evidence_banner": None if is_l3 else f"INSUFFICIENT EVIDENCE: {evidence} cannot establish Xiaomi 14 L3 redlines",
        "perf_report": perf,
        "network_report": network,
        "comparison_table": make_comparison_rows(perf, network),
        "paired_comparison_table": make_paired_comparison_table(perf, network),
    }


def _find_group(app: dict | None, actor: str, kind: str) -> dict | None:
    if not app:
        return None
    for key, value in app.get("launch_types", {}).items():
        if value.get("actor") == actor and (key == kind or key.startswith(kind + "@")):
            return value
    return None


def _delta(native: float | None, container: float | None) -> tuple[float | None, float | None]:
    if native is None or container is None:
        return None, None
    rate = float(100 * (Fraction(str(container)) / Fraction(str(native)) - 1)) if native != 0 else None
    return container - native, rate


def _pair_consistency(pairs: list[dict], app_id: str, actor: str, field: str) -> bool | str:
    selected = [p for p in pairs if p.get("app_id") == app_id and p.get("actor", "unknown") == actor]
    if not selected:
        return "INSUFFICIENT"
    categories = []
    for pair in selected:
        category = pair.get("comparisons", {}).get(field, {}).get("category")
        if category is None:
            category = pair.get("timing_comparisons", {}).get(field, {}).get("category")
        categories.append(category)
    if any(category in {"MISMATCH", "EXPLAINED"} for category in categories):
        return False
    return True if all(category == "MATCH" for category in categories) else "INSUFFICIENT"


def make_paired_comparison_table(perf: dict, network: dict) -> list[dict]:
    """One native/container row per app and actor. Missing cells stay explicit."""
    keys = set()
    for app_id, app in perf.get("apps", {}).items():
        for group in app.get("launch_types", {}).values():
            keys.add((app_id, group.get("actor", "unknown")))
    for app_id, actor_groups in network.get("timing_summary", {}).items():
        for actor in actor_groups:
            keys.add((app_id, actor))

    result = []
    for app_id, actor in sorted(keys):
        app = perf.get("apps", {}).get(app_id)
        cold = _find_group(app, actor, "cold_all") or _find_group(app, actor, "cold_guest")
        frame = _find_group(app, actor, "frame")
        stability = _find_group(app, actor, "stability")
        cold_sides = (cold or {}).get("sides", {})
        frame_sides = (frame or {}).get("sides", {})
        native_cold = cold_sides.get("native", {}).get("duration_ms", {}).get("p50")
        container_cold = cold_sides.get("container", {}).get("duration_ms", {}).get("p50")
        cold_delta, cold_rate = _delta(native_cold, container_cold)
        native_drop = frame_sides.get("native", {}).get("frame_drop_rate_percent")
        container_drop = frame_sides.get("container", {}).get("frame_drop_rate_percent")
        drop_delta, drop_rate = _delta(native_drop, container_drop)
        actor_timing = network.get("timing_summary", {}).get(app_id, {}).get(actor, {})
        native_timing = actor_timing.get("native", {})
        container_timing = actor_timing.get("container", {})
        native_dns = native_timing.get("dns_ms", {}).get("p50")
        container_dns = container_timing.get("dns_ms", {}).get("p50")
        dns_delta, dns_rate = _delta(native_dns, container_dns)
        native_ttfb = native_timing.get("https_ttfb_ms", {}).get("p50")
        container_ttfb = container_timing.get("https_ttfb_ms", {}).get("p50")
        ttfb_delta, ttfb_rate = _delta(native_ttfb, container_ttfb)
        network_pairs = [p for p in network.get("pairs", []) if p.get("app_id") == app_id and p.get("actor", "unknown") == actor]
        egress_categories = [p.get("comparisons", {}).get("server_observed_ip", {}).get("category") for p in network_pairs]
        egress_same = False if "MISMATCH" in egress_categories else (
            "INSUFFICIENT" if not network_pairs or any(category not in {"MATCH", "EXPLAINED"} for category in egress_categories) else
            "EXPLAINED" if "EXPLAINED" in egress_categories else True)
        network_type_same = _pair_consistency(network.get("pairs", []), app_id, actor, "network_type")
        timing_fields = ("dns_ms", "tcp_connect_ms", "tls_handshake_ms", "https_ttfb_ms", "https_total_ms", "total_ms")
        timing_categories = [
            pair.get("timing_comparisons", {}).get(field, {}).get("category")
            for pair in network_pairs for field in timing_fields
        ]
        missing_timing = not network_pairs or any(category not in {"MATCH", "MISMATCH"} for category in timing_categories)
        network_status = "INSUFFICIENT" if not network_pairs else (
            "FAIL" if any(p["verdict"] == "FAIL" for p in network_pairs) else
            "INSUFFICIENT" if any(p["verdict"] == "INSUFFICIENT" for p in network_pairs) else
            "PASS_WITH_EXPLAINED_EGRESS" if any(p["verdict"] == "PASS_WITH_EXPLAINED_EGRESS" for p in network_pairs) else "PASS")
        if missing_timing and network_status not in {"FAIL", "INSUFFICIENT"}:
            network_status = "INSUFFICIENT"
        stability_clean = None
        if stability:
            details = stability.get("details", {})
            stability_clean = bool(details.get("container_qualifying_runs")) and stability.get("verdict", {}).get("verdict") == "PASS"
        redline_parts = [
            (cold or {}).get("verdict", {}).get("verdict", "INSUFFICIENT"),
            (frame or {}).get("verdict", {}).get("verdict", "INSUFFICIENT"),
            (stability or {}).get("verdict", {}).get("verdict", "INSUFFICIENT"),
            network_status,
        ]
        if any(value == "FAIL" for value in redline_parts) or egress_same is False or network_type_same is False:
            redline = "FAIL"
        elif all(value in {"PASS", "PASS_WITH_EXPLAINED_EGRESS"} for value in redline_parts) and all(
            value is not None for value in (native_dns, container_dns, native_ttfb, container_ttfb)
        ) and egress_same in {True, "EXPLAINED"} and network_type_same is True:
            redline = "PASS_WITH_EXPLAINED_EGRESS" if "PASS_WITH_EXPLAINED_EGRESS" in redline_parts or egress_same == "EXPLAINED" else "PASS"
        else:
            redline = "INSUFFICIENT"

        def cell(value):
            return value if value is not None else "INSUFFICIENT"

        result.append({
            "app_id": app_id, "actor": actor,
            "native_cold_p50_ms": cell(native_cold), "container_cold_p50_ms": cell(container_cold),
            "cold_diff_ms": cell(cold_delta), "cold_diff_percent": cell(cold_rate),
            "native_drop_rate_percent": cell(native_drop), "container_drop_rate_percent": cell(container_drop),
            "drop_diff_pp": cell(drop_delta), "drop_diff_percent": cell(drop_rate),
            "native_dns_ms_p50": cell(native_dns), "container_dns_ms_p50": cell(container_dns),
            "dns_diff_ms": cell(dns_delta), "dns_diff_percent": cell(dns_rate),
            "native_https_ttfb_ms_p50": cell(native_ttfb), "container_https_ttfb_ms_p50": cell(container_ttfb),
            "https_ttfb_diff_ms": cell(ttfb_delta), "https_ttfb_diff_percent": cell(ttfb_rate),
            "egress_ip_consistent": egress_same, "network_type_consistent": network_type_same,
            "container_30m_zero_crash_anr": cell(stability_clean),
            "cold_status": redline_parts[0], "frame_status": redline_parts[1],
            "network_status": network_status, "redline_verdict": redline,
        })
    return result


def make_comparison_rows(perf: dict, network: dict) -> list[dict]:
    rows = []
    for app_id, app in perf["apps"].items():
        for kind, group in app["launch_types"].items():
            sides = group["sides"]
            native = sides["native"]
            container = sides["container"]
            launch_type, actor = kind.rsplit("@", 1) if "@" in kind else (kind, group.get("actor", "unknown"))
            rows.append({
                "kind": "perf", "app_id": app_id, "launch_type": launch_type, "actor": actor,
                "native_p50_ms": native["duration_ms"].get("p50"), "container_p50_ms": container["duration_ms"].get("p50"),
                "native_p95_ms": native["duration_ms"].get("p95"), "container_p95_ms": container["duration_ms"].get("p95"),
                "slowdown_percent": group["slowdown_percent"],
                "native_late_rate_percent": native["frame_drop_rate_percent"] if kind == "frame" else None,
                "container_late_rate_percent": container["frame_drop_rate_percent"] if kind == "frame" else None,
                "frame_difference_pp": group["details"].get("frame_difference_pp"),
                "native_crash_total": native["crash_count_total"], "container_crash_total": container["crash_count_total"],
                "native_anr_total": native["anr_count_total"], "container_anr_total": container["anr_count_total"],
                "verdict": group["verdict"]["verdict"],
            })
    for pair in network["pairs"]:
        for field, comparison in pair.get("comparisons", {}).items():
            rows.append({"kind": "network", "app_id": pair.get("app_id"), "actor": pair.get("actor", "unknown"), "pair_id": pair["pair_id"], "field": field, **comparison, "verdict": pair["verdict"]})
    return rows


def markdown_report(report: dict) -> str:
    lines = ["# Probe comparison report", "", f"**Evidence level:** `{report['evidence_level']}`", f"**Claim:** `{report['claim']}`", f"**Redline verdict:** `{report['redline_verdict']}`"]
    if report["evidence_banner"]:
        lines += ["", f"> **{report['evidence_banner']}**"]
    lines += ["", "## Paired native/container table", "", "Each row keeps one app and one actor together. `INSUFFICIENT` means the source measurement is missing. Timing deltas are descriptive because this lane has no separate latency threshold.", "", "| App | Actor | Cold native p50 ms | Cold container p50 ms | Cold diff ms / % | Drop native/container % | Drop diff pp / % | DNS native/container p50 ms | DNS diff ms / % | HTTPS TTFB native/container p50 ms | TTFB diff ms / % | Egress IP same | Network type same | 30m zero crash/ANR | Cold | Frames | Network | Redline |", "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|---|---|---|---|---|"]
    for row in report.get("paired_comparison_table", []):
        lines.append("| {app_id} | {actor} | {native_cold_p50_ms} | {container_cold_p50_ms} | {cold_diff_ms} / {cold_diff_percent} | {native_drop_rate_percent} / {container_drop_rate_percent} | {drop_diff_pp} / {drop_diff_percent} | {native_dns_ms_p50} / {container_dns_ms_p50} | {dns_diff_ms} / {dns_diff_percent} | {native_https_ttfb_ms_p50} / {container_https_ttfb_ms_p50} | {https_ttfb_diff_ms} / {https_ttfb_diff_percent} | {egress_ip_consistent} | {network_type_consistent} | {container_30m_zero_crash_anr} | {cold_status} | {frame_status} | {network_status} | {redline_verdict} |".format(**{key: show(value) for key, value in row.items()}))
    lines += ["", "## Performance and stability details", "", "| App | Launch type | Actor | Native p50/p95 ms | Container p50/p95 ms | Slowdown p50/p95 % | Late rate native/container | Frame difference pp | Crash native/container | ANR native/container | Verdict |", "|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|"]
    for row in report["comparison_table"]:
        if row["kind"] != "perf":
            continue
        lines.append("| {app_id} | {launch_type} | {actor} | {n50}/{n95} | {c50}/{c95} | {sp50}/{sp95} | {nr}/{cr} | {diff} | {nc}/{cc} | {na}/{ca} | {verdict} |".format(
            app_id=row["app_id"], launch_type=row["launch_type"], actor=row["actor"], n50=show(row["native_p50_ms"]), n95=show(row["native_p95_ms"]),
            c50=show(row["container_p50_ms"]), c95=show(row["container_p95_ms"]), sp50=show(row["slowdown_percent"].get("p50")), sp95=show(row["slowdown_percent"].get("p95")),
            nr=show(row["native_late_rate_percent"]), cr=show(row["container_late_rate_percent"]), diff=show(row["frame_difference_pp"]),
            nc=show(row["native_crash_total"]), cc=show(row["container_crash_total"]), na=show(row["native_anr_total"]), ca=show(row["container_anr_total"]), verdict=row["verdict"],
        ))
    lines += ["", "## Network field comparison", "", "| Pair | App | Actor | Field | Native | Container | Result | Pair verdict |", "|---|---|---|---|---|---|---|---|"]
    for row in report["comparison_table"]:
        if row["kind"] == "network":
            lines.append(f"| {row['pair_id']} | {row.get('app_id') or ''} | {row['actor']} | {row['field']} | {show(row.get('native'))} | {show(row.get('container'))} | {row['category']} | {row['verdict']} |")
    lines += ["", f"Performance sub-verdict: `{report['perf_report']['overall_verdict']}`. Network sub-verdict: `{report['network_report']['overall_verdict']}`.", ""]
    return "\n".join(lines)


def show(value: Any) -> str:
    if value is None:
        return "null"
    if isinstance(value, float):
        return f"{value:.2f}".rstrip("0").rstrip(".")
    if isinstance(value, (dict, list)):
        return json.dumps(value, ensure_ascii=False, sort_keys=True)
    return str(value)


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("perf_csv", type=Path)
    parser.add_argument("net_jsonl", type=Path)
    parser.add_argument("--meta", type=Path)
    parser.add_argument("--json", type=Path, required=True)
    parser.add_argument("--markdown", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        report = build_report(args.perf_csv, args.net_jsonl, read_meta(args.meta))
        args.json.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        args.markdown.write_text(markdown_report(report), encoding="utf-8")
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"collect report failed: {exc}", file=sys.stderr)
        return 2
    print(f"redline_verdict={report['redline_verdict']} claim={report['claim']} exit={report['exit_code']}")
    return report["exit_code"]


if __name__ == "__main__":
    raise SystemExit(main())

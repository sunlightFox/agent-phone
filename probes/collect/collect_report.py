#!/usr/bin/env python3
"""Combine existing performance and network probe verdicts with an evidence gate."""

from __future__ import annotations

import argparse
import json
import sys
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
    }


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
    lines += ["", "## Performance and stability", "", "| App | Launch type | Actor | Native p50/p95 ms | Container p50/p95 ms | Slowdown p50/p95 % | Late rate native/container | Frame difference pp | Crash native/container | ANR native/container | Verdict |", "|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|"]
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

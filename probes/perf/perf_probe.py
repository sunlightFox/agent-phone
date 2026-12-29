#!/usr/bin/env python3
"""Recompute same-device native/container performance comparisons from CSV."""

from __future__ import annotations

import argparse
import csv
import json
import math
from collections import Counter, defaultdict
from fractions import Fraction
from pathlib import Path
from typing import Any, Iterable, Sequence

Row = dict[str, Any]
SIDES = ("native", "container")
MIN_PAIRS = {"cold_guest": 20, "cold_all": 20, "hot": 30}
TIMED = {*MIN_PAIRS, "t2_desktop"}
LAUNCH_TYPES = TIMED | {"frame", "stability"}
STATUSES = {"ok", "fail", "timeout", "anr", "crash", "not_interactive", "not_recovered"}
COUNTERS = {"frames_total", "frames_late", "crash_count", "anr_count", "order_index"}
NETWORK_TIMINGS = {"dns_ms", "tcp_connect_ms", "tls_handshake_ms", "https_ttfb_ms", "https_total_ms", "total_ms"}
NUMBERS = COUNTERS | {
    "duration_ms", "first_frame_ms", "scroll_seconds", "run_minutes", "temp_c", "refresh_hz"
} | NETWORK_TIMINGS
REQUIRED = (NUMBERS - NETWORK_TIMINGS) | {
    "pair_id", "app_id", "side", "launch_type", "status", "timestamp_iso", "failure_reason"
}
PERCENTILES = (50, 95)
EXIT_CODES = {"PASS": 0, "FAIL": 1, "INSUFFICIENT": 2}


def nearest_rank(values: Iterable[float], percentile: float) -> float | None:
    """Select the 1-based rank ceil(p*n/100) in ascending order."""
    if not 0 < percentile <= 100:
        raise ValueError("percentile must be in (0, 100]")
    ordered = sorted(values)
    if not ordered:
        return None
    return ordered[math.ceil(percentile * len(ordered) / 100) - 1]


def distribution(values: list[float]) -> Row:
    return {"n": len(values), **{f"p{p}": nearest_rank(values, p) for p in PERCENTILES}}


def change(native: float | None, container: float | None) -> float | None:
    if not native or container is None:
        return None
    # Avoid binary subtraction error at exactly 20% on decimal measurements.
    return float(100 * (Fraction(str(container)) / Fraction(str(native)) - 1))


def parse_row(raw: Row, seen: set[tuple]) -> tuple[Row, list[str]]:
    row = raw.copy()  # Keep extra columns, including version and evidence identifiers.
    reasons = []
    for field in ("pair_id", "app_id", "side", "launch_type", "status"):
        row[field] = raw[field].strip()
    actor = raw.get("actor", "").strip() or "unknown"
    row["actor"] = actor
    if actor not in {"manual", "agent", "unknown"}:
        reasons.append(f"unknown actor {actor!r}")
    for field in ("pair_id", "app_id"):
        if not row[field]:
            reasons.append(f"{field} is empty")
    for field, allowed in (("side", SIDES), ("launch_type", LAUNCH_TYPES), ("status", STATUSES)):
        if row[field] not in allowed:
            reasons.append(f"unknown {field} {row[field]!r}")
    key = (row["pair_id"], row["side"], row["app_id"], row["launch_type"], row["actor"])
    if key in seen:
        reasons.append("duplicate pair_id+side+app_id+launch_type")
    seen.add(key)

    for field in sorted(NUMBERS):
        cell = raw.get(field, "").strip()
        row[field] = None
        if not cell:
            continue
        try:
            value = float(cell)
        except ValueError:
            reasons.append(f"{field} is not numeric")
            continue
        if not math.isfinite(value):
            reasons.append(f"{field} is not finite")
        elif value < 0:
            reasons.append(f"{field} is negative")
        elif field in COUNTERS and not value.is_integer():
            reasons.append(f"{field} must be an integer")
        else:
            row[field] = int(value) if field in COUNTERS else value

    total, late = row["frames_total"], row["frames_late"]
    if total is not None and late is not None and late > total:
        reasons.append("frames_late exceeds frames_total")
    if row["status"] == "ok":
        kind = row["launch_type"]
        if kind in TIMED and not row["duration_ms"]:
            reasons.append("ok launch requires positive duration_ms")
        if kind == "frame":
            if not total or late is None or not row["scroll_seconds"]:
                reasons.append("ok frame requires positive frames_total and scroll_seconds plus frames_late")
        if kind == "stability" and not row["run_minutes"]:
            reasons.append("ok stability requires positive run_minutes")
    return row, reasons


def read_csv_rows(path: Path) -> tuple[list[Row], list[Row]]:
    rows, invalid, seen = [], [], set()
    line = 1
    try:
        with path.open(encoding="utf-8-sig", newline="") as handle:
            reader = csv.reader(handle, strict=True)
            header = next(reader, [])
            missing = sorted(REQUIRED - set(header))
            if missing:
                return [], [{"line": 1, "reasons": ["missing required columns " + ", ".join(missing)]}]
            if len(header) != len(set(header)):
                return [], [{"line": 1, "reasons": ["duplicate column name"]}]
            while True:
                line = reader.line_num + 1
                cells = next(reader, None)
                if cells is None:
                    break
                if len(cells) != len(header):
                    invalid.append({"line": line, "reasons": ["cell count differs from header"], "row": cells})
                    continue
                raw = dict(zip(header, cells))
                row, reasons = parse_row(raw, seen)
                if reasons:
                    invalid.append({"line": line, "reasons": reasons, "row": raw})
                else:
                    rows.append(row)
    except (OSError, UnicodeError, csv.Error) as exc:
        invalid.append({"line": line, "reasons": [str(exc)]})
    return rows, invalid


def outcome(row: Row) -> str:
    """A positive incident counter cannot be hidden by an ok label."""
    if row["status"] != "ok":
        return row["status"]
    if row["crash_count"]:
        return "crash"
    if row["anr_count"]:
        return "anr"
    return "ok"


def side_summary(rows: list[Row]) -> Row:
    counts = Counter(outcome(r) for r in rows)
    ok = [r for r in rows if outcome(r) == "ok"]
    successes = counts.pop("ok", 0)
    total = sum(r["frames_total"] or 0 for r in ok)
    late = sum(r["frames_late"] or 0 for r in ok)
    summary = {
        "n_total": len(rows), "n_ok": successes, "n_fail": len(rows) - successes,
        "failure_breakdown": dict(counts),
        "failure_rate": (len(rows) - successes) / len(rows) if rows else None,
        "frames_total": total, "frames_late": late,
        "frame_drop_rate_percent": 100 * late / total if total else None,
    }
    for field in ("duration_ms", "first_frame_ms"):
        summary[field] = distribution([r[field] for r in ok if r[field] is not None])
    for field in ("crash_count", "anr_count"):
        values = [r[field] for r in rows if r[field] is not None]
        summary[field + "_total"] = sum(values) if values else None
        summary[field + "_missing"] = len(rows) - len(values)
    return summary


def paired_summary(rows: list[Row], warnings: list[Row]) -> Row:
    pairs = defaultdict(dict)
    for row in rows:
        pairs[row["pair_id"]][row["side"]] = row
    successful, unpaired, diffs = [], [], []
    for pair_id, pair in sorted(pairs.items()):
        if len(pair) != 2:
            unpaired.append(pair_id)
            continue
        native, container = pair["native"], pair["container"]
        for field, warning, limit in (
            ("refresh_hz", "refresh_hz_mismatch", 0),
            ("temp_c", "temperature_difference_gt_3C", 3),
        ):
            left, right = native[field], container[field]
            if left is not None and right is not None and abs(left - right) > limit:
                warnings.append({
                    "type": warning, "app_id": native["app_id"], "launch_type": native["launch_type"],
                    "pair_id": pair_id, "native": left, "container": right,
                })
        if outcome(native) != "ok" or outcome(container) != "ok":
            continue
        successful.append(pair_id)
        if native["launch_type"] in TIMED:
            left, right = native["duration_ms"], container["duration_ms"]
            diffs.append({"pair_id": pair_id, "ms": right - left, "percent": change(left, right)})
    return {
        "pair_id_count": len(pairs), "complete_pairs": len(pairs) - len(unpaired),
        "complete_ok_pairs": len(successful), "complete_pair_ids": successful,
        "unpaired_count": len(unpaired), "unpaired_ids": unpaired,
        "duration_diffs": diffs,
        "duration_diff_ms": distribution([d["ms"] for d in diffs]),
        "duration_diff_percent": distribution([d["percent"] for d in diffs]),
    }


def frame_details(by_side: dict[str, list[Row]], sides: Row) -> Row:
    qualified = {
        side: {r["pair_id"] for r in rows if outcome(r) == "ok" and r["scroll_seconds"] >= 60}
        for side, rows in by_side.items()
    }
    paired = qualified["native"] & qualified["container"]
    # Subtract exact rates before converting to percentage points.
    difference = None
    if all(sides[side]["frames_total"] for side in SIDES):
        native, container = (Fraction(sides[s]["frames_late"], sides[s]["frames_total"]) for s in SIDES)
        difference = float(100 * (container - native))
    return {
        "qualified_rounds_by_side": {s: len(ids) for s, ids in qualified.items()},
        "complete_qualified_pairs": len(paired), "complete_qualified_pair_ids": sorted(paired),
        "minimum_scroll_seconds": 60, "minimum_pairs": 5, "frame_difference_pp": difference,
        "frame_difference_threshold_pp": 5,
    }


def stability_details(rows: list[Row]) -> Row:
    long_runs = [r for r in rows if (r["run_minutes"] or 0) >= 30]
    clean = [
        r["pair_id"] for r in long_runs
        if outcome(r) == "ok" and r["crash_count"] == r["anr_count"] == 0
    ]
    return {
        "minimum_run_minutes": 30, "container_runs_at_least_30min": len(long_runs),
        "longest_container_minutes": max((r["run_minutes"] for r in rows if r["run_minutes"] is not None), default=None),
        "container_qualifying_runs": len(clean), "container_qualifying_pair_ids": clean,
    }


def evaluate(kind: str, sides: Row, pairs: Row, details: Row, slowdown: Row,
             warnings: list[Row]) -> tuple[str, str]:
    failures = sum(s["n_fail"] for s in sides.values())
    if kind == "t2_desktop":
        return ("FAIL", "desktop failure") if failures else ("REPORT_ONLY", "separate desktop timing")
    if kind == "stability":
        if not details["container_runs_at_least_30min"]:
            return "INSUFFICIENT", "requires a continuous 30-minute container run"
        if sides["container"]["n_fail"]:
            return "FAIL", "container failure, crash or ANR"
        if not details["container_qualifying_runs"]:
            return "INSUFFICIENT", "requires explicit zero crash and ANR counts"
        return "PASS", "clean continuous container run"

    minimum = details["minimum_pairs"]
    if pairs["complete_pairs"] < minimum:
        return "INSUFFICIENT", f"requires {minimum} complete pairs"
    if failures:
        return "FAIL", "failures present"
    if pairs["unpaired_count"]:
        return "INSUFFICIENT", "unpaired measurements in the comparison"
    if kind == "frame":
        if details["complete_qualified_pairs"] != pairs["complete_pairs"]:
            return "INSUFFICIENT", "each scroll round must last at least 60 seconds"
        if any(w["type"] == "refresh_hz_mismatch" for w in warnings):
            return "INSUFFICIENT", "paired refresh rates differ"
        if details["frame_difference_pp"] > details["frame_difference_threshold_pp"]:
            return "FAIL", "dropped-frame difference exceeds 5 percentage points"
        return "PASS", "dropped-frame difference within 5 percentage points"
    if any(value > details["slowdown_threshold_percent"] for value in slowdown.values()):
        return "FAIL", "duration p50 or p95 slowdown exceeds 20%"
    return "PASS", "duration p50 and p95 slowdowns within 20%"


def group_report(kind: str, rows: list[Row], warnings: list[Row]) -> Row:
    by_side = {side: [r for r in rows if r["side"] == side] for side in SIDES}
    sides = {s: side_summary(by_side[s]) for s in SIDES}
    group_warnings = []
    paired = paired_summary(rows, group_warnings)
    warnings.extend(group_warnings)
    slowdown = {
        key: change(sides["native"]["duration_ms"][key], sides["container"]["duration_ms"][key])
        for key in ("p50", "p95")
    }
    details = {}
    if kind in MIN_PAIRS:
        details = {"minimum_pairs": MIN_PAIRS[kind], "slowdown_threshold_percent": 20}
    elif kind == "frame":
        details = frame_details(by_side, sides)
    elif kind == "stability":
        details = stability_details(by_side["container"])
    verdict, reason = evaluate(kind, sides, paired, details, slowdown, group_warnings)
    if any(r["actor"] == "unknown" for r in rows):
        verdict, reason = "INSUFFICIENT", "actor_missing"
    return {
        "sides": sides, "paired": paired, "slowdown_percent": slowdown, "details": details,
        "verdict": {"verdict": verdict, "reason": reason},
    }


def aggregate(verdicts: Iterable[str]) -> str:
    scored = set(verdicts) - {"REPORT_ONLY"}
    if "FAIL" in scored:
        return "FAIL"
    return "PASS" if scored == {"PASS"} else "INSUFFICIENT"


def build_report(rows: list[Row], invalid: list[Row], input_name: str) -> Row:
    grouped = defaultdict(lambda: defaultdict(list))
    for row in rows:
        grouped[row["app_id"]][row["launch_type"] + "\0" + row["actor"]].append(row)
    apps, warnings = {}, []
    for app_id, groups in sorted(grouped.items()):
        results = {}
        counts_by_kind = Counter(composite.split("\0")[0] for composite in groups)
        for composite, values in sorted(groups.items()):
            kind, actor = composite.split("\0")
            result = group_report(kind, values, warnings)
            result["actor"] = actor
            results[f"{kind}@{actor}" if counts_by_kind[kind] > 1 else kind] = result
        apps[app_id] = {
            "launch_types": results,
            "verdict": aggregate(g["verdict"]["verdict"] for g in results.values()),
        }
    verdicts = [a["verdict"] for a in apps.values()]
    if invalid:
        verdicts.append("INSUFFICIENT")
    overall = aggregate(verdicts)
    return {
        "input": input_name, "percentile_method": "nearest-rank, sorted ascending, rank=ceil(p/100*n)",
        "valid_row_count": len(rows), "valid_rows": rows, "invalid_rows": invalid,
        "warnings": warnings, "apps": apps, "overall_verdict": overall, "exit_code": EXIT_CODES[overall],
    }


def text_report(report: Row) -> str:
    lines = [f"Overall {report['overall_verdict']} (exit {report['exit_code']})"]
    for item in report["invalid_rows"]:
        lines.append(f"Invalid CSV line {item['line']} — {', '.join(item['reasons'])}")
    for w in report["warnings"]:
        lines.append(f"Warning {w['app_id']}/{w['launch_type']}/{w['pair_id']} {w['type']} "
                     f"native={w['native']} container={w['container']}")
    for app_id, app in report["apps"].items():
        for kind, group in app["launch_types"].items():
            result = group["verdict"]
            lines.append(f"{app_id}/{kind} {result['verdict']} — {result['reason']}")
            for side, s in group["sides"].items():
                if not s["n_total"]:
                    continue
                lines.append(f"  {side} n_total={s['n_total']} n_ok={s['n_ok']} n_fail={s['n_fail']} "
                             f"failure_rate={s['failure_rate']:.2%} {s['failure_breakdown']}")
                if kind in TIMED:
                    lines.append(f"    duration_ms={s['duration_ms']} first_frame_ms={s['first_frame_ms']}")
                elif kind == "frame":
                    lines.append(f"    late/valid={s['frames_late']}/{s['frames_total']} "
                                 f"drop_percent={s['frame_drop_rate_percent']}")
                else:
                    lines.append(f"    crashes={s['crash_count_total']} ANRs={s['anr_count_total']}")
            pairs = group["paired"]
            if kind in MIN_PAIRS or kind == "frame":
                lines.append(f"  complete_ok_pairs={pairs['complete_ok_pairs']} unpaired={pairs['unpaired_count']}")
            if kind in TIMED:
                lines.append(f"  slowdown_percent={group['slowdown_percent']} "
                             f"paired_ms={pairs['duration_diff_ms']} paired_percent={pairs['duration_diff_percent']}")
            else:
                lines.append(f"  {group['details']}")
    return "\n".join(lines)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input_csv", type=Path)
    parser.add_argument("--json", dest="json_path", type=Path)
    parser.add_argument("--text", action="store_true", help="also print a human-readable summary")
    args = parser.parse_args(argv)
    rows, invalid = read_csv_rows(args.input_csv)
    report = build_report(rows, invalid, str(args.input_csv))
    if args.json_path:
        try:
            args.json_path.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
        except OSError as exc:
            parser.error(str(exc))
    if args.text or not args.json_path:
        print(text_report(report))
    return report["exit_code"]


if __name__ == "__main__":
    raise SystemExit(main())

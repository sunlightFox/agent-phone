#!/usr/bin/env python3
"""Compare paired native/container environment-signal observations.

Input is JSONL with one record per side (``native`` / ``container``) per
``pair_id``; see ``record-format.md``. Identifiers arrive pre-hashed from the
collector, so this tool never sees or prints raw device identifiers.

Field classes:

- ``must_match``: egress, DNS, transport, Wi-Fi, telephony operator, OAID,
  GAID, build identity, permission/appop state. A difference is a real
  environment inconsistency (FAIL); a missing value is INSUFFICIENT.
- ``scoped``: identifiers that are per-app/per-user by platform design
  (Android ID/SSAID, AAID). Both sides must present a well-formed value;
  different values are expected and reported as SCOPED_DIFFERENT, not FAIL.
  A missing/malformed value on either side is FAIL, because a native install
  always has one.
- ``presence``: container-side structural checks (system packages visible,
  host package not visible, installer known-or-unknown). Reported as
  MATCH/WARN/FAIL per field rule.

This tool only recomputes supplied observations. It never invents a value,
and a PASS says nothing about third-party risk-control acceptance.
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional

SIDES = {"native", "container"}

MUST_MATCH_FIELDS = [
    # egress / DNS / transport
    "server_observed_ip",
    "dns_servers",
    "dns_answers",
    "private_dns_mode",
    "private_dns_hostname_hash",
    "proxy",
    "transports",
    "validated",
    "metered",
    "roaming",
    "vpn_active",
    "capability_internet",
    "capability_not_restricted",
    "capability_not_suspended",
    "capability_not_vpn",
    "cleartext_permitted",
    "cleartext_policy_source",
    # Wi-Fi (hashes; redacted state must also agree)
    "wifi_ssid_hash",
    "wifi_bssid_hash",
    "wifi_mac_state",
    "wifi_ip_present",
    # telephony network identity (not subscriber/hardware identifiers)
    "network_operator",
    "sim_operator",
    "network_country_iso",
    "sim_country_iso",
    "phone_type",
    "imei_state",
    "imsi_state",
    # device-level advertising identifiers: same device, same value
    "oaid_hash",
    "gaid_hash",
    # build identity
    "build_model",
    "build_manufacturer",
    "build_fingerprint",
    "sdk_int",
    # permission / appop state for the probe's declared set
    "permission_states",
    "appop_states",
]

SCOPED_FIELDS = ["android_id_hash", "aaid_hash"]

# Fields compared as order-insensitive sets.
LIST_FIELDS = {"dns_servers", "dns_answers", "transports"}

OBS_REQUIRED = {"probe_id", "pair_id", "side", "app_id", "timestamp_iso"}


def parse_timestamp(value: Any) -> Optional[datetime]:
    if not isinstance(value, str) or not value.strip():
        return None
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def normalize(field: str, value: Any) -> Any:
    if field in LIST_FIELDS and isinstance(value, list):
        return sorted(str(v) for v in value)
    return value


def compare_must_match(field: str, native: Dict[str, Any], container: Dict[str, Any]) -> Dict[str, Any]:
    nv, cv = native.get(field), container.get(field)
    unavailable = set(native.get("api_unavailable") or []) | set(container.get("api_unavailable") or [])
    # Older records predate a field. They remain readable and are explicitly
    # marked as not collected. New records include every field in the schema.
    if field not in native and field not in container:
        return {"field": field, "verdict": "NOT_COLLECTED", "native": None,
                "container": None, "note": "field was absent from both records"}
    if nv is None or cv is None or field in unavailable:
        reason = "api_unavailable" if field in unavailable else "null value"
        return {"field": field, "verdict": "UNAVAILABLE", "native": nv,
                "container": cv, "note": reason}
    verdict = "MATCH" if normalize(field, nv) == normalize(field, cv) else "MISMATCH"
    basis = "equal normalized values" if verdict == "MATCH" else "normalized values differ"
    return {"field": field, "verdict": verdict, "native": nv, "container": cv,
            "note": basis}


def compare_scoped(field: str, native: Dict[str, Any], container: Dict[str, Any]) -> Dict[str, Any]:
    nv, cv = native.get(field), container.get(field)
    if field not in native and field not in container:
        return {"field": field, "verdict": "NOT_COLLECTED", "native": None,
                "container": None, "note": "field was absent from both records"}
    format_field = field.replace("_hash", "_format_ok")
    n_ok = native.get(format_field)
    c_ok = container.get(format_field)
    if nv is None or cv is None:
        # A native install always presents these; absence on either side is
        # an environment defect, not missing evidence.
        return {"field": field, "verdict": "MISMATCH", "native": nv, "container": cv,
                "note": "scoped identifier missing on one side"}
    if n_ok is False or c_ok is False:
        return {"field": field, "verdict": "MISMATCH", "native": nv, "container": cv,
                "note": "scoped identifier malformed on one side"}
    if nv == cv:
        return {"field": field, "verdict": "MATCH", "native": nv, "container": cv,
                "note": "same scoped value (native copy identity)"}
    return {"field": field, "verdict": "SCOPED_DIFFERENT", "native": nv, "container": cv,
            "note": "per-app/per-user by platform design"}


def compare_presence(native: Dict[str, Any], container: Dict[str, Any]) -> List[Dict[str, Any]]:
    rows: List[Dict[str, Any]] = []

    def row(field: str, verdict: str, note: str) -> None:
        rows.append({"field": field, "verdict": verdict,
                     "native": native.get(field), "container": container.get(field),
                     "note": note})

    def skip_if_absent(field: str) -> bool:
        if field not in native and field not in container:
            row(field, "NOT_COLLECTED", "field was absent from both records")
            return True
        return False

    n_sys, c_sys = native.get("system_package_count"), container.get("system_package_count")
    if skip_if_absent("system_package_count"):
        pass
    elif not isinstance(n_sys, int) or not isinstance(c_sys, int):
        row("system_package_count", "UNAVAILABLE", "system package count not collected")
    elif c_sys >= max(1, int(n_sys * 0.9)):
        row("system_package_count", "MATCH", "container sees the system package set")
    else:
        row("system_package_count", "MISMATCH",
            "container sees far fewer system packages than native")

    n_total, c_total = native.get("installed_package_count"), container.get("installed_package_count")
    if skip_if_absent("installed_package_count"):
        pass
    elif not isinstance(n_total, int) or not isinstance(c_total, int):
        row("installed_package_count", "UNAVAILABLE", "installed package count not collected")
    elif c_total >= 20:
        row("installed_package_count", "MATCH", "installed list is not near-empty")
    else:
        row("installed_package_count", "MISMATCH", "installed list is near-empty")

    host_visible = container.get("host_package_visible")
    if skip_if_absent("host_package_visible"):
        pass
    elif host_visible is None:
        row("host_package_visible", "UNAVAILABLE", "host visibility not collected")
    elif host_visible:
        row("host_package_visible", "MISMATCH", "container package leaks into guest package list")
    else:
        row("host_package_visible", "MATCH", "host package hidden from guest")

    n_inst, c_inst = native.get("installer_package"), container.get("installer_package")
    if skip_if_absent("installer_package"):
        pass
    elif n_inst is None and c_inst is None:
        row("installer_package", "MATCH", "installer unknown on both sides")
    elif n_inst == c_inst:
        row("installer_package", "MATCH", "same installer")
    elif c_inst is None:
        row("installer_package", "WARN",
            "guest installer unknown while native has one (truthful for guest-only install)")
    else:
        row("installer_package", "MISMATCH", "different installer identity")

    n_vend, c_vend = native.get("vending_present"), container.get("vending_present")
    if skip_if_absent("vending_present"):
        pass
    elif n_vend is None or c_vend is None:
        row("vending_present", "UNAVAILABLE", "Play presence not collected")
    elif n_vend == c_vend:
        row("vending_present", "MATCH", "Play presence agrees with reality")
    else:
        row("vending_present", "MISMATCH", "Play presence fabricated or hidden")

    # Container traces are evidence, rather than a parity target. The host
    # and guest are expected to have different private paths. Keep the values
    # in the diff so a missing or incorrectly mapped path is visible without
    # turning a real container path into a claimed host path.
    for field in ("container_trace", "guest_process_name", "guest_data_dir_shape"):
        if field not in native and field not in container:
            row(field, "NOT_COLLECTED", "field was absent from both records")
        elif container.get(field) in (None, "", {}, []):
            row(field, "UNAVAILABLE", "guest trace was not readable")
        else:
            row(field, "RECORDED", "diagnostic-only container evidence; no parity claim")
    return rows


def stability_rows(records: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """Scoped/device identifiers must be stable across rounds on each side."""
    rows = []
    by_side: Dict[str, List[Dict[str, Any]]] = defaultdict(list)
    for record in records:
        by_side[record["side"]].append(record)
    for side in sorted(by_side):
        side_records = sorted(by_side[side], key=lambda r: r.get("timestamp_iso") or "")
        if len(side_records) < 2:
            continue
        for field in SCOPED_FIELDS + ["oaid_hash"]:
            values = {r.get(field) for r in side_records if r.get(field) is not None}
            if len(values) > 1:
                rows.append({"field": f"{field}_stability_{side}", "verdict": "MISMATCH",
                             "native": None, "container": None,
                             "note": f"{field} changed across rounds on {side} side"})
            elif values:
                rows.append({"field": f"{field}_stability_{side}", "verdict": "MATCH",
                             "native": None, "container": None,
                             "note": f"{field} stable across {len(side_records)} rounds on {side}"})
    return rows


def evaluate(records: List[Dict[str, Any]], max_interval_seconds: float = 3600.0) -> Dict[str, Any]:
    errors: List[str] = []
    pairs: Dict[str, Dict[str, List[Dict[str, Any]]]] = defaultdict(lambda: defaultdict(list))
    for record in records:
        missing = OBS_REQUIRED - set(record)
        if missing:
            errors.append(f"record missing {sorted(missing)}: {record.get('probe_id')}")
            continue
        if record["side"] not in SIDES:
            errors.append(f"unknown side {record['side']!r}: {record.get('probe_id')}")
            continue
        pairs[record["pair_id"]][record["side"]].append(record)

    pair_reports = []
    overall = "PASS"
    if errors or not pairs:
        overall = "INSUFFICIENT"
    for pair_id in sorted(pairs):
        sides = pairs[pair_id]
        if "native" not in sides or "container" not in sides:
            pair_reports.append({"pair_id": pair_id, "verdict": "INSUFFICIENT",
                                 "fields": [], "note": "unpaired observation"})
            overall = "INSUFFICIENT" if overall == "PASS" else overall
            continue
        native = sorted(sides["native"], key=lambda r: r.get("timestamp_iso") or "")[0]
        container = sorted(sides["container"], key=lambda r: r.get("timestamp_iso") or "")[0]
        rows = [compare_must_match(f, native, container) for f in MUST_MATCH_FIELDS]
        rows += [compare_scoped(f, native, container) for f in SCOPED_FIELDS]
        rows += compare_presence(native, container)
        rows += stability_rows(sides["native"] + sides["container"])

        nt, ct = parse_timestamp(native.get("timestamp_iso")), parse_timestamp(container.get("timestamp_iso"))
        stale = nt is None or ct is None or abs((nt - ct).total_seconds()) > max_interval_seconds
        verdicts = {r["verdict"] for r in rows}
        if "MISMATCH" in verdicts:
            verdict = "FAIL"
        elif stale or "UNAVAILABLE" in verdicts:
            verdict = "INSUFFICIENT"
        elif "WARN" in verdicts or "SCOPED_DIFFERENT" in verdicts:
            verdict = "PASS_WITH_NOTES"
        else:
            verdict = "PASS"
        pair_reports.append({"pair_id": pair_id, "verdict": verdict,
                             "stale_pair": stale, "fields": rows})
        if verdict == "FAIL":
            overall = "FAIL"
        elif verdict == "INSUFFICIENT" and overall != "FAIL":
            overall = "INSUFFICIENT"
        elif verdict == "PASS_WITH_NOTES" and overall == "PASS":
            overall = "PASS_WITH_NOTES"

    return {"verdict": overall, "claim": "NOT_CLAIMED",
            "errors": errors, "pairs": pair_reports}


def load_records(path: Path) -> List[Dict[str, Any]]:
    records = []
    for line_no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line:
            continue
        try:
            records.append(json.loads(line))
        except json.JSONDecodeError as exc:
            raise ValueError(f"{path}:{line_no}: invalid JSON: {exc}") from exc
    return records


def render_text(report: Dict[str, Any]) -> str:
    lines = [f"signal probe verdict={report['verdict']} claim={report['claim']}"]
    for error in report["errors"]:
        lines.append(f"  ERROR {error}")
    for pair in report["pairs"]:
        lines.append(f"pair {pair['pair_id']}: {pair['verdict']}")
        for row in pair["fields"]:
            note = f" ({row['note']})" if row.get("note") else ""
            lines.append(f"  {row['field']:<28} {row['verdict']:<18} "
                         f"native={row['native']!r} container={row['container']!r}{note}")
    lines.append("PASS does not guarantee third-party risk-control acceptance.")
    return "\n".join(lines)


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="JSONL signal observations")
    parser.add_argument("--json", type=Path, help="write machine-readable report")
    parser.add_argument("--text", action="store_true", help="print text report")
    parser.add_argument("--max-interval-seconds", type=float, default=3600.0)
    args = parser.parse_args(argv)
    try:
        records = load_records(args.input)
    except (OSError, ValueError) as exc:
        print(f"signal_probe: {exc}", file=sys.stderr)
        return 2
    report = evaluate(records, args.max_interval_seconds)
    if args.json:
        args.json.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n",
                             encoding="utf-8")
    if args.text or not args.json:
        print(render_text(report))
    return {"PASS": 0, "PASS_WITH_NOTES": 0, "FAIL": 1}.get(report["verdict"], 2)


if __name__ == "__main__":
    raise SystemExit(main())

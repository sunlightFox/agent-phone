#!/usr/bin/env python3
"""Compare paired native/container network observations from JSONL.

This tool records and compares supplied observations.  It never supplies a
missing value, changes resolver or transport settings, or rewrites an
observation to make a pair pass.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple


SIDES = {"native", "container"}
LIST_FIELDS = {"dns_answers", "dns_servers", "transports"}
TIMING_FIELDS = {"dns_ms", "tcp_connect_ms", "tls_handshake_ms", "https_ttfb_ms", "https_total_ms", "total_ms"}
COMPARE_FIELDS = [
    "endpoint_id",
    "dns_query_name",
    "dns_answers",
    "dns_servers",
    "private_dns_mode",
    "private_dns_hostname",
    "network_id",
    "transports",
    "network_type",
    "validated",
    "metered",
    "roaming",
    "proxy",
    "vpn_active",
    "tls_version",
    "tls_cipher",
    "cert_sha256",
    "sni",
    "server_observed_ip",
]
OBS_REQUIRED = {"probe_id", "pair_id", "side", "app_id", "timestamp_iso"}
SERVER_FIELDS = {"server_observed_ip", "server_time_iso", "tls_version", "cert_sha256"}
APP_METADATA_ALIASES = {
    "probeId": "probe_id", "pairId": "pair_id", "appId": "app_id",
    "timestampIso": "timestamp_iso", "evidenceLevel": "evidence_level",
}
APP_NETWORK_ALIASES = {
    "networkId": "network_id", "transports": "transports", "validated": "validated",
    "metered": "metered", "roaming": "roaming", "vpn": "vpn_active",
    "dnsServers": "dns_servers", "privateDnsMode": "private_dns_mode",
    "privateDnsHostname": "private_dns_hostname", "httpProxy": "proxy",
    "host": "endpoint_id", "dnsAnswers": "dns_answers", "networkType": "network_type",
    "dnsMs": "dns_ms", "dnsError": "dns_error", "tcpConnectMs": "tcp_connect_ms",
    "tcpError": "tcp_error", "tlsHandshakeMs": "tls_handshake_ms", "tlsError": "tls_error",
    "httpsTtfbMs": "https_ttfb_ms", "httpsTotalMs": "https_total_ms", "totalMs": "total_ms",
    "httpStatus": "http_status", "tlsVersion": "tls_version", "tlsCipher": "tls_cipher",
    "certSha256": "cert_sha256", "exitIp": "server_observed_ip",
    "serverTimeIso": "server_time_iso", "serverObservedIpReason": "server_observed_ip_reason",
    "sni": "sni", "tlsSource": "tls_source", "error": "error",
}


def flatten_app_probe(value: Dict[str, Any]) -> Dict[str, Any]:
    """Read the app's nested camelCase tool result without inventing pairing IDs."""
    nested = value.get("network")
    if not isinstance(nested, dict):
        return value
    result = dict(value)
    result.pop("network", None)
    for source, target in APP_METADATA_ALIASES.items():
        if target not in result and source in result:
            result[target] = result[source]
    for source, target in APP_NETWORK_ALIASES.items():
        if target not in result and source in nested:
            result[target] = nested[source]
    if "dns_query_name" not in result and isinstance(nested.get("host"), str):
        result["dns_query_name"] = nested["host"]
    # App tool unavailable values are a field -> reason map. Convert only
    # network fields that this parser understands, keeping all values null.
    raw_unavailable = result.get("api_unavailable")
    unavailable = set(raw_unavailable) if isinstance(raw_unavailable, list) else set()
    reasons = result.get("unavailable")
    if isinstance(reasons, dict):
        reverse = {source: target for source, target in APP_NETWORK_ALIASES.items()}
        unavailable.update(reverse[field] for field in reasons if field in reverse)
    nested_unavailable = nested.get("api_unavailable")
    if isinstance(nested_unavailable, list):
        unavailable.update(nested_unavailable)
    if unavailable:
        result["api_unavailable"] = sorted(unavailable)
    return result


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


def _is_missing(value: Any) -> bool:
    return value is None


def _set_value(value: Any) -> set[str]:
    if not isinstance(value, list):
        return {json.dumps(value, sort_keys=True, separators=(",", ":"))}
    return {json.dumps(item, sort_keys=True, separators=(",", ":")) for item in value}


def _nearest_rank(values: List[float], percentile: int) -> Optional[float]:
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, (percentile * len(ordered) + 99) // 100 - 1)
    return ordered[index]


def read_jsonl(path: Path) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]], List[Dict[str, Any]]]:
    observations: List[Dict[str, Any]] = []
    server_records: List[Dict[str, Any]] = []
    invalid: List[Dict[str, Any]] = []
    try:
        handle = path.open("r", encoding="utf-8")
    except OSError as exc:
        return [], [], [{"line": 1, "reasons": [f"cannot read input: {exc}"]}]
    with handle:
        for line_number, line in enumerate(handle, 1):
            if not line.strip():
                continue
            try:
                value = json.loads(line)
            except json.JSONDecodeError as exc:
                invalid.append({"line": line_number, "reasons": [f"invalid JSON: {exc.msg}"]})
                continue
            if not isinstance(value, dict):
                invalid.append({"line": line_number, "reasons": ["JSON line must be an object"]})
                continue
            # probe-collector MCP returns sample/sample_json inside an
            # evidence envelope. Flatten only that measured sample object so
            # the same JSONL can be paired without hand-copying fields.
            if isinstance(value.get("sample"), dict):
                envelope = value
                value = dict(envelope["sample"])
                for field in ("evidence_level", "claim"):
                    if field in envelope:
                        value.setdefault(field, envelope[field])
            elif isinstance(value.get("sample_json"), str):
                try:
                    sample = json.loads(value["sample_json"])
                except json.JSONDecodeError:
                    sample = None
                if isinstance(sample, dict):
                    envelope = value
                    value = dict(sample)
                    for field in ("evidence_level", "claim"):
                        if field in envelope:
                            value.setdefault(field, envelope[field])
            value = flatten_app_probe(value)
            if value.get("record_type") == "server":
                reasons: List[str] = []
                if not isinstance(value.get("probe_id"), str) or not value.get("probe_id"):
                    reasons.append("server record requires probe_id")
                if "server_time_iso" in value and value.get("server_time_iso") is not None and parse_timestamp(value.get("server_time_iso")) is None:
                    reasons.append("server_time_iso is not a valid ISO timestamp")
                if reasons:
                    invalid.append({"line": line_number, "reasons": reasons, "record": value})
                else:
                    record = dict(value)
                    record["_line"] = line_number
                    server_records.append(record)
                continue
            reasons = []
            for field in OBS_REQUIRED:
                if field not in value or value[field] is None or (isinstance(value[field], str) and not value[field].strip()):
                    reasons.append(f"missing required field {field}")
            if value.get("side") not in SIDES:
                reasons.append(f"unknown side {value.get('side')!r}")
            if "timestamp_iso" in value and parse_timestamp(value.get("timestamp_iso")) is None:
                reasons.append("timestamp_iso is not a valid ISO timestamp")
            if "api_unavailable" in value and value["api_unavailable"] is not None and not isinstance(value["api_unavailable"], list):
                reasons.append("api_unavailable must be a list")
            for field in LIST_FIELDS:
                if field in value and value[field] is not None and not isinstance(value[field], list):
                    reasons.append(f"{field} must be a list or null")
            if "nat_change_explained" in value and value["nat_change_explained"] is not None and not isinstance(value["nat_change_explained"], bool):
                reasons.append("nat_change_explained must be boolean")
            if "http_status" in value and value["http_status"] is not None and not isinstance(value["http_status"], int):
                reasons.append("http_status must be an integer or null")
            if "network_type" in value and value["network_type"] is not None and not isinstance(value["network_type"], str):
                reasons.append("network_type must be a string or null")
            for field in TIMING_FIELDS:
                if field in value and value[field] is not None:
                    timing = value[field]
                    if isinstance(timing, bool) or not isinstance(timing, (int, float)) or not math.isfinite(timing) or timing < 0:
                        reasons.append(f"{field} must be a non-negative number or null")
            if reasons:
                invalid.append({"line": line_number, "reasons": reasons, "record": value})
                continue
            observation = dict(value)
            observation["actor"] = observation.get("actor") if observation.get("actor") in {"manual", "agent"} else "unknown"
            observation["_line"] = line_number
            observations.append(observation)
    return observations, server_records, invalid


def merge_server_records(observations: List[Dict[str, Any]], server_records: List[Dict[str, Any]]) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
    by_probe: Dict[str, List[Dict[str, Any]]] = defaultdict(list)
    for record in server_records:
        by_probe[record["probe_id"]].append(record)
    conflicts: List[Dict[str, Any]] = []
    merged: List[Dict[str, Any]] = []
    known_probe_ids = {o["probe_id"] for o in observations}
    for observation in observations:
        item = dict(observation)
        records = by_probe.get(observation["probe_id"], [])
        for record in records:
            for field in SERVER_FIELDS:
                if field not in record or record[field] is None:
                    continue
                old = item.get(field)
                if old is not None and old != record[field]:
                    conflicts.append({"probe_id": observation["probe_id"], "field": field, "observation_value": old, "server_value": record[field], "server_line": record.get("_line")})
                # A server value is authoritative for server-observed data and
                # the server TLS/certificate fields when supplied.
                item[field] = record[field]
        merged.append(item)
    for probe_id, records in by_probe.items():
        if probe_id not in known_probe_ids:
            conflicts.append({"probe_id": probe_id, "reason": "server record has no matching observation"})
    return merged, conflicts


def compare_field(native: Dict[str, Any], container: Dict[str, Any], field: str) -> Dict[str, Any]:
    unavailable = set(native.get("api_unavailable") or []) | set(container.get("api_unavailable") or [])
    left = native.get(field)
    right = container.get(field)
    if field in unavailable or _is_missing(left) or _is_missing(right):
        return {"category": "UNAVAILABLE", "native": left, "container": right}
    if field in LIST_FIELDS:
        category = "MATCH" if _set_value(left) == _set_value(right) else "MISMATCH"
    else:
        category = "MATCH" if left == right else "MISMATCH"
    return {"category": category, "native": left, "container": right}


def http_issue(observation: Dict[str, Any]) -> Optional[str]:
    error = observation.get("error")
    if isinstance(error, str) and error.strip():
        return "error is non-empty"
    status = observation.get("http_status")
    if not isinstance(status, int) or not 200 <= status <= 399:
        return "http_status is missing or outside 2xx-3xx"
    return None


def compare_pair(pair_id: str, observations: Sequence[Dict[str, Any]], max_interval_seconds: float, conflicts: Sequence[Dict[str, Any]]) -> Dict[str, Any]:
    by_side: Dict[str, List[Dict[str, Any]]] = defaultdict(list)
    for observation in observations:
        by_side[observation["side"]].append(observation)
    if len(by_side.get("native", [])) != 1 or len(by_side.get("container", [])) != 1:
        reason = "unpaired pair" if not by_side.get("native") or not by_side.get("container") else "duplicate side in pair"
        return {"pair_id": pair_id, "verdict": "INSUFFICIENT", "reason": reason, "observations_per_side": {k: len(v) for k, v in by_side.items()}}
    native = by_side["native"][0]
    container = by_side["container"][0]
    reasons: List[str] = []
    if native.get("app_id") != container.get("app_id"):
        reasons.append("app_id differs")
    probe_ids = {native.get("probe_id"), container.get("probe_id")}
    pair_conflicts = [c for c in conflicts if c.get("probe_id") in probe_ids and c.get("field")]
    if pair_conflicts:
        reasons.append("server record conflict")
    for observation in (native, container):
        issue = http_issue(observation)
        if issue:
            reasons.append(f"{observation['side']}: {issue}")
    native_time = parse_timestamp(native.get("timestamp_iso"))
    container_time = parse_timestamp(container.get("timestamp_iso"))
    interval = abs((container_time - native_time).total_seconds()) if native_time and container_time else None
    if interval is None:
        reasons.append("timestamp unavailable")
    elif interval > max_interval_seconds:
        reasons.append(f"stale_pair interval {interval:g}s exceeds {max_interval_seconds:g}s")
    comparisons = {field: compare_field(native, container, field) for field in COMPARE_FIELDS}
    timing_comparisons = {field: compare_field(native, container, field) for field in sorted(TIMING_FIELDS)}
    if (
        comparisons["server_observed_ip"]["category"] == "MISMATCH"
        and any(o.get("nat_change_explained") is True and isinstance(o.get("explanation_note"), str) and o["explanation_note"].strip() for o in (native, container))
    ):
        comparisons["server_observed_ip"]["category"] = "EXPLAINED"
        comparisons["server_observed_ip"]["explanation_note"] = next(o["explanation_note"] for o in (native, container) if o.get("nat_change_explained") is True and isinstance(o.get("explanation_note"), str) and o["explanation_note"].strip())

    categories = {item["category"] for item in comparisons.values()}
    if any(reason.startswith("server record conflict") or reason.endswith("error is non-empty") or "http_status" in reason or reason == "app_id differs" for reason in reasons):
        verdict = "FAIL"
    elif "MISMATCH" in categories:
        verdict = "FAIL"
        reasons.append("one or more compared fields mismatch")
    elif any(reason.startswith("stale_pair") for reason in reasons) or "UNAVAILABLE" in categories or "timestamp unavailable" in reasons or any(item["category"] == "UNAVAILABLE" for item in timing_comparisons.values()):
        verdict = "INSUFFICIENT"
        if any(item["category"] == "UNAVAILABLE" for item in timing_comparisons.values()):
            reasons.append("new timing fields are unavailable")
    elif "EXPLAINED" in categories:
        verdict = "PASS_WITH_EXPLAINED_EGRESS"
    else:
        verdict = "PASS"
    return {
        "pair_id": pair_id,
        "app_id": native.get("app_id"),
        "native_probe_id": native.get("probe_id"),
        "container_probe_id": container.get("probe_id"),
        "interval_seconds": interval,
        "max_interval_seconds": max_interval_seconds,
        "reasons": reasons,
        "comparisons": comparisons,
        "timing_comparisons": timing_comparisons,
        "verdict": verdict,
    }


def build_report(observations: List[Dict[str, Any]], server_records: List[Dict[str, Any]], invalid: List[Dict[str, Any]], max_interval_seconds: float, input_name: str) -> Dict[str, Any]:
    merged, conflicts = merge_server_records(observations, server_records)
    by_pair: Dict[str, List[Dict[str, Any]]] = defaultdict(list)
    duplicate_probe_ids: Dict[str, List[int]] = defaultdict(list)
    for observation in merged:
        by_pair[(observation["pair_id"], observation["actor"])].append(observation)
        duplicate_probe_ids[observation["probe_id"]].append(observation.get("_line", 0))
    for probe_id, lines in duplicate_probe_ids.items():
        if len(lines) > 1:
            invalid.append({"line": min(lines), "reasons": [f"duplicate probe_id {probe_id!r} on lines {lines}" ]})
    pairs = []
    for (pair_id, actor), pair_observations in sorted(by_pair.items()):
        pair = compare_pair(pair_id, pair_observations, max_interval_seconds, conflicts)
        pair["actor"] = actor
        if actor == "unknown":
            pair["verdict"] = "INSUFFICIENT"
            pair.setdefault("reasons", []).append("actor_missing")
        pairs.append(pair)
    verdicts = [p["verdict"] for p in pairs]
    if not pairs or invalid:
        overall = "INSUFFICIENT"
        exit_code = 2
    elif any(v == "FAIL" for v in verdicts):
        overall = "FAIL"
        exit_code = 1
    elif any(v == "INSUFFICIENT" for v in verdicts):
        overall = "INSUFFICIENT"
        exit_code = 2
    elif any(v == "PASS_WITH_EXPLAINED_EGRESS" for v in verdicts):
        overall = "PASS_WITH_EXPLAINED_EGRESS"
        exit_code = 0
    else:
        overall = "PASS"
        exit_code = 0
    timing_summary: Dict[str, Any] = {}
    timing_groups: Dict[Tuple[str, str, str], List[Dict[str, Any]]] = defaultdict(list)
    for observation in merged:
        timing_groups[(str(observation.get("app_id", "")), observation.get("actor", "unknown"), observation["side"])].append(observation)
    for (app_id, actor, side), values in sorted(timing_groups.items()):
        timing_summary.setdefault(app_id, {}).setdefault(actor, {})[side] = {
            field: {
                "n": len(samples := [o[field] for o in values if isinstance(o.get(field), (int, float)) and not isinstance(o.get(field), bool)]),
                "n_missing": len(values) - len(samples),
                "p50": _nearest_rank(samples, 50), "p95": _nearest_rank(samples, 95),
            }
            for field in sorted(TIMING_FIELDS)
        }
    return {
        "input": input_name,
        "max_interval_seconds": max_interval_seconds,
        "comparison_fields": COMPARE_FIELDS,
        "observations": merged,
        "server_records": server_records,
        "server_conflicts": conflicts,
        "invalid_lines": invalid,
        "pairs": pairs,
        "timing_summary": timing_summary,
        "overall_verdict": overall,
        "exit_code": exit_code,
    }


def text_report(report: Dict[str, Any]) -> str:
    lines = [f"Overall: {report['overall_verdict']} (exit {report['exit_code']})"]
    if report.get("invalid_lines"):
        for item in report["invalid_lines"]:
            lines.append(f"line {item['line']}: {'; '.join(item['reasons'])}")
    for pair in report.get("pairs", []):
        lines.append(f"{pair['pair_id']}: {pair['verdict']}" + (f" ({'; '.join(pair.get('reasons', []))})" if pair.get("reasons") else ""))
    return "\n".join(lines)


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input_jsonl", type=Path)
    parser.add_argument("--json", dest="json_path", type=Path)
    parser.add_argument("--max-interval-seconds", type=float, default=60.0)
    args = parser.parse_args(argv)
    if args.max_interval_seconds < 0:
        parser.error("--max-interval-seconds must be non-negative")
    observations, server_records, invalid = read_jsonl(args.input_jsonl)
    report = build_report(observations, server_records, invalid, args.max_interval_seconds, str(args.input_jsonl))
    if args.json_path:
        args.json_path.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    else:
        print(text_report(report))
    return int(report["exit_code"])


if __name__ == "__main__":
    sys.exit(main())

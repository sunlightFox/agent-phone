import json
import tempfile
import unittest
from pathlib import Path

from probes.net.net_probe import build_report, read_jsonl


def observation(probe, pair="pair", side="native", timestamp="2026-01-01T00:00:00Z", **changes):
    value = {
        "probe_id": probe,
        "pair_id": pair,
        "side": side,
        "actor": "manual",
        "app_id": "app",
        "timestamp_iso": timestamp,
        "endpoint_id": "endpoint",
        "dns_query_name": "service.example",
        "dns_answers": ["192.0.2.2", "192.0.2.1"],
        "dns_servers": ["192.0.2.53"],
        "private_dns_mode": "off",
        "private_dns_hostname": "off",
        "network_id": "network-1",
        "transports": ["WIFI"],
        "network_type": "WIFI",
        "validated": True,
        "metered": False,
        "roaming": False,
        "proxy": "DIRECT",
        "vpn_active": False,
        "tls_version": "TLSv1.3",
        "tls_cipher": "TLS_AES_128_GCM_SHA256",
        "cert_sha256": "cert-hash",
        "sni": "service.example",
        "http_status": 200,
        "dns_ms": 12,
        "tcp_connect_ms": 8,
        "tls_handshake_ms": 18,
        "https_ttfb_ms": 31,
        "https_total_ms": 44,
        "total_ms": 72,
        "server_observed_ip": "198.51.100.1",
        "server_time_iso": "2026-01-01T00:00:01Z",
        "error": "",
        "api_unavailable": [],
        "nat_change_explained": False,
        "explanation_note": "",
    }
    value.update(changes)
    return value


def run_records(records, max_interval=60):
    directory = tempfile.TemporaryDirectory()
    path = Path(directory.name) / "input.jsonl"
    with path.open("w") as handle:
        for record in records:
            if isinstance(record, str):
                handle.write(record + "\n")
            else:
                handle.write(json.dumps(record) + "\n")
    observations, servers, invalid = read_jsonl(path)
    report = build_report(observations, servers, invalid, max_interval, str(path))
    return directory, report


class NetProbeTests(unittest.TestCase):
    def test_probe_collect_sample_envelope_is_flattened_without_claim_promotion(self):
        sample = observation("envelope-native")
        sample.update({"dns_ms": 12, "tcp_connect_ms": 8, "tls_handshake_ms": 18,
                       "https_ttfb_ms": 31, "https_total_ms": 44, "total_ms": 72})
        envelope = {"sample": sample, "sample_json": json.dumps(sample),
                    "evidence_level": "L0_HOST", "claim": "NOT_CLAIMED"}
        container = observation("envelope-container", side="container")
        container.update({"dns_ms": 12, "tcp_connect_ms": 8, "tls_handshake_ms": 18,
                          "https_ttfb_ms": 31, "https_total_ms": 44, "total_ms": 72})
        directory, report = run_records([envelope, {"sample_json": json.dumps(container),
                                                    "evidence_level": "L0_HOST", "claim": "NOT_CLAIMED"}])
        try:
            self.assertEqual([], report["invalid_lines"])
            self.assertEqual("PASS", report["pairs"][0]["verdict"])
            self.assertEqual("NOT_CLAIMED", report["observations"][0]["claim"])
        finally:
            directory.cleanup()

    def test_nested_app_camel_case_network_is_flattened_when_pair_metadata_is_supplied(self):
        app_result = {
            "probeId": "app-probe-native", "pairId": "app-pair", "side": "native",
            "actor": "agent", "appId": "app", "timestampIso": "2026-01-01T00:00:00Z",
            "claim": "NOT_CLAIMED", "evidenceLevel": "UNKNOWN",
            "network": {
                "host": "service.example", "dnsAnswers": ["192.0.2.1"],
                "dnsMs": 12, "tcpConnectMs": 8, "tlsHandshakeMs": 18,
                "httpsTtfbMs": 31, "httpsTotalMs": 44, "totalMs": 72,
                "httpStatus": 200, "networkType": "WIFI", "transports": ["WIFI"],
                "exitIp": "198.51.100.1", "error": "",
            },
        }
        directory, report = run_records([app_result])
        try:
            self.assertEqual([], report["invalid_lines"])
            parsed = report["observations"][0]
            self.assertEqual("app-pair", parsed["pair_id"])
            self.assertEqual("service.example", parsed["dns_query_name"])
            self.assertEqual(12, parsed["dns_ms"])
            self.assertEqual(31, parsed["https_ttfb_ms"])
            self.assertEqual("198.51.100.1", parsed["server_observed_ip"])
            self.assertEqual("NOT_CLAIMED", parsed["claim"])
        finally:
            directory.cleanup()

    def test_nested_app_network_does_not_invent_missing_pair_metadata(self):
        directory, report = run_records([{"network": {"dnsMs": 12, "httpsTtfbMs": 31}}])
        try:
            self.assertEqual(1, len(report["invalid_lines"]))
            self.assertTrue(any("pair_id" in reason for reason in report["invalid_lines"][0]["reasons"]))
        finally:
            directory.cleanup()

    def test_new_timing_fields_parse_summarize_and_missing_legacy_fields_cap(self):
        records = [observation("n"), observation("c", side="container", dns_ms=14, https_ttfb_ms=39)]
        directory, report = run_records(records)
        try:
            self.assertEqual(12, report["timing_summary"]["app"]["manual"]["native"]["dns_ms"]["p50"])
            self.assertEqual(14, report["timing_summary"]["app"]["manual"]["container"]["dns_ms"]["p50"])
            self.assertEqual("PASS", report["pairs"][0]["verdict"])
            self.assertEqual("MATCH", report["pairs"][0]["comparisons"]["network_type"]["category"])
        finally:
            directory.cleanup()
        old_native = observation("old-n")
        old_container = observation("old-c", side="container")
        for record in (old_native, old_container):
            for field in ("dns_ms", "tcp_connect_ms", "tls_handshake_ms", "https_ttfb_ms", "https_total_ms", "total_ms"):
                record.pop(field)
        directory, report = run_records([old_native, old_container])
        try:
            self.assertEqual("INSUFFICIENT", report["pairs"][0]["verdict"])
            self.assertIn("new timing fields are unavailable", report["pairs"][0]["reasons"])
        finally:
            directory.cleanup()

    def test_invalid_timing_is_rejected_and_network_type_mismatch_fails(self):
        directory, report = run_records([observation("n", dns_ms="fast"), observation("c", side="container")])
        try:
            self.assertTrue(report["invalid_lines"])
            self.assertIn("dns_ms must be a non-negative number or null", report["invalid_lines"][0]["reasons"])
        finally:
            directory.cleanup()
        directory, report = run_records([observation("n"), observation("c", side="container", network_type="CELLULAR")])
        try:
            self.assertEqual("MISMATCH", report["pairs"][0]["comparisons"]["network_type"]["category"])
            self.assertEqual("FAIL", report["pairs"][0]["verdict"])
        finally:
            directory.cleanup()

    def test_actor_is_part_of_pair_key_and_unknown_is_insufficient(self):
        directory, report = run_records([observation("n", actor="manual"), observation("c", side="container", actor="agent")])
        try:
            self.assertEqual(2, len(report["pairs"]))
            self.assertTrue(all(pair["verdict"] == "INSUFFICIENT" for pair in report["pairs"]))
        finally: directory.cleanup()

    def test_missing_actor_pair_is_unknown_and_cannot_pass(self):
        native=observation("n"); container=observation("c", side="container")
        native.pop("actor"); container.pop("actor")
        directory,report=run_records([native,container])
        try:
            self.assertEqual("unknown",report["pairs"][0]["actor"])
            self.assertEqual("INSUFFICIENT",report["pairs"][0]["verdict"])
            self.assertIn("actor_missing",report["pairs"][0]["reasons"])
        finally: directory.cleanup()

    def test_full_match_pass(self):
        directory, report = run_records([
            observation("n", timestamp="2026-01-01T00:00:00Z"),
            observation("c", side="container", timestamp="2026-01-01T00:00:05Z"),
        ])
        try:
            self.assertEqual(report["pairs"][0]["verdict"], "PASS")
            self.assertEqual(report["overall_verdict"], "PASS")
            self.assertEqual(report["exit_code"], 0)
        finally:
            directory.cleanup()

    def test_dns_answer_order_is_insensitive(self):
        directory, report = run_records([
            observation("n"),
            observation("c", side="container", dns_answers=["192.0.2.1", "192.0.2.2"]),
        ])
        try:
            self.assertEqual(report["pairs"][0]["comparisons"]["dns_answers"]["category"], "MATCH")
            self.assertEqual(report["pairs"][0]["verdict"], "PASS")
        finally:
            directory.cleanup()

    def test_egress_mismatch_fails(self):
        directory, report = run_records([
            observation("n", server_observed_ip="198.51.100.1"),
            observation("c", side="container", server_observed_ip="198.51.100.2"),
        ])
        try:
            self.assertEqual(report["pairs"][0]["comparisons"]["server_observed_ip"]["category"], "MISMATCH")
            self.assertEqual(report["pairs"][0]["verdict"], "FAIL")
            self.assertEqual(report["exit_code"], 1)
        finally:
            directory.cleanup()

    def test_explained_nat_has_distinct_verdict(self):
        directory, report = run_records([
            observation("n", server_observed_ip="198.51.100.1", nat_change_explained=True, explanation_note="carrier NAT changed during paired round"),
            observation("c", side="container", server_observed_ip="198.51.100.2"),
        ])
        try:
            self.assertEqual(report["pairs"][0]["comparisons"]["server_observed_ip"]["category"], "EXPLAINED")
            self.assertEqual(report["pairs"][0]["verdict"], "PASS_WITH_EXPLAINED_EGRESS")
            self.assertEqual(report["overall_verdict"], "PASS_WITH_EXPLAINED_EGRESS")
            self.assertEqual(report["exit_code"], 0)
        finally:
            directory.cleanup()

    def test_unavailable_field_is_insufficient(self):
        directory, report = run_records([
            observation("n"),
            observation("c", side="container", api_unavailable=["network_id"]),
        ])
        try:
            self.assertEqual(report["pairs"][0]["comparisons"]["network_id"]["category"], "UNAVAILABLE")
            self.assertEqual(report["pairs"][0]["verdict"], "INSUFFICIENT")
            self.assertEqual(report["exit_code"], 2)
        finally:
            directory.cleanup()

    def test_stale_pair(self):
        directory, report = run_records([
            observation("n", timestamp="2026-01-01T00:00:00Z"),
            observation("c", side="container", timestamp="2026-01-01T00:02:00Z"),
        ], max_interval=60)
        try:
            self.assertEqual(report["pairs"][0]["verdict"], "INSUFFICIENT")
            self.assertTrue(any("stale_pair" in reason for reason in report["pairs"][0]["reasons"]))
        finally:
            directory.cleanup()

    def test_server_record_merge_and_conflict(self):
        records = [
            observation("n", server_observed_ip="198.51.100.1"),
            observation("c", side="container", server_observed_ip="198.51.100.1"),
            {"record_type": "server", "probe_id": "n", "server_observed_ip": "198.51.100.2", "tls_version": "TLSv1.3", "cert_sha256": "cert-hash"},
        ]
        directory, report = run_records(records)
        try:
            self.assertEqual(report["observations"][0]["server_observed_ip"], "198.51.100.2")
            self.assertTrue(report["server_conflicts"])
            self.assertEqual(report["pairs"][0]["verdict"], "FAIL")
        finally:
            directory.cleanup()

    def test_invalid_json_line_number(self):
        directory, report = run_records([
            observation("n"),
            "{ definitely not json",
            observation("c", side="container"),
        ])
        try:
            self.assertEqual(report["invalid_lines"][0]["line"], 2)
            self.assertEqual(report["exit_code"], 2)
        finally:
            directory.cleanup()

    def test_transport_mismatch_fails(self):
        directory, report = run_records([
            observation("n", transports=["WIFI"]),
            observation("c", side="container", transports=["CELLULAR"]),
        ])
        try:
            self.assertEqual(report["pairs"][0]["comparisons"]["transports"]["category"], "MISMATCH")
            self.assertEqual(report["pairs"][0]["verdict"], "FAIL")
        finally:
            directory.cleanup()


if __name__ == "__main__":
    unittest.main()

import copy
import json
import unittest
from pathlib import Path

import signal_probe

EXAMPLE = Path(__file__).with_name("example_synthetic.jsonl")


def load_example():
    return [json.loads(line) for line in EXAMPLE.read_text().splitlines() if line.strip()]


class SignalProbeTest(unittest.TestCase):
    def test_synthetic_pair_passes_with_notes(self):
        report = signal_probe.evaluate(load_example())
        self.assertEqual(report["verdict"], "PASS_WITH_NOTES")
        self.assertEqual(report["claim"], "NOT_CLAIMED")
        fields = {row["field"]: row["verdict"] for row in report["pairs"][0]["fields"]}
        self.assertEqual(fields["android_id_hash"], "SCOPED_DIFFERENT")
        self.assertEqual(fields["oaid_hash"], "MATCH")
        self.assertEqual(fields["installer_package"], "WARN")

    def test_egress_mismatch_fails(self):
        records = load_example()
        records[1]["server_observed_ip"] = "203.0.113.99"
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "FAIL")

    def test_missing_android_id_fails_not_insufficient(self):
        records = load_example()
        records[1]["android_id_hash"] = None
        report = signal_probe.evaluate(records)
        self.assertEqual(report["verdict"], "FAIL")

    def test_missing_oaid_is_insufficient(self):
        records = load_example()
        records[1]["oaid_hash"] = None
        records[1]["api_unavailable"] = ["oaid_hash"]
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "INSUFFICIENT")

    def test_near_empty_package_list_fails(self):
        records = load_example()
        records[1]["installed_package_count"] = 3
        records[1]["system_package_count"] = 2
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "FAIL")

    def test_host_package_leak_fails(self):
        records = load_example()
        records[1]["host_package_visible"] = True
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "FAIL")

    def test_fabricated_vending_fails(self):
        records = load_example()
        records[1]["vending_present"] = True
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "FAIL")

    def test_unstable_android_id_across_rounds_fails(self):
        records = load_example()
        second = copy.deepcopy(records[1])
        second["probe_id"] = "sig-1-container-2"
        second["timestamp_iso"] = "2026-12-29T22:05:00+08:00"
        second["android_id_hash"] = "androidid999"
        records.append(second)
        report = signal_probe.evaluate(records)
        self.assertEqual(report["verdict"], "FAIL")
        fields = {row["field"]: row["verdict"] for row in report["pairs"][0]["fields"]}
        self.assertEqual(fields["android_id_hash_stability_container"], "MISMATCH")

    def test_unpaired_is_insufficient(self):
        records = load_example()[:1]
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "INSUFFICIENT")

    def test_permission_state_mismatch_fails(self):
        records = load_example()
        records[1]["permission_states"] = {"android.permission.INTERNET": False}
        self.assertEqual(signal_probe.evaluate(records)["verdict"], "FAIL")

    def test_new_cleartext_fields_are_compared_when_collected(self):
        records = load_example()
        for record in records:
            record["cleartext_permitted"] = False
            record["cleartext_policy_source"] = "NetworkSecurityPolicy"
            record["capability_internet"] = True
        report = signal_probe.evaluate(records)
        rows = {row["field"]: row for row in report["pairs"][0]["fields"]}
        self.assertEqual(rows["cleartext_permitted"]["verdict"], "MATCH")
        self.assertEqual(rows["cleartext_permitted"]["note"], "equal normalized values")

    def test_container_trace_is_recorded_without_parity_claim(self):
        records = load_example()
        records[1]["container_trace"] = {"pid": 123, "paths": ["/guest/data"]}
        report = signal_probe.evaluate(records)
        rows = {row["field"]: row for row in report["pairs"][0]["fields"]}
        self.assertEqual(rows["container_trace"]["verdict"], "RECORDED")
        self.assertEqual(report["verdict"], "PASS_WITH_NOTES")


if __name__ == "__main__":
    unittest.main()

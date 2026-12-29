import csv
import json
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

from adb_collect import PERF_FIELDS, AdbCollector, parse_connectivity, parse_exit_info, parse_gfxinfo, parse_launch_output
from collect_report import build_report, markdown_report, perf_probe


FIXTURES = Path(__file__).parent / "fixtures"
PERF_EXAMPLE = FIXTURES.parents[1] / "perf" / "example_synthetic.csv"
NET_EXAMPLE = FIXTURES.parents[1] / "net" / "example_synthetic.jsonl"


class ParseTests(unittest.TestCase):
    def test_synthetic_fixtures_parse_and_preserve_source(self):
        launch = parse_launch_output((FIXTURES / "launch_synthetic.txt").read_text())
        self.assertEqual(("ok", 1000, "TotalTime"), (launch["status"], launch["duration_ms"], launch["duration_source"]))
        frames = parse_gfxinfo((FIXTURES / "gfxinfo_synthetic.txt").read_text())
        self.assertEqual((100, 4, "gfxinfo_janky", False), (frames["frames_total"], frames["frames_late"], frames["source"], frames["frame_timeline_equivalent"]))
        exits = parse_exit_info((FIXTURES / "exit_info_synthetic.txt").read_text(), run_minutes=30)
        self.assertEqual((None, None), (exits["crash_count"], exits["anr_count"]))
        self.assertEqual((1, 1), (exits["unwindowed_crash_count"], exits["unwindowed_anr_count"]))
        network = parse_connectivity((FIXTURES / "connectivity_synthetic.txt").read_text())
        self.assertEqual(["WIFI"], network["transports"])
        self.assertEqual(["192.0.2.53", "192.0.2.54"], network["dns_servers"])
        self.assertEqual((True, False, False), (network["validated"], network["metered"], network["roaming"]))
        self.assertIn("http_status", network["api_unavailable"])

    def test_active_wifi_does_not_inherit_cellular_or_vpn_fields(self):
        output = (FIXTURES / "connectivity_multi_synthetic.txt").read_text()
        network = parse_connectivity(output)
        # 101 has only INTERNET and NOT_ROAMING. 1101 and 102 are validated and unmetered.
        self.assertEqual("101", network["network_id"])
        self.assertEqual(["WIFI"], network["transports"])
        self.assertEqual(["192.0.2.53", "2001:db8::53"], network["dns_servers"])
        self.assertEqual((False, True, False, False),
                         tuple(network[key] for key in ("validated", "metered", "roaming", "vpn_active")))
        self.assertNotIn("validated", network["api_unavailable"])

    def test_missing_network_section_or_id_never_falls_back_to_dump(self):
        output = (FIXTURES / "connectivity_multi_synthetic.txt").read_text()
        for dump in (output.replace("network: 101", "network: 10"), output.split("\n", 1)[1],
                     "Active default network: 101\nTransports: WIFI\nCapabilities: VALIDATED"):
            with self.subTest(dump=dump):
                result = parse_connectivity(dump)
                for key in ("transports", "dns_servers", "validated", "metered", "roaming", "vpn_active"):
                    self.assertIsNone(result[key])
                    self.assertIn(key, result["api_unavailable"])

    def test_exit_window_and_device_clock_skew(self):
        output = (FIXTURES / "exit_info_window_synthetic.txt").read_text()
        host = datetime.fromisoformat("2026-01-01T00:29:50+00:00")
        device = datetime.fromisoformat("2026-01-01T08:30:00+08:00")
        # [08:00, 08:30] includes #1, #2 and #3. #0 and #4 miss by one ms each.
        exits = parse_exit_info(output, 30, host, device)
        self.assertEqual((2, 1), (exits["crash_count"], exits["anr_count"]))
        self.assertEqual((2, 1, 1), (exits["unwindowed_count"], exits["unwindowed_crash_count"],
                                     exits["unwindowed_anr_count"]))
        self.assertIn("+10.000s", exits["evidence_note"])
        self.assertIn("unwindowed", exits["evidence_note"])
        short = parse_exit_info(output, 5, host, device)
        self.assertEqual((0, 1), (short["crash_count"], short["anr_count"]))
        missing = parse_exit_info(output, now=host, device_time=device)
        self.assertIsNone(missing["crash_count"])
        self.assertEqual(7, missing["unwindowed_count"])

    def test_exit_window_host_fallback_does_not_guess_device_time_zone(self):
        host = datetime.fromisoformat("2026-01-01T00:30:00+00:00")
        output = ("timestamp=1767225600 reason=CRASH_NATIVE\n"
                  "timestamp=2026-01-01 00:29:00 reason=ANR\nreason=CRASH")
        exits = parse_exit_info(output, 30, host)
        self.assertEqual((1, 0, 2), (exits["crash_count"], exits["anr_count"], exits["unwindowed_count"]))
        self.assertIn("clock skew unknown", exits["evidence_note"])

    def test_collect_network_is_only_a_partial_observation(self):
        def runner(command):
            self.assertEqual(["adb", "shell", "dumpsys", "connectivity"], command)
            return (FIXTURES / "connectivity_multi_synthetic.txt").read_text()
        perf, net = AdbCollector(runner).collect("network", "pkg.reader", "reader", "native", "n1",
                                                 endpoint_url="https://probe.example/echo", actor="manual")
        self.assertIsNone(perf)
        self.assertEqual(["WIFI"], net["transports"])
        self.assertIsNone(net["http_status"])
        self.assertIn("http_status", net["api_unavailable"])
        self.assertEqual("endpoint_not_probed_via_adb", net["error"])
        self.assertIn("Partial", net["evidence_note"])
        self.assertIn("Cannot establish a paired verdict", net["evidence_note"])

    def test_collect_crashes_excludes_unwindowed_history(self):
        def runner(command):
            if command == ["adb", "shell", "date", "+%s,%z"]:
                return "1767227400,+0800\n"  # 08:30:00 device local time
            self.assertEqual(["adb", "shell", "dumpsys", "activity", "exit-info", "pkg.reader"], command)
            return (FIXTURES / "exit_info_window_synthetic.txt").read_text()
        row, net = AdbCollector(runner).collect("crash_count", "pkg.reader", "reader", "native", "s1", run_minutes=5, actor="manual")
        self.assertIsNone(net)
        self.assertEqual((0, 1, 2), (row["crash_count"], row["anr_count"], row["unwindowed_count"]))
        self.assertEqual(("fail", "exit_info_unwindowed"), (row["status"], row["failure_reason"]))
        self.assertIn("Device clock", row["evidence_note"])

    def test_collect_frames_keeps_gfxinfo_provenance(self):
        def runner(command):
            self.assertEqual(["adb", "shell", "dumpsys", "gfxinfo", "pkg.reader"], command)
            return (FIXTURES / "gfxinfo_synthetic.txt").read_text()
        row, net = AdbCollector(runner).collect("frames", "pkg.reader", "reader", "native", "f1", scroll_seconds=60, actor="manual")
        self.assertIsNone(net)
        # gfxinfo reports 4 / 100 = 4% janky frames over the harness-supplied interval.
        self.assertEqual((100, 4, 60), (row["frames_total"], row["frames_late"], row["scroll_seconds"]))
        self.assertEqual(("ok", "frame", "gfxinfo_janky"), (row["status"], row["launch_type"], row["source"]))
        self.assertFalse(row["frame_timeline_equivalent"])

    def test_parse_failures_and_missing_fields_stay_missing(self):
        self.assertEqual("fail", parse_launch_output("Activity launch failed")["status"])
        missing_frames = parse_gfxinfo("no frame counters")
        self.assertIsNone(missing_frames["frames_total"])
        self.assertEqual({"frames_total", "frames_late"}, set(missing_frames["api_unavailable"]))
        missing_exit = parse_exit_info("no exit history")
        self.assertIsNone(missing_exit["crash_count"])
        missing_network = parse_connectivity("empty")
        self.assertIsNone(missing_network["dns_servers"])
        self.assertIn("dns_servers", missing_network["api_unavailable"])

    def test_runner_is_injected_and_container_provenance_is_explicit(self):
        commands = []
        outputs = iter(["", (FIXTURES / "launch_synthetic.txt").read_text()])
        collector = AdbCollector(lambda command: commands.append(command) or next(outputs))
        row, net = collector.collect("cold_launch", "pkg.reader", "reader", "container", "pair-1", actor="agent")
        self.assertEqual(2, len(commands))
        self.assertEqual("ok", row["status"])
        self.assertFalse(row["measurement_complete"])
        self.assertEqual("unverified_by_adb", row["guest_ownership"])
        self.assertIsNone(net)


class EndToEndTests(unittest.TestCase):
    def test_json_table_is_the_table_rendered_in_markdown(self):
        report = build_report(PERF_EXAMPLE, NET_EXAMPLE, {"evidence_level": "L0_SYNTHETIC"})
        rendered = markdown_report(report)
        self.assertIn("| synthetic.reader | cold_guest | manual |", rendered)
        self.assertEqual(sum(1 for row in report["comparison_table"] if row["kind"] == "perf"), 3)
        self.assertIn("| syn-pair-1 | synthetic.reader | manual | endpoint_id |", rendered)
        paired = report["paired_comparison_table"][0]
        self.assertEqual("manual", paired["actor"])
        self.assertEqual(12, paired["native_dns_ms_p50"])
        self.assertEqual(13, paired["container_dns_ms_p50"])
        self.assertEqual(1, paired["dns_diff_ms"])
        self.assertEqual(5, paired["drop_diff_pp"])
        self.assertEqual(500, paired["drop_diff_percent"])
        self.assertTrue(paired["egress_ip_consistent"])
        self.assertTrue(paired["network_type_consistent"])
        self.assertEqual("PASS", paired["network_status"])
        self.assertEqual("MISMATCH", report["network_report"]["pairs"][0]["timing_comparisons"]["dns_ms"]["category"])
        self.assertIn("Paired native/container table", rendered)

    def test_combined_table_marks_egress_mismatch_as_fail(self):
        records = [json.loads(line) for line in NET_EXAMPLE.read_text().splitlines()]
        for record in records:
            if record.get("record_type") == "server" and record.get("probe_id") == "syn-container-1":
                record["server_observed_ip"] = "198.51.100.21"
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "mismatch.jsonl"
            path.write_text("".join(json.dumps(record) + "\n" for record in records))
            report = build_report(PERF_EXAMPLE, path, {"evidence_level": "L0_SYNTHETIC"})
        row = report["paired_comparison_table"][0]
        self.assertFalse(row["egress_ip_consistent"])
        self.assertEqual("FAIL", row["network_status"])
        self.assertEqual("FAIL", row["redline_verdict"])

    def test_combined_table_keeps_manual_and_agent_rows_separate(self):
        records = [json.loads(line) for line in NET_EXAMPLE.read_text().splitlines()]
        records.extend({**record, "actor": "agent", "pair_id": record.get("pair_id", "") + "-agent",
                        "probe_id": record.get("probe_id", "") + "-agent"}
                       for record in list(records) if record.get("record_type") != "server")
        records.extend({**record, "probe_id": record["probe_id"] + "-agent"}
                       for record in list(records) if record.get("record_type") == "server")
        with tempfile.TemporaryDirectory() as temp:
            net_path = Path(temp) / "both.jsonl"
            net_path.write_text("".join(json.dumps(record) + "\n" for record in records))
            perf_path = Path(temp) / "both.csv"
            with PERF_EXAMPLE.open(newline="", encoding="utf-8") as source:
                reader = csv.DictReader(source)
                rows = list(reader)
                headers = reader.fieldnames
            agent_rows = [{**row, "actor": "agent", "pair_id": row["pair_id"] + "-agent"} for row in rows]
            with perf_path.open("w", newline="", encoding="utf-8") as target:
                writer = csv.DictWriter(target, fieldnames=headers)
                writer.writeheader(); writer.writerows(rows + agent_rows)
            report = build_report(perf_path, net_path, {"evidence_level": "L0_SYNTHETIC"})
        self.assertEqual({"manual", "agent"}, {row["actor"] for row in report["paired_comparison_table"]})
        self.assertEqual(2, len(report["paired_comparison_table"]))

    def test_dispatch_only_is_retained_but_never_counts_as_successful_t1(self):
        # One complete pair, zero successful pairs. The 4 ms dispatch is not T1.
        native = dict(pair_id="p1", app_id="reader", side="native", actor="manual", launch_type="cold_all",
                      status="not_interactive", duration_ms=None, dispatch_ms=4,
                      duration_semantics="dispatch_only_no_first_frame_interactive_signal",
                      failure_reason="first_frame_and_interactive_signals_unavailable")
        container = dict(pair_id="p1", app_id="reader", side="container", actor="manual", launch_type="cold_all",
                         status="ok", duration_ms=1100)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "dispatch.csv"
            with path.open("w", newline="", encoding="utf-8") as handle:
                writer = csv.DictWriter(handle, fieldnames=PERF_FIELDS + ["dispatch_ms", "duration_semantics"])
                writer.writeheader()
                writer.writerows([native, container])
            rows, invalid = perf_probe.read_csv_rows(path)
        self.assertEqual([], invalid)
        group = perf_probe.group_report("cold_all", rows, [])
        summary = group["sides"]["native"]
        self.assertEqual((0, 1, 0), (summary["n_ok"], summary["n_fail"], summary["duration_ms"]["n"]))
        self.assertEqual({"not_interactive": 1}, summary["failure_breakdown"])
        self.assertEqual(1, group["paired"]["complete_pairs"])
        self.assertEqual(0, group["paired"]["complete_ok_pairs"])

    def test_l3_gate_pass_with_matching_network(self):
        # Synthetic gate inputs only. 1200/1000 - 1 = 20%, 216/3600 - 36/3600 = 5 pp.
        report = build_report(PERF_EXAMPLE, NET_EXAMPLE, {"evidence_level": "L3_XIAOMI14"})
        self.assertEqual(("PASS", "CLAIMED", 0), (report["redline_verdict"], report["claim"], report["exit_code"]))

    def test_l3_gate_preserves_explained_egress_and_non_l3_cap(self):
        records = [json.loads(line) for line in NET_EXAMPLE.read_text().splitlines()]
        # Only the container's server-observed IP changes, from .20 to .21.
        for record in records:
            if record.get("side") == "container":
                record.update(nat_change_explained=True, explanation_note="Synthetic carrier NAT rotation")
            elif record["probe_id"] == "syn-container-1":
                record["server_observed_ip"] = "198.51.100.21"
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "explained.jsonl"
            path.write_text("".join(json.dumps(record) + "\n" for record in records))
            report = build_report(PERF_EXAMPLE, path, {"evidence_level": "L3_XIAOMI14"})
            capped = build_report(PERF_EXAMPLE, path, {"evidence_level": "L2_PHYSICAL"})
        self.assertEqual(("PASS_WITH_EXPLAINED_EGRESS", "CLAIMED", 0),
                         (report["redline_verdict"], report["claim"], report["exit_code"]))
        self.assertIn("PASS_WITH_EXPLAINED_EGRESS", markdown_report(report))
        self.assertEqual(("INSUFFICIENT_EVIDENCE", "NOT_CLAIMED", 2),
                         (capped["redline_verdict"], capped["claim"], capped["exit_code"]))

    def test_synthetic_adb_pipeline_generates_report_and_caps_claim(self):
        parsed = parse_launch_output((FIXTURES / "launch_synthetic.txt").read_text())
        rows = []
        # 20 pairs, each native 1000 ms and container 1100 ms. Nearest-rank p50/p95 are those same values, so slowdown is 10%.
        for index in range(20):
            for side, duration in (("native", parsed["duration_ms"]), ("container", 1100)):
                rows.append({"pair_id": f"cold-{index}", "app_id": "synthetic.reader", "side": side, "actor": "manual", "launch_type": "cold_all", "status": "ok", "duration_ms": duration, "first_frame_ms": "", "frames_total": "", "frames_late": "", "scroll_seconds": "", "run_minutes": "", "crash_count": "0", "anr_count": "0", "order_index": index * 2 + (side == "container"), "temp_c": "30", "refresh_hz": "60", "timestamp_iso": "2026-01-01T00:00:00Z", "failure_reason": ""})
        frames = parse_gfxinfo((FIXTURES / "gfxinfo_synthetic.txt").read_text())
        for index in range(5):
            for side in ("native", "container"):
                late = frames["frames_late"] if side == "native" else 5
                rows.append({"pair_id": f"frame-{index}", "app_id": "synthetic.reader", "side": side, "actor": "manual", "launch_type": "frame", "status": "ok", "duration_ms": "", "first_frame_ms": "", "frames_total": frames["frames_total"], "frames_late": late, "scroll_seconds": 60, "run_minutes": "", "crash_count": 0, "anr_count": 0, "order_index": index, "temp_c": 30, "refresh_hz": 60, "timestamp_iso": "2026-01-01T00:01:00Z", "failure_reason": "", "source": frames["source"]})
        rows.append({"pair_id": "stability-1", "app_id": "synthetic.reader", "side": "container", "launch_type": "stability", "status": "ok", "duration_ms": "", "first_frame_ms": "", "frames_total": "", "frames_late": "", "scroll_seconds": "", "run_minutes": 30, "crash_count": 0, "anr_count": 0, "order_index": 1, "temp_c": 30, "refresh_hz": 60, "timestamp_iso": "2026-01-01T00:02:00Z", "failure_reason": ""})
        with tempfile.TemporaryDirectory() as temp:
            perf_path = Path(temp) / "perf.csv"
            with perf_path.open("w", newline="", encoding="utf-8") as handle:
                writer = csv.DictWriter(handle, fieldnames=PERF_FIELDS + ["source"])
                writer.writeheader(); writer.writerows(rows)
            report = build_report(perf_path, NET_EXAMPLE, {"evidence_level": "L0_SYNTHETIC", "source": "fixture"})
            markdown = markdown_report(report)
            self.assertEqual("INSUFFICIENT_EVIDENCE", report["redline_verdict"])
            self.assertEqual("NOT_CLAIMED", report["claim"])
            self.assertEqual(2, report["exit_code"])
            cold = report["perf_report"]["apps"]["synthetic.reader"]["launch_types"]["cold_all"]
            self.assertEqual(10.0, cold["slowdown_percent"]["p50"])
            frame = report["perf_report"]["apps"]["synthetic.reader"]["launch_types"]["frame"]
            self.assertAlmostEqual(1.0, frame["details"]["frame_difference_pp"])
            self.assertIn("INSUFFICIENT EVIDENCE", markdown)
            (Path(temp) / "combined.json").write_text(json.dumps(report), encoding="utf-8")
            (Path(temp) / "combined.md").write_text(markdown, encoding="utf-8")
            self.assertTrue((Path(temp) / "combined.json").exists())
            self.assertTrue((Path(temp) / "combined.md").exists())


if __name__ == "__main__":
    unittest.main()

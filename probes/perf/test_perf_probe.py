import csv
import tempfile
import unittest
from pathlib import Path

from probes.perf.perf_probe import build_report, nearest_rank, read_csv_rows


HEADERS = [
    "pair_id", "app_id", "side", "actor", "launch_type", "status", "duration_ms",
    "first_frame_ms", "frames_total", "frames_late", "scroll_seconds",
    "run_minutes", "crash_count", "anr_count", "order_index", "timestamp_iso",
    "temp_c", "refresh_hz", "failure_reason",
]


def make_row(pair, side, launch="cold_guest", status="ok", duration="100", **kwargs):
    row = {h: "" for h in HEADERS}
    row.update({
        "pair_id": pair, "app_id": "app", "side": side, "actor": "manual", "launch_type": launch,
        "status": status, "duration_ms": duration, "order_index": "1",
        "timestamp_iso": "2026-01-01T00:00:00Z", "temp_c": "30", "refresh_hz": "60",
    })
    row.update({k: str(v) for k, v in kwargs.items()})
    return row


def write_rows(rows):
    directory = tempfile.TemporaryDirectory()
    path = Path(directory.name) / "input.csv"
    with path.open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=HEADERS)
        writer.writeheader()
        writer.writerows(rows)
    return directory, path


class PerfProbeTests(unittest.TestCase):
    def test_optional_network_timing_columns_parse_without_breaking_legacy_csv(self):
        rows = [make_row("legacy", "native"), make_row("legacy", "container")]
        directory, path = write_rows(rows)
        try:
            parsed, invalid = read_csv_rows(path)
            self.assertFalse(invalid)
            self.assertIsNone(parsed[0]["dns_ms"])
        finally:
            directory.cleanup()
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "timed.csv"
            with path.open("w", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=HEADERS + ["dns_ms", "https_ttfb_ms"])
                writer.writeheader()
                writer.writerow({**make_row("timed", "native"), "dns_ms": "12.5", "https_ttfb_ms": "31"})
            parsed, invalid = read_csv_rows(path)
            self.assertFalse(invalid)
            self.assertEqual((12.5, 31), (parsed[0]["dns_ms"], parsed[0]["https_ttfb_ms"]))

    def test_legacy_csv_actor_is_unknown_and_cannot_pass(self):
        rows = [make_row("p", "native"), make_row("p", "container")]
        for row in rows: row.pop("actor")
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            self.assertFalse(invalid)
            self.assertEqual({"unknown"}, {r["actor"] for r in valid})
            result = build_report(valid, invalid, str(path))["apps"]["app"]["launch_types"]["cold_guest"]
            self.assertEqual("actor_missing", result["verdict"]["reason"])
            self.assertEqual("INSUFFICIENT", result["verdict"]["verdict"])
        finally: directory.cleanup()

    def test_manual_and_agent_rows_never_share_pairs(self):
        rows = [make_row("same", "native", actor="manual"), make_row("same", "container", actor="agent")]
        directory, path = write_rows(rows)
        try:
            parsed, invalid = read_csv_rows(path)
            report = build_report(parsed, invalid, "memory")
        finally: directory.cleanup()
        groups = report["apps"]["app"]["launch_types"]
        self.assertEqual({"cold_guest@agent", "cold_guest@manual"}, set(groups))
        self.assertEqual([0, 0], sorted(g["paired"]["complete_pairs"] for g in groups.values()))

    def test_nearest_rank_edge_cases(self):
        self.assertEqual(nearest_rank([4, 1, 3, 2], 50), 2)
        self.assertEqual(nearest_rank([4, 1, 3, 2], 95), 4)
        self.assertEqual(nearest_rank([9], 50), 9)
        self.assertIsNone(nearest_rank([], 95))

    def test_slowdown_exactly_twenty_percent_passes(self):
        rows = []
        for i in range(20):
            rows += [make_row(f"p{i}", "native", duration="100"), make_row(f"p{i}", "container", duration="120")]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            launch = report["apps"]["app"]["launch_types"]["cold_guest"]
            self.assertEqual(launch["verdict"]["verdict"], "PASS")
            self.assertEqual(launch["paired"]["duration_diff_percent"]["p50"], 20)
            self.assertEqual(launch["paired"]["duration_diff_percent"]["p95"], 20)
        finally:
            directory.cleanup()

    def test_frame_difference_exactly_five_percentage_points_passes(self):
        rows = []
        for i in range(5):
            rows += [
                make_row(f"f{i}", "native", launch="frame", duration="", frames_total=100, frames_late=0, scroll_seconds=60),
                make_row(f"f{i}", "container", launch="frame", duration="", frames_total=100, frames_late=5, scroll_seconds=60),
            ]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            launch = report["apps"]["app"]["launch_types"]["frame"]
            self.assertEqual(launch["verdict"]["verdict"], "PASS")
            self.assertEqual(launch["details"]["frame_difference_pp"], 5)
        finally:
            directory.cleanup()

    def test_insufficient_samples(self):
        directory, path = write_rows([make_row("p1", "native"), make_row("p1", "container", duration="120")])
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            self.assertEqual(report["apps"]["app"]["launch_types"]["cold_guest"]["verdict"]["verdict"], "INSUFFICIENT")
            self.assertEqual(report["exit_code"], 2)
        finally:
            directory.cleanup()

    def test_failure_prevents_pass_when_sample_minimum_met(self):
        rows = []
        for i in range(20):
            rows += [make_row(f"p{i}", "native"), make_row(f"p{i}", "container", duration="120")]
        rows.append(make_row("failed", "native", status="crash", duration=""))
        rows.append(make_row("failed", "container", status="ok", duration="120"))
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            self.assertEqual(report["apps"]["app"]["launch_types"]["cold_guest"]["verdict"]["verdict"], "FAIL")
        finally:
            directory.cleanup()

    def test_paired_diff_and_unpaired_count(self):
        rows = [make_row("p1", "native"), make_row("p1", "container", duration="110"), make_row("p2", "native")]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            paired = report["apps"]["app"]["launch_types"]["cold_guest"]["paired"]
            self.assertEqual(paired["complete_ok_pairs"], 1)
            self.assertEqual(paired["unpaired_count"], 1)
            self.assertEqual(paired["duration_diff_ms"]["p50"], 10)
        finally:
            directory.cleanup()

    def test_invalid_rows_include_csv_line_numbers(self):
        rows = [
            make_row("good", "native"),
            make_row("bad-side", "tablet"),
            make_row("bad-negative", "native", duration="-1"),
            make_row("bad-frames", "native", launch="frame", duration="", frames_total=10, frames_late=11, scroll_seconds=60),
        ]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            self.assertEqual([item["line"] for item in invalid], [3, 4, 5])
            self.assertTrue(any("unknown side" in r for item in invalid for r in item["reasons"]))
            self.assertTrue(any("negative" in r for item in invalid for r in item["reasons"]))
            self.assertTrue(any("frames_late exceeds" in r for item in invalid for r in item["reasons"]))
        finally:
            directory.cleanup()

    def test_stability_crash_does_not_pass(self):
        rows = [
            make_row("s1", "container", launch="stability", duration="", run_minutes=30, crash_count=1, anr_count=0),
            make_row("s1", "native", launch="stability", duration="", run_minutes=30, crash_count=0, anr_count=0),
        ]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            self.assertEqual(report["apps"]["app"]["launch_types"]["stability"]["verdict"]["verdict"], "FAIL")
        finally:
            directory.cleanup()

    def test_t2_is_not_merged_into_cold(self):
        rows = []
        for i in range(20):
            rows += [make_row(f"c{i}", "native"), make_row(f"c{i}", "container", duration="120")]
        rows += [make_row("t2", "native", launch="t2_desktop"), make_row("t2", "container", launch="t2_desktop", duration="120")]
        directory, path = write_rows(rows)
        try:
            valid, invalid = read_csv_rows(path)
            report = build_report(valid, invalid, str(path))
            launches = report["apps"]["app"]["launch_types"]
            self.assertEqual(launches["cold_guest"]["verdict"]["verdict"], "PASS")
            self.assertIn("t2_desktop", launches)
            self.assertEqual(launches["t2_desktop"]["paired"]["complete_ok_pairs"], 1)
        finally:
            directory.cleanup()


if __name__ == "__main__":
    unittest.main()

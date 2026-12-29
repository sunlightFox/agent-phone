# Agent-phone S5 probes

This directory contains standard-library Python tools for collecting and
recomputing performance and network parity evidence. The synthetic fixtures are
clearly labelled examples and are not device evidence.

## Contents

| Path | Purpose |
| --- | --- |
| `perf/perf_probe.py` | Validate and summarise paired performance CSV rows |
| `perf/test_perf_probe.py` | Performance probe unit tests |
| `perf/example_synthetic.csv` | Synthetic cold, frame, and stability example |
| `net/net_probe.py` | Validate, merge, and compare network JSONL observations |
| `net/test_net_probe.py` | Network probe unit tests |
| `net/example_synthetic.jsonl` | Synthetic matching network pair and server records |
| `net/record-format.md` | Network client/server record schema |
| `docs/network-probe-design.md` | Controlled endpoint and Android collection design |
| `docs/native-baseline-collection.md` | Same-device native/container baseline protocol |

## Running

From the repository root, run the unit tests with

```sh
python3 -B -m unittest discover -s probes/perf -p 'test_*.py' -v
python3 -B -m unittest discover -s probes/net -p 'test_*.py' -v
```

Summarise a performance CSV and retain machine-readable output with

```sh
python3 probes/perf/perf_probe.py probes/perf/example_synthetic.csv \
  --json /tmp/perf-report.json --text
```

Compare network JSONL observations with

```sh
python3 probes/net/net_probe.py probes/net/example_synthetic.jsonl \
  --json /tmp/net-report.json
```

The tools only recompute supplied observations. They do not collect Android
telemetry, change device networking, mock an endpoint, or fill missing values.

## Caliber summary

| Area | Implemented check | Evidence still required |
| --- | --- | --- |
| Cold launch | `cold_guest` and `cold_all` are separate, T2 is separate. A PASS requires 20 complete successful native/container pairs, at least 20 successful rows per side, no failures, and p50/p95 slowdown at most 20%. | Real paired rounds on the same device and app |
| Hot recovery | A PASS requires 30 complete successful pairs and applies the same 20% p50/p95 threshold. | Real hot recovery rounds |
| Frames | A PASS requires five complete paired rounds with at least 60 seconds of scroll per side, no failures, and aggregate container minus native late-frame rate at most 5 percentage points. | FrameTimeline, Choreographer, or trace-derived valid/late frame counts. Screenshot FPS is not accepted. |
| Stability | A PASS requires at least one successful container run of at least 30 minutes with zero crash and ANR counts. | One run for every common app, with raw logs retained |
| Failures | Invalid rows are retained with line numbers. Launch, ANR, crash, timeout, not-interactive, and not-recovered statuses count as failures. | Failure investigation and any retest labels |
| Network | Every compared field must MATCH. An explained egress mismatch is reported as `PASS_WITH_EXPLAINED_EGRESS`. Any other mismatch is FAIL. Missing or API-unavailable fields and stale pairs are INSUFFICIENT. | Real controlled HTTPS rounds on Wi-Fi, cellular, switches, and user VPN/Private DNS policies |

The performance percentile is nearest-rank. Values are sorted, then rank
`ceil(p/100*n)` is selected, with rank one for any non-empty set. Launch
slowdown at p50 or p95 is calculated from the corresponding side percentiles
as `(container percentile - native percentile) / native percentile * 100`.
Paired duration differences are also reported per pair, with their own p50/p95
in milliseconds and percent. Frame difference is the container aggregate
late/valid percentage minus the native aggregate.

The performance tool treats a failed row as FAIL when the relevant sample
minimum is met. A failed row with an unmet minimum leaves that verdict
INSUFFICIENT. Frame rounds must be complete native/container pairs. Stability
crash or ANR counts on a 30-minute run are FAIL. For network, a non-empty error
or missing/non-2xx/3xx HTTP status is FAIL, while duplicate sides, unpaired
observations, stale intervals over 60 seconds, and unavailable fields are
INSUFFICIENT. A conflicting server record is FAIL.

## Exit codes

* `0` means every evaluated verdict is PASS. Network
  `PASS_WITH_EXPLAINED_EGRESS` also returns `0`.
* `1` means at least one verdict is FAIL.
* `2` means there is insufficient data, invalid input, or no data.

These exit codes do not make a product or risk-control acceptance claim. Full
real-device rounds for S2-S4 are pending. No pass claim is valid without the
L3 evidence pack described in `docs/native-baseline-collection.md`.

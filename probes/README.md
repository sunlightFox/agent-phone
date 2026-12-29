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
| `collect/adb_collect.py` | Host-side adb collection and parsers |
| `collect/collect_report.py` | Combined performance/network evidence-gated report |
| `collect/paired_run.py` | Interleaved adb collection plan, preflight, and metadata |
| `scripts/perfnet-wqf.sh` | wqf device preflight, retained logs, paired-run wrapper, and dry-run command plan |
| `docs/perfnet-device-checklist.md` | Xiaomi 14/wqf agent scenario, evidence, and redline checklist |
| `collect/fixtures/` | Explicitly synthetic adb command output fixtures |
| `../probe-collector/` | Android SDK collector module, pure logic and unit tests |
| `docs/collection-wiring.md` | Integration, adb commands, and outstanding real-device work |
| `net/record-format.md` | Network client/server record schema |
| `signal/signal_probe.py` | Compare paired native/container environment-signal JSONL item by item |
| `signal/record-format.md` | Signal record schema, field classes, collector wiring |
| `signal/collector/SignalCollector.kt` | Reference Android signal collector (hashes identifiers on-device) |
| `docs/network-probe-design.md` | Controlled endpoint and Android collection design |
| `docs/native-baseline-collection.md` | Same-device native/container baseline protocol |

## Running

From the repository root, run the unit tests with

```sh
python3 -B -m unittest discover -s probes/perf -p 'test_*.py' -v
python3 -B -m unittest discover -s probes/net -p 'test_*.py' -v
python3 -B -m unittest discover -s probes/collect -p 'test_*.py' -v
python3 -B -m unittest discover -s probes/signal -p 'test_*.py' -v
```

Summarise a performance CSV and retain machine-readable output with

```sh
python3 probes/perf/perf_probe.py probes/perf/example_synthetic.csv \
  --json /tmp/perf-report.json --text
```

Compare environment-signal JSONL observations (egress/DNS/Wi-Fi/telephony/
OAID/Android ID/package visibility/permission state, item by item) with

```sh
python3 probes/signal/signal_probe.py probes/signal/example_synthetic.jsonl --text
```

On a device, use the existing DSH MCP session's `network_risk_diagnostics`
tool with the installed app id. It writes
`<app-private-files>/diagnostics/network-risk/<pair_id>/signal-diff.json`,
`signal-diff.md`, `signal-observations.jsonl`, a bounded `guest-logcat.txt`,
and `private-directory-inventory.json`. Supply comma-separated observed
public HTTPS origins in `domains` when current app evidence provides them.
There is no built-in per-app origin list; without `domains`, reachability stays unmeasured.
Login and account API paths are never guessed. The tool reports network
reachability separately from service-side risk control and always returns
`claim=NOT_CLAIMED`.

Compare network JSONL observations with

```sh
python3 probes/net/net_probe.py probes/net/example_synthetic.jsonl \
  --json /tmp/net-report.json
```

The existing performance and network tools only recompute supplied
observations. The new collection module is described below. No collector
changes device networking, mocks an endpoint, or fills missing values.

## Collection

`probe-collector` provides Android collection through `AndroidProbeCollector`
and a synchronous Kotlin API. The app's host `probe_collect` uses the same
endpoint timing runner and Android socket adapter. MCP hosts can register `probe_collect` using
`ProbeTools.register`. It records a single sample and always returns
`claim=NOT_CLAIMED`. The bridge marks the tool `SESSION_CONTROL` because
launching an app and making an HTTPS request have observable side effects.
The app integrating this library must already hold `INTERNET` and
`ACCESS_NETWORK_STATE` permissions.

The pure JVM helpers cover launch timing, frame counts, exit-reason mapping,
and serialization. The Android collector supports PackageManager launch
dispatch, Choreographer callback gaps, Window FrameMetrics total duration,
API 30+ process exit reasons, active-network state, default DNS resolution,
and a normal `HttpsURLConnection` GET. It does not use screenshots or OCR.
Missing Android signals remain null and are named in `api_unavailable`.
External launch dispatch records only `dispatch_ms`, sets
`measurement_complete=false`, and cannot qualify as a successful interactive
launch. It is a diagnostic dispatch-only row and must not be used as a T1 pair
in `perf_probe.py`; `status=not_interactive` counts as a failure. Real T1
measurements use engine-injected `LaunchTimer` callbacks or `adb am start -W`.
Android frame rows retain measured capture time and distinguish
collector-process vsync from target-window metrics.

Network collection measures one resolver lookup, one TCP connection, one
platform-default `SSLSocketFactory` handshake, and one HTTPS GET on that same
socket. It records `dns_ms`, `tcp_connect_ms`, `tls_handshake_ms`,
`https_ttfb_ms`, `https_total_ms`, and `total_ms`, along with the existing
TLS/certificate/status fields. SNI and HTTPS endpoint identification use the
original URL host, including when TCP connected to a resolved address. IP
literal hosts omit SNI. Explicit HTTP proxies use CONNECT. If PAC selection
cannot be obtained the probe returns unavailable and does not make a direct
request. Failed phases leave their duration null with a stage error.

For an adb-visible sample, for example:

```sh
python3 probes/collect/adb_collect.py --kind cold_launch \
  --package com.example.reader --app-id reader --side native \
  --actor manual --pair-id reader-cold-001 --perf-csv /tmp/perf.csv
python3 probes/collect/adb_collect.py --kind network \
  --package com.example.reader --app-id reader --side native \
  --actor agent --pair-id reader-net-001 --endpoint-url https://probe.example/echo \
  --net-jsonl /tmp/net.jsonl
```

Every acquisition records `actor=manual` or `actor=agent`. Performance and
network pairs are grouped by actor as well as app, launch type, and pair ID.
Rows with a missing or empty actor are `unknown`, remain parseable, and cannot
pass. Legacy CSV without an actor column is therefore capped at `INSUFFICIENT`.
Run the actors independently or retain both in one file with the actor column.

For an interleaved run, `paired_run.py` prints the complete ABBA plan and adb
commands before collection. For example,

```sh
python3 probes/collect/paired_run.py --app-id reader \
  --native-package com.example.reader --container-package com.example.reader.guest \
  --actor agent --rounds 20 --serial DEVICE_SERIAL --kind cold_launch \
  --evidence-level L2_PHYSICAL --perf-csv /tmp/perf.csv --meta /tmp/meta.json
```

The default is 20 cold pairs. `--dry-run` is a local command/plan inspection
and accepts only `L0_*`. L3 requires both `--confirm-real-device` and an
explicit `--serial`. A manual run waits for operator confirmation on each
round. The runner does not perform scrolling or keep an app alive. Frame
rounds require a harness or operator to scroll continuously for 60 seconds.
Stability rounds require a harness or operator to maintain the run window.
ADB-visible guest ownership remains unverified.

`gfxinfo` rows identify `source=gfxinfo_janky`. Its Janky frames counter is
not equivalent to FrameTimeline late frames. An adb network row reports
active-network state only and carries `error=endpoint_not_probed_via_adb`.
Keep these partial observations out of paired HTTPS input. ADB exit counts
use the run window and retain unwindowed history separately. Neither
adb source is sufficient to establish the parity redlines.

Combine supplied files and write both report formats with:

```sh
python3 probes/collect/collect_report.py probes/perf/example_synthetic.csv \
  probes/net/example_synthetic.jsonl --meta /tmp/evidence.json \
  --json /tmp/combined.json --markdown /tmp/combined.md
```

Without `evidence_level=L3_XIAOMI14`, the combined verdict is always
`INSUFFICIENT_EVIDENCE`, the claim is `NOT_CLAIMED`, and the exit code is 2.
At L3 with performance PASS, the combined verdict preserves either network
success result, `PASS` or `PASS_WITH_EXPLAINED_EGRESS`, with exit code 0.
Synthetic, host, and emulator values remain clearly
labelled test evidence. Details and the wiring boundary are in
`docs/collection-wiring.md`.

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

These exit codes do not make a product or risk-control acceptance claim. With
no real device data, redlines have not been determined and every combined
report stays `NOT_CLAIMED`. Full
real-device rounds for S2-S4 are pending. No pass claim is valid without the
L3 evidence pack described in `docs/native-baseline-collection.md`.

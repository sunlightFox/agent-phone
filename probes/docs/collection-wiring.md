# Collection Wiring

## Android and MCP

The library is `:probe-collector`. The integration lane can add this app
dependency without changing the collector:

```kotlin
dependencies {
    implementation(project(":probe-collector"))
}
```

Register the tool beside other bridge tools. The `windowProvider` must return
the actual target app `Window` only while it is valid. Choreographer capture
does not need a window. FrameMetrics must be selected explicitly and requires
that target window.

```kotlin
val collector = AndroidProbeCollector(
    context = applicationContext,
    windowProvider = { activeTargetWindow },
)
ProbeTools.register(toolRegistry, collector)
```

The `probe_collect` schema accepts `kind`, `appId`, `packageName`, `pairId`,
`side`, `actor`, `endpointUrl`, `evidenceLevel`, `launchType`, `timeoutMs`,
`durationSeconds`, `scrollSeconds`, `frameSource`, `windowMinutes`,
`runMinutes`, and `orderIndex`. Required fields are `kind`, `appId`, `pairId`,
and `side`. Actor is optional in the tool and defaults to `unknown`, which is
marked unavailable for redline evaluation. New captures should provide
`manual` or `agent`.
Kinds are `network`, `cold_launch`, `frames`, and `crash_count`. The caller
supplies the evidence level. Device fingerprint, API, ABI, and refresh rate
are metadata only and never select or upgrade that level.

`ToolRegistry` has no telemetry-specific side-effect type. The tool uses
`SESSION_CONTROL`, which requires an operationId and prevents launch/network
requests from being treated as repeatable cached reads. The returned result
contains the structured sample, its JSON string, the evidence level, and
`claim=NOT_CLAIMED`.

The native launch adapter uses PackageManager's launch Intent and
`startActivity`. A successful dispatch records `dispatch_ms`,
`duration_semantics=dispatch_only_no_first_frame_interactive_signal`,
`measurement_complete=false`, `status=not_interactive` and
`failure_reason=first_frame_and_interactive_signals_unavailable`.
Android supplies no general first-frame or interactive callback for another
app. Consequently `duration_ms`, `first_frame_ms` and `interactive_ms` stay
null. The performance tool retains the row as a failure and excludes it from
successful pairs and T1 percentiles. This dispatch-only row is a diagnostic
sample and must not be used as a T1 pair in `perf_probe.py`. Its
`status=not_interactive` is counted as a failure. A launch intent or dispatch
failure gets `status=fail`.

The injected timer port is the container boundary. The engine lane can pass
its own dispatch implementation and report actual callbacks:

```kotlin
val timer = LaunchTimer(MonotonicClock { elapsedRealtime() }, engineLaunchPort)
timer.start(appId)
// Call only from actual frame and interaction callbacks.
timer.firstFrame(frameElapsedRealtimeMs)
timer.interactive(interactionElapsedRealtimeMs)
val measured = timer.finish(timedOut = false)
// Use measured.interactiveMs for T1 duration_ms only with a real callback.
```

The generic `LaunchTimer` output path sets `measurement_complete=true` only
when a real interactive callback completes an `OK` sample. A real T1 must use
that engine-injected callback path or the host `adb am start -W` collection
route. Do not turn an external `startActivity` dispatch duration into T1 by
adding a sleep.

Do not add fixed sleeps to infer first frame or interaction. A timeout maps to
`timeout`. A first frame without an interaction maps to `not_interactive`.
The Android SDK module declares `INTERNET` and `ACCESS_NETWORK_STATE`. The
integrating application must preserve these permissions in its merged
manifest.

## Frame Counting

Call the synchronous collector on a worker thread. Choreographer stores
vsync callbacks from the collector process (`frame_scope=collector_process`).
These callbacks cannot identify a guest surface. For each adjacent
pair, the expected vsync interval is `1 / refreshHz`. The number of missed
slots is `max(0, round(delta / interval) - 1)`, which tolerates timestamp
jitter around an exact vsync boundary. `frames_total` is delivered
callbacks plus these missed slots, so its late count cannot exceed total.
Window FrameMetrics uses the supplied window (`frame_scope=target_window`)
and counts one late frame when its `TOTAL_DURATION` exceeds one vsync
interval. Keep sources and scopes consistent within each comparison.

`durationSeconds` schedules capture. `scroll_seconds` records monotonic
elapsed time from listener registration to capture end. The harness must
coordinate and independently verify actual scrolling throughout that time.
`scrollSeconds` supplies only the expectation (`expected_scroll_seconds`),
which defaults to `durationSeconds`. An absolute deviation greater than 5%
of the expectation sets `failure_reason=scroll_duration_mismatch`. The
performance tool still applies its minimum to the measured seconds.
Timeouts, missing callbacks, unavailable windows and duration mismatches
produce `status=fail` rows. A capture that never starts has null elapsed time.

## Network Collection

Network uses the active `ConnectivityManager` Network, NetworkCapabilities,
and LinkProperties. It records transports, validated, metered, roaming,
VPN-active, DNS server list, Private DNS mode/hostname, proxy, default resolver
answers, HTTPS status, TLS version and cipher, leaf certificate SHA-256, URL
host as SNI, and optional endpoint JSON echo values.
No resolver, proxy, user-agent, certificate verifier, or custom TLS trust
configuration is installed. Direct proxy is `DIRECT`. Disabled Private DNS is `off` for both
mode and hostname. Resolver failures put the exception class in `dns_error`
and leave `dns_answers` unavailable. The GET still runs and only HTTPS
request failures populate `error`.

The collector opens the normal `HttpsURLConnection` GET and one independent
connection from the platform-default `SSLSocketFactory`. That socket connects
to the endpoint host and explicit port, or port 443 when the URL omits one,
with a 15-second connect/read timeout. Its `SSLParameters` set
`endpointIdentificationAlgorithm="HTTPS"` and set SNI to
`SNIHostName(host)` for a DNS host. IP literal hosts omit SNI and carry that
fact in `sni_note`. No custom TrustManager or HostnameVerifier is installed.
`tls_version` comes from the independent handshake session protocol.
`tls_cipher` and `cert_sha256` come from the HTTPS URLConnection. The
`tls_source` field states this split. If both connections report different
ciphers, the independent value is retained as `tls_probe_cipher`.

An independent handshake failure leaves `tls_version` null, lists it in
`api_unavailable`, and stores only the exception class in `tls_error`.
`error` and `http_status` continue to describe the HTTPS GET, while
`dns_error` continues to describe resolver failure. These samples still
require real paired rounds before a network parity claim.

The collector reads at most 65,536 bytes of either response stream before
UTF-8 decoding. Use a team-controlled endpoint with a small JSON body
containing optional `server_observed_ip` and
`server_time_iso` for client-side echo capture. Keep its server access logs
with the JSONL. No endpoint is contacted by unit tests.

## Host ADB

Examples below write append-only rows. Use the same pair ID for each side of
one round and keep original failures. Run from the repository root:

```sh
python3 probes/collect/adb_collect.py --kind cold_launch \
  --package com.example.reader --app-id reader --side native \
  --actor agent --pair-id reader-cold-001 --order-index 1 --perf-csv /tmp/perf.csv
python3 probes/collect/adb_collect.py --kind cold_launch \
  --package com.example.reader.guest --app-id reader --side container \
  --actor agent --pair-id reader-cold-001 --order-index 2 --perf-csv /tmp/perf.csv
python3 probes/collect/adb_collect.py --kind frames \
  --package com.example.reader --app-id reader --side native \
  --actor manual --pair-id reader-frame-001 --scroll-seconds 60 --perf-csv /tmp/perf.csv
python3 probes/collect/adb_collect.py --kind crash_count \
  --package com.example.reader --app-id reader --side native \
  --actor manual --pair-id reader-stability-001 --run-minutes 30 --perf-csv /tmp/perf.csv
python3 probes/collect/adb_collect.py --kind network \
  --package com.example.reader --app-id reader --side native \
  --actor agent --pair-id reader-net-001 --endpoint-url https://probe.example/echo \
  --net-jsonl /tmp/net.jsonl
```

The runner can be injected into `AdbCollector` for deterministic parsing
tests. It invokes `am force-stop` and `am start -W`, `dumpsys gfxinfo`,
`date +%s,%z`, `dumpsys activity exit-info`, and `dumpsys connectivity`. ADB cannot prove
that a container package ran inside the guest. Container rows say
`guest_ownership=unverified_by_adb`. `gfxinfo` uses `Total frames rendered`
and `Janky frames`, with source `gfxinfo_janky`. It is not a substitute for
FrameTimeline. Use ADB records for diagnostics only.

The exit parser counts crashes (including native crashes) and ANRs in the
inclusive interval ending at the sampled device time and starting
`--run-minutes` earlier. It reads epoch seconds, epoch milliseconds and
ISO dates, interpreting local Android timestamps using the device offset.
`evidence_note` records the clock source and approximate device minus host
skew. If the device clock is unavailable, the host UTC clock anchors the
window and timestamps without an explicit zone or epoch remain unwindowed.
Missing or unusable timestamps contribute only to `unwindowed_count`,
`unwindowed_crash_count` and `unwindowed_anr_count`. A row with unwindowed
records is incomplete and marked failed. With no usable timestamps or no
window, both window counts stay null. Visible history alone cannot establish
continuous operation.

ADB connectivity reads the active default network ID and selects only its
network section. Unresolved transport, capability and DNS fields remain
null and listed in `api_unavailable`. The partial observation carries
`error=endpoint_not_probed_via_adb`. It cannot establish a paired verdict
on its own. The network validator treats a pair containing that error as
FAIL because no app endpoint request took place. Keep these diagnostics
separate from the app HTTPS evidence.
`--scroll-seconds` and `--run-minutes` are supplied only after the harness has
observed those intervals. The adb command does not perform or verify a scroll
or a continuous 30-minute run. Omitting either duration leaves that sample
incomplete in the existing validator.

## Real Device Procedure

The paired runner constructs ABBA order as native/container/container/native
across each two pair IDs, with monotonically increasing order indices. Actors
are separated by run and by report grouping. Example dry-run invocation:

```sh
python3 probes/collect/paired_run.py --app-id reader \
  --native-package com.example.reader --container-package com.example.reader.guest \
  --actor agent --rounds 20 --serial DEVICE_SERIAL --dry-run \
  --evidence-level L0_HOST --perf-csv /tmp/perf.csv --meta /tmp/meta.json
```

Real collection preflights adb authorization and both package installations.
The `manual` actor receives a per-round confirmation prompt. `agent` uses the
adb launch path. Neither route proves that a package runs inside a guest.
Frame/stability prompts require an external harness or operator to provide the
actual activity window. The script records supplied intervals and does not
fake scrolling or continuous app uptime. Metadata leaves unavailable battery,
temperature, refresh, and version values null and lists unavailable APIs.

1. Freeze device, app versions, signatures, cache, account, permissions, ABI,
   network policy, display refresh, and the read-only app page. Record
   fingerprint, API, ABI, temperature, power state, runtime versions, and
   test order in a meta JSON object.
2. On the same Xiaomi 14, interleave native and container cold rounds. Retain
   at least 20 complete pairs per app and launch type. Distinguish `cold_guest`
   from `cold_all`. Preserve failures and do not infer frame or interactive
   timestamps from a delay.
3. Run at least five same-refresh scroll pairs. Keep each side scrolling for
   60 seconds and use the same documented source on both sides. A graphics
   counter without duration or equivalent late-frame semantics remains
   insufficient.
4. Keep each common app's container run active for at least 30 continuous
   minutes. Retain the time window and process exit evidence. A historical
   zero by itself does not establish a 30-minute run.
5. Use the same controlled HTTPS endpoint for native and guest-side requests
   within 60 seconds. Retain endpoint logs. Repeat for Wi-Fi, cellular,
   network switches, and user-configured VPN/Private DNS states without
   changing those settings.
6. Write a metadata file with an explicit `evidence_level`, then generate
   merged JSON and Markdown using `collect_report.py`. The combined verdict is
   capped unless the evidence is marked L3 and both imported subreports pass.
   With L3 and a performance PASS, the combined verdict preserves the network
   result of PASS or PASS_WITH_EXPLAINED_EGRESS. Both return exit code 0.

Example metadata:

```json
{
  "evidence_level": "L3_XIAOMI14",
  "source": "controlled user-device round",
  "device": {"model": "Xiaomi 14", "hyperos": "record exact version", "abi": "arm64-v8a"}
}
```

Do not use this example value until it describes the actual acquisition. A
metadata string does not authenticate the device or promote a sample.

## Evidence and Open Work

### Guest engine lane collection points

`GuestProbePort` is the pure Kotlin boundary added to `probe-collector`.
`UnavailableGuestProbePort` returns nulls and `guest_kernel_not_wired` until
the engine supplies real observations. For container samples without an
injected port, `guest_ownership=unverified` is emitted. Engine wiring checklist:

| Signal | Provider | Required representation |
|---|---|---|
| Guest process identity | Engine process supervisor | Real guest pid and process name |
| Launch dispatch, first frame, interactive | Engine launch adapter and actual callbacks | Feed `LaunchTimer`; timestamps use `SystemClock.elapsedRealtime()` milliseconds |
| Guest frame counts | Guest window/surface instrumentation | FrameMetrics or equivalent counters, with guest surface scope explicitly labeled |
| Guest network | Guest network stack observer | Existing network field structure, with unavailable fields left null |
| Guest exit reason | Engine process supervisor | Actual exit reason and timestamp, no inferred zero |

Frame source scope must distinguish guest window/surface from collector process.
No engine/offscreen implementation is included in this module.

The evidence levels are `L0_SYNTHETIC`, `L0_HOST`, `L1_EMULATOR`,
`L2_PHYSICAL`, `L3_XIAOMI14`, and `UNKNOWN`. The collector defaults to
`UNKNOWN`. Synthetic fixtures test parsing only. Host adb data is L0. Emulator
and physical-device levels must be supplied by the test harness and retained
with evidence. Build properties are never used to select L3.

No real device or controlled endpoint was available in this lane. The
following remain unclosed:

* The app integration lane must add the app dependency, merge permissions,
  create a real `ToolRegistry`, and register the tool.
* The engine lane must inject its container launch port and actual first-frame
  and interactive callbacks. This lane contains no container launch
  implementation.
* The embedding UI/engine must supply the correct target `Window` for
  FrameMetrics and coordinate an actual 60-second scroll. Choreographer
  callbacks alone do not identify a guest surface.
* No real `am start -W`, `gfxinfo`, exit-info, ConnectivityManager, DNS, TLS,
  certificate, SNI, endpoint echo, or server egress observation was run.
* No cold 20-pair, hot 30-pair, five 60-second frame-pair, or per-common-app
  30-minute stability round was collected.
* API below 30 has no historical process exit API. Exit counts for another
  package are explicitly unavailable. The independent TLS handshake still
  needs real-device validation in this lane.
* `adb_collect.py` can inspect visible host output but cannot establish guest
  ownership or perform the guest's default-stack HTTPS request.

These missing checks prevent any redline pass claim. The report preserves the
existing `perf_probe.py` and `net_probe.py` decisions and applies only the
evidence gate and presentation layer.

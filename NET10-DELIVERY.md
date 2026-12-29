# NET10 delivery

This isolated lane implements read-only native/guest signal collection and
diagnostics for the Xiaomi 14 / 小红书 network-risk investigation. The code
does not claim that a third-party risk-control decision will pass.

## Changed files

- `probe-collector/src/main/kotlin/dev/agentphone/probe/SignalCollector.kt`
  collects Build identity, hashed Android ID/OAID, installer and package
  visibility, permission/AppOps state, real telephony values, active
  `NetworkCapabilities`/`LinkProperties`, package cleartext policy, container
  path shape, and supplied HTTPS endpoint DNS/TCP/TLS/HTTPS results.
- `probe-collector/src/main/kotlin/dev/agentphone/probe/GuestProbePort.kt`,
  `ProbeCore.kt`, `ProbeTools.kt`, and `AndroidProbeCollector.kt` add a
  `kind=signals` path and a real guest snapshot boundary. Missing guest wiring
  remains explicitly unavailable.
- `engine/bcore/src/main/aidl/top/niunaijun/blackbox/core/IBActivityThread.aidl`
  and `core/system/am/IBActivityManagerService.aidl` add a read-only
  `guestSignalSnapshot` call.
- `engine/bcore/src/main/java/top/niunaijun/blackbox/app/GuestSignalCollector.java`
  collects the snapshot in the guest process. It uses guest Context and hooked
  services, hashes identifiers, and uses the default resolver and TLS stack.
- `engine/bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java`
  and `core/system/am/BActivityManagerService.java` route that call to the
  selected guest process.
- `engine/src/main/kotlin/dev/agentphone/engine/blackbox/BcoreBridge.kt`
  converts only the returned guest Bundle to structured data and never falls
  back to a host snapshot.
- `app/src/main/java/dev/agentphone/app/NetworkRiskDiagnostics.kt` writes
  `signal-observations.jsonl`, `signal-diff.json`, `signal-diff.md`, bounded
  guest logcat, and a private-directory inventory. Sensitive filenames are
  listed by name and size without content.
- `app/src/main/java/dev/agentphone/app/ServiceTools.kt` and
  `AndroidDshSessions.kt` register the `network_risk_diagnostics` MCP tool.
- `probes/signal/xhs-domains.txt`, `probes/signal/signal_probe.py`, its tests, `probes/README.md`, and
  `probes/signal/record-format.md` document and validate the expanded diff.

No version, desktop UI, offscreen, bgkeep, Chrome, network_management, or
netpolicy proxy file was changed. No fake/service proxy registration was added.

## Diff conclusions

The runtime diff contains one row per signal with host and guest values,
`status` (`一致`, `不一致`, `不可得`, or `记录`), an English machine verdict,
and a basis. The covered signals are Build fingerprint fields, Android ID,
OAID, installer, package visibility and own-package metadata, permissions and
AppOps, telephony/operator/SIM states, connectivity transports/capabilities,
validated/VPN/metered/roaming/proxy/Private DNS/DNS, package-scoped cleartext
policy, and container path/process traces.

`network_probe_results` reports DNS, TCP, TLS, HTTPS status, and timings for
each supplied origin. A 2xx/3xx response from both sides is
`NETWORK_REACHABLE`. `server_risk_verdict=NOT_MEASURED` is intentional.
Reachability cannot determine service-side risk control.

## What was fixed

- A guest process now has an explicit signal snapshot Binder path. Values are
  collected in the guest Context, which preserves the existing real SSAID,
  PackageManager, AppOps, Wi-Fi, and Telephony passthrough behavior.
- The collector records cleartext policy and capability details instead of
  omitting them.
- The diagnostic path persists paired records and a human-readable diff.
- Guest logcat is filtered by the reported PID and signal-related tags, capped
  at 256 KiB. `data-spaces/<appId>/<dataSpaceId>` and the bcore virtual data
  path are both inventoried. An existing empty directory is reported as an
  actual empty directory, while a missing path is reported as a mapping/path
  problem.

## What remains unavailable

- OAID, GAID, and AAID are unavailable when the device supplier or SDK does
  not expose them. The report keeps null plus an unavailable reason.
- The guest cannot report a server-observed public egress IP without an echo
  endpoint. The result states that limitation.
- A guest process that is not running yields `guest_process_unavailable`. The
  tool never substitutes host data.
- No account/login API endpoint is guessed. The tool accepts an observed
  comma-separated origin list. Its defaults are public origins only.
- No real Xiaomi 14 run was available in this lane, so there is no claim about
  the reported 小红书 login outcome.

## Cronet10 boundary

Cronet10 owns engine/bcore `network_management` (`INetworkManagementService`)
and netpolicy privileged-setter compatibility. This lane did not touch those
files and did not add a network-management or netpolicy proxy. The only
engine/bcore files added or changed are the two signal AIDL routes, their
guest collector, and the existing process/Binder bridge methods listed above.

## MCP entry and output path

Call `network_risk_diagnostics` from the existing DSH MCP session with
`appId` set to the installed catalog id. Optionally pass `domains` as a
comma-separated list of observed public HTTPS origins and `pairId` for a
stable evidence name. Output is under the host app private path
`files/diagnostics/network-risk/<pairId>/`. The same `signal-observations.jsonl`
can be recomputed with:

```sh
python3 probes/signal/signal_probe.py signal-observations.jsonl \
  --json signal-report.json --text
```

## Xiaomi 14 acceptance

1. Install the lane APK without changing the version or account state.
2. Ensure the 小红书 catalog entry is ready and start the guest once so the
   guest process Binder is live.
3. Call `network_risk_diagnostics` with the installed 小红书 `appId`. Retain
   the output directory and endpoint access records.
4. Confirm that the JSONL contains native and container records, and that the
   diff lists every unavailable API with its reason. Check the two private
   directory entries to distinguish an empty directory from a path mapping
   failure.
5. Inspect `guest-logcat.txt` during one login attempt. It is filtered and
   bounded, and it must not contain credentials. Keep the full device logcat
   separately only if policy permits.
6. In the guest process context, verify the supplied public 小红书 origins.
   Record DNS/TCP/TLS/HTTPS as `NETWORK_REACHABLE` or `NETWORK_UNAVAILABLE`.
7. Perform one manual 小红书 login after collection and record the literal
   result as `过` or `不过`, including the exact displayed message. A network
   reachable result and a login-risk rejection can coexist. Do not call either
   result a guarantee.

## Verification run

Passed:

```sh
python3 -B -m unittest discover -s probes/signal -p 'test_*.py' -v
```

This ran 12 Python tests. A Java smoke compile of the new guest collector
against Android API 35 stubs also passed. The requested Gradle Android test
could not run in this sandbox because Gradle's daemon cannot open its local
socket (`java.net.SocketException: Operation not permitted`) and the wrapper
distribution download is network-restricted. No Android SDK unit-test result
is claimed.

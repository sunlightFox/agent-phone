# Signal probe record format

One JSON object per line: the same probe APK run natively (`side=native`)
and as a container guest (`side=container`) on the same device, same
network, within the pairing interval. Compare with:

```sh
python3 probes/signal/signal_probe.py observations.jsonl --text \
  --json /tmp/signal-report.json
```

Exit codes: `0` PASS/PASS_WITH_NOTES, `1` FAIL, `2` INSUFFICIENT/invalid.
A PASS means the two sides presented equivalent environment signals in that
round. It does not guarantee acceptance by any third-party risk-control
system.

## Collection

`collector/SignalCollector.kt` and `probe-collector/.../SignalCollector.kt`
are the reference collectors. `probe_collect` with `kind=signals` runs the
host collector. The `network_risk_diagnostics` MCP tool asks the actual bcore
guest process for its own snapshot over `guestSignalSnapshot`, then writes
both records and the diff under the app's private
`files/diagnostics/network-risk/<pair_id>/` directory. A missing guest
process is recorded as unavailable and never replaced with host values.
Collect one record per side per round, with at least two rounds per side so
identifier stability is checked. Endpoint URLs are supplied by the harness
or the diagnostic's public-origin defaults. Account/login API paths are not
guessed or probed. A controlled HTTPS endpoint may echo `server_observed_ip`
as JSON as described in `../docs/network-probe-design.md`.

Identifiers are hashed on-device (truncated SHA-256). Raw Android ID, OAID,
GAID, SSID, or BSSID values never appear in a record. IMEI/IMSI are recorded
as state only (`present` / `null` / `security_exception`); a normal app must
not obtain the values on either side.

## Field classes

| Class | Fields | Rule |
| --- | --- | --- |
| must_match | `server_observed_ip`, `dns_servers`, `dns_answers`, `private_dns_mode`, `private_dns_hostname_hash`, `proxy`, `transports`, `validated`, `metered`, `roaming`, `vpn_active` | Egress/DNS/transport identity. Difference = FAIL, missing = INSUFFICIENT. |
| must_match | `wifi_ssid_hash`, `wifi_bssid_hash`, `wifi_mac_state`, `wifi_ip_present` | `redacted` is a value: both sides redacted MATCHes; one side redacted and the other present is a permission-state inconsistency (FAIL). |
| must_match | `network_operator`, `sim_operator`, `network_country_iso`, `sim_country_iso`, `phone_type`, `imei_state`, `imsi_state` | Carrier identity and identifier-access state. |
| must_match | `oaid_hash`, `gaid_hash` | Device-level advertising IDs: same device, same value. Empty on the guest side is the classic virtual-environment tell. |
| must_match | `build_model`, `build_manufacturer`, `build_fingerprint`, `sdk_int` | Build identity is read from the real device on both sides. |
| must_match | `permission_states`, `appop_states` | Objects keyed by permission/op. Guest answers are converged to guest-declared AND host-held; they must equal the native probe's states under the same grants. |
| must_match | `capability_internet`, `capability_not_restricted`, `capability_not_suspended`, `capability_not_vpn` | Real `NetworkCapabilities` booleans from the active network. Missing API values remain unavailable. |
| must_match | `cleartext_permitted`, `cleartext_policy_source` | Real package-scoped `NetworkSecurityPolicy` decision. No cleartext policy is changed by the probe. |
| scoped | `android_id_hash` + `android_id_format_ok`, `aaid_hash` + `aaid_format_ok` | Per-app/per-user by platform design: both sides present and well-formed, values expected to differ (`SCOPED_DIFFERENT`). Missing or malformed on either side = FAIL. Must be stable across rounds on each side. |
| presence | `system_package_count`, `installed_package_count` | Container must see the system package set (>=90% of native count) and a non-near-empty installed list. |
| presence | `host_package_visible` | Must be `false` on the container side. |
| presence | `installer_package` | Same installer = MATCH; guest `null` with a native installer = WARN (truthful for a guest-only install, but a visible difference); different non-null = FAIL. |
| presence | `vending_present` | Play presence must agree with reality on both sides. |
| diagnostic | `container_trace`, `guest_process_name`, `guest_data_dir_shape` | Recorded for diagnosis only. Paths and process names describe the guest mapping. They are not made equal and do not imply a risk-control result. |

Each signal diff row also contains `host_value`, `guest_value`, a Chinese
`status` (`一致`, `不一致`, `不可得`, or `记录`), and `basis`. The English
`verdict` is retained for machine processing. `network_probe_results` contains
one result per supplied URL with DNS, TCP, TLS, HTTPS status and timing. A
successful 2xx/3xx response is `NETWORK_REACHABLE`. `server_risk_verdict` is
always `NOT_MEASURED` because reachability cannot establish a third-party
service decision.

## Guest-side diagnostics

The bcore signal proxies log one `SignalDiag` line per relevant read
(logcat tag per proxy, e.g. `PackageManagerStub`, `IAppOpsManagerProxy`,
`IWifiManagerProxy`; SSAID under `SignalDiag`). Values are counts, states,
or short hashes only. During a real guest login attempt:

```sh
adb logcat -s PackageManagerStub IAppOpsManagerProxy IWifiManagerProxy SignalDiag
```

shows what the guest actually observed: installed-package counts,
checkPermission results, appop modes, Wi-Fi redaction state, installer, and
the scoped Android ID hash. Compare the Android ID hash across guest
restarts (stable) and against the native app's (different, by design).

The diagnostic export includes `guest-logcat.txt`, filtered by the real guest
PID and signal-related tags, with a 256 KiB cap. It also includes
`private-directory-inventory.json` for both `data-spaces/<appId>/<dataSpaceId>`
and the bcore virtual data path. Inventory records path existence, entry count,
size, and an explicit empty-directory proof. Files whose names suggest
accounts, tokens, passwords, cookies, secrets, credentials, authentication,
sessions, or keys are listed by name and size only. Other files are copied
read-only up to 64 KiB each.

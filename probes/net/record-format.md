# Network probe record format

The input is JSON Lines. Each client observation is one JSON object. A server
record is an object with `record_type` set to `server`. The reader accepts the
`probe-collector` MCP envelope and extracts its measured `sample` object (or
parses `sample_json`) while retaining the envelope `claim` and `evidence_level`.
It also accepts the app tool's nested `network` object and camelCase field
names when the caller includes the real `probeId`, `pairId`, `side`, `actor`,
`appId`, and `timestampIso` metadata. The app tool does not accept pairing
metadata in its existing contract. A capture wrapper must attach the values
from its real invocation context, and the parser leaves missing metadata
invalid. Values are retained as provided. Private domains and credentials may
be redacted in a report, but a comparison value must not be replaced by a
placeholder. Hash a value when a redacted representation is required.

## Client fields

| Field | Type | Source | Required | Redaction rule |
| --- | --- | --- | --- | --- |
| `probe_id` | string | client-generated correlation ID | yes | Keep exact ID |
| `pair_id` | string | client pairing script | yes | Keep exact ID |
| `side` | `native` or `container` | test harness | yes | None |
| `actor` | `manual`, `agent`, or `unknown` | test harness | recommended | None |
| `app_id` | string | test harness/package label | yes | Hash only if sensitive |
| `timestamp_iso` | ISO-8601 string | Android clock | yes | Keep time or document time redaction |
| `endpoint_id` | string | controlled endpoint config | yes for comparison | Private host may be hashed in a report, with comparison value retained |
| `dns_query_name` | string/null | Android resolver observation | yes in schema | Private domain may be hashed in a report |
| `dns_answers` | list/null | resolver observation | yes in schema | Hash individual private values if redacted |
| `dns_ms` | number/null | monotonic duration of one resolver phase | required for timed pair | None |
| `tcp_connect_ms` | number/null | monotonic TCP connect, including HTTP proxy CONNECT when used | required for timed pair | None |
| `tls_handshake_ms` | number/null | one platform-default SSLSocket handshake | required for timed pair | None |
| `https_ttfb_ms` | number/null | request write to first HTTP response byte | required for timed pair | None |
| `https_total_ms` | number/null | request write through bounded response body read | required for timed pair | None |
| `total_ms` | number/null | resolver start through final endpoint stage | required for timed pair | None |
| `dns_servers` | list/null | `LinkProperties.dnsServers` | yes in schema | Hash private addresses if redacted |
| `private_dns_mode` | string/null | Android settings/`LinkProperties` | yes in schema | None |
| `private_dns_hostname` | string/null | Android settings | yes in schema | Hash private hostname if redacted |
| `network_id` | string/null | Android active `Network` identity | yes in schema | Hash stable identifiers if needed |
| `transports` | list/null | `NetworkCapabilities` | yes in schema | None |
| `network_type` | string/null | joined active network transport labels | recommended | None |
| `validated` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `metered` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `roaming` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `proxy` | object/string/null | `LinkProperties` proxy | yes in schema | Remove credentials and hash private host values |
| `vpn_active` | boolean/null | active network capabilities/harness | yes in schema | None |
| `tls_version` | string/null | platform-default SSLSocket used for the HTTPS request and/or server record | yes in schema | None |
| `tls_cipher` | string/null | same TLS session as the HTTPS request and/or server record | yes in schema | None |
| `tls_probe_cipher` | string/null | legacy compatibility field; may be null when the request uses one TLS session | optional | None |
| `cert_sha256` | string/null | leaf certificate from the HTTPS request TLS session and/or server record | yes in schema | Hash is already the comparison representation |
| `sni` | string/null | TLS host name, omitted for IP literal hosts | yes in schema | Hash private names if redacted |
| `sni_note` | string/null | SNI omission or endpoint-host configuration note | optional | Remove private host details |
| `tls_source` | string | source for TLS version, cipher, and certificate | optional | None |
| `tls_error` | string | TLS handshake exception class, empty on success | optional | Retain error class only |
| `http_status` | integer/null | HTTPS response | yes in schema | None |
| `server_observed_ip` | string/null | server log, optionally echoed by client | yes in schema | Hash only in a report, never substitute for comparison |
| `server_time_iso` | ISO-8601/null | server log | yes in schema | Keep or document time redaction |
| `dns_error` | string | Android resolver exception class, empty on success | optional | Remove credentials, retain error class |
| `error` | string | Android HTTPS request failure or ADB `endpoint_not_probed_via_adb` marker | yes in schema | Remove credentials, retain error class |
| `api_unavailable` | list of field names | Android API capability | yes in schema | Field names are not redacted |
| `nat_change_explained` | boolean | paired-round evidence note | yes in schema | None |
| `explanation_note` | string | tester evidence note | required when explanation is true | Remove credentials, retain reproducible explanation |

## Known absence and unavailable fields

Pair identity includes `pair_id` and `actor`. Missing or empty actor values
are read as `unknown` and force `INSUFFICIENT`, so manual and agent rounds
cannot complete each other's pairs.

When a setting is known to be absent, record an explicit sentinel. Native and
container collectors must use the same sentinel vocabulary and casing so
identical values can `MATCH`.

The Android probe collector records one device resolver lookup, performs one
TLS handshake, then sends one HTTPS GET over that TLS session. Direct traffic
connects to the resolved address. Explicit HTTP proxy traffic connects to the
proxy and sends `CONNECT endpoint-host:port`, so origin resolution happens on
the proxy and is not represented by `dns_ms`. A handshake failure leaves
`tls_version` null and fills both `tls_error` and `error`, because the same
HTTPS request cannot proceed. A DNS failure fills `dns_error` and prevents
later stages. Each failed phase has a null duration and an error field. TLS
uses an absolute socket-close deadline in addition to per-read timeouts.
Proxy use is preserved through the platform ProxySelector or explicit
LinkProperties HTTP proxy. Unsupported PAC selection fails unavailable instead
of falling back to direct traffic.

`dns_ms`, `tcp_connect_ms`, `tls_handshake_ms`, `https_ttfb_ms`,
`https_total_ms`, and `total_ms` are non-negative monotonic durations. Timing
values are summarized by side with nearest-rank p50/p95. Their difference is
reported as a diagnostic. This lane defines no separate numeric network-delay
threshold. Older rows parse without those keys but cannot produce a timed
network PASS.

* When `private_dns_mode` is `"off"`, set `private_dns_hostname` to `"off"`.
* When the connection is direct (no proxy), set `proxy` to `"DIRECT"`.

If the setting cannot be determined, use `null` and list the field in
`api_unavailable` if its API is unavailable. Either `null` or a listing in
`api_unavailable` makes the field `UNAVAILABLE`, even on both sides.

## Server record

Use one line such as

```json
{"record_type":"server","probe_id":"p-native","server_observed_ip":"198.51.100.4","server_time_iso":"2026-01-01T00:00:01Z","tls_version":"TLSv1.3","cert_sha256":"..."}
```

The server merges by `probe_id`. A supplied server value wins for
`server_observed_ip`, `tls_version`, and `cert_sha256`. If it conflicts with a
client value, the conflict is retained and the pair is FAIL. A server record
without an observation is reported as an unmatched server record.

## Pairing

Pair native and container observations by exact `pair_id`, with one observation
per side. Duplicate sides and unpaired IDs are INSUFFICIENT. Pair timestamps
must be at most the configured interval apart, 60 seconds by default. The
default tool compares every field in the table. DNS answers, DNS servers, and
transports are compared as order-insensitive sets.

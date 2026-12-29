# Network probe record format

The input is JSON Lines. Each client observation is one JSON object. A server
record is an object with `record_type` set to `server`. Values are retained as
provided. Private domains and credentials may be redacted in a report, but a
comparison value must not be replaced by a placeholder. Hash a value when a
redacted representation is required.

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
| `dns_servers` | list/null | `LinkProperties.dnsServers` | yes in schema | Hash private addresses if redacted |
| `private_dns_mode` | string/null | Android settings/`LinkProperties` | yes in schema | None |
| `private_dns_hostname` | string/null | Android settings | yes in schema | Hash private hostname if redacted |
| `network_id` | string/null | Android active `Network` identity | yes in schema | Hash stable identifiers if needed |
| `transports` | list/null | `NetworkCapabilities` | yes in schema | None |
| `validated` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `metered` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `roaming` | boolean/null | `NetworkCapabilities` | yes in schema | None |
| `proxy` | object/string/null | `LinkProperties` proxy | yes in schema | Remove credentials and hash private host values |
| `vpn_active` | boolean/null | active network capabilities/harness | yes in schema | None |
| `tls_version` | string/null | independent platform-default SSLSocket handshake session protocol and/or server record | yes in schema | None |
| `tls_cipher` | string/null | HTTPS URLConnection TLS connection and/or server record | yes in schema | None |
| `tls_probe_cipher` | string/null | independent SSLSocket cipher when it differs from `tls_cipher` | optional | None |
| `cert_sha256` | string/null | HTTPS URLConnection certificate hash and/or server record | yes in schema | Hash is already the comparison representation |
| `sni` | string/null | TLS host name, omitted for IP literal hosts | yes in schema | Hash private names if redacted |
| `sni_note` | string/null | SNI omission or independent-handshake configuration note | optional | Remove private host details |
| `tls_source` | string | source split for TLS version, cipher, and certificate | optional | None |
| `tls_error` | string | independent TLS handshake exception class, empty on success | optional | Retain error class only |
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

The Android collector performs the HTTPS GET and the independent TLS
handshake as separate connections. A handshake failure leaves `tls_version`
null, lists it in `api_unavailable`, and fills `tls_error` without filling
`error`. The latter remains reserved for the HTTPS request outcome. A DNS
failure similarly fills `dns_error` and does not overwrite either HTTPS or TLS
outcomes.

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

# Probe comparison report

**Evidence level:** `L0_SYNTHETIC`
**Claim:** `NOT_CLAIMED`
**Redline verdict:** `INSUFFICIENT_EVIDENCE`

> **INSUFFICIENT EVIDENCE: L0_SYNTHETIC cannot establish Xiaomi 14 L3 redlines**

## Paired native/container table

Each row keeps one app and one actor together. `INSUFFICIENT` means the source measurement is missing. Timing deltas are descriptive because this lane has no separate latency threshold.

| App | Actor | Cold native p50 ms | Cold container p50 ms | Cold diff ms / % | Drop native/container % | Drop diff pp / % | DNS native/container p50 ms | DNS diff ms / % | HTTPS TTFB native/container p50 ms | TTFB diff ms / % | Egress IP same | Network type same | 30m zero crash/ANR | Cold | Frames | Network | Redline |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|---|---|---|---|---|
| synthetic.reader | manual | 1000 | 1200 | 200 / 20 | 1 / 6 | 5 / 500 | 12 / 13 | 1 / 8.33 | 31 / 32 | 1 / 3.23 | True | True | True | PASS | PASS | PASS | PASS |

## Performance and stability details

| App | Launch type | Actor | Native p50/p95 ms | Container p50/p95 ms | Slowdown p50/p95 % | Late rate native/container | Frame difference pp | Crash native/container | ANR native/container | Verdict |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|
| synthetic.reader | cold_guest | manual | 1000/1000 | 1200/1200 | 20/20 | null/null | null | null/null | null/null | PASS |
| synthetic.reader | frame | manual | null/null | null/null | null/null | 1/6 | 5 | null/null | null/null | PASS |
| synthetic.reader | stability | manual | null/null | null/null | null/null | null/null | null | null/0 | null/0 | PASS |

## Network field comparison

| Pair | App | Actor | Field | Native | Container | Result | Pair verdict |
|---|---|---|---|---|---|---|---|
| syn-pair-1 | synthetic.reader | manual | endpoint_id | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | dns_query_name | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | dns_answers | ["192.0.2.10", "192.0.2.11"] | ["192.0.2.11", "192.0.2.10"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | dns_servers | ["192.0.2.53"] | ["192.0.2.53"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | private_dns_mode | off | off | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | private_dns_hostname | off | off | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | network_id | net-synthetic | net-synthetic | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | transports | ["WIFI"] | ["WIFI"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | network_type | WIFI | WIFI | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | validated | True | True | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | metered | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | roaming | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | proxy | DIRECT | DIRECT | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | vpn_active | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | tls_version | TLSv1.3 | TLSv1.3 | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | tls_cipher | TLS_AES_128_GCM_SHA256 | TLS_AES_128_GCM_SHA256 | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | cert_sha256 | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | sni | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | manual | server_observed_ip | 198.51.100.20 | 198.51.100.20 | MATCH | PASS |

Performance sub-verdict: `PASS`. Network sub-verdict: `PASS`.

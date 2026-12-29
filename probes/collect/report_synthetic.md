# Probe comparison report

**Evidence level:** `L0_SYNTHETIC`
**Claim:** `NOT_CLAIMED`
**Redline verdict:** `INSUFFICIENT_EVIDENCE`

> **INSUFFICIENT EVIDENCE: L0_SYNTHETIC cannot establish Xiaomi 14 L3 redlines**

## Performance and stability

| App | Launch type | Native p50/p95 ms | Container p50/p95 ms | Slowdown p50/p95 % | Late rate native/container | Frame difference pp | Crash native/container | ANR native/container | Verdict |
|---|---|---:|---:|---:|---:|---:|---:|---:|---|
| synthetic.reader | cold_guest | 1000/1000 | 1200/1200 | 20/20 | null/null | null | null/null | null/null | PASS |
| synthetic.reader | frame | null/null | null/null | null/null | 1/6 | 5 | null/null | null/null | PASS |
| synthetic.reader | stability | null/null | null/null | null/null | null/null | null | null/0 | null/0 | PASS |

## Network field comparison

| Pair | App | Field | Native | Container | Result | Pair verdict |
|---|---|---|---|---|---|---|
| syn-pair-1 | synthetic.reader | endpoint_id | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | dns_query_name | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | dns_answers | ["192.0.2.10", "192.0.2.11"] | ["192.0.2.11", "192.0.2.10"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | dns_servers | ["192.0.2.53"] | ["192.0.2.53"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | private_dns_mode | off | off | MATCH | PASS |
| syn-pair-1 | synthetic.reader | private_dns_hostname | off | off | MATCH | PASS |
| syn-pair-1 | synthetic.reader | network_id | net-synthetic | net-synthetic | MATCH | PASS |
| syn-pair-1 | synthetic.reader | transports | ["WIFI"] | ["WIFI"] | MATCH | PASS |
| syn-pair-1 | synthetic.reader | validated | True | True | MATCH | PASS |
| syn-pair-1 | synthetic.reader | metered | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | roaming | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | proxy | DIRECT | DIRECT | MATCH | PASS |
| syn-pair-1 | synthetic.reader | vpn_active | False | False | MATCH | PASS |
| syn-pair-1 | synthetic.reader | tls_version | TLSv1.3 | TLSv1.3 | MATCH | PASS |
| syn-pair-1 | synthetic.reader | tls_cipher | TLS_AES_128_GCM_SHA256 | TLS_AES_128_GCM_SHA256 | MATCH | PASS |
| syn-pair-1 | synthetic.reader | cert_sha256 | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | MATCH | PASS |
| syn-pair-1 | synthetic.reader | sni | controlled.example | controlled.example | MATCH | PASS |
| syn-pair-1 | synthetic.reader | server_observed_ip | 198.51.100.20 | 198.51.100.20 | MATCH | PASS |

Performance sub-verdict: `PASS`. Network sub-verdict: `PASS`.

# Network parity probe design

## Controlled endpoint

Operate an endpoint owned by the test team over HTTPS. The endpoint logs the
request `probe_id` from a path segment or a non-secret header, source egress IP,
server timestamp, negotiated TLS version and cipher, certificate hash, SNI, and
HTTP status. The identifier carries no credentials. Retain the server log with
the client JSONL and make the time zone and clock source explicit.

The endpoint must not redirect through a proxy, rewrite headers, or use a test
DNS answer. Use the normal Android HTTPS client and certificate verification.

## Android collection

Collect the active `ConnectivityManager` `Network`, its
`NetworkCapabilities` transports, validated, metered, roaming, and VPN state.
Collect `LinkProperties` DNS servers, proxy, and available Private DNS details.
Use the default resolver and default TLS stack. Do not add custom DNS or DoH,
proxy tunnels, fixed egress, user-agent overrides, hostname-verifier bypasses,
or other changes that rewrite environment signals.

Record the DNS query and answer observation when the platform exposes it. DNS
cache can make a query absent from a packet trace. Record that caveat. An app's
own DoH is a separate round and is recorded as such, never substituted for the
default resolver result.

## Rounds and pairing

Run native and container observations in alternating or randomized order with
less than 60 seconds between paired timestamps. Keep Wi-Fi, cellular, and a
controlled network switch as separate rounds. User-selected VPN and Private
DNS modes are separate rounds and follow the same system policy. Do not force a
VPN, Private DNS server, resolver, proxy, or egress address for the test.

The tool marks an unavailable Android API as `api_unavailable` and reports the
field as `UNAVAILABLE`. It never invents a value. A server-observed egress
mismatch is FAIL unless a reproducible carrier/NAT change is documented on the
pair with `nat_change_explained=true` and a non-empty note. That case is
`PASS_WITH_EXPLAINED_EGRESS`, not an ordinary PASS.

## Interpretation

PASS means the supplied controlled endpoint saw equivalent values for all
compared fields in that round. It does not guarantee behavior at third-party
endpoints, acceptance by fraud or risk-control systems, or equivalence under a
different carrier, DNS cache state, VPN, or Private DNS policy.

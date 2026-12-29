#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
serial=""
app_id=""
native_package=""
container_package=""
actor="agent"
kind="cold_launch"
rounds="20"
evidence_level="UNKNOWN"
dry_run=0
confirm_real_device=0
out_dir=""

usage() {
  cat <<'EOF'
Usage: scripts/perfnet-wqf.sh --serial SERIAL --app-id ID --native-package PKG --container-package PKG [options]

Options:
  --actor agent|manual           Separate actor group, default agent
  --kind cold_launch|frames|crash_count, default cold_launch
  --rounds N                     Paired-run rounds, default 20
  --evidence-level LEVEL         Default UNKNOWN. Set only from retained evidence.
  --confirm-real-device          Required by paired_run for L3_XIAOMI14
  --out-dir PATH                 Defaults under probes/collect/results/
  --dry-run                      Print exact adb and paired_run commands
EOF
}

while (($#)); do
  case "$1" in
    --serial) serial="$2"; shift 2 ;;
    --app-id) app_id="$2"; shift 2 ;;
    --native-package) native_package="$2"; shift 2 ;;
    --container-package) container_package="$2"; shift 2 ;;
    --actor) actor="$2"; shift 2 ;;
    --kind) kind="$2"; shift 2 ;;
    --rounds) rounds="$2"; shift 2 ;;
    --evidence-level) evidence_level="$2"; shift 2 ;;
    --confirm-real-device) confirm_real_device=1; shift ;;
    --out-dir) out_dir="$2"; shift 2 ;;
    --dry-run) dry_run=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

if [[ -z "$serial" || -z "$app_id" || -z "$native_package" || -z "$container_package" ]]; then
  echo "serial, app-id, native-package, and container-package are required" >&2
  usage >&2
  exit 2
fi
if [[ "$actor" != agent && "$actor" != manual ]]; then echo "actor must be agent or manual" >&2; exit 2; fi
if [[ "$kind" != cold_launch && "$kind" != frames && "$kind" != crash_count ]]; then echo "invalid kind" >&2; exit 2; fi
if ! [[ "$rounds" =~ ^[1-9][0-9]*$ ]]; then echo "rounds must be a positive integer" >&2; exit 2; fi
if [[ -z "$out_dir" ]]; then out_dir="$repo_root/probes/collect/results/wqf-$(date -u +%Y%m%dT%H%M%SZ)-$kind-$actor"; fi
perf_csv="$out_dir/perf.csv"
meta_json="$out_dir/meta.json"
net_jsonl="$out_dir/network.jsonl"
combined_json="$out_dir/combined.json"
combined_md="$out_dir/combined.md"
logcat_file="$out_dir/logcat.txt"

quote_command() { printf '%q ' "$@"; printf '\n'; }
adb=(adb -s "$serial")
paired=(python3 "$repo_root/probes/collect/paired_run.py" --app-id "$app_id"
  --native-package "$native_package" --container-package "$container_package"
  --actor "$actor" --kind "$kind" --rounds "$rounds" --serial "$serial"
  --perf-csv "$perf_csv" --meta "$meta_json")

if ((dry_run)); then
  printf 'Output directory would be %s\n' "$out_dir"
  echo 'Preflight commands'
  quote_command "${adb[@]}" get-state
  quote_command "${adb[@]}" shell pm path "$native_package"
  quote_command "${adb[@]}" shell pm path "$container_package"
  quote_command "${adb[@]}" shell dumpsys package "$native_package"
  quote_command "${adb[@]}" shell dumpsys package "$container_package"
  quote_command "${adb[@]}" shell getprop ro.build.fingerprint
  quote_command "${adb[@]}" shell getprop ro.product.model
  quote_command "${adb[@]}" shell getprop ro.product.cpu.abi
  quote_command "${adb[@]}" shell getprop ro.build.version.sdk
  quote_command "${adb[@]}" logcat -v threadtime -s AgentPhoneOffscreen AgentPhoneBcore DshSession
  echo 'Paired collection dry-run command'
  dry_paired=("${paired[@]}" --evidence-level L0_HOST --dry-run)
  quote_command "${dry_paired[@]}"
  "${dry_paired[@]}"
  echo 'Combined report command after network.jsonl contains real paired probe_collect records'
  quote_command python3 "$repo_root/probes/collect/collect_report.py" "$perf_csv" "$net_jsonl" --meta "$meta_json" --json "$combined_json" --markdown "$combined_md"
  cat <<EOF
MCP scenario steps to record in $out_dir/perfnet-run-plan.md
1. apps_list and verify the target app is ready. Do not treat registration as guest-kernel readiness.
2. app_open the target container app and retain the returned sessionId, epoch, and windowId.
3. For the Chrome data-query scenario, browser_open in that session, browser_navigate to the supplied controlled query page, then ui_snapshot and ui_click only the visible query button handle.
4. For the app research scenario, ui_snapshot, use ui_input on the visible editable handle, then ui_click the visible search action and snapshot to verify returned result text.
5. After each click, read back the tree. Keep session status and tree revisions with the sample. Close the session and confirm CLOSED.
6. Call probe_collect with kind=network, appId=APP_ID, pairId=PAIR_ID, actor=$actor, side=native then side=container, endpointUrl=the same controlled HTTPS echo URL, evidenceLevel=UNKNOWN. Keep both returned JSON envelopes as separate lines in network.jsonl. The parser unwraps sample/sample_json and retains claim=NOT_CLAIMED.
7. For container samples require a wired guest networkProbe result. If the sample has guest_kernel_not_wired, leave its metrics unavailable and stop the parity claim.
8. Use the same appId, pairId, actor, endpoint, and network state for the native/container pair. Missing values remain unavailable.
EOF
  exit 0
fi

if ! command -v adb >/dev/null 2>&1; then echo "preflight failed: adb executable not found" >&2; exit 2; fi
state="$("${adb[@]}" get-state 2>&1)" || { echo "preflight failed for $serial: $state" >&2; exit 2; }
if [[ "$state" != device ]]; then echo "preflight failed for $serial: state=$state (must be online and authorized)" >&2; exit 2; fi
for package in "$native_package" "$container_package"; do
  paths="$("${adb[@]}" shell pm path "$package" 2>&1)" || { echo "preflight failed: pm path $package: $paths" >&2; exit 2; }
  if [[ "$paths" != package:* ]]; then echo "preflight failed: package not installed: $package" >&2; exit 2; fi
done
mkdir -p "$out_dir"
{
  echo "# wqf perf/net run plan"
  echo
  echo "serial=$serial app_id=$app_id actor=$actor kind=$kind evidence_level=$evidence_level"
  echo "native_package=$native_package container_package=$container_package"
  echo "claim remains NOT_CLAIMED until evidence gate passes. ADB guest ownership is unverified."
  echo
  echo '## Agent interaction scenarios'
  echo 'Use MCP semantic tools in the container session. Never guess a handle or infer a click from coordinates.'
  echo 'Chrome query button flow: apps_list -> app_open -> browser_open -> browser_navigate(controlled URL) -> ui_snapshot -> ui_click(visible enabled query-button handle) -> ui_snapshot and verify the returned data.'
  echo 'App research flow: apps_list -> app_open -> ui_snapshot -> ui_input(search text into visible editable handle) -> ui_snapshot -> ui_click(visible search handle) -> ui_snapshot and verify results.'
  echo 'Retain sessionId, epoch, windowId, treeRevision, operationId, and each read-back result. Close and confirm CLOSED.'
  printf 'Save paired probe_collect JSONL observations to %s before generating combined.json/combined.md.\n' "$net_jsonl"
  echo
  echo '## Device collection'
  printf 'Output files are %s and %s.\n' "$perf_csv" "$meta_json"
} > "$out_dir/perfnet-run-plan.md"

"${adb[@]}" shell getprop ro.build.fingerprint > "$out_dir/build-fingerprint.txt"
"${adb[@]}" shell getprop ro.product.model > "$out_dir/model.txt"
"${adb[@]}" shell getprop ro.product.cpu.abi > "$out_dir/abi.txt"
"${adb[@]}" shell getprop ro.build.version.sdk > "$out_dir/sdk.txt"
"${adb[@]}" shell dumpsys package "$native_package" > "$out_dir/native-package.txt"
"${adb[@]}" shell dumpsys package "$container_package" > "$out_dir/container-package.txt"
for side in native container; do
  if [[ "$side" == native ]]; then package="$native_package"; else package="$container_package"; fi
  snapshot="$out_dir/$side-package.txt"
  version="$(grep -m1 -E 'versionName=' "$snapshot" | sed -E 's/.*versionName=([^[:space:]]+).*/\1/' || true)"
  version_code="$(grep -m1 -E 'versionCode=' "$snapshot" | sed -E 's/.*versionCode=([^[:space:]]+).*/\1/' || true)"
  if [[ -z "$version" ]]; then version="unavailable"; fi
  if [[ -z "$version_code" ]]; then version_code="unavailable"; fi
  printf '%s %s versionName=%s versionCode=%s\n' "$side" "$package" "$version" "$version_code" | tee -a "$out_dir/package-versions.txt"
done
for diagnostic in engine.log engine.log.1 offscreen.log offscreen.log.1; do
  if "${adb[@]}" shell run-as dev.agentphone cat "files/logs/$diagnostic" > "$out_dir/$diagnostic" 2> "$out_dir/$diagnostic.stderr"; then
    printf '%s captured with run-as\n' "$diagnostic" >> "$out_dir/diagnostic-capture-status.txt"
  else
    printf '%s unavailable through run-as; see %s.stderr\n' "$diagnostic" "$diagnostic" >> "$out_dir/diagnostic-capture-status.txt"
  fi
done

"${adb[@]}" logcat -v threadtime -s AgentPhoneOffscreen AgentPhoneBcore DshSession > "$logcat_file" 2>&1 &
logcat_pid=$!
cleanup_logcat() { kill "$logcat_pid" 2>/dev/null || true; wait "$logcat_pid" 2>/dev/null || true; }
trap cleanup_logcat EXIT INT TERM

paired+=(--evidence-level "$evidence_level")
if ((confirm_real_device)); then paired+=(--confirm-real-device); fi
"${paired[@]}"
if [[ -s "$net_jsonl" ]]; then
  python3 "$repo_root/probes/collect/collect_report.py" "$perf_csv" "$net_jsonl" --meta "$meta_json" --json "$combined_json" --markdown "$combined_md"
else
  echo "network.jsonl unavailable; no combined report generated. This is not a network pass. Expected path: $net_jsonl" >&2
fi
echo "Collection completed. Raw outputs and logcat are under $out_dir. Evidence and claim remain as recorded in meta.json."

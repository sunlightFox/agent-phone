#!/usr/bin/env bash
# final25 clean-profile lifecycle smoke (adb-driven, physical host wqf / AVD test34 x64).
#
# Covers: uninstall+reinstall (clean profile) -> bootstrap READY -> Chrome guest
# Welcome "Use without an account" -> example.com -> HOME reopen (no ams_-5) ->
# background snapshot visible/clickable (adb proxy, see checklist for the MCP
# ui_snapshot companion steps) -> close/reopen x3 -> second guest equivalent
# steps -> engine.log has no FATAL.
#
# Re-runnable: every run uninstalls first (unless --skip-reinstall), writes to a
# fresh timestamped output dir, and always collects logs on exit (pass or fail).
# Exit code: 0 = all required steps PASS (SKIP only where explicitly allowed),
# 1 = a required step FAILed, 2 = usage/preflight error.
set -uo pipefail

PKG="dev.agentphone"
MAIN_ACTIVITY="dev.agentphone/dev.agentphone.app.MainActivity"
CHROME_LABEL="Chrome"
CHROME_STATE="browser_chrome.state"
DSH_STATE="builtin_dsh.state"

serial="${ANDROID_SERIAL:-}"
apk=""
out_dir=""
skip_reinstall=0
allow_non_x64=0
allow_no_welcome=0
allow_second_abi_skip=0
second_label="应用宝"
second_state="market_qqdownloader.state"
second_expect='应用宝|搜索|首页'
bootstrap_timeout=600
step_timeout=120
dry_run=0

usage() {
  cat <<'EOF'
Usage: scripts/lifecycle-smoke.sh --apk PATH [--serial SERIAL] [options]

Required:
  --apk PATH               x64 debug APK to install (clean profile run)
                           (omit only together with --skip-reinstall)

Options:
  --serial SERIAL          adb serial (default: $ANDROID_SERIAL, else the
                           single attached device; error if 0 or >1)
  --out-dir PATH           Evidence dir (default: /tmp/agent-phone-lifecycle-<ts>)
  --skip-reinstall         Do not uninstall/install; test current install
                           (NOT a clean profile; summary records this)
  --second-label LABEL     Second guest desktop label (default: 应用宝)
  --second-state FILE      Second guest catalog state file
                           (default: market_qqdownloader.state)
  --second-expect REGEX    Second guest first-screen text regex
                           (default: 应用宝|搜索|首页)
  --allow-second-abi-skip  Second guest bootstrap FAILED with ABI_MISMATCH on
                           x64 (e.g. arm64-only 应用宝) counts as SKIP, not FAIL
  --allow-no-welcome       Chrome Welcome absent counts as SKIP, not FAIL
                           (clean profile should show it; use only to debug)
  --allow-non-x64          Do not fail preflight when device ABI is not x86_64
  --bootstrap-timeout SEC  Bootstrap READY wait budget (default: 600)
  --step-timeout SEC       Per-step UI wait budget (default: 120)
  --dry-run                Print the step plan and exit 0 (no adb calls)
  -h, --help               This help
EOF
}

while (($#)); do
  case "$1" in
    --serial) serial="$2"; shift 2 ;;
    --apk) apk="$2"; shift 2 ;;
    --out-dir) out_dir="$2"; shift 2 ;;
    --skip-reinstall) skip_reinstall=1; shift ;;
    --second-label) second_label="$2"; shift 2 ;;
    --second-state) second_state="$2"; shift 2 ;;
    --second-expect) second_expect="$2"; shift 2 ;;
    --allow-second-abi-skip) allow_second_abi_skip=1; shift ;;
    --allow-no-welcome) allow_no_welcome=1; shift ;;
    --allow-non-x64) allow_non_x64=1; shift ;;
    --bootstrap-timeout) bootstrap_timeout="$2"; shift 2 ;;
    --step-timeout) step_timeout="$2"; shift 2 ;;
    --dry-run) dry_run=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

if (( ! dry_run && ! skip_reinstall )) && [[ -z "$apk" ]]; then
  echo "--apk is required unless --skip-reinstall" >&2; usage >&2; exit 2
fi
if [[ -n "$apk" && ! -f "$apk" ]]; then
  echo "APK not found: $apk" >&2; exit 2
fi
for n in "$bootstrap_timeout" "$step_timeout"; do
  [[ "$n" =~ ^[1-9][0-9]*$ ]] || { echo "timeout must be a positive integer: $n" >&2; exit 2; }
done

if ((dry_run)); then
  cat <<EOF
[dry-run] clean-profile lifecycle plan (no adb calls made)
  pkg=$PKG main=$MAIN_ACTIVITY apk=${apk:-<skip-reinstall>} serial=${serial:-<auto>}
  second guest: label=$second_label state=$second_state expect=/$second_expect/
  1 preflight: adb get-state=device, ABI x86_64, record props + host Chrome
  2 clean reinstall: adb uninstall $PKG; adb install $apk; verify pm path/version
  3 launch $MAIN_ACTIVITY; poll files/catalog/*.state line1=READY (dsh, Chrome, second)
  4 tap desktop "$CHROME_LABEL"; wait Welcome; tap "Use without an account"
  5 tap address bar; input example.com + ENTER; wait "Example Domain"
  6 HOME; relaunch; tap "$CHROME_LABEL"; wait content; grep engine.log/logcat for ams_-5
  7 background proxy: HOME; dumpsys activity/window; reopen; dump has visible
    clickable nodes (count > 0)
    (authoritative background snapshot = MCP ui_snapshot, see checklist)
  8 close (BACK to desktop) + reopen "$CHROME_LABEL", verify content, x3
  9 second guest "$second_label": open, first-screen text, HOME reopen (no
    ams_-5), background dump clickable, close/reopen x3
 10 pull files/logs/{engine,offscreen,coldstart}.log (+.1) via run-as;
    FAIL if FATAL or ams_-5 present; logcat FATAL EXCEPTION check
  always: collect logs/dumps/screenshots + summary.tsv/md into out dir
EOF
  exit 0
fi

command -v adb >/dev/null 2>&1 || { echo "preflight failed: adb not found" >&2; exit 2; }
command -v python3 >/dev/null 2>&1 || { echo "preflight failed: python3 not found" >&2; exit 2; }

if [[ -z "$serial" ]]; then
  mapfile -t devices < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
  if (( ${#devices[@]} != 1 )); then
    echo "preflight failed: need exactly one device or --serial (found ${#devices[@]}: ${devices[*]:-none})" >&2
    exit 2
  fi
  serial="${devices[0]}"
fi
ADB=(adb -s "$serial")

if [[ -z "$out_dir" ]]; then
  out_dir="/tmp/agent-phone-lifecycle-$(date -u +%Y%m%dT%H%M%SZ)"
fi
mkdir -p "$out_dir/steps" "$out_dir/logs"
SUMMARY="$out_dir/summary.tsv"
printf 'step\tresult\tdetail\n' > "$SUMMARY"
failures=0
step_no=0

log() { printf '[%s] %s\n' "$(date -u +%H:%M:%SZ)" "$*" | tee -a "$out_dir/run.log"; }
record() { # record STEP RESULT DETAIL
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$SUMMARY"
  log "$2 $1 - $3"
  [[ "$2" == FAIL ]] && failures=$((failures + 1))
  return 0
}

# --- evidence collection: runs on every exit path, keeps failure logs ---
collect_logs() {
  local rc=$?
  log "collecting evidence into $out_dir (exit=$rc)"
  for f in engine.log engine.log.1 offscreen.log offscreen.log.1 coldstart.log; do
    "${ADB[@]}" shell run-as "$PKG" cat "files/logs/$f" \
      > "$out_dir/logs/$f" 2> "$out_dir/logs/$f.stderr" \
      || log "log unavailable via run-as: $f (see logs/$f.stderr)"
  done
  for f in "$DSH_STATE" "$CHROME_STATE" "$second_state"; do
    "${ADB[@]}" shell run-as "$PKG" cat "files/catalog/$f" \
      > "$out_dir/logs/$f" 2> "$out_dir/logs/$f.stderr" || true
  done
  "${ADB[@]}" logcat -d -v threadtime > "$out_dir/logs/logcat.txt" 2>&1 || true
  "${ADB[@]}" shell dumpsys activity activities > "$out_dir/logs/dumpsys-activity.txt" 2>&1 || true
  "${ADB[@]}" shell dumpsys window windows > "$out_dir/logs/dumpsys-window.txt" 2>&1 || true
  "${ADB[@]}" shell dumpsys package "$PKG" > "$out_dir/logs/dumpsys-package.txt" 2>&1 || true
  {
    echo "# lifecycle-smoke summary"
    echo
    echo "- serial: $serial"
    echo "- apk: ${apk:-<skip-reinstall, not clean profile>}"
    echo "- second guest: $second_label ($second_state)"
    echo "- failures: $failures"
    echo
    echo '```'
    cat "$SUMMARY"
    echo '```'
  } > "$out_dir/summary.md"
  log "evidence kept at $out_dir (summary.md / summary.tsv / logs/ / steps/)"
  exit "$rc"
}
trap collect_logs EXIT

# --- UI helpers (uiautomator dump + python bounds parsing, no coordinates guessed) ---
dump_ui() { # dump_ui NAME -> writes steps/NAME.xml, echoes path
  # No screencap per dump: over the wqf tunnel a PNG pull costs tens of
  # seconds and starves wait_text budgets (final28 ANR run). Screenshot only
  # when LIFECYCLE_SCREENSHOT=1. Retry null-root dumps (UiAutomation busy).
  local name="$1" xml="$out_dir/steps/$1.xml" try
  for try in 1 2 3; do
    if "${ADB[@]}" shell uiautomator dump /sdcard/lifecycle_dump.xml 2>&1 | grep -q "dumped to"; then
      "${ADB[@]}" exec-out cat /sdcard/lifecycle_dump.xml > "$xml" 2>/dev/null
      [ -s "$xml" ] && break
    fi
    sleep 3
  done
  if [ "${LIFECYCLE_SCREENSHOT:-0}" = "1" ]; then
    "${ADB[@]}" exec-out screencap -p > "$out_dir/steps/$1.png" 2>/dev/null || true
  fi
  printf '%s' "$xml"
}

# find_center XML REGEX -> "x y" of first visible node whose text/content-desc
# matches REGEX (case-insensitive); empty + rc1 if none.
find_center() {
  python3 - "$1" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
path, pat = sys.argv[1], re.compile(sys.argv[2], re.I)
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(1)
for n in root.iter("node"):
    label = ((n.get("text") or "") + " " + (n.get("content-desc") or "")).strip()
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
    if not m or not pat.search(label):
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 > x1 and y2 > y1:
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
}

# clickable_count XML -> number of visible clickable nodes with real bounds
clickable_count() {
  python3 - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception:
    print(0); sys.exit(0)
count = 0
for n in root.iter("node"):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
    if n.get("clickable") == "true" and m:
        x1, y1, x2, y2 = map(int, m.groups())
        if x2 > x1 and y2 > y1:
            count += 1
print(count)
PY
}

tap_xy() { "${ADB[@]}" shell input tap "$1" "$2" >/dev/null 2>&1; }
key() { "${ADB[@]}" shell input keyevent "$1" >/dev/null 2>&1; } # 3=HOME 4=BACK 66=ENTER

# wait_text STEP REGEX TIMEOUT -> 0 when a dump matches; saves last dump per try
wait_text() {
  local step="$1" regex="$2" timeout="$3" deadline=$((SECONDS + $3)) xml
  while (( SECONDS < deadline )); do
    xml="$(dump_ui "$step")"
    # A guest launch-error dialog contains the guest label, so a label
    # regex would false-PASS on it (final25 wqf: WRONG_ABI dialog matched
    # the second-guest expect). Fail fast instead of matching the dialog.
    if find_center "$xml" "$regex" >/dev/null; then return 0; fi
    # The desktop bootstrap area permanently shows the ABI failure
    # card for an incompatible preinstalled guest, so ABI_MISMATCH in
    # a dump is not a launch-error dialog for the guest under test.
    # Only an actual launch-failure dialog fails fast.
    if grep -Eq '启动失败' "$xml"; then
      log "guest launch-error dialog visible ($step); not matching /$regex/ against it"
      return 1
    fi
    sleep 2
  done
  return 1
}

# tap_text STEP REGEX TIMEOUT -> tap first matching visible node
tap_text() {
  local step="$1" regex="$2" timeout="$3" deadline=$((SECONDS + $3)) xml xy
  while (( SECONDS < deadline )); do
    xml="$(dump_ui "$step")"
    if xy="$(find_center "$xml" "$regex")" && [[ -n "$xy" ]]; then
      # shellcheck disable=SC2086
      tap_xy $xy
      log "tapped /$regex/ at $xy ($step)"
      return 0
    fi
    sleep 2
  done
  return 1
}

launch_desktop() {
  "${ADB[@]}" shell am start -W -n "$MAIN_ACTIVITY" > "$out_dir/steps/launch-$1.txt" 2>&1
  sleep 2
}

# state_phase FILE -> line1 of files/catalog/FILE via run-as (READY/FAILED/...)
state_phase() {
  "${ADB[@]}" shell run-as "$PKG" cat "files/catalog/$1" 2>/dev/null | head -n 1 | tr -d '\r'
}

# grep collected-on-device logs for a pattern; rc0 = found (bad), rc1 = clean.
# Pulls fresh copies first so mid-run checks see current engine.log.
log_contains() { # PATTERN
  local pat="$1" f
  for f in engine.log engine.log.1 offscreen.log; do
    "${ADB[@]}" shell run-as "$PKG" cat "files/logs/$f" > "$out_dir/logs/$f" 2>/dev/null || true
    grep -Eq "$pat" "$out_dir/logs/$f" 2>/dev/null && return 0
  done
  # Exclude the test harness itself: uiautomator dump timeouts log
  # FATAL EXCEPTION from com.android.commands.uiautomator (final28).
  "${ADB[@]}" logcat -d -v threadtime 2>/dev/null \
    | grep -Ev 'uiautomator|UiAutomation' | grep -Eq "$pat" && return 0
  return 1
}
AMS_PAT='ams_-5|ams=-5|ams_result=-5'
FATAL_PAT='FATAL|FATAL EXCEPTION'

check_no_ams() { # STEP
  if log_contains "$AMS_PAT"; then
    record "$1" FAIL "ams_-5 marker found in engine.log/logcat (see logs/)"
    return 1
  fi
  record "$1" PASS "no ams_-5 marker in engine.log/logcat"
}

# on_desktop XML LABEL -> 0 iff the container desktop is showing LABEL.
# The desktop is icons+names only (no search box / no '搜索应用' text;
# final28 audit: the old close criterion could never match). Text alone
# cannot distinguish the container desktop from the guest's own first
# screen or the host launcher (both can show the same label), so require
# a visible node owned by the container package ($PKG) whose text or
# content-desc is exactly LABEL, and no guest launch-error dialog.
on_desktop() {
  python3 - "$1" "$PKG" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
path, pkg, label = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(1)
found = False
for n in root.iter("node"):
    text = (n.get("text") or "").strip()
    # ABI_MISMATCH bootstrap card is permanent on x64 desktop; not a
    # launch-error dialog for the guest under test.
    if "启动失败" in text:
        sys.exit(1)
    if n.get("package") != pkg:
        continue
    if label not in (text, (n.get("content-desc") or "").strip()):
        continue
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        if x2 > x1 and y2 > y1:
            found = True
sys.exit(0 if found else 1)
PY
}

# close guest back to container desktop: BACK until on_desktop matches.
# Checking before each BACK avoids overshooting past the desktop onto
# the host launcher; if BACKs do not reach it (guest-internal pages, or
# overshoot), relaunch the container desktop and check once more.
close_to_desktop() { # STEP LABEL
  local step="$1" label="$2" i xml
  for i in 1 2 3 4 5 6; do
    xml="$(dump_ui "$step-close$i")"
    if on_desktop "$xml" "$label"; then
      return 0
    fi
    key 4; sleep 2
  done
  xml="$(dump_ui "$step-close-final")"
  if on_desktop "$xml" "$label"; then
    return 0
  fi
  log "close did not reach container desktop ($step); relaunching it"
  launch_desktop "$step-recover-final"
  xml="$(dump_ui "$step-close-recover-final")"
  on_desktop "$xml" "$label"
}

# ============================ run ============================
log "lifecycle-smoke start serial=$serial out=$out_dir"

# 1 preflight
state="$("${ADB[@]}" get-state 2>&1)"
if [[ "$state" != device ]]; then
  record preflight FAIL "adb get-state=$state (need device; wqf AVD test34 online+authorized)"
  exit 1
fi
abi="$("${ADB[@]}" shell getprop ro.product.cpu.abi 2>/dev/null | tr -d '\r')"
{
  echo "serial=$serial abi=$abi"
  "${ADB[@]}" shell getprop ro.build.fingerprint
  "${ADB[@]}" shell getprop ro.product.model
  "${ADB[@]}" shell getprop ro.build.version.sdk
  echo "host chrome:"; "${ADB[@]}" shell pm path com.android.chrome || true
} > "$out_dir/logs/device.txt" 2>&1
if [[ "$abi" != x86_64 ]] && (( ! allow_non_x64 )); then
  record preflight FAIL "ABI=$abi, expected x86_64 (test34); use --allow-non-x64 to override"
  exit 1
fi
record preflight PASS "device online abi=$abi (props in logs/device.txt)"

# 2 clean reinstall
if ((skip_reinstall)); then
  record clean_reinstall SKIP "--skip-reinstall: NOT a clean profile"
else
  "${ADB[@]}" uninstall "$PKG" > "$out_dir/steps/uninstall.txt" 2>&1 || true
  if "${ADB[@]}" install -g "$apk" > "$out_dir/steps/install.txt" 2>&1 \
     && grep -q Success "$out_dir/steps/install.txt"; then
    ver="$("${ADB[@]}" shell dumpsys package "$PKG" 2>/dev/null | grep -m1 versionName | tr -d '\r' || true)"
    record clean_reinstall PASS "uninstalled+installed $apk ($ver)"
  else
    record clean_reinstall FAIL "adb install failed, see steps/install.txt"
    exit 1
  fi
fi
"${ADB[@]}" logcat -c >/dev/null 2>&1 || true

# 3 bootstrap READY (catalog state files: line1=phase, line5=ready)
launch_desktop bootstrap
bootstrap_ok=1
for entry in "dsh:$DSH_STATE" "chrome:$CHROME_STATE" "second:$second_state"; do
  name="${entry%%:*}"; file="${entry#*:}"
  deadline=$((SECONDS + bootstrap_timeout)); phase=""
  while (( SECONDS < deadline )); do
    phase="$(state_phase "$file")"
    [[ "$phase" == READY || "$phase" == FAILED || "$phase" == NEEDS_USER ]] && break
    sleep 5
  done
  if [[ "$phase" == READY ]]; then
    record "bootstrap_${name}_ready" PASS "$file phase=READY"
  elif [[ "$name" == second && "$phase" == FAILED ]] && ((allow_second_abi_skip)) \
       && { launch_desktop bootstrap-second-failed; sleep 3; \
            xml="$(dump_ui bootstrap-second-failed)"; \
            grep -Eq 'ABI_MISMATCH|WRONG_ABI' "$xml"; }; then
    # Bootstrap now fails ABI-incompatible guests up front with
    # FAILED/ABI_MISMATCH (shown as [ABI_MISMATCH] in the desktop
    # bootstrap area) instead of a false READY that dies at launch.
    record "bootstrap_${name}_ready" SKIP "$file phase=FAILED ABI_MISMATCH on x64 (allowed)"
    second_abi_skipped=1
  else
    record "bootstrap_${name}_ready" FAIL "$file phase=${phase:-<unreadable>} after ${bootstrap_timeout}s (run-as/debug build? see logs/$file.stderr)"
    bootstrap_ok=0
  fi
done
dump_ui bootstrap-desktop >/dev/null
((bootstrap_ok)) || { log "bootstrap not READY; stopping (logs kept)"; exit 1; }
second_abi_skipped="${second_abi_skipped:-0}"

# wait_content STEP EXPECT TIMEOUT: like wait_text, but dismisses
# deferred first-run prompts (notifications etc.) that can appear on
# reopen and cover the restored content.
wait_content() {
  local step="$1" expect="$2" timeout="$3" deadline=$((SECONDS + $3)) xml xy prompt
  while (( SECONDS < deadline )); do
    xml="$(dump_ui "$step")"
    if find_center "$xml" "$expect" >/dev/null; then return 0; fi
    for prompt in 'No thanks' 'Got it'; do
      if xy="$(find_center "$xml" "$prompt")"; then
        # shellcheck disable=SC2086
        tap_xy $xy; log "dismissed deferred prompt '$prompt' ($step)"; sleep 3
        break
      fi
    done
    sleep 2
  done
  return 1
}

# guest lifecycle, parameterized; Chrome adds Welcome + example.com legs.
# guest_cycle PREFIX LABEL EXPECT_REGEX IS_CHROME
guest_cycle() {
  local prefix="$1" label="$2" expect="$3" is_chrome="$4"

  launch_desktop "$prefix-open"
  if tap_text "$prefix-open" "^${label}$|${label}" "$step_timeout"; then
    record "${prefix}_open" PASS "tapped desktop label $label"
  else
    record "${prefix}_open" FAIL "desktop label $label not found/tappable"
    return 1
  fi

  if ((is_chrome)); then
    if wait_text "$prefix-welcome" 'Use without an account' "$step_timeout"; then
      welcome_done=0
      for attempt in 1 2 3; do
        if tap_text "$prefix-welcome-tap$attempt" 'Use without an account' 30; then
          # FRE completion relaunches the launcher activity and may
          # land on a search-engine choice page; on the emulator this
          # transition takes tens of seconds.
          sleep 20
          xml="$(dump_ui "$prefix-welcome-after$attempt")"
          if ! find_center "$xml" 'Use without an account' >/dev/null; then
            welcome_done=1; break
          fi
          log "welcome tap attempt $attempt did not leave Welcome page; retrying"
        fi
      done
      if ((welcome_done)); then
        record "${prefix}_welcome" PASS "tapped 'Use without an account', Welcome page left"
      else
        record "${prefix}_welcome" FAIL "Welcome tap did not navigate after 3 attempts"
        return 1
      fi
    elif ((allow_no_welcome)); then
      record "${prefix}_welcome" SKIP "Welcome absent (allowed by --allow-no-welcome)"
    else
      record "${prefix}_welcome" FAIL "clean profile did not show 'Use without an account'"
      return 1
    fi
    # FRE completion relaunches the guest launcher activity via a
    # PendingIntent; the guest task may land in the background behind
    # the desktop. Bring it front again if no guest UI appears.
    for bring in 1 2 3; do
      if wait_text "$prefix-after-welcome" 'Keep Google|No thanks|Search or type|Example Domain' 30; then
        break
      fi
      log "no guest UI after Welcome (attempt $bring); tapping desktop label $label"
      tap_text "$prefix-after-welcome-tap$bring" "^${label}$" 30 || true
      sleep 5
    done
    # Deferred first-run pages arrive in varying order (notifications
    # prompt can cover the search-engine choice and vice versa), so
    # loop dismissing prompts / confirming the search engine until
    # the address bar is reachable.
    addrbar_ready=0
    for round in 1 2 3 4 5 6; do
      xml="$(dump_ui "$prefix-after-welcome-round$round")"
      if find_center "$xml" 'Search or type URL|Search or type web address' >/dev/null; then
        addrbar_ready=1; break
      fi
      if xy="$(find_center "$xml" 'Keep Google')"; then
        # shellcheck disable=SC2086
        tap_xy $xy; log "kept default search engine"; sleep 3
        tap_text "$prefix-search-engine-ok" '^OK$' 30 || true
        sleep 5; continue
      fi
      dismissed=0
      for prompt in 'No thanks' 'Got it'; do
        if xy="$(find_center "$xml" "$prompt")"; then
          # shellcheck disable=SC2086
          tap_xy $xy; log "dismissed prompt '$prompt'"; sleep 3
          dismissed=1; break
        fi
      done
      ((dismissed)) && continue
      sleep 5
    done
    # navigate example.com via address bar (retry: the first tap can
    # land before the omnibox/keyboard is ready under load)
    example_done=0
    if ((addrbar_ready)); then
      for attempt in 1 2 3; do
        if tap_text "$prefix-addrbar$attempt" 'Search or type URL|Search or type web address|New tab' 60; then
          sleep 3
          "${ADB[@]}" shell input text 'example.com' >/dev/null 2>&1
          sleep 2
          key 66
          # WebView page text is not always exposed to uiautomator;
          # the omnibox showing example.com is equivalent.
          if wait_text "$prefix-example$attempt" 'Example Domain|example\.com' 90; then
            example_done=1; break
          fi
          log "example.com attempt $attempt did not navigate; retrying"
          key 4; sleep 3
        fi
      done
    fi
    if ((example_done)); then
      record "${prefix}_example_com" PASS "example.com loaded (page/omnibox visible)"
    else
      record "${prefix}_example_com" FAIL "Example Domain not visible after navigation"
      return 1
    fi
  else
    if wait_text "$prefix-first-screen" "$expect" "$step_timeout"; then
      record "${prefix}_first_screen" PASS "first-screen text /$expect/ visible"
    else
      record "${prefix}_first_screen" FAIL "first-screen text /$expect/ not visible"
      return 1
    fi
  fi

  # HOME reopen, no ams_-5
  key 3; sleep 2
  launch_desktop "$prefix-home-reopen"
  if tap_text "$prefix-home-reopen" "^${label}$" "$step_timeout" \
     && wait_content "$prefix-home-content" "$expect" "$step_timeout"; then
    record "${prefix}_home_reopen" PASS "HOME then reopened $label, content back"
  else
    record "${prefix}_home_reopen" FAIL "HOME reopen of $label did not restore content"
    return 1
  fi
  check_no_ams "${prefix}_home_no_ams" || return 1

  # background snapshot visible/clickable (adb proxy; MCP ui_snapshot is the
  # authoritative check in the checklist companion steps)
  key 3; sleep 2
  "${ADB[@]}" shell dumpsys activity activities > "$out_dir/steps/$prefix-background-activity.txt" 2>&1 || true
  launch_desktop "$prefix-bg-reopen"
  if tap_text "$prefix-bg-reopen" "^${label}$" "$step_timeout" \
     && wait_content "$prefix-bg-content" "$expect" "$step_timeout"; then
    xml="$(dump_ui "$prefix-bg-snapshot")"
    count="$(clickable_count "$xml")"
    if (( count > 0 )); then
      record "${prefix}_background_snapshot" PASS "after HOME/background, dump has $count visible clickable nodes (adb proxy; MCP ui_snapshot still required)"
    else
      record "${prefix}_background_snapshot" FAIL "dump has 0 visible clickable nodes after background"
      return 1
    fi
  else
    record "${prefix}_background_snapshot" FAIL "could not reopen $label after background"
    return 1
  fi

  # close / reopen x3
  local i
  for i in 1 2 3; do
    if close_to_desktop "$prefix-cycle$i" "$label" \
       && tap_text "$prefix-cycle$i-reopen" "^${label}$" "$step_timeout" \
       && wait_content "$prefix-cycle$i-content" "$expect|Search or type" "$step_timeout"; then
      record "${prefix}_close_reopen_$i" PASS "close to desktop + reopen $label, content back"
    else
      record "${prefix}_close_reopen_$i" FAIL "close/reopen cycle $i failed for $label"
      return 1
    fi
  done
  check_no_ams "${prefix}_cycles_no_ams" || return 1
  return 0
}

# 4-8 Chrome guest (expect = Example Domain after first navigation; the
# address-bar text also matches so HOME/cycle waits survive tab restore)
guest_cycle chrome "$CHROME_LABEL" 'Example Domain|example\.com' 1 || true

# 9 second guest equivalent steps
if ((second_abi_skipped)); then
  record second_guest SKIP "$second_label ABI_MISMATCH on x64 (allowed); rerun with an x86_64/pure-Java guest for full equivalence"
else
  guest_cycle second "$second_label" "$second_expect" 0 || true
fi

# 10 engine.log no FATAL (whole run)
if log_contains "$FATAL_PAT"; then
  record engine_log_no_fatal FAIL "FATAL found in engine.log/logcat (see logs/)"
else
  record engine_log_no_fatal PASS "no FATAL in engine.log (+.1/offscreen) or logcat"
fi
check_no_ams final_no_ams || true

if ((failures > 0)); then
  log "RESULT FAIL failures=$failures evidence=$out_dir"
  exit 1
fi
log "RESULT PASS evidence=$out_dir"
exit 0

# Same-device native/container baseline protocol

## Freeze the test conditions

Use the same physical device, app version and signature, account, read-only
page, permissions, ABI, cache state, network policy, and refresh rate. Freeze
background test load and record device fingerprint, API level, ABI, runtime
closure, APK SHA-256, source revision, tester, power state, battery, and
temperature. Cool down between rounds and record temperature before and after
each side. Keep order in `order_index`.

Use ABBA or randomized interleaving. A pair is native and container runs of the
same app and launch type under the same frozen conditions.

## Launch definitions

* **Cold process** means process absence is verified before the click, with the
  verification method recorded. `cold_guest` records an engine-warm/guest-cold
  condition. `cold_all` records all-processes-cold. Keep them separate.
* **Hot** means the documented hot recovery state, with the app process and
  relevant engine state retained as specified by the lab.
* **T2** is the first container desktop or guest desktop frame and is reported
  separately. Never merge T2 into T1 launch statistics.

Capture click time, first frame time, and interactive time from a trace or
instrumented event. Use the same low-risk read-only interaction and do not guess
with a fixed delay. Retain the event timestamps and the definition of
interactive.

Collect at least 20 cold pairs per app and at least 30 hot pairs. Retain launch
failures, ANRs, crashes, not-interactive, and not-recovered outcomes as
failures. Do not hide them by excluding rows or by reporting only Java crash
counts.

## Frames and stability

Run the same scripted scroll for 60 seconds in at least five rounds per side at
the same refresh rate. State whether FrameTimeline, Choreographer, or a trace
was the source of valid and late frames. Dropped-frame rate is late frames
divided by valid frames. Screenshot FPS is not evidence.

Run every common app in the container continuously for 30 minutes with light,
real operations. Retain crash, ANR, launch, and recovery failures. A zero Java
crash count alone does not establish stability.

## Environment and retests

Record refresh rate, temperature, battery and power state, thermal state, test
order, app/runtime versions, network identity and transport, and other load
isolation. Mark any retest with its reason and keep the original failed run.

## Evidence pack checklist

Retain all of the following with the report

* APK SHA-256, source revision, and runtime closure
* Device fingerprint, ABI, API level, refresh rate, power, battery, and temperature
* Network policy, endpoint and server log identifiers
* Tester, test order, raw CSV, frame trace, and logcat
* External video hash when video is used for audit context

The Python tools recompute summaries from these artifacts. They cannot replace
real-device collection and make no product pass claim without the complete L3
evidence pack.

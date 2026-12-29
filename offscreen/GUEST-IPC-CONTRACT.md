# Guest UI IPC contract

This document is the boundary between the offscreen lane and the engine lane. The code in this
lane defines the transport-neutral `GuestUiChannel` in `bridge`. `InProcessGuestUiChannel` is a
same-process adapter around `GuestViewBridge` and `ActivityWindowRegistry`. A production app
adapter is required for a guest in `:guestN`.

## Open and window readiness

1. The host allocates a private `VirtualDisplay`, obtains its positive `displayId`, and creates a
   `DisplayLease(appId, generation, displayId, leaseEpoch)` for
   `EnginePort.open(appId, AGENT_OFFSCREEN, displayLease)`.
2. `Accepted` means that the engine accepted the launch request. It does not mean that a window is
   ready. `Failed` and `NeedsUser` are terminal for this request. The host never starts the host
   package or retries on the default display after either result.
3. The guest process declares `GuestWindowDeclaration(appId, lease, displayId, windowId,
   processId)` through `declareWindow`. The receiver requires the app, session ID, epoch, and
   process registration to match the active lease. `displayId` must be positive and equal to the
   lease display. Blank IDs, wrong displays, old epochs, and unknown sessions are rejected and
   cannot transition the session to `READY`.
4. A successor Activity in the same lease declares a new `windowId` on the same `displayId`.
   The host updates the window identity atomically while retaining `READY`. A successor on any
   other display is rejected. If the old window disappears without a valid successor, status
   returns `SESSION_EXPIRED` and the session is revoked.

## RPC operations

`inspect`, `waitFor`, and `perform` carry the existing `SessionLease`. Snapshot requests carry an
optional `windowId`, and action requests carry `windowId`, `treeRevision`, `handle`, `operationId`,
and a positive timeout. The receiver checks the lease, window, revision, and handle at dispatch.
Calls are bounded by their timeout. A dead process or broken channel returns `TRANSPORT_DIED`,
invalidates the session, and does not leave a caller waiting.

`click`, `scroll`, and `back` return `Verified` only after a tree revision or window change is
observed within the deadline. With no observed change they return `DispatchedUnverified`.
`setText` reads the target text back. Password values remain redacted and return
`DispatchedUnverified`. A dispatch timeout or transport loss is `UnknownOutcome` and its
`operationId` must not be replayed automatically. The bridge dispatcher caches the result for a
given tool name and operation ID.

## Close and transport death

`revoke` and `session_close` block input, detach listeners, close the guest window, release the
display, and invalidate the lease. A close response is accepted only after `session_status`
returns `CLOSED`. Old handles and revisions then return `STALE_TREE` or `SESSION_EXPIRED`.
Process death, Binder death, display revocation, timeout, and a missing successor all fail closed.
They never invoke a foreground host Activity, coordinate click, image/OCR fallback, or automatic
action replay.

## Production app wiring required

The app lane must provide the following without changing this contract.

- Pass the engine's exact `DisplayLease` to `EnginePort.open` with `OpenMode.AGENT_OFFSCREEN`.
- Bind a Binder (or equivalent bounded IPC) implementation of `GuestUiChannel` in every `:guestN`
  process and send process death to `onTransportDied`.
- Register each guest Activity after its decor is attached. Include the actual decor display ID,
  stable per-window ID, app ID, lease epoch, and process identity.
- Forward semantic snapshots and actions to the guest UI thread with bounded replies. Preserve
  `treeRevision`, `handle`, and `operationId` exactly. Do not expose passwords.
- Forward Activity replacement and disappearance events. Use `revoke` on close, timeout, display
  revocation, and transport death. Call `AndroidOffscreenSessionManager.onWindowGone` when a
  window disappears without a successor.
- Connect the channel to `AndroidOffscreenSessionManager.attachGuestUiChannel` and keep app
  assembly changes in the app/ lane. This document records the need and does not modify app/.

## Evidence levels

- **Unit-tested here**. Lease and single-writer transitions, same-display window replacement,
  stale epochs, fail-closed display checks, operation-id caching, tool install/open/action/close
  sequencing, and the in-process channel's declaration and transport-death semantics.
- **Android source/instrumentation only**. VirtualDisplay creation, attached Activity View-tree
  access, semantic action dispatch, and password redaction are covered by existing source and
  instrumentation tests. Those tests have not run on a device in this lane.
- **Pending engine/device evidence**. Real Binder or cross-process `:guestN` declarations,
  engine `DisplayLease` plumbing, Activity replacement across processes, Android background launch
  policy, IME/focus isolation, and the install-to-desktop-to-guest flow with a real 小红书 package.

## Fail-closed audit

The searched `offscreen/`, `bridge/`, and `mcp/` code contains no host foreground launch path,
coordinate or image click fallback, or default-display retry. `displayId <= 0`, a display mismatch,
and an epoch mismatch are rejected. Unknown action results are cached and never replayed.

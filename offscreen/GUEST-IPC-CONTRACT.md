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

## Binder implementation and wiring

`GuestUiBinderService` is declared by the offscreen library manifest as non-exported in `:guest`.
`GuestEndpoint` holds the exact app, session lease, display, process identity, guest bridge, active
window callback, and lease-validity callback. It validates declarations and routes snapshot, wait,
action, window-gone, and revoke calls. `GuestViewBridge` marshals View work to the guest main thread
with bounded waits. The endpoint adds a bounded worker wait around each call. `GuestWireCodec` is
versioned and explicitly encodes bridge fields. Password node text is nulled before encoding and
on decode. Actions preserve operation IDs and outcomes. The host creates `BinderGuestUiChannel`
from the connected Binder and attaches it through the existing `attachGuestUiChannel` method.
Binder death and non-timeout remote errors invalidate the host session once. Calls do not retry.

App and engine assembly remains required. The app owns the `ServiceConnection`, lease/session
source, and callbacks. The engine-side guest process supplies `GuestViewBridge` and its active-window
callback after the Activity attaches.

- Pass the engine's exact `DisplayLease` to `EnginePort.open` with `OpenMode.AGENT_OFFSCREEN`.
- Bind `GuestUiBinderService` from the host with
  `BinderGuestUiConnector(context, { manager.currentSession() }, manager::onTransportDied) { channel ->
  manager.attachGuestUiChannel(channel) }`. The connector owns `bindService` and unbinds through
  `disconnect()` during app teardown. The lower-level equivalent is
  `BinderGuestUiChannel(serviceBinder, { manager.currentSession() }, manager::onTransportDied)`.
- In the service's `:guest` process, register `GuestEndpoint(appId, lease, displayId,
  android.os.Process.myPid().toString(), guestViewBridge, { activeWindowId }, { candidate ->
  candidate == currentLease })` with `GuestUiBinderService.register(endpoint)`.
- Once the decor is attached, announce `GuestWindowDeclaration(appId, lease, actualDisplayId,
  stableWindowId, android.os.Process.myPid().toString())` through the connected channel's
  `declareWindow`. Announce a successor only on the same leased display. The endpoint checks
  process identity, lease, app, and display before accepting it.
- Forward Activity replacement and disappearance events. Use `revoke` on close, timeout, display
  revocation, and transport death. Call `AndroidOffscreenSessionManager.onWindowGone` when a
  window disappears without a successor.
- Keep app assembly changes in the app/ lane. This lane did not change app/ or engine guest init.

## Evidence levels

- **Unit tests present, execution unverified**. `GuestWireCodecTest` covers lease, declaration, full node fields,
  password redaction, action variants, and structured errors. `GuestEndpointTest` covers
  process/app/display/lease validation, stale windows, and bounded dispatch.
  `BinderGuestUiChannelTest` uses a fake Binder transport to verify transport-death reporting
  exactly once, bounded calls, and fail-closed behavior after death including no replay of an
  operation ID. The requested Gradle tasks remain unverified. The wrapper could not create its
  lock under the read-only `~/.gradle` sandbox path. Running the installed Gradle distribution
  with a workspace-local cache then failed because the sandbox denied creation of Gradle's
  localhost server socket (`java.net.SocketException: Operation not permitted`).
- **Android source/instrumentation only**. VirtualDisplay creation, attached Activity View-tree
  access, semantic action dispatch, and password redaction are covered by existing source and
  instrumentation tests. Those tests have not run on a device in this lane.
- **Pending engine/device evidence**. Binder transactions across processes, engine `DisplayLease`
  plumbing, Activity replacement across processes, Android background launch
  policy, IME/focus isolation, and the install-to-desktop-to-guest flow with a real 小红书 package.

## Fail-closed audit

The searched `offscreen/`, `bridge/`, and `mcp/` code contains no host foreground launch path,
coordinate or image click fallback, or default-display retry. `displayId <= 0`, a display mismatch,
and an epoch mismatch are rejected. Unknown action results are cached and never replayed.

package dev.agentphone.bridge

internal fun sessionMap(info: SessionInfo) = mapOf(
    "sessionId" to info.lease.sessionId.value, "epoch" to info.lease.epoch, "appId" to info.appId.value,
    "state" to info.state.name, "windowId" to info.windowId, "displayId" to info.displayId,
    "tier" to info.tier.wire, "mode" to info.mode.wire,
    "processAlive" to when (info.state) {
        SessionState.READY -> true
        SessionState.CLOSED, SessionState.FAILED -> false
        else -> null
    },
    "processEvidence" to when (info.state) {
        SessionState.READY -> "guest_window_status"
        SessionState.CLOSED, SessionState.FAILED -> "session_terminal"
        else -> null
    },
)
internal fun nodeMap(node: UiNode) = mapOf(
    "handle" to node.handle, "parentHandle" to node.parentHandle, "role" to node.role.name,
    "className" to node.className, "text" to if (node.password) null else node.text,
    "contentDescription" to node.contentDescription, "resourceId" to node.resourceId,
    "bounds" to mapOf("left" to node.bounds.left, "top" to node.bounds.top, "right" to node.bounds.right, "bottom" to node.bounds.bottom),
    "visible" to node.visible, "enabled" to node.enabled, "editable" to node.editable,
    "checked" to node.checked, "selected" to node.selected, "focused" to node.focused,
    "availableActions" to node.availableActions.map { it.name }.sorted(), "password" to node.password,
)
internal fun snapshotMap(tree: TreeSnapshot) = mapOf(
    "sessionId" to tree.sessionId.value, "epoch" to tree.epoch, "windowId" to tree.windowId,
    "treeRevision" to tree.treeRevision, "nodes" to tree.nodes.map(::nodeMap),
    "truncated" to tree.truncated, "continuationCursor" to tree.continuationCursor,
)
internal fun appMap(app: ContainerApp) = mapOf(
    "appId" to app.appId.value, "displayName" to app.displayName, "packageName" to app.packageName,
    "ready" to app.ready, "installReady" to app.ready, "sessionState" to app.sessionState,
    "sessionProcessAlive" to app.sessionProcessAlive, "source" to app.source, "versionName" to app.versionName,
    "versionCode" to app.versionCode, "state" to app.state, "isSelf" to app.isSelf,
    "errorCode" to app.errorCode, "errorMessage" to app.errorMessage,
    "tier" to app.tier.wire, "availableTiers" to app.availableTiers.map { it.wire },
    "hostInstalled" to app.hostInstalled,
)
internal fun installMap(outcome: InstallOutcome) = buildMap<String, Any?> {
    put("installId", outcome.installId); put("status", outcome.status.name.lowercase()); put("appId", outcome.appId?.value)
    put("code", outcome.code); put("message", outcome.message); put("nextSteps", outcome.nextSteps)
    outcome.targetAppId?.let { put("targetAppId", it.value) }
    // Always present: session=null means there is no live session to act on,
    // as opposed to a stale snapshot the caller might retry.
    put("session", outcome.session?.let(::sessionMap))
}

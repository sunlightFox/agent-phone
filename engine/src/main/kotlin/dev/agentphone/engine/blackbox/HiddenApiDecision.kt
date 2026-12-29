package dev.agentphone.engine.blackbox

/** Pure decision model for the native-first, Java-fallback, non-fatal policy. */
internal enum class HiddenApiDecision { NATIVE, JAVA_FALLBACK, UNAVAILABLE_CONTINUE }

internal fun hiddenApiDecision(nativeEnabled: Boolean, javaFallbackEnabled: Boolean): HiddenApiDecision =
    when {
        nativeEnabled -> HiddenApiDecision.NATIVE
        javaFallbackEnabled -> HiddenApiDecision.JAVA_FALLBACK
        else -> HiddenApiDecision.UNAVAILABLE_CONTINUE
    }

package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId

/** Generation reservations. Bcore assigns actual process IDs independently. */
class ProxySlotPlan(
    count: Int = PROCESS_COUNT,
    private val prefix: String = ":guest",
) {
    class Slot internal constructor(val index: Int, val appId: AppId, val generation: Long, val processName: String)

    private val slots = arrayOfNulls<Slot>(count)

    @Synchronized
    fun find(appId: AppId): Slot? = slots.firstOrNull { it?.appId == appId }

    /** A generation change requires explicit teardown. Null means no safe assignment. */
    @Synchronized
    fun allocate(appId: AppId, generation: Long): Slot? {
        if (generation <= 0) return null
        find(appId)?.let { return it.takeIf { slot -> slot.generation == generation } }
        val index = slots.indexOfFirst { it == null }
        if (index < 0) return null
        return Slot(index, appId, generation, "$prefix$index").also { slots[index] = it }
    }

    @Synchronized
    fun release(slot: Slot): Boolean {
        if (slots.getOrNull(slot.index) !== slot) return false
        slots[slot.index] = null
        return true
    }

    companion object {
        const val PROCESS_COUNT = 2
        const val ACTIVITY_COUNT = PROCESS_COUNT
        const val SERVICE_COUNT = PROCESS_COUNT
        const val PROVIDER_COUNT = PROCESS_COUNT
        const val RECEIVER_COUNT = PROCESS_COUNT
    }
}

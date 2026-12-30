package dev.agentphone.offscreen

import java.util.ArrayDeque

/** Iterative and bounded hierarchy evidence collection for guest windows. */
internal object BoundedHierarchySummary {
    const val MAX_NODES = 4_096

    data class Counts(
        val treeNodeCount: Int,
        val visibleChainNodeCount: Int,
        val contentPresent: Boolean,
        val contentNodeCount: Int,
    )

    private data class Pending<T>(val node: T, val parentVisible: Boolean, val inContent: Boolean)

    fun <T : Any> count(
        root: T,
        contentRoot: T?,
        childCount: (T) -> Int,
        childAt: (T, Int) -> T,
        isVisible: (T) -> Boolean,
        isLaidOut: (T) -> Boolean,
    ): Counts {
        val pending = ArrayDeque<Pending<T>>()
        pending.addLast(Pending(root, parentVisible = true, inContent = false))
        var total = 0
        var visible = 0
        var contentNodes = 0

        while (pending.isNotEmpty() && total < MAX_NODES) {
            val current = pending.removeLast()
            total++
            // Root decor visibility is system-owned: moveTaskToBack marks
            // the decor INVISIBLE even though the hierarchy stays alive and
            // operable in-process on the leased display. Ignore the root's
            // own flag; every descendant's own visibility still counts.
            val chainVisible = current.parentVisible &&
                (current.node === root || isVisible(current.node))
            if (chainVisible && isLaidOut(current.node)) visible++
            if (current.inContent) contentNodes++

            val count = childCount(current.node).coerceAtLeast(0)
            val childInContent = current.inContent || current.node === contentRoot
            var index = count - 1
            while (index >= 0 && total + pending.size < MAX_NODES) {
                pending.addLast(Pending(childAt(current.node, index), chainVisible, childInContent))
                index--
            }
        }

        return Counts(
            treeNodeCount = total,
            visibleChainNodeCount = visible,
            contentPresent = contentRoot != null && childCount(contentRoot) > 0,
            contentNodeCount = contentNodes,
        )
    }
}

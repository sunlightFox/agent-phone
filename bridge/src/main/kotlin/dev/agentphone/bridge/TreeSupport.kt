package dev.agentphone.bridge

import java.lang.ref.WeakReference

/** Weak handle table bound to one session generation and exact tree revision. */
class HandleRegistry<T : Any> {
    private data class Entry<T : Any>(val weak: WeakReference<T>, val sessionId: SessionId, val epoch: Long, val revision: Long)
    private val entries = mutableMapOf<String, Entry<T>>()
    @Synchronized fun register(handle: String, value: T, lease: SessionLease, revision: Long) {
        require(handle.isNotBlank() && revision >= 0)
        entries[handle] = Entry(WeakReference(value), lease.sessionId, lease.epoch, revision)
    }
    @Synchronized fun resolve(handle: String, lease: SessionLease, revision: Long): T? {
        val e = entries[handle] ?: return null
        if (e.sessionId != lease.sessionId || e.epoch != lease.epoch || e.revision != revision) return null
        return e.weak.get()
    }
    @Synchronized fun invalidate() = entries.clear()
}

data class TreePage(val nodes: List<UiNode>, val truncated: Boolean, val continuationCursor: String?)
object TreePager {
    fun page(nodes: List<UiNode>, offset: Int, maxNodes: Int): TreePage {
        require(offset in 0..nodes.size && maxNodes > 0)
        val end = minOf(nodes.size, offset + maxNodes)
        val more = end < nodes.size
        return TreePage(nodes.subList(offset, end).toList(), more, if (more) end.toString() else null)
    }
    fun resume(nodes: List<UiNode>, cursor: String, maxNodes: Int): TreePage =
        page(nodes, cursor.toIntOrNull() ?: throw IllegalArgumentException("Invalid tree cursor"), maxNodes)
}

class NodeMatcher {
    fun unique(nodes: List<UiNode>, predicate: NodePredicate): UiNode? {
        val matches = nodes.filter { node ->
            (predicate.text == null || node.text == predicate.text) &&
                (predicate.resourceId == null || node.resourceId == predicate.resourceId) &&
                (predicate.role == null || node.role == predicate.role)
        }
        if (matches.size > 1) throw AmbiguousNodeException()
        return matches.singleOrNull()
    }
}
class AmbiguousNodeException : IllegalStateException("Node predicate matches multiple nodes")

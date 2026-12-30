package dev.agentphone.offscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedHierarchySummaryTest {
    private class Node(val children: MutableList<Node> = mutableListOf())

    @Test fun capsDeepHierarchyAndCountsContentToTheCap() {
        val content = Node()
        var cursor = content
        repeat(BoundedHierarchySummary.MAX_NODES + 500) {
            val child = Node()
            cursor.children += child
            cursor = child
        }

        val counts = count(content, content)
        assertEquals(BoundedHierarchySummary.MAX_NODES, counts.treeNodeCount)
        assertEquals(BoundedHierarchySummary.MAX_NODES, counts.visibleChainNodeCount)
        assertEquals(BoundedHierarchySummary.MAX_NODES - 1, counts.contentNodeCount)
        assertTrue(counts.contentPresent)
    }

    @Test fun smallFrameworkShellRemainsDistinguishableFromContentTree() {
        val decor = Node()
        val content = Node()
        decor.children += content
        repeat(8) { content.children += Node() }

        val counts = count(decor, content)
        assertEquals(10, counts.treeNodeCount)
        assertEquals(10, counts.visibleChainNodeCount)
        assertEquals(8, counts.contentNodeCount)
        assertTrue(counts.contentPresent)
    }

    @Test fun backgroundedRootDecorInvisibleDoesNotCollapseTree() {
        // moveTaskToBack: system marks decor INVISIBLE, descendants stay visible.
        val decor = Node()
        val content = Node()
        decor.children += content
        repeat(8) { content.children += Node() }
        val counts = BoundedHierarchySummary.count(
            root = decor, contentRoot = content,
            childCount = { it.children.size },
            childAt = { node, index -> node.children[index] },
            isVisible = { it !== decor },
            isLaidOut = { true },
        )
        assertEquals(10, counts.visibleChainNodeCount)
    }

    @Test fun hierarchyEvidenceWaitOnTheUiThreadIsAtMostThreeHundredMilliseconds() {
        assertTrue(HIERARCHY_UI_WAIT_MS <= 300L)
    }

    private fun count(root: Node, content: Node) = BoundedHierarchySummary.count(
        root = root,
        contentRoot = content,
        childCount = { it.children.size },
        childAt = { node, index -> node.children[index] },
        isVisible = { true },
        isLaidOut = { true },
    )
}

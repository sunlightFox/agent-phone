package top.niunaijun.blackbox.app;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class BoundedHierarchyCounterTest {
    @Test public void capsLargeAndDeepTreesWithoutRecursion() {
        Node content = new Node();
        Node cursor = content;
        for (int i = 0; i < BoundedHierarchyCounter.MAX_NODES + 500; i++) {
            Node child = new Node();
            cursor.children.add(child);
            cursor = child;
        }

        BoundedHierarchyCounter.Counts counts = count(content, content);
        assertEquals(BoundedHierarchyCounter.MAX_NODES, counts.total);
        assertEquals(BoundedHierarchyCounter.MAX_NODES, counts.visible);
        assertEquals(BoundedHierarchyCounter.MAX_NODES - 1, counts.contentNodes);
    }

    @Test public void preservesSmallFrameworkShellCounts() {
        Node decor = new Node();
        Node content = new Node();
        decor.children.add(content);
        for (int i = 0; i < 8; i++) content.children.add(new Node());

        BoundedHierarchyCounter.Counts counts = count(decor, content);
        assertEquals(10, counts.total);
        assertEquals(10, counts.visible);
        assertEquals(8, counts.contentNodes);
    }

    private static BoundedHierarchyCounter.Counts count(Node root, Node content) {
        return BoundedHierarchyCounter.count(root, content, new BoundedHierarchyCounter.NodeAccess<Node>() {
            @Override public int childCount(Node node) { return node.children.size(); }
            @Override public Node childAt(Node node, int index) { return node.children.get(index); }
            @Override public boolean visible(Node node) { return node.visible; }
            @Override public boolean laidOut(Node node) { return node.laidOut; }
        });
    }

    private static final class Node {
        final java.util.List<Node> children = new java.util.ArrayList<>();
        boolean visible = true;
        boolean laidOut = true;
    }
}

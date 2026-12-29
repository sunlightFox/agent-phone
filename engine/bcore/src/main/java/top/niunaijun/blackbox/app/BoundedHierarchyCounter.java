package top.niunaijun.blackbox.app;

import java.util.ArrayDeque;

/** Bounded iterative traversal shared by lifecycle evidence collection. */
final class BoundedHierarchyCounter {
    static final int MAX_NODES = 4_096;

    interface NodeAccess<T> {
        int childCount(T node);
        T childAt(T node, int index);
        boolean visible(T node);
        boolean laidOut(T node);
    }

    static final class Counts {
        final int total;
        final int visible;
        final int contentNodes;

        Counts(int total, int visible, int contentNodes) {
            this.total = total;
            this.visible = visible;
            this.contentNodes = contentNodes;
        }
    }

    private static final class Pending<T> {
        final T node;
        final boolean parentVisible;
        final boolean inContent;

        Pending(T node, boolean parentVisible, boolean inContent) {
            this.node = node;
            this.parentVisible = parentVisible;
            this.inContent = inContent;
        }
    }

    private BoundedHierarchyCounter() {}

    static <T> Counts count(T root, T content, NodeAccess<T> access) {
        ArrayDeque<Pending<T>> pending = new ArrayDeque<>();
        pending.addLast(new Pending<>(root, true, false));
        int total = 0;
        int visible = 0;
        int contentNodes = 0;

        while (!pending.isEmpty() && total < MAX_NODES) {
            Pending<T> current = pending.removeLast();
            total++;
            boolean chainVisible = current.parentVisible && access.visible(current.node);
            if (chainVisible && access.laidOut(current.node)) visible++;
            if (current.inContent) contentNodes++;

            int childCount = Math.max(0, access.childCount(current.node));
            boolean childInContent = current.inContent || current.node == content;
            for (int index = childCount - 1; index >= 0 && total + pending.size() < MAX_NODES; index--) {
                pending.addLast(new Pending<>(access.childAt(current.node, index), chainVisible, childInContent));
            }
        }
        return new Counts(total, visible, contentNodes);
    }
}

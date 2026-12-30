package dev.chpg.pg.multiverse.ephemeral;

import java.util.concurrent.atomic.AtomicInteger;

/** Generates IDs for the Ephemeral sandbox. */
public final class EphemeralIdGenerator {

    // reserving zero and positive values for multiverse elements, and Integer.MIN_VALUE as sentinel
    private final AtomicInteger nextNodeId = new AtomicInteger(-1);
    private final AtomicInteger nextEdgeId = new AtomicInteger(-1);

    /**
     * Creates a new node id.
     * @return the node id
     */
    public int createNodeId() {
        return nextNodeId.getAndUpdate(curr -> {
            if (curr == Integer.MIN_VALUE + 1) {
                throw new IllegalStateException("EphemeralNode ID space exhausted.");
            }
            return curr - 1;
        });
    }

    /**
     * Creates a new edge id.
     * @return the edge id
     */
    public int createEdgeId() {
        return nextEdgeId.getAndUpdate(curr -> {
            if (curr == Integer.MIN_VALUE + 1) {
                throw new IllegalStateException("EphemeralEdge ID space exhausted.");
            }
            return curr - 1;
        });
    }
}

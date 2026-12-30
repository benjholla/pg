package dev.chpg.pg.multiverse.universe;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.TagSet;
import dev.chpg.pg.multiverse.ephemeral.ShadowEdge;

import java.util.Objects;

/**
 * A read-optimized Flyweight representing a persistent directed edge in the pg-multiverse.
 * Contains strictly zero local collections or state beyond its primitive ID.
 */
public final class UniverseEdge implements Edge, UniverseView {

    private final Universe universe;
    private final int id;

    /**
     * Constructs a flyweight wrapper for a persistent Universe edge.
     *
     * @param universe the Universe instance to wrap
     * @param id       the strictly positive Universe edge ID
     */
    public UniverseEdge(Universe universe, int id) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");

        if (id <= 0) {
            throw new IllegalArgumentException("UniverseEdge IDs must be strictly positive. Received: " + id);
        }
        this.id = id;
    }

    // =========================================================================
    // 1. PRIMITIVE IDENTITY
    // =========================================================================

    @Override
    public int id() {
        return this.id;
    }

    /**
     * Exposes the underlying bitwise storage engine backing this element.
     */
    @Override
    public Universe universe() {
        return this.universe;
    }

    // =========================================================================
    // 2. LAZY TOPOLOGY RESOLUTION
    // =========================================================================

    @Override
    public Node from() {
        // We do not store a Node reference. We ask the central engine for the
        // raw primitive integer from the edgeSources array, and wrap it on the fly.
        int sourceId = this.universe.edgeSource(this.id);
        return new UniverseNode(this.universe, sourceId);
    }

    @Override
    public Node to() {
        int targetId = this.universe.edgeTarget(this.id);
        return new UniverseNode(this.universe, targetId);
    }

    // =========================================================================
    // 3. EQUALITY & HASHING
    // =========================================================================

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o instanceof UniverseEdge that) {
            return this.id == that.id;
        }
        if (o instanceof ShadowEdge shadow) {
            return this.id == shadow.id();
        }
        return false;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(this.id);
    }

    // =========================================================================
    // 4. COLUMNAR PROPERTY PROXIES
    // =========================================================================

    @Override
    public TagSet tags() {
        return new UniverseEdgeTagProxy(this.universe, this.id);
    }

    @Override
    public AttributeMap attributes() {
        return new UniverseEdgeAttributeProxy(this.universe, this.id);
    }

    @Override
    public String toString() {
        if (!this.universe.hasEdge(this.id)) {
            return "UniverseEdge [id=" + this.id + ", attributes=" + this.attributes().toString() + ", tags=" + this.tags().toString() + "]";
        }
        return "UniverseEdge [from=" + from() + ", to=" + to() + ", attributes=" + this.attributes().toString() + ", tags=" + this.tags().toString() + "]";
    }
}

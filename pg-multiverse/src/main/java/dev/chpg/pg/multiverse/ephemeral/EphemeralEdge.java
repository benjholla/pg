package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.TagSet;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseView;
import java.util.Objects;

/** The ephemeral implementation of an Edge. */
public final class EphemeralEdge implements Edge, UniverseView {

    private final int id;
    private final TagSet tags;
    private final AttributeMap attributes;
    private final Node from;
    private final Node to;

    private final Universe universe;

    /**
     * Constructs a new EphemeralEdge.
     * @param universe the universe
     * @param id the edge id
     * @param from the source node
     * @param to the target node
     */
    public EphemeralEdge(Universe universe, int id, Node from, Node to) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");
        if (id >= 0) {
            throw new IllegalArgumentException("EphemeralEdge IDs must be strictly negative. Received: " + id);
        }
        if (from == null || to == null) {
            throw new IllegalArgumentException("Edge endpoints cannot be null.");
        }
        this.id = id;
        this.tags = new EphemeralTagSet();
        this.attributes = new EphemeralAttributeMap();
        this.from = from;
        this.to = to;
    }

    @Override
    public Universe universe() {
        return universe;
    }

    @Override
    public int id() {
        return id;
    }

    @Override
    public TagSet tags() {
        return tags;
    }

    @Override
    public AttributeMap attributes() {
        return attributes;
    }

    @Override
    public Node from() {
        return from;
    }

    @Override
    public Node to() {
        return to;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(id);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof EphemeralEdge other)) {
            return false;
        }
        return this.id == other.id && this.universe == other.universe;
    }

    @Override
    public String toString() {
        return "EphemeralEdge [from=" + from + ", to=" + to + ", attributes=" + this.attributes().toString() + ", tags=" + this.tags().toString() + "]";
    }

}

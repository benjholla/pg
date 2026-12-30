package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.TagSet;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseNode;
import dev.chpg.pg.multiverse.universe.UniverseView;

/**
 * A transactional view over a baseline universe node.
 */
public class ShadowNode implements Node, UniverseView {

    /**
     * Gets the associated transaction.
     * @return the ephemeral graph
     */
    public EphemeralGraph transaction() { return transactionContext; }

    private final EphemeralGraph transactionContext;
    private final UniverseNode backingNode;

    /**
     * Constructs a new ShadowNode.
     * @param context the ephemeral context
     * @param backingNode the backing universe node
     */
    public ShadowNode(EphemeralGraph context, UniverseNode backingNode) {
        this.transactionContext = java.util.Objects.requireNonNull(context, "Transaction context cannot be null");
        this.backingNode = java.util.Objects.requireNonNull(backingNode, "Backing node cannot be null");
    }

    /**
     * Gets the backing universe node.
     * @return the universe node
     */
    public UniverseNode backingNode() {
        return backingNode;
    }

    @Override
    public int id() {
        return backingNode.id(); // ID remains identical
    }

    @Override
    public Universe universe() {
        return backingNode.universe();
    }

    @Override
    public TagSet tags() {
        // Returns a custom TagSet proxy that reads from backingNode.tags()
        // but routes all add/remove operations to transactionContext.pendingNodeTags
        return new ShadowTagSet(transactionContext, backingNode);
    }

    @Override
    public AttributeMap attributes() {
        // Routes reads through the local buffer first, falls back to backingNode
        // Routes writes strictly to transactionContext.pendingNodeAttributes
        return new ShadowAttributeMap(transactionContext, backingNode);
    }

    @Override
    public int hashCode() {
        return backingNode.hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj instanceof ShadowNode shadow) {
            return this.backingNode.equals(shadow.backingNode);
        }
        return this.backingNode.equals(obj);
    }

    @Override
    public String toString() {
        return "ShadowNode [ attributes=" + this.attributes().toString() + ", tags=" + this.tags().toString() + "]";
    }
}

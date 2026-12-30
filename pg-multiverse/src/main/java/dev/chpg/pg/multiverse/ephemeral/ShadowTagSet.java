package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.TagSet;
import dev.chpg.pg.multiverse.universe.UniverseNode;
import dev.chpg.pg.multiverse.universe.UniverseEdge;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Objects;
import java.util.Set;

/**
 * A transactional view for tags on shadowed universe elements.
 */
public class ShadowTagSet extends AbstractSet<String> implements TagSet {

    private final EphemeralGraph transaction;
    private final TagSet backingTags;
    private final int id;
    private final boolean isNode;

    /**
     * Constructs a shadow tag set for a universe node.
     * @param transaction the ephemeral transaction
     * @param backingNode the backing universe node
     */
    public ShadowTagSet(EphemeralGraph transaction, UniverseNode backingNode) {
        this.transaction = Objects.requireNonNull(transaction, "Transaction cannot be null");
        this.backingTags = Objects.requireNonNull(backingNode, "Backing node cannot be null").tags();
        this.id = backingNode.id();
        this.isNode = true;
    }

    /**
     * Constructs a shadow tag set for a universe edge.
     * @param transaction the ephemeral transaction
     * @param backingEdge the backing universe edge
     */
    public ShadowTagSet(EphemeralGraph transaction, UniverseEdge backingEdge) {
        this.transaction = Objects.requireNonNull(transaction, "Transaction cannot be null");
        this.backingTags = Objects.requireNonNull(backingEdge, "Backing edge cannot be null").tags();
        this.id = backingEdge.id();
        this.isNode = false;
    }

    private Set<String> getPendingTags() {
        return isNode ? transaction.getPendingNodeTags(id) : transaction.getPendingEdgeTags(id);
    }
    private Set<String> getOrComputePendingTags() {
        return isNode ? transaction.getOrComputePendingNodeTags(id) : transaction.getOrComputePendingEdgeTags(id);
    }

    private Set<String> getRemovedTags() {
        return isNode ? transaction.getRemovedNodeTags(id) : transaction.getRemovedEdgeTags(id);
    }
    private Set<String> getOrComputeRemovedTags() {
        return isNode ? transaction.getOrComputeRemovedNodeTags(id) : transaction.getOrComputeRemovedEdgeTags(id);
    }

    @Override
    public boolean add(String tag) {
        Objects.requireNonNull(tag, "Tag cannot be null");
        // 1. Clear any pending tombstone for this tag
        boolean resurrected = getRemovedTags().remove(tag);

        // 2. If it's already in the universe, don't buffer a redundant add
        if (backingTags.contains(tag)) {
            return resurrected;
        }

        // 3. Buffer the addition
        return getOrComputePendingTags().add(tag) || resurrected;
    }

    @Override
    public boolean addAll(Collection<? extends String> c) {
        Objects.requireNonNull(c, "Tag collection cannot be null");
        for (String tag : c) {
            Objects.requireNonNull(tag, "Tag cannot be null");
        }
        boolean modified = false;
        for (String tag : c) {
            if (add(tag)) {
                modified = true;
            }
        }
        return modified;
    }

    @Override
    public boolean remove(Object o) {
        if (!(o instanceof String tag)) {
            return false;
        }

        // 1. Try to remove it from the uncommitted adds
        boolean removedFromPending = getPendingTags().remove(tag);

        // 2. If it exists in the backing universe, we MUST drop a tombstone
        if (backingTags.contains(tag)) {
            boolean newlyTombstoned = getOrComputeRemovedTags().add(tag);
            return newlyTombstoned || removedFromPending;
        }

        return removedFromPending;
    }

    @Override
    public void clear() {
        getPendingTags().clear();
        for (String tag : backingTags) {
            getOrComputeRemovedTags().add(tag);
        }
    }

    @Override
    public boolean contains(Object o) {
        if (!(o instanceof String tag)) {
            return false;
        }
        // If it's tombstoned in this transaction, it's virtually gone
        if (getRemovedTags().contains(tag)) {
            return false;
        }
        // Otherwise, it exists if it's pending OR if it's in the universe
        return getPendingTags().contains(tag) || backingTags.contains(tag);
    }

    @Override
    public int size() {
        Set<String> removed = getRemovedTags();
        Set<String> pending = getPendingTags();
        int count = 0;
        for (String tag : backingTags) {
            if (!removed.contains(tag)) {
                count++;
            }
        }
        for (String tag : pending) {
            if (!removed.contains(tag) && !backingTags.contains(tag)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public Iterator<String> iterator() {
        // Composite snapshot: Pending Adds + (Universe Tags - Tombstones)
        Set<String> composite = new HashSet<>();

        for (String tag : backingTags) {
            composite.add(tag);
        }

        composite.removeAll(getRemovedTags());
        composite.addAll(getPendingTags());

        Iterator<String> delegate = composite.iterator();
        return new Iterator<String>() {
            private String lastReturned = null;

            @Override
            public boolean hasNext() {
                return delegate.hasNext();
            }

            @Override
            public String next() {
                lastReturned = delegate.next();
                return lastReturned;
            }

            @Override
            public void remove() {
                if (lastReturned == null) {
                    throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                }
                delegate.remove();
                ShadowTagSet.this.remove(lastReturned);
                lastReturned = null;
            }
        };
    }
}

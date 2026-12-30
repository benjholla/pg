package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;
import dev.chpg.pg.multiverse.universe.UniverseImmutableNodeSet;
import dev.chpg.pg.multiverse.universe.UniverseImmutableSingletonNodeSet;
import dev.chpg.pg.multiverse.universe.UniverseNode;
import dev.chpg.pg.multiverse.universe.UniverseNodeSet;

import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A composite NodeSet that merges the baseline Universe state with Ephemeral local additions.
 */
public class ShadowNodeSet implements NodeSet {
    private final EphemeralGraph transactionContext;
    private final NodeSet backingSet;       // The core engine baseline
    private final Set<Node> localAdds;      // The transaction additions (ceiling)

    /**
     * Standard constructor for traversing universe topology.
     * @param context the ephemeral transaction
     * @param backingSet the baseline universe node set
     */
    public ShadowNodeSet(EphemeralGraph context, NodeSet backingSet) {
        this(context, backingSet, Collections.emptySet());
    }

    /**
     * Composite constructor for complex algebra and graph captures.
     * @param context the ephemeral transaction
     * @param backingSet the baseline universe node set
     * @param localAdds the uncommitted ephemeral additions
     */
    public ShadowNodeSet(EphemeralGraph context, NodeSet backingSet, Set<Node> localAdds) {
        this.transactionContext = Objects.requireNonNull(context, "Transaction context cannot be null");
        this.backingSet = Objects.requireNonNull(backingSet, "Backing NodeSet cannot be null");
        this.localAdds = Objects.requireNonNull(localAdds, "Local additions cannot be null");
    }

    private UniverseNodeSet toEffectiveUniverseSet(NodeSet set, BitSet tombstones) {
        BitSet bits = new BitSet();
        for (int id : set.ids()) {
            if (id > 0 && !tombstones.get(id)) {
                bits.set(id);
            }
        }
        return new UniverseNodeSet(this.transactionContext.universe(), bits);
    }

    // --- The Strict Algebra Firewall ---
    private NodeSet unwrapForAlgebra(Collection<? extends Node> other) {
        Objects.requireNonNull(other, "Collection cannot be null");

        if (other instanceof ShadowNodeSet shadow) {
            if (shadow.transactionContext.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Shadow sets belong to different universes.");
            }
            if (shadow.transactionContext == this.transactionContext) {
                return shadow.backingSet;
            }
            return toEffectiveUniverseSet(shadow.backingSet, shadow.transactionContext.getTombstonedNodeIds());
        }

        if (other instanceof UniverseNodeSet universeSet) {
            if (universeSet.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            return universeSet;
        }

        if (other instanceof UniverseImmutableNodeSet universeImmutableSet) {
            if (universeImmutableSet.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            return toEffectiveUniverseSet(universeImmutableSet, new BitSet());
        }

        if (other instanceof UniverseImmutableSingletonNodeSet universeSingleton) {
            if (universeSingleton.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            BitSet bits = new BitSet();
            bits.set(universeSingleton.one().get().id());
            return new UniverseNodeSet(this.transactionContext.universe(), bits);
        }

        if (other instanceof EphemeralNodeSet ||
            other instanceof EphemeralImmutableNodeSet ||
            other instanceof EphemeralImmutableSingletonNodeSet ||
            other instanceof EphemeralUnmodifiableLiveNodeSet ||
            other.isEmpty()) {
            BitSet positiveBits = new BitSet();
            for (Node n : other) {
                if (n instanceof UniverseNode un) {
                    if (un.universe() != this.transactionContext.universe()) {
                        throw new IllegalArgumentException("Cross-universe contamination: Node belongs to a different universe.");
                    }
                    positiveBits.set(un.id());
                } else if (n instanceof ShadowNode sn) {
                    if (sn.universe() != this.transactionContext.universe()) {
                        throw new IllegalArgumentException("Cross-universe contamination: ShadowNode belongs to a different universe.");
                    }
                    positiveBits.set(sn.id());
                }
            }
            return new UniverseNodeSet(this.transactionContext.universe(), positiveBits);
        }

        // FAIL FAST: No more silent filtering or fallback arrays
        throw new IllegalArgumentException(
            "Strict algebra whitelist violation: Expected ShadowNodeSet or UniverseNodeSet, got " + other.getClass().getSimpleName()
        );
    }

    private Set<Node> extractLocalDelta(Collection<? extends Node> other) {
        if (other instanceof ShadowNodeSet shadow) {
            return shadow.localAdds;
        }
        if (other instanceof UniverseNodeSet ||
            other instanceof UniverseImmutableNodeSet ||
            other instanceof UniverseImmutableSingletonNodeSet) {
            return Collections.emptySet(); // Core baselines have no local delta
        }
        // Only keep negative-ID local additions; positive-ID elements are handled in backingSet
        Set<Node> locals = new HashSet<>();
        for (Node n : other) {
            if (n.id() < 0) {
                locals.add(n);
            }
        }
        return locals;
    }

    @Override
    public NodeSet union(Collection<? extends Node> other) {
        NodeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        NodeSet newBacking = this.backingSet.union(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Node> combinedLocalAdds = new HashSet<>(this.localAdds);
        combinedLocalAdds.addAll(extractLocalDelta(other));

        // 3. Wrap it up (ShadowNodeSet intrinsically masks tombstones, no manual subtraction needed!)
        return new ShadowNodeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public NodeSet difference(Collection<? extends Node> other) {
        NodeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        NodeSet newBacking = this.backingSet.difference(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Node> combinedLocalAdds = new HashSet<>(this.localAdds);
        combinedLocalAdds.removeAll(extractLocalDelta(other));

        return new ShadowNodeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public NodeSet intersect(Collection<? extends Node> other) {
        NodeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        NodeSet newBacking = this.backingSet.intersect(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Node> combinedLocalAdds = new HashSet<>();
        Set<Node> otherLocal = extractLocalDelta(other);

        for (Node local : this.localAdds) {
            if (otherLocal.contains(local)) {
                combinedLocalAdds.add(local);
            }
        }

        return new ShadowNodeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public Iterator<Node> iterator() {
        Iterator<Node> backingIter = new ShadowNodeIterator(transactionContext, backingSet.iterator());
        return new Iterator<Node>() {
            private Node nextNode = null;
            private final Iterator<Node> localIter = localAdds.iterator();

            private void advance() {
                if (nextNode != null) { return; }

                while (backingIter.hasNext()) {
                    Node potential = backingIter.next();
                    // Perfect Tombstone Masking
                    if (!transactionContext.getTombstonedNodeIds().get(potential.id())) {
                        nextNode = potential;
                        return;
                    }
                }

                if (localIter.hasNext()) {
                    nextNode = localIter.next();
                }
            }

            @Override
            public boolean hasNext() {
                advance();
                return nextNode != null;
            }

            @Override
            public Node next() {
                advance();
                if (nextNode == null) { throw new java.util.NoSuchElementException(); }
                Node toReturn = nextNode;
                nextNode = null;
                return toReturn;
            }
        };
    }

    @Override
    public int size() {
        // Dynamically compute the size minus active tombstones
        BitSet overlap = new BitSet();
        for (int id : backingSet.ids()) {
            overlap.set(id);
        }
        overlap.and(transactionContext.getTombstonedNodeIds());

        return backingSet.size() - overlap.cardinality() + localAdds.size();
    }

    @Override
    public boolean contains(Object obj) {
        if (!(obj instanceof Node node)) { return false; }

        if (localAdds.contains(node)) { return true; }

        if (node.id() >= 0 && transactionContext.getTombstonedNodeIds().get(node.id())) {
            return false;
        }

        if (node instanceof ShadowNode sn) {
            if (sn.universe() != transactionContext.universe()) {
                return false;
            }
            return backingSet.contains(sn.backingNode());
        }

        return backingSet.contains(node);
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        Objects.requireNonNull(c, "Collection cannot be null");
        for (Object o : c) {
            if (!contains(o)) { return false; }
        }
        return true;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public boolean isMaterialized() {
        return backingSet.isMaterialized();
    }

    @Override
    public boolean isSizeKnown() {
        return backingSet.isSizeKnown();
    }

    @Override
    public Set<Integer> ids() {
        Set<Integer> res = new HashSet<>();
        for (int id : backingSet.ids()) {
            if (!transactionContext.getTombstonedNodeIds().get(id)) {
                res.add(id);
            }
        }
        for (Node n : localAdds) {
            res.add(n.id());
        }
        return Collections.unmodifiableSet(res);
    }

    @Override
    public int[] toIdArray() {
        return ids().stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    public Optional<Node> one() {
        Iterator<Node> it = iterator();
        return it.hasNext() ? Optional.of(it.next()) : Optional.empty();
    }

    @Override
    public NodeSet toImmutable() {
        if (isEmpty()) { return NodeSet.empty(); }
        if (size() == 1) { return new dev.chpg.pg.api.GenericImmutableNodeSet(Collections.singleton(one().get())); }
        return new dev.chpg.pg.api.GenericImmutableNodeSet(this);
    }

    @Override
    public boolean add(Node e) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean remove(Object o) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean addAll(Collection<? extends Node> c) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean removeAll(Collection<?> c) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean retainAll(Collection<?> c) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public void clear() { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public Object[] toArray() { return materialize().toArray(); }

    @Override
    public <T> T[] toArray(T[] a) { return materialize().toArray(a); }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Set<?> other)) {
            return false;
        }
        if (this.size() != other.size()) {
            return false;
        }
        try {
            return containsAll(other);
        } catch (ClassCastException | NullPointerException unused) {
            return false;
        }
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (Node n : this) {
            h += n.hashCode();
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Node n : this) {
            if (!first) {
                sb.append(", ");
            }
            sb.append(n);
            first = false;
        }
        sb.append("]");
        return sb.toString();
    }
}

package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;
import dev.chpg.pg.multiverse.universe.UniverseEdge;
import dev.chpg.pg.multiverse.universe.UniverseEdgeSet;
import dev.chpg.pg.multiverse.universe.UniverseImmutableEdgeSet;
import dev.chpg.pg.multiverse.universe.UniverseImmutableSingletonEdgeSet;

import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A composite EdgeSet that merges the baseline Universe state with Ephemeral local additions.
 */
public class ShadowEdgeSet implements EdgeSet {
    private final EphemeralGraph transactionContext;
    private final EdgeSet backingSet;       // The core engine baseline
    private final Set<Edge> localAdds;      // The transaction additions (ceiling)

    /**
     * Standard constructor for traversing universe topology.
     * @param context the ephemeral transaction
     * @param backingSet the baseline universe edge set
     */
    public ShadowEdgeSet(EphemeralGraph context, EdgeSet backingSet) {
        this(context, backingSet, Collections.emptySet());
    }

    /**
     * Composite constructor for complex algebra and graph captures.
     * @param context the ephemeral transaction
     * @param backingSet the baseline universe edge set
     * @param localAdds the uncommitted ephemeral additions
     */
    public ShadowEdgeSet(EphemeralGraph context, EdgeSet backingSet, Set<Edge> localAdds) {
        this.transactionContext = Objects.requireNonNull(context, "Transaction context cannot be null");
        this.backingSet = Objects.requireNonNull(backingSet, "Backing EdgeSet cannot be null");
        this.localAdds = Objects.requireNonNull(localAdds, "Local additions cannot be null");
    }

    private UniverseEdgeSet toEffectiveUniverseSet(EdgeSet set, BitSet tombstones) {
        BitSet bits = new BitSet();
        for (int id : set.ids()) {
            if (id > 0 && !tombstones.get(id)) {
                bits.set(id);
            }
        }
        return new UniverseEdgeSet(this.transactionContext.universe(), bits);
    }

    // --- The Strict Algebra Firewall ---
    private EdgeSet unwrapForAlgebra(Collection<? extends Edge> other) {
        Objects.requireNonNull(other, "Collection cannot be null");

        if (other instanceof ShadowEdgeSet shadow) {
            if (shadow.transactionContext.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Shadow sets belong to different universes.");
            }
            if (shadow.transactionContext == this.transactionContext) {
                return shadow.backingSet;
            }
            return toEffectiveUniverseSet(shadow.backingSet, shadow.transactionContext.getTombstonedEdgeIds());
        }

        if (other instanceof UniverseEdgeSet universeSet) {
            if (universeSet.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            return universeSet;
        }

        if (other instanceof UniverseImmutableEdgeSet universeImmutableSet) {
            if (universeImmutableSet.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            return toEffectiveUniverseSet(universeImmutableSet, new BitSet());
        }

        if (other instanceof UniverseImmutableSingletonEdgeSet universeSingleton) {
            if (universeSingleton.universe() != this.transactionContext.universe()) {
                throw new IllegalArgumentException("Cross-universe contamination: Universe sets do not match.");
            }
            BitSet bits = new BitSet();
            bits.set(universeSingleton.one().get().id());
            return new UniverseEdgeSet(this.transactionContext.universe(), bits);
        }

        if (other instanceof EphemeralEdgeSet ||
            other instanceof EphemeralImmutableEdgeSet ||
            other instanceof EphemeralImmutableSingletonEdgeSet ||
            other instanceof EphemeralUnmodifiableLiveEdgeSet ||
            other.isEmpty()) {
            BitSet positiveBits = new BitSet();
            for (Edge e : other) {
                if (e instanceof UniverseEdge ue) {
                    if (ue.universe() != this.transactionContext.universe()) {
                        throw new IllegalArgumentException("Cross-universe contamination: Edge belongs to a different universe.");
                    }
                    positiveBits.set(ue.id());
                } else if (e instanceof ShadowEdge se) {
                    if (se.universe() != this.transactionContext.universe()) {
                        throw new IllegalArgumentException("Cross-universe contamination: ShadowEdge belongs to a different universe.");
                    }
                    positiveBits.set(se.id());
                }
            }
            return new UniverseEdgeSet(this.transactionContext.universe(), positiveBits);
        }

        // FAIL FAST: No more silent filtering or fallback arrays
        throw new IllegalArgumentException(
            "Strict algebra whitelist violation: Expected ShadowEdgeSet or UniverseEdgeSet, got " + other.getClass().getSimpleName()
        );
    }

    private Set<Edge> extractLocalDelta(Collection<? extends Edge> other) {
        if (other instanceof ShadowEdgeSet shadow) {
            return shadow.localAdds;
        }
        if (other instanceof UniverseEdgeSet ||
            other instanceof UniverseImmutableEdgeSet ||
            other instanceof UniverseImmutableSingletonEdgeSet) {
            return Collections.emptySet(); // Core baselines have no local delta
        }
        Set<Edge> locals = new HashSet<>();
        for (Edge e : other) {
            if (e.id() < 0) {
                locals.add(e);
            }
        }
        return locals;
    }

    @Override
    public EdgeSet union(Collection<? extends Edge> other) {
        EdgeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        EdgeSet newBacking = this.backingSet.union(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Edge> combinedLocalAdds = new HashSet<>(this.localAdds);
        combinedLocalAdds.addAll(extractLocalDelta(other));

        // 3. Wrap it up (ShadowEdgeSet intrinsically masks tombstones, no manual subtraction needed!)
        return new ShadowEdgeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public EdgeSet difference(Collection<? extends Edge> other) {
        EdgeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        EdgeSet newBacking = this.backingSet.difference(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Edge> combinedLocalAdds = new HashSet<>(this.localAdds);
        combinedLocalAdds.removeAll(extractLocalDelta(other));

        return new ShadowEdgeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public EdgeSet intersect(Collection<? extends Edge> other) {
        EdgeSet unwrappedOther = unwrapForAlgebra(other);

        // 1. O(1) Bitwise Algebra on the core engine
        EdgeSet newBacking = this.backingSet.intersect(unwrappedOther);

        // 2. Set Algebra on the local delta
        Set<Edge> combinedLocalAdds = new HashSet<>();
        Set<Edge> otherLocal = extractLocalDelta(other);

        for (Edge local : this.localAdds) {
            if (otherLocal.contains(local)) {
                combinedLocalAdds.add(local);
            }
        }

        return new ShadowEdgeSet(this.transactionContext, newBacking, combinedLocalAdds);
    }

    @Override
    public Iterator<Edge> iterator() {
        Iterator<Edge> backingIter = new ShadowEdgeIterator(transactionContext, backingSet.iterator());
        return new Iterator<Edge>() {
            private Edge nextEdge = null;
            private final Iterator<Edge> localIter = localAdds.iterator();

            private void advance() {
                if (nextEdge != null) { return; }

                while (backingIter.hasNext()) {
                    Edge potential = backingIter.next();
                    // Perfect Tombstone Masking
                    if (!transactionContext.getTombstonedEdgeIds().get(potential.id())) {
                        nextEdge = potential;
                        return;
                    }
                }

                if (localIter.hasNext()) {
                    nextEdge = localIter.next();
                }
            }

            @Override
            public boolean hasNext() {
                advance();
                return nextEdge != null;
            }

            @Override
            public Edge next() {
                advance();
                if (nextEdge == null) { throw new java.util.NoSuchElementException(); }
                Edge toReturn = nextEdge;
                nextEdge = null;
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
        overlap.and(transactionContext.getTombstonedEdgeIds());

        return backingSet.size() - overlap.cardinality() + localAdds.size();
    }

    @Override
    public boolean contains(Object obj) {
        if (!(obj instanceof Edge edge)) { return false; }

        if (localAdds.contains(edge)) { return true; }

        if (edge.id() >= 0 && transactionContext.getTombstonedEdgeIds().get(edge.id())) {
            return false;
        }

        if (edge instanceof ShadowEdge se) {
            if (se.universe() != transactionContext.universe()) {
                return false;
            }
            return backingSet.contains(se.backingEdge());
        }

        return backingSet.contains(edge);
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
            if (!transactionContext.getTombstonedEdgeIds().get(id)) {
                res.add(id);
            }
        }
        for (Edge e : localAdds) {
            res.add(e.id());
        }
        return Collections.unmodifiableSet(res);
    }

    @Override
    public int[] toIdArray() {
        return ids().stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    public Optional<Edge> one() {
        Iterator<Edge> it = iterator();
        return it.hasNext() ? Optional.of(it.next()) : Optional.empty();
    }

    @Override
    public EdgeSet toImmutable() {
        if (isEmpty()) { return EdgeSet.empty(); }
        if (size() == 1) { return new dev.chpg.pg.api.GenericImmutableEdgeSet(Collections.singleton(one().get())); }
        return new dev.chpg.pg.api.GenericImmutableEdgeSet(this);
    }

    @Override
    public boolean add(Edge e) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean remove(Object o) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

    @Override
    public boolean addAll(Collection<? extends Edge> c) { throw new UnsupportedOperationException("Removals/additions must be routed explicitly through EphemeralGraph APIs."); }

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
        for (Edge e : this) {
            h += e.hashCode();
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Edge e : this) {
            if (!first) {
                sb.append(", ");
            }
            sb.append(e);
            first = false;
        }
        sb.append("]");
        return sb.toString();
    }
}

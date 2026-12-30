package dev.chpg.pg.multiverse.universe;

import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;

import java.util.AbstractSet;
import java.util.BitSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * A bitwise-backed, mutable topological viewport into a pg-multiverse Universe.
 * Modifying this set only alters the local bit-mask, never the underlying engine arrays.
 * Strictly rejects cross-contamination from foreign graphs or sandboxes.
 */
public final class UniverseEdgeSet implements EdgeSet, UniverseView {

    private final Universe universe;
    private final BitSet activeBits;
    private long setModCount = 0;

    /**
     * Constructs a new UniverseEdgeSet backed by a bit-mask.
     *
     * @param universe   the Universe instance to wrap
     * @param activeBits the active edges BitSet
     */
    public UniverseEdgeSet(Universe universe, BitSet activeBits) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");
        this.activeBits = Objects.requireNonNull(activeBits, "Active BitSet cannot be null");
    }

    BitSet copyActiveBits() {
        return (BitSet) this.activeBits.clone();
    }

    @Override
    public Universe universe() {
        return this.universe;
    }

    // =========================================================================
    // 1. CORE API & MAGNITUDE
    // =========================================================================

    @Override
    public int size() {
        return this.activeBits.cardinality();
    }

    @Override
    public boolean isEmpty() {
        return this.activeBits.isEmpty();
    }

    @Override
    public boolean isSizeKnown() {
        return true;
    }

    @Override
    public boolean isMaterialized() {
        return true;
    }

    @Override
    public EdgeSet materialize() {
        return toImmutable();
    }

    @Override
    public EdgeSet toImmutable() {
        if (isEmpty()) {
            return EdgeSet.empty();
        } else if (size() == 1) {
            return new UniverseImmutableSingletonEdgeSet((UniverseEdge) one().get());
        }
        BitSet clonedBits = (BitSet) this.activeBits.clone();
        return new UniverseImmutableEdgeSet(new UniverseEdgeSet(this.universe, clonedBits));
    }

    @Override
    public Optional<Edge> one() {
        int firstId = this.activeBits.nextSetBit(0);
        if (firstId == -1) {
            return Optional.empty();
        }
        return Optional.of(new UniverseEdge(this.universe, firstId));
    }

    // =========================================================================
    // 2. PRIMITIVE ROUTING & CONTAINMENT
    // =========================================================================

    @Override
    public boolean contains(Object o) {
        if (!(o instanceof UniverseEdge edge)) { return false; }

        if (edge.universe() != this.universe) { return false; }

        return this.activeBits.get(edge.id());
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        Objects.requireNonNull(c, "Collection cannot be null");
        long expectedModCount = this.universe.modCount();
        long expectedSetModCount = this.setModCount;
        for (Object e : c) {
            if (!contains(e)) {
                if (this.universe.modCount() != expectedModCount || this.setModCount != expectedSetModCount) {
                    throw new java.util.ConcurrentModificationException("Universe engine was modified during bulk operation.");
                }
                return false;
            }
        }
        if (this.universe.modCount() != expectedModCount || this.setModCount != expectedSetModCount) {
            throw new java.util.ConcurrentModificationException("Universe engine was modified during bulk operation.");
        }
        return true;
    }

    // =========================================================================
    // 3. STRICTLY BOUNDED SET OPERATIONS
    // =========================================================================

    @Override
    public EdgeSet intersect(Collection<? extends Edge> other) {
        Objects.requireNonNull(other, "other cannot be null");
        if (other instanceof UniverseEdgeSet otherSet && otherSet.universe == this.universe) {
            BitSet clonedBits = (BitSet) this.activeBits.clone();
            clonedBits.and(otherSet.activeBits);
            return clonedBits.isEmpty() ? EdgeSet.empty() : new UniverseEdgeSet(this.universe, clonedBits);
        }

        BitSet fallbackBits = new BitSet();
        for (Edge e : other) {
            if (this.contains(e)) { fallbackBits.set(e.id()); }
        }
        return fallbackBits.isEmpty() ? EdgeSet.empty() : new UniverseEdgeSet(this.universe, fallbackBits);
    }

    @Override
    public EdgeSet difference(Collection<? extends Edge> other) {
        Objects.requireNonNull(other, "other cannot be null");
        if (other instanceof UniverseEdgeSet otherSet && otherSet.universe == this.universe) {
            BitSet clonedBits = (BitSet) this.activeBits.clone();
            clonedBits.andNot(otherSet.activeBits);
            return clonedBits.isEmpty() ? EdgeSet.empty() : new UniverseEdgeSet(this.universe, clonedBits);
        }

        BitSet fallbackBits = (BitSet) this.activeBits.clone();
        for (Edge e : other) {
            if (e instanceof UniverseEdge uEdge && uEdge.universe() == this.universe) {
                fallbackBits.clear(uEdge.id());
            }
        }
        return fallbackBits.isEmpty() ? EdgeSet.empty() : new UniverseEdgeSet(this.universe, fallbackBits);
    }

    @Override
    public EdgeSet union(Collection<? extends Edge> other) {
        Objects.requireNonNull(other, "other cannot be null");
        if (other instanceof UniverseEdgeSet otherSet && otherSet.universe == this.universe) {
            BitSet clonedBits = (BitSet) this.activeBits.clone();
            clonedBits.or(otherSet.activeBits);
            return new UniverseEdgeSet(this.universe, clonedBits);
        }

        BitSet clonedBits = (BitSet) this.activeBits.clone();
        for (Edge e : other) {
            if (!(e instanceof UniverseEdge uEdge)) {
                throw new IllegalArgumentException("Cannot union with foreign edge. Must be a UniverseEdge.");
            }
            if (uEdge.universe() != this.universe) {
                throw new IllegalArgumentException("Cannot union with a UniverseEdge from a different Universe instance.");
            }
            clonedBits.set(uEdge.id());
        }

        return new UniverseEdgeSet(this.universe, clonedBits);
    }

    // =========================================================================
    // 4. ZERO-ALLOCATION TRAVERSAL & ID BRIDGING
    // =========================================================================

    @Override
    public Iterator<Edge> iterator() {
        return new Iterator<>() {
            // 1. Capture the timeline
            private final long expectedModCount = universe.modCount();
            private final long expectedSetModCount = setModCount;
            // 2. Initialize the L1-cached hardware scan
            private int cursor = activeBits.nextSetBit(0);

            private void checkForComodification() {
                if (universe.modCount() != expectedModCount || setModCount != expectedSetModCount) {
                    throw new java.util.ConcurrentModificationException(
                        "Universe engine was modified during EdgeSet iteration."
                    );
                }
            }

            @Override
            public boolean hasNext() {
                checkForComodification();
                return cursor >= 0;
            }

            @Override
            public Edge next() {
                checkForComodification();
                if (cursor < 0) {
                    throw new java.util.NoSuchElementException();
                }

                // Capture the current valid ID
                int currentId = cursor;

                // Advance the bitset cursor to the next active ID
                cursor = activeBits.nextSetBit(currentId + 1);

                // Spawn the ephemeral flyweight
                return new UniverseEdge(universe, currentId);
            }

            @Override
            public void remove() {
                throw new UnsupportedOperationException("Universe views are strictly read-only.");
            }
        };
    }

    @Override
    public Spliterator<Edge> spliterator() {
        return Spliterators.spliterator(
            iterator(),
            size(),
            Spliterator.DISTINCT | Spliterator.NONNULL | Spliterator.ORDERED | Spliterator.SIZED
        );
    }

    @Override
    public Stream<Edge> stream() {
        return StreamSupport.stream(spliterator(), false);
    }

    @Override
    public Stream<Edge> parallelStream() {
        return StreamSupport.stream(spliterator(), true);
    }

    @Override
    public Set<Integer> ids() {
        return new AbstractSet<Integer>() {
            @Override
            public Iterator<Integer> iterator() {
                return new Iterator<Integer>() {
                    private final long expectedModCount = universe.modCount();
                    private final long expectedSetModCount = setModCount;
                    private int cursor = activeBits.nextSetBit(0);

                    private void checkForComodification() {
                        if (universe.modCount() != expectedModCount || setModCount != expectedSetModCount) {
                            throw new java.util.ConcurrentModificationException(
                                "Universe engine was modified during ID set iteration."
                            );
                        }
                    }

                    @Override
                    public boolean hasNext() {
                        checkForComodification();
                        return cursor >= 0;
                    }

                    @Override
                    public Integer next() {
                        checkForComodification();
                        if (cursor < 0) {
                            throw new java.util.NoSuchElementException();
                        }
                        int currentId = cursor;
                        cursor = activeBits.nextSetBit(currentId + 1);
                        return currentId;
                    }

                    @Override
                    public void remove() {
                        throw new UnsupportedOperationException("Universe views are strictly read-only.");
                    }
                };
            }
            @Override
            public int size() {
                return activeBits.cardinality();
            }
            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Integer id) || id < 0) { return false; }
                return activeBits.get(id);
            }
        };
    }

    @Override
    public int[] toIdArray() {
        long expectedModCount = this.universe.modCount();
        long expectedSetModCount = this.setModCount;
        int size = size();
        int[] result = new int[size];
        int i = 0;
        for (int id = this.activeBits.nextSetBit(0); id >= 0; id = this.activeBits.nextSetBit(id + 1)) {
            result[i++] = id;
        }
        if (this.universe.modCount() != expectedModCount || this.setModCount != expectedSetModCount) {
            throw new java.util.ConcurrentModificationException("Universe engine was modified during bulk operation.");
        }
        return result;
    }

    @Override
    public Object[] toArray() {
        long expectedModCount = this.universe.modCount();
        long expectedSetModCount = this.setModCount;
        int size = size();
        Object[] result = new Object[size];
        int i = 0;
        for (int id = this.activeBits.nextSetBit(0); id >= 0; id = this.activeBits.nextSetBit(id + 1)) {
            result[i++] = new UniverseEdge(this.universe, id);
        }
        if (this.universe.modCount() != expectedModCount || this.setModCount != expectedSetModCount) {
            throw new java.util.ConcurrentModificationException("Universe engine was modified during bulk operation.");
        }
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T[] toArray(T[] a) {
        long expectedModCount = this.universe.modCount();
        long expectedSetModCount = this.setModCount;
        int size = size();
        T[] result = a.length >= size ? a : (T[]) java.lang.reflect.Array.newInstance(a.getClass().getComponentType(), size);
        int i = 0;
        for (int id = this.activeBits.nextSetBit(0); id >= 0; id = this.activeBits.nextSetBit(id + 1)) {
            result[i++] = (T) new UniverseEdge(this.universe, id);
        }
        if (result.length > size) { result[size] = null; }
        if (this.universe.modCount() != expectedModCount || this.setModCount != expectedSetModCount) {
            throw new java.util.ConcurrentModificationException("Universe engine was modified during bulk operation.");
        }
        return result;
    }

    // =========================================================================
    // 5. MUTABILITY & LINEAGE CHECKS
    // =========================================================================

    @Override
    public boolean add(Edge edge) {
        if (!(edge instanceof UniverseEdge uEdge)) {
            throw new IllegalArgumentException("Cannot add foreign edge. Must be a UniverseEdge.");
        }
        if (uEdge.universe() != this.universe) {
            throw new IllegalArgumentException("Cannot add a UniverseEdge from a different Universe instance.");
        }

        boolean isNew = !this.activeBits.get(uEdge.id());
        if (isNew) {
            this.activeBits.set(uEdge.id());
            this.setModCount++;
        }
        return isNew;
    }

    @Override
    public boolean remove(Object o) {
        if (!(o instanceof UniverseEdge uEdge)) { return false; }
        if (uEdge.universe() != this.universe) { return false; }

        boolean exists = this.activeBits.get(uEdge.id());
        if (exists) {
            this.activeBits.clear(uEdge.id());
            this.setModCount++;
        }
        return exists;
    }

    @Override
    public boolean addAll(Collection<? extends Edge> c) {
        Objects.requireNonNull(c, "Collection cannot be null");
        for (Edge e : c) {
            if (!(e instanceof UniverseEdge uEdge)) {
                throw new IllegalArgumentException("Cannot add foreign edge. Must be a UniverseEdge.");
            }
            if (uEdge.universe() != this.universe) {
                throw new IllegalArgumentException("Cannot add a UniverseEdge from a different Universe instance.");
            }
        }
        boolean modified = false;
        for (Edge e : c) {
            if (this.add(e)) { modified = true; }
        }
        return modified;
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        Objects.requireNonNull(c, "Collection cannot be null");
        if (c == this) {
            boolean hadElements = !this.activeBits.isEmpty();
            clear();
            return hadElements;
        }
        boolean modified = false;
        for (Object o : c) {
            if (this.remove(o)) { modified = true; }
        }
        return modified;
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        Objects.requireNonNull(c, "Collection cannot be null");
        BitSet retainMask = new BitSet();
        for (Object o : c) {
            if (o instanceof UniverseEdge uEdge && uEdge.universe() == this.universe) {
                retainMask.set(uEdge.id());
            }
        }

        int preSize = this.activeBits.cardinality();
        this.activeBits.and(retainMask);
        boolean modified = this.activeBits.cardinality() != preSize;
        if (modified) {
            this.setModCount++;
        }
        return modified;
    }

    @Override
    public void clear() {
        if (!this.activeBits.isEmpty()) {
            this.activeBits.clear();
            this.setModCount++;
        }
    }

    // =========================================================================
    // 6. SET EQUALITY, HASHING, AND STRING REPRESENTATION
    // =========================================================================

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Set<?> other)) {
            return false;
        }
        if (other instanceof UniverseEdgeSet otherSet && otherSet.universe == this.universe) {
            return this.activeBits.equals(otherSet.activeBits);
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
        for (int id = this.activeBits.nextSetBit(0); id >= 0; id = this.activeBits.nextSetBit(id + 1)) {
            h += Integer.hashCode(id);
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (int id = this.activeBits.nextSetBit(0); id >= 0; id = this.activeBits.nextSetBit(id + 1)) {
            if (!first) {
                sb.append(", ");
            }
            sb.append(new UniverseEdge(this.universe, id));
            first = false;
        }
        sb.append("]");
        return sb.toString();
    }
}

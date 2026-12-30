package dev.chpg.pg.api;

import java.util.AbstractSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A deferred evaluation pipeline for graph edges.
 * <p>
 * <b>What it represents:</b> A lazily evaluated wrapper around an existing {@link EdgeSet} that applies filtering predicates.
 * <p>
 * <b>Why it exists:</b> To prevent functional query pipelines from prematurely allocating memory when chained together. Filters are compounded and only execute when a terminal operation is called.
 * <p>
 * <b>When to use it:</b> Primarily used internally by the API when operations like {@link EdgeSet#withAttribute(String)} are invoked.
 * <p>
 * <b>Common usage patterns:</b>
 * <ul>
 * <li>Chaining multiple filters before calling {@code size()} or {@code toIdArray()}.</li>
 * </ul>
 * <p>
 * <b>Thread safety:</b> Relies on the thread safety of the underlying {@code EdgeSet}. If the underlying graph changes during evaluation, a {@code ConcurrentModificationException} may occur.
 * <p>
 * <b>Performance characteristics:</b> Defers computation (O(1) creation). Terminal operations require O(N) evaluation time over the original set.
 */
public class DeferredEdgeSet extends AbstractSet<Edge> implements EdgeSet {
    private final EdgeSet source;
    private final Predicate<Edge> combinedPredicate;

    /**
     * Constructs a new deferred edge set.
     *
     * @param source           the underlying source edge set
     * @param initialPredicate the initial filtering predicate
     */
    public DeferredEdgeSet(EdgeSet source, Predicate<Edge> initialPredicate) {
        this.source = java.util.Objects.requireNonNull(source, "source cannot be null");
        this.combinedPredicate = java.util.Objects.requireNonNull(initialPredicate, "initialPredicate cannot be null");
    }

    @Override
    public EdgeSet withAttribute(String attribute) {
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(edge -> edge.attributes().containsKey(attribute))
        );
    }

    @Override
    public EdgeSet withAttribute(String attribute, AttributeValue... values) {
        AttributeValue[] allowed = (values == null) ? null : values.clone();
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(edge -> {
                AttributeValue val = edge.attributes().get(attribute);
                if (val == null || allowed == null || allowed.length == 0) { return false; }
                for (AttributeValue v : allowed) {
                    if (java.util.Objects.equals(val, v)) { return true; }
                }
                return false;
            })
        );
    }

    @Override
    public EdgeSet withAnyTag(String... tags) {
        String[] expected = (tags == null) ? null : tags.clone();
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(edge -> {
                if (expected == null || expected.length == 0) { return false; }
                for (String tag : expected) {
                    if (edge.tags().contains(tag)) { return true; }
                }
                return false;
            })
        );
    }

    @Override
    public EdgeSet withAllTags(String... tags) {
        String[] expected = (tags == null) ? null : tags.clone();
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(edge -> {
                if (expected == null || expected.length == 0) { return false; }
                for (String tag : expected) {
                    if (!edge.tags().contains(tag)) { return false; }
                }
                return true;
            })
        );
    }

    @Override
    public EdgeSet materialize() {
        Set<Edge> materialized = new java.util.HashSet<>();
        for (Edge e : this) {
            materialized.add(e);
        }
        return materialized.isEmpty() ? EdgeSet.empty() : new GenericImmutableEdgeSet(materialized);
    }

    @Override
    public EdgeSet toImmutable() {
        return materialize();
    }

    @Override
    public java.util.Optional<Edge> one() {
        Iterator<Edge> it = iterator();
        if (it.hasNext()) { return java.util.Optional.of(it.next()); }
        return java.util.Optional.empty();
    }

    @Override
    public EdgeSet intersect(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(other::contains)
        );
    }

    @Override
    public EdgeSet difference(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return new DeferredEdgeSet(
            this.source,
            this.combinedPredicate.and(e -> !other.contains(e))
        );
    }

    @Override
    public EdgeSet union(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return materialize().union(other);
    }

    @Override
    public Set<Integer> ids() {
        Set<Integer> ids = new java.util.HashSet<>();
        for (Edge edge : this) {
            ids.add(edge.id());
        }
        return java.util.Collections.unmodifiableSet(ids);
    }

    @Override
    public int[] toIdArray() {
        int[] result = new int[16];
        int i = 0;
        for (Edge edge : this) {
            if (i == result.length) {
                result = java.util.Arrays.copyOf(result, result.length * 2);
            }
            result[i++] = edge.id();
        }
        return i == result.length ? result : java.util.Arrays.copyOf(result, i);
    }

    @Override
    public boolean contains(Object o) {
        if (!(o instanceof Edge)) { return false; }
        Edge e = (Edge) o;
        return source.contains(e) && combinedPredicate.test(e);
    }

    @Override
    public Iterator<Edge> iterator() {
        Iterator<Edge> sourceIterator = source.iterator();

        return new Iterator<Edge>() {
            private Edge nextEdge = null;

            private void advance() {
                while (nextEdge == null && sourceIterator.hasNext()) {
                    Edge candidate = sourceIterator.next();
                    if (combinedPredicate.test(candidate)) {
                        nextEdge = candidate;
                    }
                }
            }

            @Override
            public boolean hasNext() {
                if (nextEdge == null) { advance(); }
                return nextEdge != null;
            }

            @Override
            public Edge next() {
                if (!hasNext()) { throw new NoSuchElementException(); }
                Edge result = nextEdge;
                nextEdge = null;
                return result;
            }
        };
    }

    @Override
    public boolean isSizeKnown() {
        return false;
    }

    @Override
    public boolean isMaterialized() {
        return false;
    }

    @Override
    public boolean isEmpty() {
        return !iterator().hasNext();
    }

    /**
     * Computes the size of this deferred set by evaluating the pipeline.
     * <p>
     * <b>Warning:</b> This is an O(N) operation that iterates the source and tests the predicate.
     * Do not use in a loop condition (e.g. {@code for (int i = 0; i < set.size(); i++)}).
     */
    @Override
    public int size() {
        int count = 0;
        Iterator<Edge> it = iterator();
        while (it.hasNext()) {
            it.next();
            count++;
        }
        return count;
    }

    @Override
    public boolean add(Edge e) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public boolean remove(Object o) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public boolean addAll(Collection<? extends Edge> c) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public boolean removeIf(Predicate<? super Edge> filter) {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("DeferredEdgeSet is unmodifiable.");
    }
}

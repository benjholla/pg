package dev.chpg.pg.api;

import java.util.AbstractSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.Optional;
import java.util.Set;

/**
 * An empty, immutable implementation of {@link EdgeSet}.
 * <p>
 * <b>What it represents:</b> A singleton representing a mathematical empty set of edges.
 * <p>
 * <b>Why it exists:</b> To prevent unnecessary memory allocations when returning empty results from graph queries.
 * <p>
 * <b>When to use it:</b> Primarily used internally to return {@link EdgeSet#empty()}.
 * <p>
 * <b>Common usage patterns:</b>
 * <ul>
 * <li>Returning an empty set when a query yields no edges.</li>
 * </ul>
 * <p>
 * <b>Thread safety:</b> Fully thread-safe as it is an empty, immutable singleton.
 * <p>
 * <b>Performance characteristics:</b> Zero allocation overhead, O(1) for all operations.
 */
public final class ImmutableEmptyEdgeSet extends AbstractSet<Edge> implements EdgeSet {

    @Override
    public EdgeSet materialize() {
        return this;
    }

    @Override
    public EdgeSet toImmutable() {
        return this;
    }
    @Override
    public boolean isMaterialized() {
        return true;
    }

    @Override
    public int size() {
        return 0;
    }

    @Override
    public boolean contains(Object o) {
        return false;
    }

    @Override
    public Iterator<Edge> iterator() {
        return Collections.emptyIterator();
    }

    @Override
    public Optional<Edge> one() {
        return Optional.empty();
    }

    @Override
    public EdgeSet withAttribute(String attribute) {
        return this;
    }

    @Override
    public EdgeSet withAttribute(String attribute, AttributeValue... values) {
        return this;
    }

    @Override
    public EdgeSet withAnyTag(String... tags) {
        return this;
    }

    @Override
    public EdgeSet withAllTags(String... tags) {
        return this;
    }

    @Override
    public EdgeSet intersect(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return this;
    }

    @Override
    public EdgeSet difference(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return this;
    }

    @Override
    public EdgeSet union(Collection<? extends Edge> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        if (other.isEmpty()) {
            return this;
        }
        if (other instanceof EdgeSet) {
            return ((EdgeSet) other).toImmutable();
        }
        return new GenericImmutableEdgeSet(other);
    }

    @Override
    public Set<Integer> ids() {
        return Collections.emptySet();
    }

    @Override
    public int[] toIdArray() {
        return new int[0];
    }

    @Override
    public boolean add(Edge e) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public boolean remove(Object o) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public boolean addAll(Collection<? extends Edge> c) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public boolean removeIf(java.util.function.Predicate<? super Edge> filter) {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("ImmutableEmptyEdgeSet is immutable.");
    }
}

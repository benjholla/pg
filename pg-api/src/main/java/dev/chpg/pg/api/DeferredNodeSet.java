package dev.chpg.pg.api;

import java.util.AbstractSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A deferred evaluation pipeline for graph nodes.
 * <p>
 * <b>What it represents:</b> A lazily evaluated wrapper around an existing {@link NodeSet} that applies filtering predicates.
 * <p>
 * <b>Why it exists:</b> To prevent functional query pipelines from prematurely allocating memory when chained together. Filters are compounded and only execute when a terminal operation is called.
 * <p>
 * <b>When to use it:</b> Primarily used internally by the API when operations like {@link NodeSet#withAttribute(String)} are invoked.
 * <p>
 * <b>Common usage patterns:</b>
 * <ul>
 * <li>Chaining multiple filters before calling {@code size()} or {@code toIdArray()}.</li>
 * </ul>
 * <p>
 * <b>Thread safety:</b> Relies on the thread safety of the underlying {@code NodeSet}. If the underlying graph changes during evaluation, a {@code ConcurrentModificationException} may occur.
 * <p>
 * <b>Performance characteristics:</b> Defers computation (O(1) creation). Terminal operations require O(N) evaluation time over the original set.
 */
public class DeferredNodeSet extends AbstractSet<Node> implements NodeSet {
    private final NodeSet source;
    private final Predicate<Node> combinedPredicate;

    /**
     * Constructs a new deferred node set.
     *
     * @param source           the underlying source node set
     * @param initialPredicate the initial filtering predicate
     */
    public DeferredNodeSet(NodeSet source, Predicate<Node> initialPredicate) {
        this.source = java.util.Objects.requireNonNull(source, "source cannot be null");
        this.combinedPredicate = java.util.Objects.requireNonNull(initialPredicate, "initialPredicate cannot be null");
    }

    @Override
    public NodeSet withAttribute(String attribute) {
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(node -> node.attributes().containsKey(attribute))
        );
    }

    @Override
    public NodeSet withAttribute(String attribute, AttributeValue... values) {
        AttributeValue[] allowed = (values == null) ? null : values.clone();
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(node -> {
                AttributeValue val = node.attributes().get(attribute);
                if (val == null || allowed == null || allowed.length == 0) { return false; }
                for (AttributeValue v : allowed) {
                    if (java.util.Objects.equals(val, v)) { return true; }
                }
                return false;
            })
        );
    }

    @Override
    public NodeSet withAnyTag(String... tags) {
        String[] expected = (tags == null) ? null : tags.clone();
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(node -> {
                if (expected == null || expected.length == 0) { return false; }
                for (String tag : expected) {
                    if (node.tags().contains(tag)) { return true; }
                }
                return false;
            })
        );
    }

    @Override
    public NodeSet withAllTags(String... tags) {
        String[] expected = (tags == null) ? null : tags.clone();
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(node -> {
                if (expected == null || expected.length == 0) { return false; }
                for (String tag : expected) {
                    if (!node.tags().contains(tag)) { return false; }
                }
                return true;
            })
        );
    }

    @Override
    public NodeSet materialize() {
        Set<Node> materialized = new java.util.HashSet<>();
        for (Node n : this) {
            materialized.add(n);
        }
        return materialized.isEmpty() ? NodeSet.empty() : new GenericImmutableNodeSet(materialized);
    }

    @Override
    public NodeSet toImmutable() {
        return materialize();
    }

    @Override
    public java.util.Optional<Node> one() {
        Iterator<Node> it = iterator();
        if (it.hasNext()) { return java.util.Optional.of(it.next()); }
        return java.util.Optional.empty();
    }

    @Override
    public NodeSet intersect(Collection<? extends Node> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(other::contains)
        );
    }

    @Override
    public NodeSet difference(Collection<? extends Node> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return new DeferredNodeSet(
            this.source,
            this.combinedPredicate.and(n -> !other.contains(n))
        );
    }

    @Override
    public NodeSet union(Collection<? extends Node> other) {
        java.util.Objects.requireNonNull(other, "other cannot be null");
        return materialize().union(other);
    }

    @Override
    public Set<Integer> ids() {
        Set<Integer> ids = new java.util.HashSet<>();
        for (Node node : this) {
            ids.add(node.id());
        }
        return java.util.Collections.unmodifiableSet(ids);
    }

    @Override
    public int[] toIdArray() {
        int[] result = new int[16];
        int i = 0;
        for (Node node : this) {
            if (i == result.length) {
                result = java.util.Arrays.copyOf(result, result.length * 2);
            }
            result[i++] = node.id();
        }
        return i == result.length ? result : java.util.Arrays.copyOf(result, i);
    }

    @Override
    public boolean contains(Object o) {
        if (!(o instanceof Node)) { return false; }
        Node e = (Node) o;
        return source.contains(e) && combinedPredicate.test(e);
    }

    @Override
    public Iterator<Node> iterator() {
        Iterator<Node> sourceIterator = source.iterator();

        return new Iterator<Node>() {
            private Node nextNode = null;

            private void advance() {
                while (nextNode == null && sourceIterator.hasNext()) {
                    Node candidate = sourceIterator.next();
                    if (combinedPredicate.test(candidate)) {
                        nextNode = candidate;
                    }
                }
            }

            @Override
            public boolean hasNext() {
                if (nextNode == null) { advance(); }
                return nextNode != null;
            }

            @Override
            public Node next() {
                if (!hasNext()) { throw new NoSuchElementException(); }
                Node result = nextNode;
                nextNode = null;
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
        Iterator<Node> it = iterator();
        while (it.hasNext()) {
            it.next();
            count++;
        }
        return count;
    }

    @Override
    public boolean add(Node e) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public boolean remove(Object o) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public boolean addAll(Collection<? extends Node> c) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public boolean removeIf(Predicate<? super Node> filter) {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("DeferredNodeSet is unmodifiable.");
    }
}

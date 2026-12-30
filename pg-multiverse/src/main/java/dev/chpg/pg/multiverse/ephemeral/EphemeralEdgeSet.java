package dev.chpg.pg.multiverse.ephemeral;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;

/** The ephemeral implementation of an EdgeSet. */
public final class EphemeralEdgeSet implements EdgeSet {

    // WIDENED: Now holds Edge to seamlessly support Shadow wrappers if they have negative IDs
    private final HashSet<Edge> internalSet;

    /** Constructs an empty EphemeralEdgeSet. */
    public EphemeralEdgeSet() {
        this.internalSet = new HashSet<>();
    }

    /**
     * Constructs an EphemeralEdgeSet with an initial edge.
     * @param initialEdge the initial edge
     */
    public EphemeralEdgeSet(Edge initialEdge) {
        this();
        add(initialEdge);
    }

    /**
     * Constructs an EphemeralEdgeSet with initial edges.
     * @param initialEdges the initial edges
     */
    public EphemeralEdgeSet(Edge... initialEdges) {
        Objects.requireNonNull(initialEdges, "Edge array cannot be null");
        this.internalSet = new HashSet<>((int) (initialEdges.length / 0.75f) + 1);
        for (Edge edge : initialEdges) {
            add(edge);
        }
    }

    /**
     * Constructs an EphemeralEdgeSet with a collection of initial edges.
     * @param initialEdges the initial edges
     */
    public EphemeralEdgeSet(Collection<Edge> initialEdges) {
        this();
        Objects.requireNonNull(initialEdges, "Edge collection cannot be null");
        addAll(initialEdges);
    }

    private boolean isValidEphemeralEdge(Edge edge) {
        return (edge instanceof EphemeralEdge || edge instanceof ShadowEdge) && edge.id() < 0;
    }

    private Edge validate(Edge edge) {
        Objects.requireNonNull(edge, "Edge cannot be null");

        if (!(edge instanceof EphemeralEdge) && !(edge instanceof ShadowEdge)) {
            throw new IllegalArgumentException(
                "Cross-graph contamination: Expected EphemeralEdge or ShadowEdge, got " + edge.getClass().getSimpleName()
            );
        }

        // Strict ID check for the Topological Delta
        if (edge.id() >= 0) {
            throw new IllegalArgumentException(
                "Topological violation: Local adjacency sets can only store brand-new transaction edges (negative IDs)."
            );
        }

        return edge;
    }

    @Override
    public EdgeSet materialize() {
        return toImmutable();
    }

    @Override
    public EdgeSet toImmutable() {
        if (internalSet.isEmpty()) { return EdgeSet.empty(); }
        if (internalSet.size() == 1) { return new EphemeralImmutableSingletonEdgeSet(internalSet.iterator().next()); }
        return new EphemeralImmutableEdgeSet(new EphemeralEdgeSet(this));
    }

    @Override
    public Optional<Edge> one() {
        if (internalSet.isEmpty()) { return Optional.empty(); }
        return Optional.of(internalSet.iterator().next());
    }

    @Override
    public EdgeSet intersect(Collection<? extends Edge> other) {
        EphemeralEdgeSet result = new EphemeralEdgeSet();
        if (other == null || other.isEmpty()) {
            return EdgeSet.empty();
        }

        // 1. Pre-flight Fail-Fast Validation
        for (Edge e : other) {
            this.validate(e);
        }

        // 2. Safe Algebra
        for (Edge edge : internalSet) {
            if (other.contains(edge)) {
                result.internalSet.add(edge); // Safely bypass validate since it's already in 'this'
            }
        }
        return result.isEmpty() ? EdgeSet.empty() : (result.size() == 1 ? new EphemeralImmutableSingletonEdgeSet(result.iterator().next()) : new EphemeralImmutableEdgeSet(result));
    }

    @Override
    public EdgeSet difference(Collection<? extends Edge> other) {
        EphemeralEdgeSet result = new EphemeralEdgeSet();

        // 1. Pre-flight Fail-Fast Validation
        if (other != null) {
            for (Edge e : other) {
                this.validate(e);
            }
        }

        // 2. Safe Algebra
        for (Edge edge : internalSet) {
            if (other == null || !other.contains(edge)) {
                result.internalSet.add(edge); // Safely bypass validate since it's already in 'this'
            }
        }
        return result.isEmpty() ? EdgeSet.empty() : (result.size() == 1 ? new EphemeralImmutableSingletonEdgeSet(result.iterator().next()) : new EphemeralImmutableEdgeSet(result));
    }

    @Override
    public EdgeSet union(Collection<? extends Edge> other) {
        EphemeralEdgeSet result = new EphemeralEdgeSet();
        result.internalSet.addAll(this.internalSet);
        if (other != null) {
            for (Edge e : other) {
                // FAIL FAST: Force incoming edges through the strict firewall
                result.internalSet.add(this.validate(e));
            }
        }
        return result.isEmpty() ? EdgeSet.empty() : (result.size() == 1 ? new EphemeralImmutableSingletonEdgeSet(result.iterator().next()) : new EphemeralImmutableEdgeSet(result));
    }

    @Override
    public Set<Integer> ids() {
        Set<Integer> ids = new HashSet<>((int) (internalSet.size() / 0.75f) + 1);
        for (Edge edge : internalSet) {
            ids.add(edge.id());
        }
        return java.util.Collections.unmodifiableSet(ids);
    }

    @Override
    public int[] toIdArray() {
        int[] result = new int[internalSet.size()];
        int i = 0;
        for (Edge edge : internalSet) {
            result[i++] = edge.id();
        }
        return result;
    }

    @Override
    public boolean add(Edge edge) {
        return internalSet.add(validate(edge));
    }

    @Override
    public boolean contains(Object obj) {
        if (!(obj instanceof Edge edge) || !isValidEphemeralEdge(edge)) { return false; }
        return internalSet.contains(edge);
    }

    @Override
    public boolean remove(Object obj) {
        if (!(obj instanceof Edge edge) || !isValidEphemeralEdge(edge)) { return false; }
        return internalSet.remove(edge);
    }

    @Override
    public boolean isMaterialized() {
        return true;
    }

    @Override
    public int size() {
        return internalSet.size();
    }

    @Override
    public boolean isEmpty() {
        return internalSet.isEmpty();
    }

    @Override
    public void clear() {
        internalSet.clear();
    }

    @Override
    public Iterator<Edge> iterator() {
        return internalSet.iterator(); // No unchecked casting needed anymore
    }

    @Override
    public Object[] toArray() {
        return internalSet.toArray();
    }

    @Override
    public <T> T[] toArray(T[] a) {
        return internalSet.toArray(a);
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        Objects.requireNonNull(c);
        for (Object obj : c) {
            if (!contains(obj)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean addAll(Collection<? extends Edge> c) {
        Objects.requireNonNull(c, "Edge collection cannot be null");
        for (Edge e : c) {
            validate(e);
        }
        boolean modified = false;
        for (Edge e : c) {
            modified |= internalSet.add(e); // Cast removed
        }
        return modified;
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        Objects.requireNonNull(c);
        boolean modified = false;
        Iterator<Edge> it = internalSet.iterator();
        while (it.hasNext()) {
            if (!c.contains(it.next())) {
                it.remove();
                modified = true;
            }
        }
        return modified;
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        Objects.requireNonNull(c);
        boolean modified = false;
        for (Object obj : c) {
            modified |= this.remove(obj);
        }
        return modified;
    }

    @Override
    public String toString() {
        String joined = internalSet.stream()
                .map(Object::toString)
                .collect(Collectors.joining(", ", "[", "]"));
        return "EphemeralEdgeSet [edges=" + joined + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) { return true; }
        return internalSet.equals(o);
    }

    @Override
    public int hashCode() {
        return internalSet.hashCode();
    }
}

package dev.chpg.pg.multiverse.ephemeral;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseEdge;

public class ShadowEdgeSetTest {

    private Universe universe;
    private UniverseEdge uEdge1;
    private UniverseEdge uEdge2;
    private UniverseEdge uEdge3;
    private EphemeralGraph graph;
    private Edge localEdge1;
    private Edge localEdge2;

    @BeforeEach
    public void setUp() {
        universe = new Universe();
        EphemeralGraph seed = new EphemeralGraph(universe);
        Node n1 = seed.factory().createNode();
        Node n2 = seed.factory().createNode();
        Node n3 = seed.factory().createNode();
        seed.addNode(n1);
        seed.addNode(n2);
        seed.addNode(n3);

        Edge e1 = seed.factory().createEdge(n1, n2);
        e1.attributes().put("k", new AttributeValue.IntegerValue(1));
        Edge e2 = seed.factory().createEdge(n2, n3);
        e2.attributes().put("k", new AttributeValue.IntegerValue(2));
        Edge e3 = seed.factory().createEdge(n3, n1);
        e3.attributes().put("k", new AttributeValue.IntegerValue(3));
        seed.addEdge(e1);
        seed.addEdge(e2);
        seed.addEdge(e3);
        universe.promote(seed);

        for (Edge e : universe.asGraph().edges()) {
            int k = ((AttributeValue.IntegerValue) e.attributes().get("k")).value();
            if (k == 1) {
                uEdge1 = (UniverseEdge) e;
            } else if (k == 2) {
                uEdge2 = (UniverseEdge) e;
            } else if (k == 3) {
                uEdge3 = (UniverseEdge) e;
            }
        }
        assertNotNull(uEdge1);
        assertNotNull(uEdge2);
        assertNotNull(uEdge3);

        // Hybrid transaction: tombstone uEdge2, add localEdge1 and localEdge2
        graph = new EphemeralGraph(universe);
        graph.removeEdge(uEdge2);
        Node ln1 = graph.factory().createNode();
        Node ln2 = graph.factory().createNode();
        Node ln3 = graph.factory().createNode();
        graph.addNode(ln1);
        graph.addNode(ln2);
        graph.addNode(ln3);
        localEdge1 = graph.factory().createEdge(ln1, ln2);
        localEdge2 = graph.factory().createEdge(ln2, ln3);
        graph.addEdge(localEdge1);
        graph.addEdge(localEdge2);
    }

    @Test
    public void testUnsupportedOperations() {
        ShadowEdgeSet shadowSet = (ShadowEdgeSet) graph.edges();

        assertThrows(UnsupportedOperationException.class, () -> shadowSet.add(localEdge1));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.remove(localEdge1));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.addAll(Collections.singletonList(localEdge1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.removeAll(Collections.singletonList(localEdge1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.retainAll(Collections.singletonList(localEdge1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.removeIf(x -> true));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.clear());

        Iterator<Edge> it = shadowSet.iterator();
        assertTrue(it.hasNext());
        it.next();
        assertThrows(UnsupportedOperationException.class, it::remove);
    }

    @Test
    public void testTombstoneMaskingAndMembership() {
        ShadowEdgeSet shadowSet = (ShadowEdgeSet) graph.edges();

        // Live edges: uEdge1, uEdge3 (from universe), localEdge1, localEdge2 (ephemeral); uEdge2 is tombstoned
        assertEquals(4, shadowSet.size());
        assertFalse(shadowSet.isEmpty());
        assertTrue(shadowSet.isMaterialized());
        assertTrue(shadowSet.isSizeKnown());

        assertTrue(shadowSet.contains(uEdge1));
        assertTrue(shadowSet.contains(new ShadowEdge(graph, uEdge1)));
        assertTrue(shadowSet.contains(uEdge3));
        assertTrue(shadowSet.contains(localEdge1));
        assertTrue(shadowSet.contains(localEdge2));

        assertFalse(shadowSet.contains(uEdge2));
        assertFalse(shadowSet.contains(new ShadowEdge(graph, uEdge2)));
        assertFalse(shadowSet.contains("not-an-edge"));
        assertFalse(shadowSet.contains(null));

        assertTrue(shadowSet.containsAll(Arrays.asList(uEdge1, uEdge3, localEdge1)));
        assertFalse(shadowSet.containsAll(Arrays.asList(uEdge1, uEdge2)));
    }

    @Test
    public void testIteratorIdsArraysAndToImmutable() {
        ShadowEdgeSet shadowSet = (ShadowEdgeSet) graph.edges();

        Set<Integer> expectedIds = new HashSet<>(Arrays.asList(
                uEdge1.id(), uEdge3.id(), localEdge1.id(), localEdge2.id()));
        assertEquals(expectedIds, shadowSet.ids());

        int[] idArray = shadowSet.toIdArray();
        assertEquals(4, idArray.length);
        Set<Integer> fromArray = new HashSet<>();
        for (int id : idArray) {
            fromArray.add(id);
        }
        assertEquals(expectedIds, fromArray);

        Set<Integer> iteratedIds = new HashSet<>();
        Iterator<Edge> it = shadowSet.iterator();
        while (it.hasNext()) {
            iteratedIds.add(it.next().id());
        }
        assertEquals(expectedIds, iteratedIds);
        assertThrows(NoSuchElementException.class, it::next);

        assertTrue(shadowSet.one().isPresent());
        assertEquals(4, shadowSet.toArray().length);
        assertEquals(4, shadowSet.toArray(new Edge[0]).length);

        EdgeSet immutable = shadowSet.toImmutable();
        assertEquals(4, immutable.size());
        assertThrows(UnsupportedOperationException.class, () -> immutable.add(localEdge1));

        // Singleton toImmutable path
        ShadowEdgeSet singletonShadow = new ShadowEdgeSet(
                graph,
                universe.asGraph().differenceEdges(uEdge1).differenceEdges(uEdge3).edges(),
                Collections.singleton(localEdge1));
        assertEquals(1, singletonShadow.size());
        assertEquals(1, singletonShadow.toImmutable().size());
        assertTrue(singletonShadow.toImmutable().contains(localEdge1));

        // Empty toImmutable path (all baseline edges tombstoned and no local adds)
        EphemeralGraph emptyGraph = new EphemeralGraph(universe);
        emptyGraph.removeEdge(uEdge1);
        emptyGraph.removeEdge(uEdge2);
        emptyGraph.removeEdge(uEdge3);
        ShadowEdgeSet emptyShadow = (ShadowEdgeSet) emptyGraph.edges();
        assertTrue(emptyShadow.isEmpty());
        assertEquals(0, emptyShadow.size());
        assertTrue(emptyShadow.one().isEmpty());
        assertTrue(emptyShadow.toImmutable().isEmpty());
    }

    @Test
    public void testCompositeAlgebra() {
        EdgeSet e1AndE2 = universe.asGraph().differenceEdges(uEdge3).edges();
        EdgeSet e2AndE3 = universe.asGraph().differenceEdges(uEdge1).edges();

        ShadowEdgeSet setA = new ShadowEdgeSet(graph, e1AndE2, new HashSet<>(Collections.singleton(localEdge1)));
        ShadowEdgeSet setB = new ShadowEdgeSet(graph, e2AndE3, new HashSet<>(Arrays.asList(localEdge1, localEdge2)));

        // Union: {uEdge1, uEdge3, localEdge1, localEdge2} (uEdge2 masked by tombstone)
        EdgeSet union = setA.union(setB);
        assertEquals(4, union.size());
        assertTrue(union.containsAll(Arrays.asList(uEdge1, uEdge3, localEdge1, localEdge2)));
        assertFalse(union.contains(uEdge2));

        // Intersect: only localEdge1 survives (uEdge2 is tombstoned)
        EdgeSet intersect = setA.intersect(setB);
        assertEquals(1, intersect.size());
        assertTrue(intersect.contains(localEdge1));
        assertFalse(intersect.contains(uEdge2));

        // Difference: setA \ setB = {uEdge1}
        EdgeSet diff = setA.difference(setB);
        assertEquals(1, diff.size());
        assertTrue(diff.contains(uEdge1));
        assertFalse(diff.contains(localEdge1));

        // Algebra with UniverseEdgeSet
        EdgeSet diffUniverse = setA.difference(universe.asGraph().edges());
        assertEquals(1, diffUniverse.size());
        assertTrue(diffUniverse.contains(localEdge1));

        // Algebra with pure-local EphemeralEdgeSet
        EphemeralEdgeSet localOnly = new EphemeralEdgeSet(localEdge1, localEdge2);
        EdgeSet intersectLocal = setA.intersect(localOnly);
        assertEquals(1, intersectLocal.size());
        assertTrue(intersectLocal.contains(localEdge1));

        // Algebra with empty collection
        EdgeSet unionEmpty = setA.union(Collections.emptySet());
        assertEquals(setA.size(), unionEmpty.size());
        assertTrue(setA.intersect(Collections.emptySet()).isEmpty());
    }

    @Test
    public void testStrictAlgebraFirewall() {
        ShadowEdgeSet shadowSet = (ShadowEdgeSet) graph.edges();

        // Null collection
        assertThrows(NullPointerException.class, () -> shadowSet.union(null));
        assertThrows(NullPointerException.class, () -> shadowSet.difference(null));
        assertThrows(NullPointerException.class, () -> shadowSet.intersect(null));

        // Cross-universe contamination (ShadowEdgeSet and UniverseEdgeSet)
        Universe otherUniverse = new Universe();
        EphemeralGraph otherGraph = new EphemeralGraph(otherUniverse);
        Node oa = otherGraph.factory().createNode();
        Node ob = otherGraph.factory().createNode();
        Edge oe = otherGraph.factory().createEdge(oa, ob);
        otherGraph.addEdge(oe);
        otherUniverse.promote(otherGraph);

        EphemeralGraph otherTx = new EphemeralGraph(otherUniverse);
        assertThrows(IllegalArgumentException.class, () -> shadowSet.union(otherTx.edges()));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.difference(otherUniverse.asGraph().edges()));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.intersect(otherUniverse.asGraph().edges()));

        // Non-whitelisted non-empty standard collection
        Set<Edge> foreignCollection = Collections.singleton(localEdge1);
        assertThrows(IllegalArgumentException.class, () -> shadowSet.union(foreignCollection));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.difference(foreignCollection));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.intersect(foreignCollection));
    }
}

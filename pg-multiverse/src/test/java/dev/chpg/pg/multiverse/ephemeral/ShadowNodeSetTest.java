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
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseNode;

public class ShadowNodeSetTest {

    private Universe universe;
    private UniverseNode u1;
    private UniverseNode u2;
    private UniverseNode u3;
    private EphemeralGraph graph;
    private Node local1;
    private Node local2;

    @BeforeEach
    public void setUp() {
        universe = new Universe();
        EphemeralGraph seed = new EphemeralGraph(universe);
        Node n1 = seed.factory().createNode();
        n1.attributes().put("k", new AttributeValue.IntegerValue(1));
        Node n2 = seed.factory().createNode();
        n2.attributes().put("k", new AttributeValue.IntegerValue(2));
        Node n3 = seed.factory().createNode();
        n3.attributes().put("k", new AttributeValue.IntegerValue(3));
        seed.addNode(n1);
        seed.addNode(n2);
        seed.addNode(n3);
        universe.promote(seed);

        for (Node n : universe.asGraph().nodes()) {
            int k = ((AttributeValue.IntegerValue) n.attributes().get("k")).value();
            if (k == 1) {
                u1 = (UniverseNode) n;
            } else if (k == 2) {
                u2 = (UniverseNode) n;
            } else if (k == 3) {
                u3 = (UniverseNode) n;
            }
        }
        assertNotNull(u1);
        assertNotNull(u2);
        assertNotNull(u3);

        // Hybrid transaction: tombstone u2, add local1 and local2
        graph = new EphemeralGraph(universe);
        graph.removeNode(u2);
        local1 = graph.factory().createNode();
        local2 = graph.factory().createNode();
        graph.addNode(local1);
        graph.addNode(local2);
    }

    @Test
    public void testUnsupportedOperations() {
        ShadowNodeSet shadowSet = (ShadowNodeSet) graph.nodes();

        assertThrows(UnsupportedOperationException.class, () -> shadowSet.add(local1));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.remove(local1));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.addAll(Collections.singletonList(local1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.removeAll(Collections.singletonList(local1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.retainAll(Collections.singletonList(local1)));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.removeIf(x -> true));
        assertThrows(UnsupportedOperationException.class, () -> shadowSet.clear());

        Iterator<Node> it = shadowSet.iterator();
        assertTrue(it.hasNext());
        it.next();
        assertThrows(UnsupportedOperationException.class, it::remove);
    }

    @Test
    public void testTombstoneMaskingAndMembership() {
        ShadowNodeSet shadowSet = (ShadowNodeSet) graph.nodes();

        // Live nodes: u1, u3 (from universe), local1, local2 (ephemeral); u2 is tombstoned
        assertEquals(4, shadowSet.size());
        assertFalse(shadowSet.isEmpty());
        assertTrue(shadowSet.isMaterialized());
        assertTrue(shadowSet.isSizeKnown());

        assertTrue(shadowSet.contains(u1));
        assertTrue(shadowSet.contains(new ShadowNode(graph, u1)));
        assertTrue(shadowSet.contains(u3));
        assertTrue(shadowSet.contains(local1));
        assertTrue(shadowSet.contains(local2));

        assertFalse(shadowSet.contains(u2));
        assertFalse(shadowSet.contains(new ShadowNode(graph, u2)));
        assertFalse(shadowSet.contains(graph.factory().createNode()));
        assertFalse(shadowSet.contains("not-a-node"));
        assertFalse(shadowSet.contains(null));

        assertTrue(shadowSet.containsAll(Arrays.asList(u1, u3, local1)));
        assertFalse(shadowSet.containsAll(Arrays.asList(u1, u2)));
    }

    @Test
    public void testIteratorIdsArraysAndToImmutable() {
        ShadowNodeSet shadowSet = (ShadowNodeSet) graph.nodes();

        Set<Integer> expectedIds = new HashSet<>(Arrays.asList(u1.id(), u3.id(), local1.id(), local2.id()));
        assertEquals(expectedIds, shadowSet.ids());

        int[] idArray = shadowSet.toIdArray();
        assertEquals(4, idArray.length);
        Set<Integer> fromArray = new HashSet<>();
        for (int id : idArray) {
            fromArray.add(id);
        }
        assertEquals(expectedIds, fromArray);

        Set<Integer> iteratedIds = new HashSet<>();
        Iterator<Node> it = shadowSet.iterator();
        while (it.hasNext()) {
            iteratedIds.add(it.next().id());
        }
        assertEquals(expectedIds, iteratedIds);
        assertThrows(NoSuchElementException.class, it::next);

        assertTrue(shadowSet.one().isPresent());
        assertEquals(4, shadowSet.toArray().length);
        assertEquals(4, shadowSet.toArray(new Node[0]).length);

        NodeSet immutable = shadowSet.toImmutable();
        assertEquals(4, immutable.size());
        assertThrows(UnsupportedOperationException.class, () -> immutable.add(local1));

        // Singleton toImmutable path
        ShadowNodeSet singletonShadow = new ShadowNodeSet(
                graph,
                universe.asGraph().difference(u1).difference(u3).nodes(),
                Collections.singleton(local1));
        assertEquals(1, singletonShadow.size());
        assertEquals(1, singletonShadow.toImmutable().size());
        assertTrue(singletonShadow.toImmutable().contains(local1));

        // Empty toImmutable path (all baseline nodes tombstoned and no local adds)
        EphemeralGraph emptyGraph = new EphemeralGraph(universe);
        emptyGraph.removeNode(u1);
        emptyGraph.removeNode(u2);
        emptyGraph.removeNode(u3);
        ShadowNodeSet emptyShadow = (ShadowNodeSet) emptyGraph.nodes();
        assertTrue(emptyShadow.isEmpty());
        assertEquals(0, emptyShadow.size());
        assertTrue(emptyShadow.one().isEmpty());
        assertTrue(emptyShadow.toImmutable().isEmpty());
    }

    @Test
    public void testCompositeAlgebra() {
        NodeSet u1AndU2 = universe.asGraph().difference(u3).nodes();
        NodeSet u2AndU3 = universe.asGraph().difference(u1).nodes();

        ShadowNodeSet setA = new ShadowNodeSet(graph, u1AndU2, new HashSet<>(Collections.singleton(local1)));
        ShadowNodeSet setB = new ShadowNodeSet(graph, u2AndU3, new HashSet<>(Arrays.asList(local1, local2)));

        // Union: {u1, u3, local1, local2} (u2 masked by tombstone)
        NodeSet union = setA.union(setB);
        assertEquals(4, union.size());
        assertTrue(union.containsAll(Arrays.asList(u1, u3, local1, local2)));
        assertFalse(union.contains(u2));

        // Intersect: only local1 survives (u2 is tombstoned)
        NodeSet intersect = setA.intersect(setB);
        assertEquals(1, intersect.size());
        assertTrue(intersect.contains(local1));
        assertFalse(intersect.contains(u2));

        // Difference: setA \ setB = {u1}
        NodeSet diff = setA.difference(setB);
        assertEquals(1, diff.size());
        assertTrue(diff.contains(u1));
        assertFalse(diff.contains(local1));

        // Algebra with UniverseNodeSet
        NodeSet diffUniverse = setA.difference(universe.asGraph().nodes());
        assertEquals(1, diffUniverse.size());
        assertTrue(diffUniverse.contains(local1));

        // Algebra with pure-local EphemeralNodeSet
        EphemeralNodeSet localOnly = new EphemeralNodeSet(local1, local2);
        NodeSet intersectLocal = setA.intersect(localOnly);
        assertEquals(1, intersectLocal.size());
        assertTrue(intersectLocal.contains(local1));

        // Algebra with empty collection
        NodeSet unionEmpty = setA.union(Collections.emptySet());
        assertEquals(setA.size(), unionEmpty.size());
        assertTrue(setA.intersect(Collections.emptySet()).isEmpty());
    }

    @Test
    public void testStrictAlgebraFirewall() {
        ShadowNodeSet shadowSet = (ShadowNodeSet) graph.nodes();

        // Null collection
        assertThrows(NullPointerException.class, () -> shadowSet.union(null));
        assertThrows(NullPointerException.class, () -> shadowSet.difference(null));
        assertThrows(NullPointerException.class, () -> shadowSet.intersect(null));

        // Cross-universe contamination (ShadowNodeSet and UniverseNodeSet)
        Universe otherUniverse = new Universe();
        EphemeralGraph otherGraph = new EphemeralGraph(otherUniverse);
        Node otherNode = otherGraph.factory().createNode();
        otherGraph.addNode(otherNode);
        otherUniverse.promote(otherGraph);

        EphemeralGraph otherTx = new EphemeralGraph(otherUniverse);
        assertThrows(IllegalArgumentException.class, () -> shadowSet.union(otherTx.nodes()));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.difference(otherUniverse.asGraph().nodes()));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.intersect(otherUniverse.asGraph().nodes()));

        // Non-whitelisted non-empty standard collection
        Set<Node> foreignCollection = Collections.singleton(local1);
        assertThrows(IllegalArgumentException.class, () -> shadowSet.union(foreignCollection));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.difference(foreignCollection));
        assertThrows(IllegalArgumentException.class, () -> shadowSet.intersect(foreignCollection));
    }
}

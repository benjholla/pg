package dev.chpg.pg.multiverse.universe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.multiverse.ephemeral.EphemeralFactory;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.ephemeral.EphemeralNodeSet;

/**
 * Validates properties related to differenceEdges operations on UniverseGraph.
 */
public class DifferenceEdgesPropertiesInvariantTest {
    private Universe universe;
    private Graph gA;
    private Graph gB;
    private Edge uAB;
    private Edge uBC;

    @BeforeEach
    public void setUp() {
        universe = new Universe();
        EphemeralFactory factory = new EphemeralGraph(universe).factory();

        Node a = factory.createNode();
        a.attributes().put("id", new AttributeValue.IntegerValue(1));
        Node b = factory.createNode();
        b.attributes().put("id", new AttributeValue.IntegerValue(2));
        Node c = factory.createNode();
        c.attributes().put("id", new AttributeValue.IntegerValue(3));

        Edge ab = factory.createEdge(a, b);
        ab.attributes().put("id", new AttributeValue.IntegerValue(12));
        Edge bc = factory.createEdge(b, c);
        bc.attributes().put("id", new AttributeValue.IntegerValue(23));

        Graph ephA = factory.createGraph(new EphemeralNodeSet(a, b, c));
        ephA.addEdge(ab);
        ephA.addEdge(bc);

        gA = universe.promote((EphemeralGraph) ephA);
        Graph empty = gA.difference(gA);

        Node uA = findNodeById(gA, 1);
        Node uB = findNodeById(gA, 2);
        uAB = findEdgeById(gA, 12);
        uBC = findEdgeById(gA, 23);

        gB = empty.union(uA).union(uB).union(uAB);
    }

    private Node findNodeById(Graph graph, int markerId) {
        AttributeValue target = new AttributeValue.IntegerValue(markerId);
        for (Node n : graph.nodes()) {
            if (target.equals(n.attributes().get("id"))) {
                return n;
            }
        }
        return null;
    }

    private Edge findEdgeById(Graph graph, int markerId) {
        AttributeValue target = new AttributeValue.IntegerValue(markerId);
        for (Edge e : graph.edges()) {
            if (target.equals(e.attributes().get("id"))) {
                return e;
            }
        }
        return null;
    }

    private void assertGraphsEqual(Graph expected, Graph actual) {
        assertEquals(expected.nodes().size(), actual.nodes().size(), "Node count mismatch");
        assertEquals(expected.edges().size(), actual.edges().size(), "Edge count mismatch");
        assertTrue(expected.nodes().containsAll(actual.nodes()), "Nodes mismatch");
        assertTrue(actual.nodes().containsAll(expected.nodes()), "Nodes mismatch");
        assertTrue(expected.edges().containsAll(actual.edges()), "Edges mismatch");
        assertTrue(actual.edges().containsAll(expected.edges()), "Edges mismatch");
    }

    @Test
    public void testDifferenceEdgesFromEmpty() {
        // ∅ \_e A = ∅
        Graph empty = gA.difference(gA);
        Graph diff = empty.differenceEdges(gA);
        assertTrue(diff.nodes().isEmpty(), "Empty graph minus edges should have no nodes");
        assertTrue(diff.edges().isEmpty(), "Empty graph minus edges should have no edges");
    }

    @Test
    public void testDifferenceEdgesOfEmpty() {
        // A \_e ∅ = A
        Graph empty = gA.difference(gA);
        Graph diff = gA.differenceEdges(empty);
        assertGraphsEqual(gA, diff);
    }

    @Test
    public void testDifferenceEdgesSelf() {
        // A \_e A = Nodes(A) (All edges removed, all nodes remain)
        Graph diff = gA.differenceEdges(gA);
        assertEquals(gA.nodes().size(), diff.nodes().size(), "differenceEdges should not remove nodes");
        assertTrue(diff.nodes().containsAll(gA.nodes()), "differenceEdges should retain all nodes");
        assertEquals(0, diff.edges().size(), "differenceEdges self should remove all edges");
    }

    @Test
    public void testDifferenceEdgesDisjoint() {
        // A \_e B = A (if A and B have no edges in common)
        EphemeralFactory factory = new EphemeralGraph(universe).factory();
        Node d = factory.createNode();
        d.attributes().put("id", new AttributeValue.IntegerValue(4));
        Node e = factory.createNode();
        e.attributes().put("id", new AttributeValue.IntegerValue(5));
        Edge de = factory.createEdge(d, e);
        de.attributes().put("id", new AttributeValue.IntegerValue(45));

        Graph gDisjointEph = factory.createGraph(new EphemeralNodeSet(d, e));
        gDisjointEph.addEdge(de);

        Graph promoted = universe.promote((EphemeralGraph) gDisjointEph);
        Node uD = findNodeById(promoted, 4);
        Node uE = findNodeById(promoted, 5);
        Edge uDE = findEdgeById(promoted, 45);
        assertNotNull(uD);
        assertNotNull(uE);
        assertNotNull(uDE);

        Graph gDisjoint = gA.difference(gA).union(uD).union(uE).union(uDE);
        assertTrue(gA.intersection(gDisjoint).nodes().isEmpty(), "Graphs should be disjoint");
        assertTrue(gA.intersection(gDisjoint).edges().isEmpty(), "Graphs should have no shared edges");

        Graph diff = gA.differenceEdges(gDisjoint);
        assertGraphsEqual(gA, diff);
    }

    @Test
    public void testDifferenceEdgesSubset() {
        // A \_e B should strictly remove the edges present in B
        Graph diff = gA.differenceEdges(gB);
        assertEquals(gA.nodes().size(), diff.nodes().size(), "differenceEdges should not remove nodes");
        assertTrue(diff.nodes().containsAll(gA.nodes()), "differenceEdges should retain all nodes");
        assertEquals(1, diff.edges().size(), "One edge should remain");
        assertFalse(diff.edges().contains(uAB), "Edge ab from B should be removed");
        assertTrue(diff.edges().contains(uBC), "The remaining edge should be bc");
    }
}

package dev.chpg.pg.multiverse.universe;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * Validates invariant identity properties related to set differences on UniverseGraph.
 */
public class DifferenceIdentityInvariantTest {
    private Universe universe;
    private Graph gA;
    private Graph gB;
    private Graph gC;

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
        Node d = factory.createNode();
        d.attributes().put("id", new AttributeValue.IntegerValue(4));

        Edge ab = factory.createEdge(a, b);
        ab.attributes().put("id", new AttributeValue.IntegerValue(12));
        Edge bc = factory.createEdge(b, c);
        bc.attributes().put("id", new AttributeValue.IntegerValue(23));
        Edge cd = factory.createEdge(c, d);
        cd.attributes().put("id", new AttributeValue.IntegerValue(34));

        // Promote a single combined graph so gA, gB, and gC share real Universe IDs
        // instead of creating disjoint or strictly nested graphs via repeated promotions.
        Graph ephAll = factory.createGraph(new EphemeralNodeSet(a, b, c, d));
        ephAll.addEdge(ab);
        ephAll.addEdge(bc);
        ephAll.addEdge(cd);

        Graph all = universe.promote((EphemeralGraph) ephAll);
        Graph empty = all.difference(all);

        Node uA = findNodeById(all, 1);
        Node uB = findNodeById(all, 2);
        Node uC = findNodeById(all, 3);
        Node uD = findNodeById(all, 4);
        Edge uAB = findEdgeById(all, 12);
        Edge uBC = findEdgeById(all, 23);
        Edge uCD = findEdgeById(all, 34);

        assertNotNull(uA);
        assertNotNull(uB);
        assertNotNull(uC);
        assertNotNull(uD);
        assertNotNull(uAB);
        assertNotNull(uBC);
        assertNotNull(uCD);

        // gA = {a, b, c} with {ab, bc}
        gA = empty.union(uA).union(uB).union(uC).union(uAB).union(uBC);
        // gB = {b, c, d} with {bc, cd}
        gB = empty.union(uB).union(uC).union(uD).union(uBC).union(uCD);
        // gC = {a, d} with {}
        gC = empty.union(uA).union(uD);

        // Guard against vacuous identity tests: verify partial overlap and non-empty differences
        assertEquals(3, gA.nodes().size());
        assertEquals(2, gA.edges().size());
        assertEquals(3, gB.nodes().size());
        assertEquals(2, gB.edges().size());
        assertEquals(2, gC.nodes().size());
        assertEquals(0, gC.edges().size());
        assertEquals(2, gA.intersection(gB).nodes().size(), "gA and gB must partially overlap");
        assertEquals(1, gA.intersection(gB).edges().size(), "gA and gB must share edge bc");
        assertEquals(1, gA.difference(gB).nodes().size(), "gA \\ gB must be non-empty");
        assertEquals(1, gA.differenceEdges(gB).edges().size(), "gA \\_e gB must retain edge ab");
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
    public void testDifferenceIntersectionIdentity() {
        // A \ B == A \ (A ∩ B)
        Graph aMinusB = gA.difference(gB);
        Graph aIntB = gA.intersection(gB);
        Graph aMinusAIntB = gA.difference(aIntB);

        assertEquals(1, aMinusB.nodes().size());
        assertGraphsEqual(aMinusB, aMinusAIntB);
    }

    @Test
    public void testDifferenceEdgesIntersectionIdentity() {
        // A \_e B == A \_e (A ∩ B)
        Graph aMinusEdgesB = gA.differenceEdges(gB);
        Graph aIntB = gA.intersection(gB);
        Graph aMinusEdgesAIntB = gA.differenceEdges(aIntB);

        assertEquals(3, aMinusEdgesB.nodes().size());
        assertEquals(1, aMinusEdgesB.edges().size());
        assertGraphsEqual(aMinusEdgesB, aMinusEdgesAIntB);
    }

    @Test
    public void testDifferenceUnionIdentity() {
        // (A \ B) \ C == A \ (B U C)
        Graph aMinusB = gA.difference(gB);
        Graph aMinusBMinusC = aMinusB.difference(gC);

        Graph bUnionC = gB.union(gC);
        Graph aMinusBUnionC = gA.difference(bUnionC);

        assertGraphsEqual(aMinusBMinusC, aMinusBUnionC);
    }

    @Test
    public void testDifferenceEdgesUnionIdentity() {
        // (A \_e B) \_e C == A \_e (B U C)
        Graph aMinusEdgesB = gA.differenceEdges(gB);
        Graph aMinusEdgesBMinusEdgesC = aMinusEdgesB.differenceEdges(gC);

        Graph bUnionC = gB.union(gC);
        Graph aMinusEdgesBUnionC = gA.differenceEdges(bUnionC);

        assertEquals(1, aMinusEdgesBMinusEdgesC.edges().size());
        assertGraphsEqual(aMinusEdgesBMinusEdgesC, aMinusEdgesBUnionC);
    }

    @Test
    public void testDifferenceNodeIdentity() {
        // A \ n == A \ {n}
        Node a = gA.nodes().one().get();
        Graph aMinusNode = gA.difference(a);
        Graph aMinusGraphNode = gA.difference(gA.difference(gA).union(a));

        assertGraphsEqual(aMinusNode, aMinusGraphNode);
    }

    @Test
    public void testDifferenceEdgeIdentity() {
        // API Contract: Graph.difference(Edge) inherently removes the terminal nodes of the edge.
        // Therefore, subtracting a single edge should result in the same graph as subtracting
        // a graph containing that edge (which also contains its terminal nodes due to auto-vivification).
        // A \ e == A \ {e}
        Edge e = gA.edges().one().get();
        Graph aMinusEdge = gA.difference(e);

        Graph gE = gA.difference(gA).union(e);
        Graph aMinusGraphEdge = gA.difference(gE);

        assertGraphsEqual(aMinusEdge, aMinusGraphEdge);
    }

    @Test
    public void testDifferenceEdgesEdgeIdentity() {
        // A \_e e == A \_e {e}
        Edge e = gA.edges().one().get();
        Graph aMinusEdgesEdge = gA.differenceEdges(e);

        Graph gE = gA.difference(gA).union(e);
        Graph aMinusEdgesGraphEdge = gA.differenceEdges(gE);

        assertGraphsEqual(aMinusEdgesEdge, aMinusEdgesGraphEdge);
    }
}

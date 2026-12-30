package dev.chpg.pg.global;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Direction;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;
import dev.chpg.pg.api.GenericImmutableEdgeSet;
import dev.chpg.pg.api.GenericImmutableNodeSet;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;
import dev.chpg.pg.api.TagSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.Spliterator;
import org.junit.jupiter.api.Test;

class GlobalAuditRegressionTest {

    private static final class ForeignNode implements Node {
        private final int id;

        ForeignNode(int id) {
            this.id = id;
        }

        @Override
        public int id() {
            return id;
        }

        @Override
        public TagSet tags() {
            return null;
        }

        @Override
        public AttributeMap attributes() {
            return null;
        }
    }

    private static final class ForeignEdge implements Edge {
        private final int id;
        private final Node from;
        private final Node to;

        ForeignEdge(int id, Node from, Node to) {
            this.id = id;
            this.from = from;
            this.to = to;
        }

        @Override
        public int id() {
            return id;
        }

        @Override
        public Node from() {
            return from;
        }

        @Override
        public Node to() {
            return to;
        }

        @Override
        public TagSet tags() {
            return null;
        }

        @Override
        public AttributeMap attributes() {
            return null;
        }
    }

    @Test
    void clearEdgesPreservesNodesAndAllowsRelinking() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        g.addNode(a);
        g.addNode(b);

        Edge e1 = g.factory().createEdge(a, b);
        g.linkEdge(e1);
        assertEquals(1, g.edges().size());
        assertEquals(1, g.degree(a, Direction.OUT));

        g.clearEdges();
        assertEquals(2, g.nodes().size());
        assertTrue(g.edges().isEmpty());
        assertEquals(0, g.degree(a, Direction.OUT));
        assertEquals(0, g.degree(b, Direction.IN));

        // Previously threw NPE because clearEdges() cleared outer adjacency maps
        Edge e2 = g.factory().createEdge(a, b);
        assertTrue(g.linkEdge(e2));
        assertEquals(1, g.edges().size());
        assertEquals(1, g.degree(a, Direction.OUT));
        assertEquals(1, g.degree(b, Direction.IN));
    }

    @Test
    void globalEdgeAndSingletonRejectForeignTypesWithIllegalArgumentException() {
        GlobalGraph g = new GlobalGraph();
        Node valid = g.factory().createNode();
        Node foreign = new ForeignNode(valid.id());
        Edge foreignEdge = new ForeignEdge(999, foreign, foreign);

        assertThrows(IllegalArgumentException.class, () -> g.factory().createEdge(foreign, valid));
        assertThrows(IllegalArgumentException.class, () -> g.factory().createEdge(valid, foreign));
        assertThrows(IllegalArgumentException.class, () -> g.singleton(foreign));
        assertThrows(IllegalArgumentException.class, () -> g.singleton(foreignEdge));
    }

    @Test
    void nullDirectionInEdgesAndDegreeThrowsNpe() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        g.addNode(a);

        assertThrows(NullPointerException.class, () -> g.edges(a, (Direction) null));
        assertThrows(NullPointerException.class, () -> g.degree(a, null));
    }

    @Test
    void setRemoveAllSelfAndUnmodifiableIds() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        Edge e = g.factory().createEdge(a, b);

        GlobalNodeSet ns = new GlobalNodeSet();
        ns.add(a);
        ns.add(b);
        Set<Integer> nodeIds = ns.ids();
        assertThrows(UnsupportedOperationException.class, () -> nodeIds.add(12345));
        assertTrue(ns.removeAll(ns));
        assertTrue(ns.isEmpty());

        GlobalEdgeSet es = new GlobalEdgeSet();
        es.add(e);
        Set<Integer> edgeIds = es.ids();
        assertThrows(UnsupportedOperationException.class, () -> edgeIds.add(12345));
        assertTrue(es.removeAll(es));
        assertTrue(es.isEmpty());
    }

    @Test
    void globalAttributeMapRejectsNullViaEntrySetAndReplace() {
        GlobalAttributeMap map = new GlobalAttributeMap();
        map.put("k", AttributeValue.value("v"));

        Map.Entry<String, AttributeValue> entry = map.entrySet().iterator().next();
        assertThrows(NullPointerException.class, () -> entry.setValue(null));
        assertEquals(AttributeValue.value("v"), map.get("k"));

        assertThrows(NullPointerException.class, () -> map.replace("k", null));
        assertThrows(NullPointerException.class, () -> map.replace("k", AttributeValue.value("v"), null));
    }

    @Test
    void globalTagSetAddAllIsAtomic() {
        GlobalTagSet tags = new GlobalTagSet();
        tags.add("existing");

        assertThrows(NullPointerException.class, () -> tags.addAll(Arrays.asList("ok", null, "after")));
        assertEquals(Set.of("existing"), tags);
    }

    @Test
    void singletonSetsRejectForeignUnionAndAllMutators() {
        GlobalGraph g = new GlobalGraph();
        GlobalNode a = (GlobalNode) g.factory().createNode();
        GlobalNode b = (GlobalNode) g.factory().createNode();
        GlobalEdge e = (GlobalEdge) g.factory().createEdge(a, b);

        GlobalImmutableSingletonNodeSet singleNode = new GlobalImmutableSingletonNodeSet(a);
        NodeSet foreignNodes = new GenericImmutableNodeSet(Collections.singleton(new ForeignNode(77)));
        assertThrows(IllegalArgumentException.class, () -> singleNode.union(foreignNodes));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.add(b));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.remove(a));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.addAll(Set.of(b)));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.retainAll(Set.of(b)));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.removeAll(Set.of(a)));
        assertThrows(UnsupportedOperationException.class, () -> singleNode.removeIf(n -> true));
        assertThrows(UnsupportedOperationException.class, singleNode::clear);

        GlobalImmutableSingletonEdgeSet singleEdge = new GlobalImmutableSingletonEdgeSet(e);
        EdgeSet foreignEdges = new GenericImmutableEdgeSet(Collections.singleton(new ForeignEdge(88, a, b)));
        assertThrows(IllegalArgumentException.class, () -> singleEdge.union(foreignEdges));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.add(e));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.remove(e));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.addAll(Set.of(e)));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.retainAll(Set.of(e)));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.removeAll(Set.of(e)));
        assertThrows(UnsupportedOperationException.class, () -> singleEdge.removeIf(edge -> true));
        assertThrows(UnsupportedOperationException.class, singleEdge::clear);
    }

    @Test
    void liveSetSpliteratorsReportDistinctAndNonnull() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        g.addEdge(g.factory().createEdge(a, b));

        int nodeChars = g.nodes().spliterator().characteristics();
        assertTrue((nodeChars & Spliterator.DISTINCT) != 0);
        assertTrue((nodeChars & Spliterator.NONNULL) != 0);

        int edgeChars = g.edges().spliterator().characteristics();
        assertTrue((edgeChars & Spliterator.DISTINCT) != 0);
        assertTrue((edgeChars & Spliterator.NONNULL) != 0);
    }

    @Test
    void forwardAndReverseGraphDoNotLeakForeignEdges() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        Node c = g.factory().createNode();
        Edge ab = g.factory().createEdge(a, b);
        Edge bc = g.factory().createEdge(b, c);
        g.addEdge(ab);
        g.addEdge(bc);

        // Origin graph contains an edge (a -> c) that is NOT in g
        GlobalGraph origin = new GlobalGraph();
        Edge foreignAc = origin.factory().createEdge(a, c);
        origin.addEdge(foreignAc);

        Graph fwd = g.forward(origin);
        assertFalse(fwd.edges().contains(foreignAc), "forward(Graph) must not include edges absent from target graph");
        assertTrue(fwd.edges().contains(ab));
        assertTrue(fwd.edges().contains(bc));

        Graph rev = g.reverse(origin);
        assertFalse(rev.edges().contains(foreignAc), "reverse(Graph) must not include edges absent from target graph");
        assertTrue(rev.edges().contains(ab));
        assertTrue(rev.edges().contains(bc));
    }

    @Test
    void bulkMutationsAreAtomicOnInvalidElements() {
        GlobalGraph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        g.addNode(a);

        NodeSet badNodes = new GenericImmutableNodeSet(Set.of(b, new ForeignNode(123)));
        assertThrows(IllegalArgumentException.class, () -> g.addAllNodes(badNodes));
        assertFalse(g.nodes().contains(b), "addAllNodes must not partially mutate on failure");

        Edge ab = g.factory().createEdge(a, b);
        EdgeSet badEdges = new GenericImmutableEdgeSet(Set.of(ab, new ForeignEdge(456, a, b)));
        assertThrows(IllegalArgumentException.class, () -> g.addAllEdges(badEdges));
        assertFalse(g.edges().contains(ab), "addAllEdges must not partially mutate on failure");
        assertFalse(g.nodes().contains(b));

        // linkAllEdges with missing endpoint b
        Node c = g.factory().createNode();
        g.addNode(c);
        Edge ac = g.factory().createEdge(a, c);
        EdgeSet missingEndpoint = new GenericImmutableEdgeSet(Set.of(ac, ab));
        assertThrows(IllegalArgumentException.class, () -> g.linkAllEdges(missingEndpoint));
        assertFalse(g.edges().contains(ac), "linkAllEdges must not partially mutate when a later edge lacks endpoints");
    }

    @Test
    void globalAttributeMapEntrySetFullContract() {
        GlobalAttributeMap map = new GlobalAttributeMap();
        map.put("a", AttributeValue.value(1));
        map.put("b", AttributeValue.value(2));

        Set<Map.Entry<String, AttributeValue>> entries = map.entrySet();
        assertEquals(2, entries.size());
        assertTrue(entries.contains(Map.entry("a", AttributeValue.value(1))));
        assertFalse(entries.contains(Map.entry("a", AttributeValue.value(99))));
        assertFalse(entries.contains("not-an-entry"));

        assertTrue(entries.remove(Map.entry("a", AttributeValue.value(1))));
        assertFalse(entries.remove(Map.entry("a", AttributeValue.value(1))));
        assertEquals(1, map.size());

        var it = entries.iterator();
        assertTrue(it.hasNext());
        Map.Entry<String, AttributeValue> remaining = it.next();
        assertEquals("b", remaining.getKey());
        assertEquals(AttributeValue.value(2), remaining.setValue(AttributeValue.value(20)));
        assertEquals(AttributeValue.value(20), map.get("b"));
        it.remove();
        assertTrue(map.isEmpty());

        map.put("c", AttributeValue.value("x"));
        entries.clear();
        assertTrue(map.isEmpty());
    }
}

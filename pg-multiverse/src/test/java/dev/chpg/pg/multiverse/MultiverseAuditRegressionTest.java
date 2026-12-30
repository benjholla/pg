package dev.chpg.pg.multiverse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Direction;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.ephemeral.ShadowEdge;
import dev.chpg.pg.multiverse.ephemeral.ShadowNode;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseGraph;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MultiverseAuditRegressionTest {

    @Test
    void universeSetContractAndModCountOnStream() {
        Universe u = new Universe();
        EphemeralGraph eg = new EphemeralGraph(u);
        Node n1 = eg.factory().createNode();
        Node n2 = eg.factory().createNode();
        Edge e1 = eg.factory().createEdge(n1, n2);
        eg.addEdge(e1);
        UniverseGraph ug = u.promote(eg);

        NodeSet nodes = ug.nodes();
        EdgeSet edges = ug.edges();

        // contains(this) must be false, ids().contains(-1) must be false
        assertFalse(nodes.contains(nodes));
        assertFalse(edges.contains(edges));
        assertFalse(nodes.ids().contains(-1));
        assertFalse(edges.ids().contains(-1));

        // java.util.Set equals/hashCode contract
        Set<Node> hashNodes = new HashSet<>(nodes);
        assertEquals(hashNodes, nodes);
        assertEquals(nodes, hashNodes);
        assertEquals(hashNodes.hashCode(), nodes.hashCode());

        Set<Edge> hashEdges = new HashSet<>(edges);
        assertEquals(hashEdges, edges);
        assertEquals(edges, hashEdges);
        assertEquals(hashEdges.hashCode(), edges.hashCode());

        // stream() fails fast on concurrent universe mutation
        var stream = nodes.stream();
        EphemeralGraph eg2 = new EphemeralGraph(u);
        eg2.addNode(eg2.factory().createNode());
        u.promote(eg2);
        assertThrows(ConcurrentModificationException.class, () -> stream.collect(Collectors.toList()));
    }

    @Test
    void universeGraphInducePreservesExistingActiveEdgesAndValidatesNullDirection() {
        Universe u = new Universe();
        EphemeralGraph eg = new EphemeralGraph(u);
        Node a = eg.factory().createNode();
        Node b = eg.factory().createNode();
        Node c = eg.factory().createNode();
        Edge ab = eg.factory().createEdge(a, b);
        Edge bc = eg.factory().createEdge(b, c);
        Edge ac = eg.factory().createEdge(a, c);
        eg.addEdge(ab);
        eg.addEdge(bc);
        eg.addEdge(ac);

        UniverseGraph full = u.promote(eg);
        Node ua = full.nodes().stream().filter(n -> full.degree(n, Direction.IN) == 0).findFirst().orElseThrow();
        Edge uab = full.edges(ua, Direction.OUT).stream()
                .filter(e -> full.degree(e.to(), Direction.OUT) == 1)
                .findFirst().orElseThrow();
        Edge ubc = full.edges(uab.to(), Direction.OUT).one().orElseThrow();
        Edge uac = full.edges(ua, Direction.OUT).stream()
                .filter(e -> !e.equals(uab))
                .findFirst().orElseThrow();

        // Start with subgraph containing {a, b, c} and only edge {uab}
        UniverseGraph sub = new UniverseGraph(u);
        sub.addAllNodes(full.nodes());
        sub.addEdge(uab);
        assertEquals(1, sub.edges().size());

        // induce(ubc) must preserve uab AND include ubc (and NOT drop uab!)
        Graph induced = sub.induce(ubc);
        assertTrue(induced.edges().contains(uab), "induce(Edge) must preserve existing active edges");
        assertTrue(induced.edges().contains(ubc), "induce(Edge) must include target edge");
        assertFalse(induced.edges().contains(uac), "induce(Edge) must not pull in unrelated universe edges");

        assertThrows(NullPointerException.class, () -> full.edges(ua, (Direction) null));
        assertThrows(NullPointerException.class, () -> full.degree(ua, null));
    }

    @Test
    void universePromoteRejectsForeignUniverseAndCleansZombieState() {
        Universe u1 = new Universe();
        Universe u2 = new Universe();
        EphemeralGraph foreignTx = new EphemeralGraph(u2);
        foreignTx.addNode(foreignTx.factory().createNode());

        assertThrows(IllegalArgumentException.class, () -> u1.promote(foreignTx));

        // Seed u1 with a node and edge
        EphemeralGraph seed = new EphemeralGraph(u1);
        Node n1 = seed.factory().createNode();
        Node n2 = seed.factory().createNode();
        n1.tags().add("Base");
        n1.attributes().put("k", AttributeValue.value("v0"));
        Edge e1 = seed.factory().createEdge(n1, n2);
        seed.addEdge(e1);
        UniverseGraph baseline = u1.promote(seed);

        // In a new tx, mutate edge property then cascade-delete its endpoint node
        EphemeralGraph tx = new EphemeralGraph(u1);
        Node sn1 = tx.nodes().stream().filter(n -> n.tags().contains("Base")).findFirst().orElseThrow();
        Edge se1 = tx.edges().one().orElseThrow();
        se1.tags().add("ShouldNotPersist");
        se1.attributes().put("zombie", AttributeValue.value("bad"));
        tx.removeNode(sn1); // cascades removal of se1

        u1.promote(tx);
        // Baseline edge still exists in Universe core, but its zombie tag/attr must NOT have been flushed
        Edge baseEdge = baseline.edges().one().orElseThrow();
        assertFalse(baseEdge.tags().contains("ShouldNotPersist"));
        assertNull(baseEdge.attributes().get("zombie"));
    }

    @Test
    void universeTagAndAttributeProxiesSupportFullCollectionMutations() {
        Universe u = new Universe();
        EphemeralGraph eg = new EphemeralGraph(u);
        Node n = eg.factory().createNode();
        n.tags().add("A");
        n.tags().add("B");
        n.tags().add("C");
        n.attributes().put("k1", AttributeValue.value(1));
        n.attributes().put("k2", AttributeValue.value(2));
        eg.addNode(n);
        UniverseGraph ug = u.promote(eg);

        Node un = ug.nodes().one().orElseThrow();
        assertTrue(un.tags().retainAll(Set.of("A", "C")));
        assertEquals(Set.of("A", "C"), un.tags());
        assertTrue(un.tags().removeIf(t -> t.equals("C")));
        assertEquals(Set.of("A"), un.tags());
        assertThrows(NullPointerException.class, () -> un.tags().addAll(Arrays.asList("D", null)));
        assertEquals(Set.of("A"), un.tags(), "addAll must be atomic on null");

        assertTrue(un.attributes().keySet().remove("k1"));
        assertFalse(un.attributes().containsKey("k1"));

        Map.Entry<String, AttributeValue> entry = un.attributes().entrySet().iterator().next();
        assertEquals(AttributeValue.value(2), entry.setValue(AttributeValue.value(99)));
        assertEquals(AttributeValue.value(99), un.attributes().get("k2"));
        assertThrows(NullPointerException.class, () -> entry.setValue(null));
        assertThrows(NullPointerException.class, () -> un.attributes().replace("k2", null));
    }

    @Test
    void shadowSetsRespectBackingSubsetMembershipAndSetEquality() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node n1 = seed.factory().createNode();
        n1.tags().add("Keep");
        Node n2 = seed.factory().createNode();
        n2.tags().add("Drop");
        Edge e1 = seed.factory().createEdge(n1, n2);
        e1.tags().add("KeepEdge");
        Edge e2 = seed.factory().createEdge(n2, n1);
        e2.tags().add("DropEdge");
        seed.addEdge(e1);
        seed.addEdge(e2);
        u.promote(seed);

        EphemeralGraph tx = new EphemeralGraph(u);
        Node keepNode = tx.nodes().withAnyTag("Keep").one().orElseThrow();
        Node dropNode = tx.nodes().withAnyTag("Drop").one().orElseThrow();
        assertTrue(keepNode instanceof ShadowNode);
        assertTrue(dropNode instanceof ShadowNode);

        // P0 fix: contains(ShadowNode) on a subset ShadowNodeSet must check backingSet, not just universe membership
        NodeSet keepSet = tx.nodes().withAnyTag("Keep");
        assertTrue(keepSet.contains(keepNode));
        assertFalse(keepSet.contains(dropNode), "ShadowNodeSet subset must not report excluded ShadowNode as contained");

        Edge keepEdge = tx.edges().withAnyTag("KeepEdge").one().orElseThrow();
        Edge dropEdge = tx.edges().withAnyTag("DropEdge").one().orElseThrow();
        assertTrue(keepEdge instanceof ShadowEdge);
        assertTrue(dropEdge instanceof ShadowEdge);

        EdgeSet keepEdgeSet = tx.edges().withAnyTag("KeepEdge");
        assertTrue(keepEdgeSet.contains(keepEdge));
        assertFalse(keepEdgeSet.contains(dropEdge), "ShadowEdgeSet subset must not report excluded ShadowEdge as contained");

        // Set equals/hashCode contract
        Set<Node> expectedNodes = new HashSet<>(tx.nodes());
        assertEquals(expectedNodes, tx.nodes());
        assertEquals(tx.nodes(), expectedNodes);
        assertEquals(expectedNodes.hashCode(), tx.nodes().hashCode());

        assertThrows(UnsupportedOperationException.class, () -> tx.nodes().ids().add(999));
        assertThrows(UnsupportedOperationException.class, () -> tx.edges().ids().add(999));
    }

    @Test
    void shadowTagSetAndAttributeMapLifecycleSemantics() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node n = seed.factory().createNode();
        n.tags().add("Base1");
        n.tags().add("Base2");
        n.attributes().put("baseKey", AttributeValue.value("orig"));
        n.attributes().put("otherKey", AttributeValue.value(10));
        seed.addNode(n);
        u.promote(seed);

        EphemeralGraph tx = new EphemeralGraph(u);
        Node sn = tx.nodes().one().orElseThrow();

        // ShadowTagSet return values, iterator().remove(), retainAll, clear()
        assertFalse(sn.tags().add("Base1"));
        assertTrue(sn.tags().add("Local1"));
        assertEquals(3, sn.tags().size());

        Iterator<String> tagIt = sn.tags().iterator();
        while (tagIt.hasNext()) {
            if ("Base1".equals(tagIt.next())) {
                tagIt.remove();
            }
        }
        assertFalse(sn.tags().contains("Base1"));
        assertEquals(2, sn.tags().size());

        sn.tags().clear();
        assertTrue(sn.tags().isEmpty());
        assertEquals(0, sn.tags().size());
        assertFalse(sn.tags().contains("Base2"));

        // ShadowAttributeMap remove, repeated remove, put-after-remove, entrySet.setValue, clear
        assertEquals(AttributeValue.value("orig"), sn.attributes().remove("baseKey"));
        assertNull(sn.attributes().remove("baseKey"), "Second remove of tombstoned key must return null");
        assertNull(sn.attributes().put("baseKey", AttributeValue.value("revived")),
                "Put after remove of tombstoned key must return null");
        assertEquals(AttributeValue.value("revived"), sn.attributes().get("baseKey"));

        assertTrue(sn.attributes().keySet().remove("otherKey"));
        assertFalse(sn.attributes().containsKey("otherKey"));

        Map.Entry<String, AttributeValue> entry = sn.attributes().entrySet().iterator().next();
        assertEquals(AttributeValue.value("revived"), entry.setValue(AttributeValue.value("updated")));
        assertEquals(AttributeValue.value("updated"), sn.attributes().get("baseKey"));
        assertThrows(NullPointerException.class, () -> entry.setValue(null));

        sn.attributes().clear();
        assertTrue(sn.attributes().isEmpty());
        assertNull(sn.attributes().get("baseKey"));
        assertNull(sn.attributes().get("otherKey"));
    }

    @Test
    void ephemeralGraphHybridTopologyAndSubgraphOperations() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node u1 = seed.factory().createNode();
        u1.tags().add("U1");
        Node u2 = seed.factory().createNode();
        u2.tags().add("U2");
        Edge uEdge = seed.factory().createEdge(u1, u2);
        seed.addEdge(uEdge);
        u.promote(seed);

        EphemeralGraph tx = new EphemeralGraph(u);
        Node su1 = tx.nodes().withAnyTag("U1").one().orElseThrow();
        Node su2 = tx.nodes().withAnyTag("U2").one().orElseThrow();

        // Hybrid linkEdge connecting UniverseNode (Shadow) -> EphemeralNode
        Node local = tx.factory().createNode();
        local.tags().add("Local");
        tx.addNode(local);
        Edge hybridEdge = tx.factory().createEdge(su2, local);
        assertTrue(tx.linkEdge(hybridEdge));

        // Hybrid queries: roots, leaves, isolated, degree, edges, forward, reverse, between
        assertEquals(Set.of(su1), tx.roots());
        assertEquals(Set.of(local), tx.leaves());
        assertTrue(tx.isolated().isEmpty());
        assertEquals(1, tx.degree(su2, Direction.OUT));
        assertEquals(1, tx.degree(su2, Direction.IN));
        assertEquals(2, tx.degree(su2, Direction.BOTH));
        assertTrue(tx.adjacent(su2, local));
        assertEquals(1, tx.edges(su2, local).size());

        // Forward from su2 must only contain {su2, local} and {hybridEdge}, NOT baseline u1/uEdge
        Graph fwd = tx.forward(su2);
        assertEquals(2, fwd.nodes().size());
        assertEquals(1, fwd.edges().size());
        assertTrue(fwd.nodes().contains(su2));
        assertTrue(fwd.nodes().contains(local));
        assertFalse(fwd.nodes().contains(su1));

        // Between su1 and local must contain all 3 nodes and 2 edges
        Graph between = tx.between(su1, local);
        assertEquals(3, between.nodes().size());
        assertEquals(2, between.edges().size());

        // Removing UniverseNode cascades attached local EphemeralEdge
        assertTrue(tx.removeNode(su2));
        assertFalse(tx.nodes().contains(su2));
        assertFalse(tx.edges().contains(hybridEdge), "Removing UniverseNode must cascade local incident edges");
        assertEquals(Set.of(su1, local), tx.isolated());

        // addEdge resurrects tombstoned endpoint cleanly
        Edge resurrected = tx.factory().createEdge(su2, local);
        assertTrue(tx.addEdge(resurrected));
        assertTrue(tx.nodes().contains(su2));
        assertTrue(tx.edges().contains(resurrected));

        // clearEdges removes both Universe baseline and local edges, while keeping nodes
        tx.clearEdges();
        assertTrue(tx.edges().isEmpty());
        assertEquals(3, tx.nodes().size());

        // clear removes both Universe baseline and local nodes
        tx.clear();
        assertTrue(tx.nodes().isEmpty());
        assertTrue(tx.edges().isEmpty());
    }
}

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
import dev.chpg.pg.multiverse.universe.UniverseImmutableSingletonNodeSet;
import dev.chpg.pg.multiverse.universe.UniverseNode;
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

    @Test
    void universeGraphBulkMutationsEdgesBetweenNodesAndInduceOverloads() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node a = seed.factory().createNode();
        Node b = seed.factory().createNode();
        Node c = seed.factory().createNode();
        a.tags().add("A");
        b.tags().add("B");
        c.tags().add("C");
        Edge ab1 = seed.factory().createEdge(a, b);
        Edge ab2 = seed.factory().createEdge(a, b);
        Edge bc = seed.factory().createEdge(b, c);
        seed.addEdge(ab1);
        seed.addEdge(ab2);
        seed.addEdge(bc);
        UniverseGraph full = u.promote(seed);

        Node ua = full.nodes().withAnyTag("A").one().orElseThrow();
        Node ub = full.nodes().withAnyTag("B").one().orElseThrow();
        Node uc = full.nodes().withAnyTag("C").one().orElseThrow();
        EdgeSet abEdges = full.edges(ua, ub);
        assertEquals(2, abEdges.size());
        assertEquals(1, full.edges(ub, uc).size());
        assertTrue(full.edges(uc, ua).isEmpty());
        assertTrue(full.edges(ub, Direction.IN).size() == 2);
        assertTrue(full.adjacent(ua, ub));
        assertFalse(full.adjacent(uc, ua));
        assertTrue(full.node(-1).isEmpty());
        assertTrue(full.edge(-1).isEmpty());
        assertThrows(UnsupportedOperationException.class, full::factory);

        // Bulk addAllEdges, linkAllEdges, removeAllEdges, retainAllEdges, retainAllNodes, clearEdges, clear
        UniverseGraph view = new UniverseGraph(u);
        assertTrue(view.addAllNodes(Set.of(ua, ub)));
        assertTrue(view.linkAllEdges(abEdges));
        assertEquals(2, view.edges().size());

        // Atomic failure in linkAllEdges when an endpoint (uc) is not active
        Edge ubc = full.edges(ub, uc).one().orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> view.linkAllEdges(Set.of(ubc)));
        assertFalse(view.edges().contains(ubc));

        // addAllEdges brings in uc and ubc
        assertTrue(view.addAllEdges(Set.of(ubc)));
        assertTrue(view.nodes().contains(uc));
        assertEquals(3, view.edges().size());

        // induce(Graph) and induce(EdgeSet) preserve existing active edges
        UniverseGraph partial = new UniverseGraph(u);
        partial.addAllNodes(full.nodes());
        Edge firstAb = abEdges.one().orElseThrow();
        partial.addEdge(firstAb);
        Graph inducedByGraph = partial.induce(full);
        assertEquals(3, inducedByGraph.edges().size());
        Graph inducedBySet = partial.induce(full.edges(ub, uc));
        assertTrue(inducedBySet.edges().contains(firstAb));
        assertTrue(inducedBySet.edges().contains(ubc));

        // retainAllEdges & removeAllEdges
        assertTrue(view.retainAllEdges(Set.of(firstAb)));
        assertEquals(1, view.edges().size());
        assertTrue(view.removeAllEdges(Set.of(firstAb)));
        assertTrue(view.edges().isEmpty());

        // retainAllNodes cascades incident edges
        view.addAllEdges(full.edges());
        assertTrue(view.retainAllNodes(Set.of(ua, ub)));
        assertFalse(view.nodes().contains(uc));
        assertFalse(view.edges().contains(ubc));
        assertEquals(2, view.edges().size());

        // removeAllNodes, clearEdges, clear
        assertTrue(view.removeAllNodes(Set.of(ub)));
        assertEquals(1, view.nodes().size());
        assertTrue(view.edges().isEmpty());
        view.addAllEdges(full.edges());
        view.clearEdges();
        assertEquals(3, view.nodes().size());
        assertTrue(view.edges().isEmpty());
        view.clear();
        assertTrue(view.nodes().isEmpty());

        // Cross-universe validation
        Universe otherU = new Universe();
        EphemeralGraph otherSeed = new EphemeralGraph(otherU);
        Node oa = otherSeed.factory().createNode();
        Node ob = otherSeed.factory().createNode();
        Edge oab = otherSeed.factory().createEdge(oa, ob);
        otherSeed.addEdge(oab);
        UniverseGraph otherFull = otherU.promote(otherSeed);
        assertThrows(IllegalArgumentException.class, () -> full.union(otherFull));
        assertThrows(IllegalArgumentException.class, () -> full.edges(otherFull.nodes().one().orElseThrow(), Direction.OUT));
        assertThrows(IllegalArgumentException.class, () -> full.induce(otherFull.edges().one().orElseThrow()));
    }

    @Test
    void shadowSetAlgebraWithImmutableSingletonsAndCrossTxTombstones() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node n1 = seed.factory().createNode();
        n1.tags().add("N1");
        Node n2 = seed.factory().createNode();
        n2.tags().add("N2");
        Edge e1 = seed.factory().createEdge(n1, n2);
        e1.tags().add("E1");
        Edge e2 = seed.factory().createEdge(n2, n1);
        e2.tags().add("E2");
        seed.addEdge(e1);
        seed.addEdge(e2);
        UniverseGraph ug = u.promote(seed);

        EphemeralGraph tx1 = new EphemeralGraph(u);
        EphemeralGraph tx2 = new EphemeralGraph(u);
        // Tombstone n2 and e2 in tx2 ONLY
        Node tx2N2 = tx2.nodes().withAnyTag("N2").one().orElseThrow();
        tx2.removeNode(tx2N2);
        assertEquals(1, tx2.nodes().size());
        assertTrue(tx2.edges().isEmpty());

        // Cross-tx algebra must respect tx2's tombstones
        NodeSet diffNodes = tx1.nodes().difference(tx2.nodes());
        assertEquals(1, diffNodes.size());
        assertTrue(diffNodes.one().orElseThrow().tags().contains("N2"));

        EdgeSet intersectEdges = tx1.edges().intersect(tx2.edges());
        assertTrue(intersectEdges.isEmpty());

        // Algebra with UniverseImmutable*Set and UniverseImmutableSingleton*Set
        NodeSet immNodes = ug.nodes().materialize();
        assertEquals(2, tx1.nodes().intersect(immNodes).size());
        assertEquals(2, tx1.nodes().union(immNodes).size());
        assertTrue(tx1.nodes().difference(immNodes).isEmpty());

        EdgeSet immEdges = ug.edges().materialize();
        assertEquals(2, tx1.edges().intersect(immEdges).size());
        assertEquals(2, tx1.edges().union(immEdges).size());
        assertTrue(tx1.edges().difference(immEdges).isEmpty());

        NodeSet singleNode = new UniverseImmutableSingletonNodeSet(
                (UniverseNode) ug.nodes().withAnyTag("N1").one().orElseThrow());
        assertEquals(1, tx1.nodes().intersect(singleNode).size());

        EdgeSet singleEdge = ug.edges(ug.nodes().withAnyTag("N1").one().orElseThrow(),
                ug.nodes().withAnyTag("N2").one().orElseThrow());
        assertEquals(1, tx1.edges().intersect(singleEdge).size());

        // ShadowEdgeSet equals/hashCode/toString contract
        EdgeSet txEdges = tx1.edges();
        Set<Edge> hashEdges = new HashSet<>(txEdges);
        assertEquals(txEdges, txEdges);
        assertEquals(hashEdges, txEdges);
        assertEquals(txEdges, hashEdges);
        assertEquals(hashEdges.hashCode(), txEdges.hashCode());
        assertFalse(txEdges.equals("not-a-set"));
        assertTrue(txEdges.toString().startsWith("[") && txEdges.toString().endsWith("]"));

        // Cross-universe immutable & singleton rejection
        Universe foreignU = new Universe();
        EphemeralGraph fSeed = new EphemeralGraph(foreignU);
        Node fn1 = fSeed.factory().createNode();
        Node fn2 = fSeed.factory().createNode();
        fSeed.addEdge(fSeed.factory().createEdge(fn1, fn2));
        UniverseGraph foreignUg = foreignU.promote(fSeed);
        assertThrows(IllegalArgumentException.class, () -> tx1.nodes().union(foreignUg.nodes().materialize()));
        assertThrows(IllegalArgumentException.class, () -> tx1.edges().union(foreignUg.edges().materialize()));
    }

    @Test
    void universeAndShadowAttributeAndEdgeTagProxiesFullMapContract() {
        Universe u = new Universe();
        EphemeralGraph seed = new EphemeralGraph(u);
        Node n1 = seed.factory().createNode();
        Node n2 = seed.factory().createNode();
        n1.attributes().put("k1", AttributeValue.value("v1"));
        Edge e1 = seed.factory().createEdge(n1, n2);
        e1.tags().add("T1");
        e1.tags().add("T2");
        e1.attributes().put("ek1", AttributeValue.value(10));
        seed.addEdge(e1);
        UniverseGraph ug = u.promote(seed);

        // Exercise UniverseNodeAttributeProxy & Universe$2 (node attribute entrySet)
        Node un = ug.nodes().stream().filter(n -> n.attributes().containsKey("k1")).findFirst().orElseThrow();
        un.attributes().putAll(Map.of("k2", AttributeValue.value("v2")));
        assertEquals(AttributeValue.value("v1"), un.attributes().putIfAbsent("k1", AttributeValue.value("ignored")));
        assertNull(un.attributes().putIfAbsent("k3", AttributeValue.value("v3")));
        assertTrue(un.attributes().replace("k2", AttributeValue.value("v2"), AttributeValue.value("v2b")));
        assertFalse(un.attributes().replace("k2", AttributeValue.value("wrong"), AttributeValue.value("nope")));
        assertTrue(un.attributes().containsValue(AttributeValue.value("v2b")));
        assertTrue(un.attributes().entrySet().contains(Map.entry("k2", AttributeValue.value("v2b"))));
        assertFalse(un.attributes().entrySet().contains("not-entry"));
        assertTrue(un.attributes().entrySet().remove(Map.entry("k3", AttributeValue.value("v3"))));
        assertFalse(un.attributes().containsKey("k3"));
        assertThrows(NullPointerException.class, () -> un.attributes().putIfAbsent("k1", (AttributeValue) null));
        assertThrows(NullPointerException.class, () -> un.attributes().replace("k1", AttributeValue.value("v1"), null));
        un.attributes().entrySet().clear();
        assertTrue(un.attributes().isEmpty());

        // Exercise UniverseEdgeTagProxy, UniverseEdgeAttributeProxy & Universe$4 (edge attribute entrySet)
        Edge ue = ug.edges().one().orElseThrow();
        assertTrue(ue.tags().retainAll(Set.of("T1")));
        assertEquals(Set.of("T1"), ue.tags());
        assertThrows(NullPointerException.class, () -> ue.tags().addAll(Arrays.asList("T3", null)));
        assertEquals(Set.of("T1"), ue.tags());

        ue.attributes().putAll(Map.of("ek2", AttributeValue.value(20)));
        assertEquals(AttributeValue.value(10), ue.attributes().putIfAbsent("ek1", AttributeValue.value(99)));
        assertNull(ue.attributes().putIfAbsent("ek3", AttributeValue.value(30)));
        assertEquals(AttributeValue.value(20), ue.attributes().replace("ek2", AttributeValue.value(25)));
        assertTrue(ue.attributes().replace("ek2", AttributeValue.value(25), AttributeValue.value(26)));
        assertTrue(ue.attributes().entrySet().contains(Map.entry("ek2", AttributeValue.value(26))));
        assertTrue(ue.attributes().entrySet().remove(Map.entry("ek3", AttributeValue.value(30))));
        assertFalse(ue.attributes().containsKey("ek3"));
        assertThrows(NullPointerException.class, () -> ue.attributes().putIfAbsent("ek1", (AttributeValue) null));
        assertThrows(NullPointerException.class, () -> ue.attributes().replace("ek1", null));

        // Exercise ShadowAttributeMap full entrySet / compute / merge / replaceAll / putAll / putIfAbsent
        EphemeralGraph tx = new EphemeralGraph(u);
        Edge se = tx.edges().one().orElseThrow();
        assertTrue(se.attributes().entrySet().contains(Map.entry("ek1", AttributeValue.value(10))));
        assertFalse(se.attributes().entrySet().contains(Map.entry("ek1", AttributeValue.value(999))));
        assertFalse(se.attributes().entrySet().contains("nope"));
        assertTrue(se.attributes().entrySet().remove(Map.entry("ek1", AttributeValue.value(10))));
        assertFalse(se.attributes().containsKey("ek1"));
        assertEquals(AttributeValue.value(26), se.attributes().putIfAbsent("ek2", AttributeValue.value(100)));
        assertNull(se.attributes().putIfAbsent("ek4", AttributeValue.value(40)));
        se.attributes().putAll(Map.of("ek5", AttributeValue.value(50)));
        assertTrue(se.attributes().replace("ek4", AttributeValue.value(40), AttributeValue.value(41)));
        assertEquals(AttributeValue.value(41), se.attributes().compute("ek4", (k, v) -> v));
        assertEquals(AttributeValue.value(55), se.attributes().merge("ek5", AttributeValue.value(55), (a, b) -> b));
        se.attributes().entrySet().clear();
        assertTrue(se.attributes().isEmpty());
        // Underlying Universe edge was untouched by shadow transaction mutations
        assertTrue(ue.attributes().containsKey("ek1"));
    }

    @Test
    void ephemeralGraphHybridRetainAllAndInduce() {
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
        Node local = tx.factory().createNode();
        tx.addNode(local);
        Edge localEdge = tx.factory().createEdge(su2, local);
        tx.linkEdge(localEdge);

        // Hybrid induce(Edge) on subgraph containing only {su1, su2, local} and no edges
        EphemeralGraph sub = tx.createGraph(su1, su2, local);
        assertTrue(sub.edges().isEmpty());
        Graph induced = sub.induce(localEdge);
        assertEquals(1, induced.edges().size());
        assertTrue(induced.edges().contains(localEdge));

        // Hybrid retainAllEdges keeps only localEdge and tombstones baseline uEdge
        assertTrue(tx.retainAllEdges(Set.of(localEdge)));
        assertEquals(1, tx.edges().size());
        assertTrue(tx.edges().contains(localEdge));

        // Hybrid retainAllNodes keeps only su1 and cascades localEdge + tombstones su2 + removes local
        assertTrue(tx.retainAllNodes(Set.of(su1)));
        assertEquals(1, tx.nodes().size());
        assertTrue(tx.nodes().contains(su1));
        assertTrue(tx.edges().isEmpty());
    }
}

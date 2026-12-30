package dev.chpg.pg.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AlgorithmAuditRegressionTest {

    @Test
    void fastDominanceRejectsAbsentRoot() {
        Graph g = new GlobalGraph();
        Node present = g.factory().createNode();
        Node absent = g.factory().createNode();
        g.addNode(present);

        assertThrows(IllegalArgumentException.class, () -> new FastDominanceAnalysis(g, absent, false));
    }

    @Test
    void fastDominanceComputesFrontiersForRootCycleAndSelfLoop() {
        // Cycle returning to root: R -> A -> R
        Graph g = new GlobalGraph();
        Node r = g.factory().createNode();
        Node a = g.factory().createNode();
        g.addEdge(g.factory().createEdge(r, a));
        g.addEdge(g.factory().createEdge(a, r));

        FastDominanceAnalysis dom = new FastDominanceAnalysis(g, r, false);
        Map<Node, Set<Node>> df = dom.getDominanceFrontiers();
        assertTrue(df.get(a).contains(r), "R must be in DF(A) because A dominates R's predecessor A and does not strictly dominate R");
        assertTrue(df.get(r).contains(r), "R must be in DF(R) because R dominates R's predecessor A and does not strictly dominate R");

        // Self-loop on root: S -> S
        Graph selfLoop = new GlobalGraph();
        Node s = selfLoop.factory().createNode();
        selfLoop.addEdge(selfLoop.factory().createEdge(s, s));

        FastDominanceAnalysis selfDom = new FastDominanceAnalysis(selfLoop, s, false);
        assertTrue(selfDom.getDominanceFrontiers().get(s).contains(s));
    }

    @Test
    void fastDominanceHandlesDeepChainWithoutStackOverflow() {
        int depth = 10_000;
        Graph g = new GlobalGraph();
        Node root = g.factory().createNode();
        g.addNode(root);
        Node prev = root;
        for (int i = 1; i < depth; i++) {
            Node curr = g.factory().createNode();
            g.addEdge(g.factory().createEdge(prev, curr));
            prev = curr;
        }

        FastDominanceAnalysis dom = new FastDominanceAnalysis(g, root, false);
        assertEquals(depth - 1, dom.getIdoms().size());
        List<Node> topo = dom.topologicalTraversal();
        assertEquals(depth, topo.size());
        assertEquals(root, topo.get(0));
        assertEquals(prev, topo.get(depth - 1));
    }

    @Test
    void fastDominanceHandlesMultigraphParallelEdgesAndDeepFreezesCollections() {
        Graph g = new GlobalGraph();
        Node a = g.factory().createNode();
        Node b = g.factory().createNode();
        // Parallel edges a -> b
        g.addEdge(g.factory().createEdge(a, b));
        g.addEdge(g.factory().createEdge(a, b));

        FastDominanceAnalysis dom = new FastDominanceAnalysis(g, a, false);
        assertEquals(a, dom.getIdoms().get(b));
        assertTrue(dom.getDominanceFrontiers().get(a).isEmpty());
        assertTrue(dom.getDominanceFrontiers().get(b).isEmpty());

        // Inner sets must be unmodifiable
        assertThrows(UnsupportedOperationException.class, () -> dom.getDominatorTree().get(a).clear());
        assertThrows(UnsupportedOperationException.class, () -> dom.getDominanceFrontiers().get(a).add(b));
    }

    @Test
    void controlDependenceValidatesInputsFiltersDeadCodeAndDeepFreezes() {
        Graph g = new GlobalGraph();
        Node entry = g.factory().createNode();
        Node cond = g.factory().createNode();
        Node branch = g.factory().createNode();
        Node exit = g.factory().createNode();
        Node dead = g.factory().createNode();
        Node absent = g.factory().createNode();

        g.addEdge(g.factory().createEdge(entry, cond));
        g.addEdge(g.factory().createEdge(cond, branch));
        g.addEdge(g.factory().createEdge(cond, exit));
        g.addEdge(g.factory().createEdge(branch, exit));
        // Dead unreachable node flowing into exit (and branch)
        g.addEdge(g.factory().createEdge(dead, branch));
        g.addEdge(g.factory().createEdge(dead, exit));

        // Absent entry/exit rejected
        assertThrows(IllegalArgumentException.class, () -> new ControlDependenceAnalysis(g, absent, exit));
        assertThrows(IllegalArgumentException.class, () -> new ControlDependenceAnalysis(g, entry, absent));

        // Mismatched postDomAnalysis rejected: forward dominance, wrong root, wrong graph
        FastDominanceAnalysis forwardDom = new FastDominanceAnalysis(g, exit, false);
        assertThrows(IllegalArgumentException.class, () -> new ControlDependenceAnalysis(g, entry, exit, forwardDom));

        FastDominanceAnalysis wrongRoot = new FastDominanceAnalysis(g, entry, true);
        assertThrows(IllegalArgumentException.class, () -> new ControlDependenceAnalysis(g, entry, exit, wrongRoot));

        Graph other = new GlobalGraph();
        Node otherExit = other.factory().createNode();
        other.addNode(otherExit);
        FastDominanceAnalysis wrongGraph = new FastDominanceAnalysis(other, otherExit, true);
        assertThrows(IllegalArgumentException.class, () -> new ControlDependenceAnalysis(g, entry, exit, wrongGraph));

        // Valid analysis must exclude dead unreachable node and deep-freeze inner sets
        ControlDependenceAnalysis cd = new ControlDependenceAnalysis(g, entry, exit);
        Map<Node, Set<Node>> deps = cd.getControlDependencies();
        assertFalse(deps.containsKey(dead), "Unreachable dead node must not appear in controlDependencies");
        assertTrue(deps.get(cond).contains(branch));
        assertThrows(UnsupportedOperationException.class, () -> deps.get(cond).clear());
    }
}

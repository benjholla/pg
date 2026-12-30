package dev.chpg.pg.algorithm;

import dev.chpg.pg.api.Direction;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * An implementation of the Cooper, Harvey, and Kennedy iterative dominance algorithm
 * for building the dominator tree and dominance frontiers of a graph.
 * <p>
 * Runs in near-linear time in practice on reducible control-flow graphs, with {@code O(V^2)} worst-case time complexity.
 * <p>
 * This class strictly performs mathematical analysis. To mutate the underlying
 * graph with the resulting edges, explicitly call {@link #injectEdges()}.
 */
public class FastDominanceAnalysis {

    /**
     * The tag applied to dominator tree edges.
     */
    public static final String DOMINATOR_TREE_EDGE = "idom";
    /**
     * The tag applied to post-dominator tree edges.
     */
    public static final String POST_DOMINATOR_TREE_EDGE = "ipdom";
    /**
     * The tag applied to dominance frontier edges.
     */
    public static final String DOMINANCE_FRONTIER_EDGE = "dom-frontier";
    /**
     * The tag applied to post-dominance frontier edges.
     */
    public static final String POST_DOMINANCE_FRONTIER_EDGE = "pdom-frontier";

    private final Graph graph;
    private final Node root;
    private final boolean invertEdges;

    private final Map<Node, Node> idomMap = new HashMap<>();
    private final Map<Node, Set<Node>> domTree = new HashMap<>();
    private final Map<Node, Set<Node>> dfMap = new HashMap<>();
    private List<Node> topoTraversal = null;

    /**
     * Constructs a dominance analysis.
     *
     * @param graph The graph to analyze.
     * @param root The root node (Entry node for Dominance, Exit node for Post-Dominance).
     * @param invertEdges True to compute post-dominance.
     * @throws NullPointerException if {@code graph} or {@code root} is null.
     * @throws IllegalArgumentException if {@code root} is not contained in {@code graph}.
     */
    public FastDominanceAnalysis(Graph graph, Node root, boolean invertEdges) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(root, "root cannot be null");
        if (!graph.nodes().contains(root)) {
            throw new IllegalArgumentException("Root node is not in the graph: " + root);
        }
        this.graph = graph;
        this.root = root;
        this.invertEdges = invertEdges;

        List<Node> rpo = new ArrayList<>();
        Map<Node, Integer> rpoIndex = new HashMap<>();
        Set<Node> visited = new HashSet<>();

        // 1. Compute Reverse Post Order (iteratively to prevent StackOverflowError on deep graphs)
        postOrderDFS(root, visited, rpo);
        Collections.reverse(rpo);

        int n = rpo.size();
        if (n == 0) {
            return;
        }

        Map<Node, Set<Node>> mutableDomTree = new HashMap<>(n);
        Map<Node, Set<Node>> mutableDfMap = new HashMap<>(n);
        for (int i = 0; i < n; i++) {
            Node node = rpo.get(i);
            rpoIndex.put(node, i);
            mutableDomTree.put(node, new HashSet<>());
            mutableDfMap.put(node, new HashSet<>());
        }

        // 2. CHK Algorithm for Immediate Dominators
        int[] idom = new int[n];
        Arrays.fill(idom, -1);
        idom[0] = 0;

        Direction predDir = invertEdges ? Direction.OUT : Direction.IN;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 1; i < n; i++) {
                Node b = rpo.get(i);
                int newIdom = -1;

                for (Edge inEdge : graph.edges(b, predDir)) {
                    Node p = invertEdges ? inEdge.to() : inEdge.from();
                    Integer pIndex = rpoIndex.get(p);

                    if (pIndex != null && idom[pIndex] != -1) {
                        if (newIdom == -1) {
                            newIdom = pIndex;
                        } else {
                            int finger1 = pIndex;
                            int finger2 = newIdom;
                            while (finger1 != finger2) {
                                while (finger1 > finger2) {
                                    finger1 = idom[finger1];
                                }
                                while (finger2 > finger1) {
                                    finger2 = idom[finger2];
                                }
                            }
                            newIdom = finger1;
                        }
                    }
                }

                if (newIdom != -1 && idom[i] != newIdom) {
                    idom[i] = newIdom;
                    changed = true;
                }
            }
        }

        // 3. Map Internal Array to Public API & Build Dominator Tree
        for (int i = 1; i < n; i++) {
            if (idom[i] != -1) {
                Node child = rpo.get(i);
                Node parent = rpo.get(idom[i]);
                idomMap.put(child, parent);
                mutableDomTree.get(parent).add(child);
            }
        }

        // 4. Compute Dominance Frontiers (including cycles/self-loops returning to root at i == 0)
        for (int i = 0; i < n; i++) {
            Node b = rpo.get(i);

            Set<Node> validPreds = new HashSet<>();
            for (Edge inEdge : graph.edges(b, predDir)) {
                Node p = invertEdges ? inEdge.to() : inEdge.from();
                if (rpoIndex.containsKey(p)) {
                    validPreds.add(p);
                }
            }

            if (i == 0) {
                // Nobody strictly dominates root: every dominator of any reachable predecessor of root has root in its DF
                for (Node p : validPreds) {
                    int runner = rpoIndex.get(p);
                    while (runner != -1) {
                        mutableDfMap.get(rpo.get(runner)).add(b);
                        if (runner == 0) {
                            break;
                        }
                        runner = idom[runner];
                    }
                }
            } else if (validPreds.size() >= 2) {
                int targetIdom = idom[i];
                for (Node p : validPreds) {
                    int runner = rpoIndex.get(p);
                    while (runner != targetIdom && runner != -1) {
                        mutableDfMap.get(rpo.get(runner)).add(b);
                        runner = idom[runner];
                    }
                }
            }
        }

        // 5. Deep-freeze inner sets so exposed maps cannot be mutated through their values
        for (Map.Entry<Node, Set<Node>> entry : mutableDomTree.entrySet()) {
            domTree.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
        for (Map.Entry<Node, Set<Node>> entry : mutableDfMap.entrySet()) {
            dfMap.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
    }

    private void postOrderDFS(Node start, Set<Node> visited, List<Node> rpo) {
        Direction succDir = invertEdges ? Direction.IN : Direction.OUT;
        Deque<Node> nodeStack = new ArrayDeque<>();
        Deque<Iterator<Edge>> edgeIterStack = new ArrayDeque<>();

        visited.add(start);
        nodeStack.push(start);
        edgeIterStack.push(graph.edges(start, succDir).iterator());

        while (!nodeStack.isEmpty()) {
            Iterator<Edge> it = edgeIterStack.peek();
            if (it.hasNext()) {
                Edge edge = it.next();
                Node target = invertEdges ? edge.from() : edge.to();
                if (visited.add(target)) {
                    nodeStack.push(target);
                    edgeIterStack.push(graph.edges(target, succDir).iterator());
                }
            } else {
                edgeIterStack.pop();
                rpo.add(nodeStack.pop());
            }
        }
    }

    Graph getGraph() {
        return graph;
    }

    Node getRoot() {
        return root;
    }

    boolean isInvertEdges() {
        return invertEdges;
    }

    /**
     * Injects the computed dominator tree and dominance frontier edges into the graph.
     * This mutates the underlying graph topology.
     */
    public void injectEdges() {
        String idomTag = invertEdges ? POST_DOMINATOR_TREE_EDGE : DOMINATOR_TREE_EDGE;
        for (Map.Entry<Node, Node> entry : idomMap.entrySet()) {
            Edge idomEdge = graph.factory().createEdge(entry.getValue(), entry.getKey());
            idomEdge.tags().add(idomTag);
            graph.addEdge(idomEdge);
        }

        String dfTag = invertEdges ? POST_DOMINANCE_FRONTIER_EDGE : DOMINANCE_FRONTIER_EDGE;
        for (Map.Entry<Node, Set<Node>> entry : dfMap.entrySet()) {
            for (Node target : entry.getValue()) {
                Edge dfEdge = graph.factory().createEdge(entry.getKey(), target);
                dfEdge.tags().add(dfTag);
                graph.addEdge(dfEdge);
            }
        }
    }

    /**
     * Returns an unmodifiable map representing the immediate dominators.
     * @return the immediate dominators map
     */
    public Map<Node, Node> getIdoms() {
        return Collections.unmodifiableMap(idomMap);
    }

    /**
     * Returns an unmodifiable map representing the dominator tree, with unmodifiable child sets.
     * @return the dominator tree map
     */
    public Map<Node, Set<Node>> getDominatorTree() {
        return Collections.unmodifiableMap(domTree);
    }

    /**
     * Returns an unmodifiable map representing the dominance frontiers, with unmodifiable frontier sets.
     * @return the dominance frontiers map
     */
    public Map<Node, Set<Node>> getDominanceFrontiers() {
        return Collections.unmodifiableMap(dfMap);
    }

    /**
     * Returns an O(V) topological traversal of the dominator tree.
     * @return a list of nodes in topological order
     */
    public List<Node> topologicalTraversal() {
        if (topoTraversal == null) {
            topoTraversal = new ArrayList<>(domTree.size());
            Set<Node> roots = new HashSet<>(domTree.keySet());
            roots.removeAll(idomMap.keySet()); // Nodes with no dominator parent

            for (Node treeRoot : roots) {
                traverseTree(treeRoot);
            }
        }
        return Collections.unmodifiableList(topoTraversal);
    }

    private void traverseTree(Node start) {
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(start);
        while (!stack.isEmpty()) {
            Node current = stack.pop();
            topoTraversal.add(current);
            for (Node child : domTree.getOrDefault(current, Collections.emptySet())) {
                stack.push(child);
            }
        }
    }

    /**
     * Returns an O(V) reverse topological traversal of the dominator tree.
     * @return an iterable of nodes in reverse topological order
     */
    public Iterable<Node> reverseTopologicalTraversal() {
        return () -> {
            List<Node> reversed = new ArrayList<>(topologicalTraversal());
            Collections.reverse(reversed);
            return reversed.iterator();
        };
    }
}

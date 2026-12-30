package dev.chpg.pg.algorithm;

import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Computes the Control Dependence of a graph.
 * <p>
 * Node A is control-dependent on Node B if B determines whether A executes.
 * Mathematically, this is computed by finding the Post-Dominance Frontier (PDF)
 * of the graph and reversing the edges: if B is in PDF(A), then A is control-dependent on B.
 */
public class ControlDependenceAnalysis {

    /**
     * The tag applied to control dependence edges.
     */
    public static final String CONTROL_DEPENDENCE_EDGE = "control-dependence";

    private final Graph graph;
    private final Map<Node, Set<Node>> controlDependencies = new HashMap<>();

    /**
     * Constructs a control dependence analysis.
     *
     * @param graph The control flow graph to analyze.
     * @param entryNode The entry node of the graph (used for reachability validation).
     * @param exitNode The exit node of the graph (used as the root for Post-Dominance).
     * @throws NullPointerException if {@code graph}, {@code entryNode}, or {@code exitNode} is null.
     * @throws IllegalArgumentException if {@code entryNode} or {@code exitNode} is not in {@code graph}, or no path exists from entry to exit.
     */
    public ControlDependenceAnalysis(Graph graph, Node entryNode, Node exitNode) {
        this(graph, entryNode, exitNode, createPostDom(graph, entryNode, exitNode));
    }

    private static FastDominanceAnalysis createPostDom(Graph graph, Node entryNode, Node exitNode) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(entryNode, "Entry node cannot be null");
        Objects.requireNonNull(exitNode, "Exit node cannot be null");
        return new FastDominanceAnalysis(graph, exitNode, true);
    }

    /**
     * Constructs a control dependence analysis using a pre-computed post-dominance analysis.
     *
     * @param graph The control flow graph to analyze.
     * @param entryNode The entry node of the graph (used for reachability validation).
     * @param exitNode The exit node of the graph (used as the root for Post-Dominance).
     * @param postDomAnalysis A pre-computed post-dominance analysis for {@code graph} rooted at {@code exitNode} with {@code invertEdges = true}.
     * @throws NullPointerException if any argument is null.
     * @throws IllegalArgumentException if {@code entryNode} or {@code exitNode} is not in {@code graph}, {@code postDomAnalysis} does not match, or no path exists from entry to exit.
     */
    public ControlDependenceAnalysis(Graph graph, Node entryNode, Node exitNode, FastDominanceAnalysis postDomAnalysis) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(entryNode, "Entry node cannot be null");
        Objects.requireNonNull(exitNode, "Exit node cannot be null");
        Objects.requireNonNull(postDomAnalysis, "Post-dominance analysis cannot be null");

        if (!graph.nodes().contains(entryNode)) {
            throw new IllegalArgumentException("Entry node is not in the graph: " + entryNode);
        }
        if (!graph.nodes().contains(exitNode)) {
            throw new IllegalArgumentException("Exit node is not in the graph: " + exitNode);
        }
        if (postDomAnalysis.getGraph() != graph) {
            throw new IllegalArgumentException("Post-dominance analysis was computed for a different graph");
        }
        if (!postDomAnalysis.isInvertEdges()) {
            throw new IllegalArgumentException("Expected a post-dominance analysis (invertEdges=true), not forward dominance");
        }
        if (!postDomAnalysis.getRoot().equals(exitNode)) {
            throw new IllegalArgumentException("Post-dominance analysis root must match exitNode");
        }

        this.graph = graph;

        // Validate that the graph is a well-formed CFG (path exists from entry to exit)
        Graph pathGraph = graph.between(entryNode, exitNode);
        NodeSet reachableNodes = pathGraph.nodes();
        if (reachableNodes.isEmpty()) {
            throw new IllegalArgumentException("Graph must contain a path from the given entry to the given exit node");
        }

        Map<Node, Set<Node>> postDomFrontiers = postDomAnalysis.getDominanceFrontiers();

        // 2. Initialize the Control Dependence map for all nodes on paths from entry to exit
        Map<Node, Set<Node>> mutableDependencies = new HashMap<>(reachableNodes.size());
        for (Node n : reachableNodes) {
            mutableDependencies.put(n, new HashSet<>());
        }

        // 3. Map Post-Dominance Frontiers to Control Dependencies (strictly within entry->exit reachable CFG)
        // In FastDominanceAnalysis, PDF(X) contains Y means Y is in the post-dominance frontier of X.
        // Therefore, X is control-dependent on Y. (Control flow from Y -> X)
        for (Map.Entry<Node, Set<Node>> entry : postDomFrontiers.entrySet()) {
            Node dependentNode = entry.getKey();   // X
            if (!reachableNodes.contains(dependentNode)) {
                continue;
            }

            for (Node controllingNode : entry.getValue()) { // Y
                if (!reachableNodes.contains(controllingNode)) {
                    continue;
                }
                mutableDependencies.get(controllingNode).add(dependentNode);
            }
        }

        // 4. Deep-freeze inner sets so exposed map values cannot be mutated
        for (Map.Entry<Node, Set<Node>> entry : mutableDependencies.entrySet()) {
            controlDependencies.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
    }

    /**
     * Returns an unmodifiable map representing the control dependencies, with unmodifiable dependent sets.
     * The key is the controlling node (e.g., a branch), and the value is the set of nodes dependent on it.
     * @return the control dependencies map
     */
    public Map<Node, Set<Node>> getControlDependencies() {
        return Collections.unmodifiableMap(controlDependencies);
    }

    /**
     * Injects the computed control dependence edges into the graph.
     * This mutates the underlying graph topology.
     */
    public void injectEdges() {
        for (Map.Entry<Node, Set<Node>> entry : controlDependencies.entrySet()) {
            Node controllingNode = entry.getKey();

            for (Node dependentNode : entry.getValue()) {
                Edge cdEdge = graph.factory().createEdge(controllingNode, dependentNode);

                // Strictly tag the edge rather than setting a boolean attribute
                cdEdge.tags().add(CONTROL_DEPENDENCE_EDGE);

                graph.addEdge(cdEdge);
            }
        }
    }

}

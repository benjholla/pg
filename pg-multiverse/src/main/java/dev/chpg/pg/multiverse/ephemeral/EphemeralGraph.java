package dev.chpg.pg.multiverse.ephemeral;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Direction;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeSet;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeSet;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseEdge;
import dev.chpg.pg.multiverse.universe.UniverseEdgeSet;
import dev.chpg.pg.multiverse.universe.UniverseNode;
import dev.chpg.pg.multiverse.universe.UniverseNodeSet;
import dev.chpg.pg.multiverse.universe.UniverseView;

/**
 * EphemeralGraph provides the core storage, adjacency maps, and graph operations.
 */
public final class EphemeralGraph implements Graph, EphemeralFactory, UniverseView {

    private static final EdgeSet EMPTY_EDGES = EdgeSet.empty();

    private final Universe universe;
    private Map<Integer, Node> nodes;
    private Map<Integer, Edge> edges;
    private Map<Integer, EphemeralEdgeSet> inEdges;
    private Map<Integer, EphemeralEdgeSet> outEdges;
    private final EphemeralIdGenerator idGenerator;
    private final BitSet tombstonedNodeIds = new BitSet();
    private final BitSet tombstonedEdgeIds = new BitSet();

    // The Delta Logs (Track pending property mutations for Universe elements)
    // Key = Universe ID
    private final Map<Integer, Set<String>> pendingNodeTags;
    private final Map<Integer, Set<String>> removedNodeTags;
    private final Map<Integer, Map<String, AttributeValue>> pendingNodeAttributes;
    private final Map<Integer, Set<String>> removedNodeAttributes;

    private final Map<Integer, Set<String>> pendingEdgeTags;
    private final Map<Integer, Set<String>> removedEdgeTags;
    private final Map<Integer, Map<String, AttributeValue>> pendingEdgeAttributes;
    private final Map<Integer, Set<String>> removedEdgeAttributes;

    private static <T> T[] requireNonNullArray(T[] array, String message) {
        return Objects.requireNonNull(array, message);
    }

    private static int safeMapCapacity(long expectedEntries) {
        long capacity = (long) Math.ceil(expectedEntries / 0.75d) + 1L;
        return (int) Math.min(Math.max(capacity, 16L), 1L << 30);
    }

    /**
     * Constructs a new empty graph
     */
    @Override
    public EphemeralGraph createGraph() {
        return new EphemeralGraph(this.universe, this.idGenerator);
    }

    /**
     * Gets the mask of universe nodes that have been deleted in this transaction.
     * @return the tombstoned node IDs
     */
    public BitSet getTombstonedNodeIds() {
        return this.tombstonedNodeIds;
    }

    /**
     * Gets the mask of universe edges that have been deleted in this transaction.
     * @return the tombstoned edge IDs
     */
    public BitSet getTombstonedEdgeIds() {
        return this.tombstonedEdgeIds;
    }

    /**
     * Clears all local additions, tombstones, and pending property deltas.
     * Invoked by {@link Universe#promote(EphemeralGraph)} after committing this transaction.
     */
    public void resetDeltas() {
        this.nodes.clear();
        this.edges.clear();
        this.inEdges.clear();
        this.outEdges.clear();
        this.tombstonedNodeIds.clear();
        this.tombstonedEdgeIds.clear();
        clearPropertyDeltas();
    }

    private void clearEdgePropertyDeltas() {
        this.pendingEdgeTags.clear();
        this.removedEdgeTags.clear();
        this.pendingEdgeAttributes.clear();
        this.removedEdgeAttributes.clear();
    }

    private void clearPropertyDeltas() {
        this.pendingNodeTags.clear();
        this.removedNodeTags.clear();
        this.pendingNodeAttributes.clear();
        this.removedNodeAttributes.clear();
        clearEdgePropertyDeltas();
    }

    private void copyPropertyDeltasTo(EphemeralGraph target) {
        this.pendingNodeTags.forEach((id, tags) -> target.pendingNodeTags.put(id, new HashSet<>(tags)));
        this.removedNodeTags.forEach((id, tags) -> target.removedNodeTags.put(id, new HashSet<>(tags)));
        this.pendingNodeAttributes.forEach((id, attrs) -> target.pendingNodeAttributes.put(id, new HashMap<>(attrs)));
        this.removedNodeAttributes.forEach((id, attrs) -> target.removedNodeAttributes.put(id, new HashSet<>(attrs)));

        this.pendingEdgeTags.forEach((id, tags) -> target.pendingEdgeTags.put(id, new HashSet<>(tags)));
        this.removedEdgeTags.forEach((id, tags) -> target.removedEdgeTags.put(id, new HashSet<>(tags)));
        this.pendingEdgeAttributes.forEach((id, attrs) -> target.pendingEdgeAttributes.put(id, new HashMap<>(attrs)));
        this.removedEdgeAttributes.forEach((id, attrs) -> target.removedEdgeAttributes.put(id, new HashSet<>(attrs)));
    }

    private EphemeralGraph createEmptySubgraph() {
        EphemeralGraph empty = new EphemeralGraph(this.universe, this.idGenerator);
        for (int id : this.universe.asGraph().nodes().ids()) {
            empty.tombstonedNodeIds.set(id);
        }
        for (int id : this.universe.asGraph().edges().ids()) {
            empty.tombstonedEdgeIds.set(id);
        }
        empty.tombstonedNodeIds.or(this.tombstonedNodeIds);
        empty.tombstonedEdgeIds.or(this.tombstonedEdgeIds);
        copyPropertyDeltasTo(empty);
        return empty;
    }

    Node validateAndWrap(Node node) {
        Objects.requireNonNull(node, "Node cannot be null");
        if (node instanceof ShadowNode shadow) {
            if (shadow.transaction() != this) {
                throw new IllegalArgumentException("Shadow node belongs to a foreign transaction.");
            }
            return shadow;
        }
        if (node instanceof EphemeralNode ephemeral) {
            if (ephemeral.universe() != this.universe) {
                throw new IllegalArgumentException("Ephemeral node is bound to a foreign Universe.");
            }
            return ephemeral;
        }
        if (node instanceof UniverseNode universeNode) {
            if (universeNode.universe() != this.universe) {
                throw new IllegalArgumentException("Universe node belongs to a foreign Universe.");
            }
            return new ShadowNode(this, universeNode);
        }
        throw new IllegalArgumentException("Unsupported Node type: " + node.getClass().getName());
    }

    Edge validateAndWrap(Edge edge) {
        if (edge == null) {
            return null;
        }

        // 1. If it's already a local transaction element, it's safe to yield raw
        if (edge instanceof EphemeralEdge ephemeral) {
            if (ephemeral.universe() != this.universe) {
                throw new IllegalArgumentException("Ephemeral edge is bound to a foreign Universe.");
            }
            return edge;
        }
        // 2. If it's a Shadow wrapper, it's already shielded
        if (edge instanceof ShadowEdge shadow) {
            if (shadow.transaction() != this) {
                throw new IllegalArgumentException("Shadow edge belongs to a foreign transaction.");
            }
            return edge;
        }
        // 3. If it's a raw UniverseEdge, wrap it to protect the core engine
        if (edge instanceof UniverseEdge universeEdge) {
            if (universeEdge.universe() != this.universe) {
                throw new IllegalArgumentException("Cross-universe contamination detected.");
            }
            return new ShadowEdge(this, universeEdge);
        }

        throw new IllegalArgumentException("Foreign edge type detected: " + edge.getClass().getSimpleName());
    }

    @Override
    public EphemeralGraph createGraph(Node... nodes) {
        Objects.requireNonNull(nodes, "nodes cannot be null");
        for (Node n : nodes) { Objects.requireNonNull(n, "nodes elements cannot be null"); }
        return new EphemeralGraph(this.universe, this.idGenerator, nodes);
    }

    @Override
    public EphemeralGraph createGraph(NodeSet nodes) {
        Objects.requireNonNull(nodes, "nodes cannot be null");
        return new EphemeralGraph(this.universe, this.idGenerator, nodes);
    }

    @Override
    public EphemeralGraph createGraph(Edge... edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        for (Edge e : edges) { Objects.requireNonNull(e, "edges elements cannot be null"); }
        return new EphemeralGraph(this.universe, this.idGenerator, edges);
    }

    @Override
    public EphemeralGraph createGraph(EdgeSet edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        return new EphemeralGraph(this.universe, this.idGenerator, edges);
    }

    @Override
    public EphemeralGraph createGraph(NodeSet nodes, EdgeSet edges) {
        Objects.requireNonNull(nodes, "nodes cannot be null");
        Objects.requireNonNull(edges, "edges cannot be null");
        return new EphemeralGraph(this.universe, this.idGenerator, nodes, edges);
    }

    @Override
    public EphemeralGraph createGraph(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        validateLineage(graph);
        return ((EphemeralGraph) graph).createCopy();
    }

    /**
     * Constructs a new empty graph bound to the given universe.
     * @param universe the baseline universe to wrap
     */
    public EphemeralGraph(Universe universe) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");
        this.nodes = new HashMap<>();
        this.edges = new HashMap<>();
        this.inEdges = new HashMap<>();
        this.outEdges = new HashMap<>();
        this.idGenerator = new EphemeralIdGenerator();
        this.pendingNodeTags = new HashMap<>();
        this.removedNodeTags = new HashMap<>();
        this.pendingNodeAttributes = new HashMap<>();
        this.removedNodeAttributes = new HashMap<>();
        this.pendingEdgeTags = new HashMap<>();
        this.removedEdgeTags = new HashMap<>();
        this.pendingEdgeAttributes = new HashMap<>();
        this.removedEdgeAttributes = new HashMap<>();
    }

    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");
        this.nodes = new HashMap<>();
        this.edges = new HashMap<>();
        this.inEdges = new HashMap<>();
        this.outEdges = new HashMap<>();
        this.idGenerator = idGenerator;
        this.pendingNodeTags = new HashMap<>();
        this.removedNodeTags = new HashMap<>();
        this.pendingNodeAttributes = new HashMap<>();
        this.removedNodeAttributes = new HashMap<>();
        this.pendingEdgeTags = new HashMap<>();
        this.removedEdgeTags = new HashMap<>();
        this.pendingEdgeAttributes = new HashMap<>();
        this.removedEdgeAttributes = new HashMap<>();
    }

    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, long nodeCapacity, long edgeCapacity) {
        this.universe = Objects.requireNonNull(universe, "Universe cannot be null");
        int nodeMapCapacity = safeMapCapacity(nodeCapacity);
        int edgeMapCapacity = safeMapCapacity(edgeCapacity);
        this.nodes = new HashMap<>(nodeMapCapacity);
        this.edges = new HashMap<>(edgeMapCapacity);
        this.inEdges = new HashMap<>(nodeMapCapacity);
        this.outEdges = new HashMap<>(nodeMapCapacity);
        this.idGenerator = idGenerator;
        this.pendingNodeTags = new HashMap<>();
        this.removedNodeTags = new HashMap<>();
        this.pendingNodeAttributes = new HashMap<>();
        this.removedNodeAttributes = new HashMap<>();
        this.pendingEdgeTags = new HashMap<>();
        this.removedEdgeTags = new HashMap<>();
        this.pendingEdgeAttributes = new HashMap<>();
        this.removedEdgeAttributes = new HashMap<>();
    }

    /**
     * Ensures that all incoming graphs belong to the exact same Ephemeral ID sandbox.
     * Blocks cross-engine algebra and cross-sandbox contamination.
     */
    private void validateLineage(Graph... others) {
        for (Graph other : others) {
            // 1. Block Cross-Engine Contamination
            if (!(other instanceof EphemeralGraph ephemeralOther)) {
                throw new IllegalArgumentException(
                    "Engine mismatch: EphemeralGraph can only perform set algebra with other EphemeralGraphs. " +
                    "Received: " + other.getClass().getSimpleName()
                );
            }

            // 2. Block Cross-Sandbox Contamination
            if (this.idGenerator != ephemeralOther.idGenerator) {
                throw new IllegalArgumentException(
                    "Sandbox mismatch: Cannot perform operations across independent EphemeralGraph instances. " +
                    "The graphs do not share the same EphemeralIdGenerator lineage."
                );
            }
        }
    }

    /**
     * Gets the graph factory.
     * @return the factory
     */
    @Override
    public Universe universe() {
        return universe;
    }

    /**
     * Flushes uncommitted property mutations (tags and attributes)
     * directly into the provided Universe engine, filtering out any
     * elements that were deleted, tombstoned, or cascade-deleted.
     * @param core the target universe to flush properties into
     */
    public void flushPropertiesTo(Universe core) {
        Objects.requireNonNull(core, "Universe cannot be null");
        if (core != this.universe) {
            throw new IllegalArgumentException("Cannot flush properties to a different Universe.");
        }

        // Intersection Filters: element must exist in core and not be tombstoned
        java.util.function.IntPredicate isNodeAlive = id ->
            id > 0 && core.hasNode(id) && !this.tombstonedNodeIds.get(id);

        java.util.function.IntPredicate isEdgeAlive = id ->
            id > 0 && core.hasEdge(id) && !this.tombstonedEdgeIds.get(id);

        // Node Properties
        pendingNodeTags.forEach((id, tags) -> {
            if (isNodeAlive.test(id)) {
                tags.forEach(t -> core.addNodeTag(id, t));
            }
        });
        removedNodeTags.forEach((id, tags) -> {
            if (isNodeAlive.test(id)) {
                tags.forEach(t -> core.removeNodeTag(id, t));
            }
        });
        pendingNodeAttributes.forEach((id, attrs) -> {
            if (isNodeAlive.test(id)) {
                attrs.forEach((k, v) -> core.setNodeAttribute(id, k, v));
            }
        });
        removedNodeAttributes.forEach((id, attrs) -> {
            if (isNodeAlive.test(id)) {
                attrs.forEach(k -> core.removeNodeAttribute(id, k));
            }
        });

        // Edge Properties
        pendingEdgeTags.forEach((id, tags) -> {
            if (isEdgeAlive.test(id)) {
                tags.forEach(t -> core.addEdgeTag(id, t));
            }
        });
        removedEdgeTags.forEach((id, tags) -> {
            if (isEdgeAlive.test(id)) {
                tags.forEach(t -> core.removeEdgeTag(id, t));
            }
        });
        pendingEdgeAttributes.forEach((id, attrs) -> {
            if (isEdgeAlive.test(id)) {
                attrs.forEach((k, v) -> core.setEdgeAttribute(id, k, v));
            }
        });
        removedEdgeAttributes.forEach((id, attrs) -> {
            if (isEdgeAlive.test(id)) {
                attrs.forEach(k -> core.removeEdgeAttribute(id, k));
            }
        });
    }

    Set<String> getPendingNodeTags(int id) { Set<String> s = this.pendingNodeTags.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputePendingNodeTags(int id) { return this.pendingNodeTags.computeIfAbsent(id, k -> new HashSet<>()); }
    Set<String> getRemovedNodeTags(int id) { Set<String> s = this.removedNodeTags.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputeRemovedNodeTags(int id) { return this.removedNodeTags.computeIfAbsent(id, k -> new HashSet<>()); }
    Map<String, AttributeValue> getPendingNodeAttributes(int id) { Map<String, AttributeValue> m = this.pendingNodeAttributes.get(id); return m != null ? m : java.util.Collections.emptyMap(); }
    Map<String, AttributeValue> getOrComputePendingNodeAttributes(int id) { return this.pendingNodeAttributes.computeIfAbsent(id, k -> new HashMap<>()); }
    Set<String> getRemovedNodeAttributes(int id) { Set<String> s = this.removedNodeAttributes.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputeRemovedNodeAttributes(int id) { return this.removedNodeAttributes.computeIfAbsent(id, k -> new HashSet<>()); }

    Set<String> getPendingEdgeTags(int id) { Set<String> s = this.pendingEdgeTags.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputePendingEdgeTags(int id) { return this.pendingEdgeTags.computeIfAbsent(id, k -> new HashSet<>()); }
    Set<String> getRemovedEdgeTags(int id) { Set<String> s = this.removedEdgeTags.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputeRemovedEdgeTags(int id) { return this.removedEdgeTags.computeIfAbsent(id, k -> new HashSet<>()); }
    Map<String, AttributeValue> getPendingEdgeAttributes(int id) { Map<String, AttributeValue> m = this.pendingEdgeAttributes.get(id); return m != null ? m : java.util.Collections.emptyMap(); }
    Map<String, AttributeValue> getOrComputePendingEdgeAttributes(int id) { return this.pendingEdgeAttributes.computeIfAbsent(id, k -> new HashMap<>()); }
    Set<String> getRemovedEdgeAttributes(int id) { Set<String> s = this.removedEdgeAttributes.get(id); return s != null ? s : java.util.Collections.emptySet(); }
    Set<String> getOrComputeRemovedEdgeAttributes(int id) { return this.removedEdgeAttributes.computeIfAbsent(id, k -> new HashSet<>()); }

    public EphemeralFactory factory() {
        return this;
    }

    /**
     * Constructs a new graph of the given nodes
     */
    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, Node... nodes) {
        this(universe, idGenerator, requireNonNullArray(nodes, "nodes cannot be null").length, 0L);
        for (Node n : nodes) { Objects.requireNonNull(n, "nodes elements cannot be null"); }
        for (Node node : nodes) {
            addNode(node);
        }
    }

    /**
     * Constructs a new graph of the given nodes
     */
    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, NodeSet nodes) {
        this(universe, idGenerator);
        Objects.requireNonNull(nodes, "nodes cannot be null");
        addAllNodes(nodes);
    }

    /**
     * Constructs a new graph of the given edges and respective edge nodes
     */
    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, Edge... edges) {
        this(universe, idGenerator, (long) requireNonNullArray(edges, "edges cannot be null").length * 2L, edges.length);
        for (Edge e : edges) { Objects.requireNonNull(e, "edges elements cannot be null"); }
        for (Edge edge : edges) {
            addEdge(edge);
        }
    }

    /**
     * Constructs a new graph of the given edges and respective edge nodes
     */
    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, EdgeSet edges) {
        this(universe, idGenerator);
        Objects.requireNonNull(edges, "edges cannot be null");
        for (Edge edge : edges) {
            addEdge(edge);
        }
    }

    /**
     * Constructs a new graph of the given edges and respective edge nodes
     */
    private EphemeralGraph(Universe universe, EphemeralIdGenerator idGenerator, NodeSet nodes, EdgeSet edges) {
        this(universe, idGenerator);
        Objects.requireNonNull(nodes, "nodes cannot be null");
        Objects.requireNonNull(edges, "edges cannot be null");
        addAllNodes(nodes);
        addAllEdges(edges);
    }

    /**
     * Gets incoming edges to node
     * @return The set of incoming edges to the given node
     * @param node the node
     */
    protected Optional<EdgeSet> getInEdgesToNode(Node node) {
        if (!isNativeNode(node)) {
            return Optional.empty();
        }
        int targetId = node.id();
        if (!isNodePresent(targetId)) {
            return Optional.empty();
        }
        EphemeralEdgeSet localIns = inEdges.get(targetId);

        if (targetId > 0) {
            int[] baselineIn = this.universe.inboundEdges(targetId);
            BitSet combinedBits = new BitSet();
            if (baselineIn != null) {
                for (int edgeId : baselineIn) {
                    if (!this.tombstonedEdgeIds.get(edgeId)) {
                        combinedBits.set(edgeId);
                    }
                }
            }
            Set<Edge> combinedLocals = new HashSet<>();
            if (localIns != null) {
                for (Edge e : localIns) {
                    combinedLocals.add(e);
                }
            }

            if (combinedBits.isEmpty() && combinedLocals.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new ShadowEdgeSet(this, new UniverseEdgeSet(this.universe, combinedBits), combinedLocals));
        }

        if (localIns == null || localIns.isEmpty()) {
            return Optional.empty();
        }
        Set<Edge> combinedLocals = new HashSet<>();
        for (Edge e : localIns) {
            combinedLocals.add(e);
        }
        return Optional.of(new ShadowEdgeSet(this, new UniverseEdgeSet(this.universe, new BitSet()), combinedLocals));
    }

    /**
     * Gets out-coming edges from node
     * @return The set of out-coming edges from the given node
     * @param node the node
     */
    protected Optional<EdgeSet> getOutEdgesFromNode(Node node) {
        if (!isNativeNode(node)) {
            return Optional.empty();
        }
        int targetId = node.id();
        if (!isNodePresent(targetId)) {
            return Optional.empty();
        }
        EphemeralEdgeSet localOuts = outEdges.get(targetId);

        if (targetId > 0) {
            int[] baselineOut = this.universe.outboundEdges(targetId);
            BitSet combinedBits = new BitSet();
            if (baselineOut != null) {
                for (int edgeId : baselineOut) {
                    if (!this.tombstonedEdgeIds.get(edgeId)) {
                        combinedBits.set(edgeId);
                    }
                }
            }
            Set<Edge> combinedLocals = new HashSet<>();
            if (localOuts != null) {
                for (Edge e : localOuts) {
                    combinedLocals.add(e);
                }
            }

            if (combinedBits.isEmpty() && combinedLocals.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new ShadowEdgeSet(this, new UniverseEdgeSet(this.universe, combinedBits), combinedLocals));
        }

        if (localOuts == null || localOuts.isEmpty()) {
            return Optional.empty();
        }
        Set<Edge> combinedLocals = new HashSet<>();
        for (Edge e : localOuts) {
            combinedLocals.add(e);
        }
        return Optional.of(new ShadowEdgeSet(this, new UniverseEdgeSet(this.universe, new BitSet()), combinedLocals));
    }

    @Override
    public Optional<Node> node(int id) {
        // 1. Check local ephemeral topology
        if (id < 0) {
            return Optional.ofNullable(nodes.get(id));
        }

        // 2. Check if the core node was deleted in this transaction
        if (id == 0 || this.tombstonedNodeIds.get(id)) {
            return Optional.empty();
        }

        // 3. Fallback to the core engine baseline
        if (this.universe.hasNode(id)) {
            return Optional.of(new ShadowNode(this, new UniverseNode(this.universe, id)));
        }

        return Optional.empty();
    }

    @Override
    public Optional<Edge> edge(int id) {
        // 1. Check local ephemeral topology
        if (id < 0) {
            return Optional.ofNullable(edges.get(id));
        }

        // 2. Check if the core edge was deleted in this transaction
        if (id == 0 || this.tombstonedEdgeIds.get(id)) {
            return Optional.empty();
        }

        // 3. Fallback to the core engine baseline
        if (this.universe.hasEdge(id)) {
            return Optional.of(new ShadowEdge(this, new UniverseEdge(this.universe, id)));
        }

        return Optional.empty();
    }

    @Override
    public boolean addNode(Node node) {
        Objects.requireNonNull(node, "node cannot be null");

        // --- 1. Handle Universe Baseline Elements ---
        if (node instanceof UniverseNode un) {
            if (un.universe() != this.universe) {
                throw new IllegalArgumentException("Cross-universe contamination: Node belongs to a different universe.");
            }
            if (!this.universe.hasNode(un.id())) {
                throw new IllegalArgumentException("UniverseNode does not exist in this Universe: " + un.id());
            }
            // If it was deleted in this transaction, resurrect it
            if (this.tombstonedNodeIds.get(un.id())) {
                this.tombstonedNodeIds.clear(un.id());
                return true;
            }
            return false;
        }

        if (node instanceof ShadowNode sn) {
            if (sn.universe() != this.universe) {
                throw new IllegalArgumentException("Cross-universe contamination: ShadowNode belongs to a different universe.");
            }
            if (!this.universe.hasNode(sn.id())) {
                throw new IllegalArgumentException("ShadowNode does not exist in this Universe: " + sn.id());
            }
            if (this.tombstonedNodeIds.get(sn.id())) {
                this.tombstonedNodeIds.clear(sn.id());
                return true;
            }
            return false;
        }

        // --- 2. Handle Local Ephemeral Elements ---
        if (!(node instanceof EphemeralNode en)) {
            throw new IllegalArgumentException("Expected EphemeralNode or UniverseNode in EphemeralGraph, got " + node.getClass().getSimpleName());
        }
        if (en.universe() != this.universe) {
            throw new IllegalArgumentException("Cross-universe contamination: EphemeralNode belongs to a different universe.");
        }
        if (en.id() >= 0) {
            throw new IllegalArgumentException("Node ID domain must be negative.");
        }

        // 3. Idempotent check (don't overwrite existing wiring)
        if (nodes.containsKey(en.id())) {
            return false;
        }

        // 4. Synchronize the 4 Pillars
        nodes.put(en.id(), en);
        outEdges.put(en.id(), new EphemeralEdgeSet());
        inEdges.put(en.id(), new EphemeralEdgeSet());
        return true;
    }

    @Override
    public boolean addEdge(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");

        // --- 1. Handle Universe Baseline Elements ---
        if (edge instanceof UniverseEdge ue) {
            if (ue.universe() != this.universe) {
                throw new IllegalArgumentException("Cross-universe contamination: Edge belongs to a different universe.");
            }
            if (!this.universe.hasEdge(ue.id())) {
                throw new IllegalArgumentException("UniverseEdge does not exist in this Universe: " + ue.id());
            }
            boolean changed = false;
            changed |= addNode(ue.from());
            changed |= addNode(ue.to());
            if (this.tombstonedEdgeIds.get(ue.id())) {
                this.tombstonedEdgeIds.clear(ue.id());
                changed = true;
            }
            return changed;
        }

        if (edge instanceof ShadowEdge se) {
            if (se.universe() != this.universe) {
                throw new IllegalArgumentException("Cross-universe contamination: ShadowEdge belongs to a different universe.");
            }
            if (!this.universe.hasEdge(se.id())) {
                throw new IllegalArgumentException("ShadowEdge does not exist in this Universe: " + se.id());
            }
            boolean changed = false;
            changed |= addNode(se.backingEdge().from());
            changed |= addNode(se.backingEdge().to());
            if (this.tombstonedEdgeIds.get(se.id())) {
                this.tombstonedEdgeIds.clear(se.id());
                changed = true;
            }
            return changed;
        }

        // --- 2. Handle Local Ephemeral Elements ---
        if (!(edge instanceof EphemeralEdge ee)) {
            throw new IllegalArgumentException("Expected EphemeralEdge or UniverseEdge in EphemeralGraph, got " + edge.getClass().getSimpleName());
        }
        if (ee.universe() != this.universe) {
            throw new IllegalArgumentException("Cross-universe contamination: EphemeralEdge belongs to a different universe.");
        }

        // Auto-vivify terminal nodes
        boolean result = false;
        result |= addNode(ee.from());
        result |= addNode(ee.to());
        result |= linkEdge(ee);
        return result;
    }

    @Override
    public boolean linkAllEdges(Collection<? extends Edge> edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        for (Edge edge : edges) {
            Objects.requireNonNull(edge, "edge set elements cannot be null");
            Edge validated = validateAndWrap(edge);
            int fromId = validated.id() > 0 ? this.universe.edgeSource(validated.id()) : validated.from().id();
            int toId = validated.id() > 0 ? this.universe.edgeTarget(validated.id()) : validated.to().id();
            if (!isNodePresent(fromId) || !isNodePresent(toId)) {
                throw new IllegalArgumentException("Source or target node is not present in the graph.");
            }
        }
        boolean result = false;
        for (Edge edge : edges) {
            result |= linkEdge(edge);
        }
        return result;
    }

    private boolean isNodePresent(int id) {
        if (id > 0) {
            // Universe Node: Must exist in the core engine AND not be deleted in this transaction
            return !this.tombstonedNodeIds.get(id) && this.universe.hasNode(id);
        }
        if (id < 0) {
            // Ephemeral Node: Must exist in the local sandbox
            return nodes.containsKey(id);
        }
        return false;
    }

    @Override
    public boolean linkEdge(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");

        Edge validated = validateAndWrap(edge);
        int targetId = validated.id();

        if (targetId > 0) {
            if (!this.universe.hasEdge(targetId)) {
                throw new IllegalArgumentException("Edge does not exist in this Universe: " + targetId);
            }
            int sourceId = this.universe.edgeSource(targetId);
            int destId = this.universe.edgeTarget(targetId);
            if (!isNodePresent(sourceId) || !isNodePresent(destId)) {
                throw new IllegalArgumentException("Source or target node is not present in the graph.");
            }
            if (this.tombstonedEdgeIds.get(targetId)) {
                this.tombstonedEdgeIds.clear(targetId);
                return true;
            }
            return false;
        } else {
            // Validate Topology Anchors
            if (!isNodePresent(validated.from().id()) || !isNodePresent(validated.to().id())) {
                throw new IllegalArgumentException("Source or target node is not present in the graph.");
            }

            // Idempotent check
            if (edges.putIfAbsent(targetId, validated) != null) {
                return false; // Edge already existed
            }

            // Wire the adjacency maps
            outEdges.computeIfAbsent(validated.from().id(), k -> new EphemeralEdgeSet()).add(validated);
            inEdges.computeIfAbsent(validated.to().id(), k -> new EphemeralEdgeSet()).add(validated);
            return true;
        }
    }

    @Override
    public boolean addAllNodes(Collection<? extends Node> nodes) {
        Objects.requireNonNull(nodes, "nodes cannot be null");
        for (Node node : nodes) {
            Objects.requireNonNull(node, "node set elements cannot be null");
            if (!isNativeNode(node)) {
                throw new IllegalArgumentException("Expected native node in EphemeralGraph, got " + node.getClass().getSimpleName());
            }
        }
        boolean result = false;
        for (Node node : nodes) {
            result |= addNode(node);
        }
        return result;
    }

    @Override
    public boolean addAllEdges(Collection<? extends Edge> edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        for (Edge edge : edges) {
            Objects.requireNonNull(edge, "edge set elements cannot be null");
            validateAndWrap(edge);
        }
        boolean result = false;
        for (Edge edge : edges) {
            result |= addEdge(edge);
        }
        return result;
    }

    private void scrubLocalIncidentEdges(int targetId) {
        EphemeralEdgeSet outSet = outEdges.remove(targetId);
        EphemeralEdgeSet inSet = inEdges.remove(targetId);

        if (outSet != null) {
            for (Edge out : outSet) {
                edges.remove(out.id());
                int toId = out.to().id();
                if (toId != targetId) {
                    EphemeralEdgeSet neighborIn = inEdges.get(toId);
                    if (neighborIn != null) {
                        neighborIn.remove(out);
                    }
                }
            }
        }

        if (inSet != null) {
            for (Edge in : inSet) {
                int fromId = in.from().id();
                if (fromId != targetId) {
                    edges.remove(in.id());
                    EphemeralEdgeSet neighborOut = outEdges.get(fromId);
                    if (neighborOut != null) {
                        neighborOut.remove(in);
                    }
                }
            }
        }
    }

    private boolean tombstoneUniverseNode(int id) {
        if (!this.universe.hasNode(id) || this.tombstonedNodeIds.get(id)) {
            return false;
        }
        this.tombstonedNodeIds.set(id);

        // Cascade tombstones to baseline Universe edges
        int[] outs = this.universe.outboundEdges(id);
        if (outs != null) {
            for (int edgeId : outs) {
                this.tombstonedEdgeIds.set(edgeId);
            }
        }
        int[] ins = this.universe.inboundEdges(id);
        if (ins != null) {
            for (int edgeId : ins) {
                this.tombstonedEdgeIds.set(edgeId);
            }
        }

        // Cascade delete any local ephemeral edges attached to this Universe node
        scrubLocalIncidentEdges(id);
        return true;
    }

    @Override
    public boolean removeNode(Node node) {
        if (node instanceof UniverseNode un) {
            if (un.universe() == this.universe) {
                return tombstoneUniverseNode(un.id());
            }
            return false;
        }
        if (node instanceof ShadowNode sn) {
            if (sn.universe() == this.universe) {
                return tombstoneUniverseNode(sn.id());
            }
            return false;
        }

        // 1. Silent Ignore
        if (!(node instanceof EphemeralNode en) || en.universe() != this.universe) {
            return false;
        }

        int targetId = en.id();

        // 2. Collapse the pillars for this ID
        if (nodes.remove(targetId) == null) {
            return false;
        }

        // 3. Cascading Teardown: Scrub Outbound & Inbound Local Edges
        scrubLocalIncidentEdges(targetId);

        return true;
    }

    @Override
    public boolean removeEdge(Edge edge) {
        if (edge instanceof UniverseEdge ue) {
            if (ue.universe() == this.universe && this.universe.hasEdge(ue.id())) {
                if (this.tombstonedEdgeIds.get(ue.id())) {
                    return false;
                }
                this.tombstonedEdgeIds.set(ue.id());
                return true;
            }
            return false;
        }
        if (edge instanceof ShadowEdge se) {
            if (se.universe() == this.universe && this.universe.hasEdge(se.id())) {
                if (this.tombstonedEdgeIds.get(se.id())) {
                    return false;
                }
                this.tombstonedEdgeIds.set(se.id());
                return true;
            }
            return false;
        }

        // 1. Silent Ignore
        if (!(edge instanceof EphemeralEdge ee) || ee.universe() != this.universe || !edges.containsKey(ee.id())) {
            return false;
        }

        // 2. Teardown
        edges.remove(ee.id());
        EphemeralEdgeSet outSet = outEdges.get(ee.from().id());
        if (outSet != null) {
            outSet.remove(ee);
        }
        EphemeralEdgeSet inSet = inEdges.get(ee.to().id());
        if (inSet != null) {
            inSet.remove(ee);
        }
        return true;
    }

    @Override
    public boolean removeAllNodes(Collection<? extends Node> nodes) {
        Objects.requireNonNull(nodes, "nodes cannot be null");
        boolean result = false;
        for (Node node : nodes) {
            Objects.requireNonNull(node, "node set elements cannot be null");
        }
        for (Node node : new ArrayList<>(nodes)) {
            result |= removeNode(node);
        }
        return result;
    }

    @Override
    public boolean removeAllEdges(Collection<? extends Edge> edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        boolean result = false;
        for (Edge edge : edges) {
            Objects.requireNonNull(edge, "edge set elements cannot be null");
        }
        for (Edge edge : new ArrayList<>(edges)) {
            result |= removeEdge(edge);
        }
        return result;
    }

    @Override
    public boolean retainAllNodes(Collection<? extends Node> nodesToKeep) {
        Objects.requireNonNull(nodesToKeep, "nodes cannot be null");
        for (Node node : nodesToKeep) {
            Objects.requireNonNull(node, "node set elements cannot be null");
        }
        boolean result = false;
        Collection<Node> toRemove = new ArrayList<>();
        for (Node node : new ArrayList<>(this.nodes())) {
            if (!nodesToKeep.contains(node)) {
                toRemove.add(node);
            }
        }
        for (Node node : toRemove) {
            result |= removeNode(node);
        }
        return result;
    }

    @Override
    public boolean retainAllEdges(Collection<? extends Edge> edgesToKeep) {
        Objects.requireNonNull(edgesToKeep, "edges cannot be null");
        for (Edge edge : edgesToKeep) {
            Objects.requireNonNull(edge, "edge set elements cannot be null");
        }
        boolean result = false;
        Collection<Edge> toRemove = new ArrayList<>();
        for (Edge edge : new ArrayList<>(this.edges())) {
            if (!edgesToKeep.contains(edge)) {
                toRemove.add(edge);
            }
        }
        for (Edge edge : toRemove) {
            result |= removeEdge(edge);
        }
        return result;
    }

    @Override
    public void clearEdges() {
        for (EphemeralEdgeSet set : inEdges.values()) {
            set.clear();
        }
        for (EphemeralEdgeSet set : outEdges.values()) {
            set.clear();
        }
        edges.clear();
        for (int id : this.universe.asGraph().edges().ids()) {
            this.tombstonedEdgeIds.set(id);
        }
        clearEdgePropertyDeltas();
    }

    @Override
    public void clear() {
        inEdges.clear();
        outEdges.clear();
        edges.clear();
        nodes.clear();
        for (int id : this.universe.asGraph().nodes().ids()) {
            this.tombstonedNodeIds.set(id);
        }
        for (int id : this.universe.asGraph().edges().ids()) {
            this.tombstonedEdgeIds.set(id);
        }
        clearPropertyDeltas();
    }

    @Override
    public NodeSet nodes() {
        return new ShadowNodeSet(this, universe.asGraph().nodes(), new HashSet<>(nodes.values()));
    }

    /**
     * Returns an unmodifiable view of the pure local nodes that have been added
     * directly into this Ephemeral transaction boundary.
     *
     * @return a pure local NodeSet
     */
    public Collection<Node> localNodes() {
        return java.util.Collections.unmodifiableCollection(nodes.values());
    }

    /**
     * Returns an unmodifiable view of the pure local edges that have been added
     * directly into this Ephemeral transaction boundary.
     *
     * @return a pure local EdgeSet
     */
    public Collection<Edge> localEdges() {
        return java.util.Collections.unmodifiableCollection(edges.values());
    }

    @Override
    public EdgeSet edges() {
        return new ShadowEdgeSet(this, universe.asGraph().edges(), new HashSet<>(edges.values()));
    }

    @Override
    public EdgeSet edges(Node node, Direction direction) {
        Objects.requireNonNull(direction, "direction cannot be null");
        if (!isNativeNode(node) || !isNodePresent(node.id())) {
            return EMPTY_EDGES;
        }
        return switch (direction) {
            case IN -> getInEdgesToNode(node).orElse(EMPTY_EDGES);
            case OUT -> getOutEdgesFromNode(node).orElse(EMPTY_EDGES);
            case BOTH -> {
                Optional<EdgeSet> ins = getInEdgesToNode(node);
                Optional<EdgeSet> outs = getOutEdgesFromNode(node);
                if (ins.isEmpty()) {
                    yield outs.orElse(EMPTY_EDGES);
                }
                if (outs.isEmpty()) {
                    yield ins.get();
                }
                yield ins.get().union(outs.get());
            }
        };
    }

    private NodeSet buildHybridNodeSet(BitSet positiveIds, Set<Node> localNodesSet) {
        if (positiveIds.isEmpty() && localNodesSet.isEmpty()) {
            return NodeSet.empty();
        }
        return new ShadowNodeSet(this, new UniverseNodeSet(this.universe, positiveIds), localNodesSet);
    }

    @Override
    public NodeSet roots() {
        BitSet positiveRoots = new BitSet();
        Set<Node> localRoots = new HashSet<>();
        for (Node n : this.nodes()) {
            if (degree(n, Direction.IN) == 0) {
                if (n.id() > 0) {
                    positiveRoots.set(n.id());
                } else {
                    localRoots.add(n);
                }
            }
        }
        return buildHybridNodeSet(positiveRoots, localRoots);
    }

    @Override
    public NodeSet leaves() {
        BitSet positiveLeaves = new BitSet();
        Set<Node> localLeaves = new HashSet<>();
        for (Node n : this.nodes()) {
            if (degree(n, Direction.OUT) == 0) {
                if (n.id() > 0) {
                    positiveLeaves.set(n.id());
                } else {
                    localLeaves.add(n);
                }
            }
        }
        return buildHybridNodeSet(positiveLeaves, localLeaves);
    }

    @Override
    public NodeSet isolated() {
        BitSet positiveIsolated = new BitSet();
        Set<Node> localIsolated = new HashSet<>();
        for (Node n : this.nodes()) {
            if (degree(n, Direction.IN) == 0 && degree(n, Direction.OUT) == 0) {
                if (n.id() > 0) {
                    positiveIsolated.set(n.id());
                } else {
                    localIsolated.add(n);
                }
            }
        }
        return buildHybridNodeSet(positiveIsolated, localIsolated);
    }

    @Override
    public NodeSet predecessors(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return predecessors(singleton(origin));
    }

    @Override
    public NodeSet predecessors(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return predecessors(origin.nodes());
    }

    @Override
    public NodeSet predecessors(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        BitSet positiveIds = new BitSet();
        Set<Node> localSet = new HashSet<>();
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            getInEdgesToNode(node).ifPresent(inEdgeSet -> {
                for (Edge edge : inEdgeSet) {
                    Node from = edge.from();
                    if (from.id() > 0) {
                        positiveIds.set(from.id());
                    } else {
                        localSet.add(from);
                    }
                }
            });
        }
        return buildHybridNodeSet(positiveIds, localSet);
    }

    @Override
    public NodeSet successors(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return successors(singleton(origin));
    }

    @Override
    public NodeSet successors(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return successors(origin.nodes());
    }

    @Override
    public NodeSet successors(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        BitSet positiveIds = new BitSet();
        Set<Node> localSet = new HashSet<>();
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            getOutEdgesFromNode(node).ifPresent(outEdgeSet -> {
                for (Edge edge : outEdgeSet) {
                    Node to = edge.to();
                    if (to.id() > 0) {
                        positiveIds.set(to.id());
                    } else {
                        localSet.add(to);
                    }
                }
            });
        }
        return buildHybridNodeSet(positiveIds, localSet);
    }

    @Override
    public Graph forwardStep(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return forwardStep(singleton(origin));
    }

    private void forwardStepCore(NodeSet origin, EphemeralGraph result) {
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            if (!isNativeNode(node) || !isNodePresent(node.id())) {
                continue;
            }
            result.addNode(node);
            getOutEdgesFromNode(node).ifPresent(outEdgeSet -> {
                for (Edge edge : outEdgeSet) {
                    result.addNode(edge.from());
                    result.addNode(edge.to());
                    result.addEdge(edge);
                }
            });
        }
    }

    @Override
    public Graph forwardStep(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        validateLineage(origin);
        return forwardStep(origin.nodes());
    }

    @Override
    public Graph forwardStep(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        EphemeralGraph result = createEmptySubgraph();
        forwardStepCore(origin, result);
        return result;
    }

    @Override
    public Graph reverseStep(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return reverseStep(singleton(origin));
    }

    private void reverseStepCore(NodeSet origin, EphemeralGraph result) {
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            if (!isNativeNode(node) || !isNodePresent(node.id())) {
                continue;
            }
            result.addNode(node);
            getInEdgesToNode(node).ifPresent(inEdgeSet -> {
                for (Edge edge : inEdgeSet) {
                    result.addNode(edge.from());
                    result.addNode(edge.to());
                    result.addEdge(edge);
                }
            });
        }
    }

    @Override
    public Graph reverseStep(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        validateLineage(origin);
        return reverseStep(origin.nodes());
    }

    @Override
    public Graph reverseStep(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        EphemeralGraph result = createEmptySubgraph();
        reverseStepCore(origin, result);
        return result;
    }

    private EphemeralGraph createCopy() {
        // 1. Copy the local topological deltas
        EphemeralGraph copy = new EphemeralGraph(
            this.universe,
            this.idGenerator,
            new EphemeralNodeSet(this.localNodes()),
            new EphemeralEdgeSet(this.localEdges())
        );

        // 2. Clone the Tombstones
        copy.tombstonedNodeIds.or(this.tombstonedNodeIds);
        copy.tombstonedEdgeIds.or(this.tombstonedEdgeIds);

        // 3. Deep Copy Property Deltas
        copyPropertyDeltasTo(copy);

        return copy;
    }

    @Override
    public Graph union(Node node) {
        Objects.requireNonNull(node, "node cannot be null");
        Graph union = createCopy();
        union.addNode(node);
        return union;
    }

    @Override
    public Graph union(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");
        Graph union = createCopy();
        union.addEdge(edge);
        return union;
    }

    private Optional<Long> topologicalVolume(Graph g) {
        if (g.nodes().isSizeKnown() && g.edges().isSizeKnown()) {
            return Optional.of((long) g.nodes().size() + (long) g.edges().size());
        }
        return Optional.empty();
    }

    @Override
    public Graph union(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        validateLineage(graph);

        Optional<Long> thisVol = topologicalVolume(this);
        Optional<Long> otherVol = topologicalVolume(graph);
        if (thisVol.isPresent() && otherVol.isPresent() && thisVol.get() < otherVol.get()) {
            return graph.union(this);
        }

        Graph union = createCopy();
        union.addAllNodes(graph.nodes());
        union.addAllEdges(graph.edges());
        return union;
    }

    @Override
    public Graph difference(Node node) {
        Objects.requireNonNull(node, "node cannot be null");
        Graph difference = createCopy();
        difference.removeNode(node);
        return difference;
    }

    @Override
    public Graph difference(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");
        Graph difference = createCopy();

        for (Edge e : new ArrayList<>(difference.edges())) {
            if (e.equals(edge)) {
                difference.removeEdge(e);
            }
        }

        for (Node n : new ArrayList<>(difference.nodes())) {
            if (n.equals(edge.from()) || n.equals(edge.to())) {
                difference.removeNode(n);
            }
        }

        return difference;
    }

    @Override
    public Graph difference(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        validateLineage(graph);
        Graph difference = createCopy();
        if (difference.nodes().isEmpty()) {
            return difference;
        }
        for (Node node : graph.nodes()) {
            difference.removeNode(node);
        }
        difference.removeAllEdges(graph.edges());
        return difference;
    }

    @Override
    public Graph differenceEdges(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");
        Graph difference = createCopy();

        for (Edge e : new ArrayList<>(difference.edges())) {
            if (e.equals(edge)) {
                difference.removeEdge(e);
            }
        }

        return difference;
    }

    @Override
    public Graph differenceEdges(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        validateLineage(graph);
        Graph difference = createCopy();
        if (difference.edges().isEmpty()) {
            return difference;
        }
        difference.removeAllEdges(graph.edges());
        return difference;
    }

    @Override
    public Graph intersection(Node node) {
        Objects.requireNonNull(node, "node cannot be null");
        Graph intersection = createCopy();

        for (Edge e : new ArrayList<>(intersection.edges())) {
            intersection.removeEdge(e);
        }

        for (Node n : new ArrayList<>(intersection.nodes())) {
            if (!n.equals(node)) {
                intersection.removeNode(n);
            }
        }

        return intersection;
    }

    @Override
    public Graph intersection(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");

        // 1. Start with an exact replica of the current transaction state
        Graph intersection = createCopy();

        // 2. Tombstone all edges that are NOT the target edge
        for (Edge e : new ArrayList<>(intersection.edges())) {
            if (!e.equals(edge)) {
                intersection.removeEdge(e);
            }
        }

        // 3. Tombstone all nodes that are NOT the terminal nodes of the edge
        for (Node n : new ArrayList<>(intersection.nodes())) {
            if (!n.equals(edge.from()) && !n.equals(edge.to())) {
                intersection.removeNode(n);
            }
        }

        return intersection;
    }

    @Override
    public Graph intersection(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        validateLineage(graph);

        Optional<Long> thisVol = topologicalVolume(this);
        Optional<Long> otherVol = topologicalVolume(graph);
        if (thisVol.isPresent() && otherVol.isPresent() && thisVol.get() > otherVol.get()) {
            return graph.intersection(this);
        }

        Graph intersection = createCopy();
        if (intersection.nodes().isEmpty()) {
            return intersection;
        }
        intersection.retainAllNodes(graph.nodes());
        intersection.retainAllEdges(graph.edges());
        return intersection;
    }

    @Override
    public Graph betweenStep(Node from, Node to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        return betweenStep(singleton(from), singleton(to));
    }

    @Override
    public Graph betweenStep(Graph from, Graph to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        validateLineage(from, to);
        return betweenStep(from.nodes(), to.nodes());
    }

    @Override
    public Graph betweenStep(NodeSet from, NodeSet to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        if (from.isEmpty() || to.isEmpty()) {
            return createEmptySubgraph();
        }
        Graph forward = forwardStep(from);
        if (forward.nodes().isEmpty()) {
            return createEmptySubgraph();
        }
        Graph reverse = reverseStep(to);
        if (reverse.nodes().isEmpty()) {
            return createEmptySubgraph();
        }
        return forward.intersection(reverse);
    }

    @Override
    public Graph between(Node from, Node to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        return between(singleton(from), singleton(to));
    }

    @Override
    public Graph between(Graph from, Graph to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        validateLineage(from, to);
        return between(from.nodes(), to.nodes());
    }

    @Override
    public Graph between(NodeSet from, NodeSet to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        if (from.isEmpty() || to.isEmpty()) {
            return createEmptySubgraph();
        }
        Graph forward = forward(from);
        if (forward.nodes().isEmpty()) {
            return createEmptySubgraph();
        }
        Graph reverse = reverse(to);
        if (reverse.nodes().isEmpty()) {
            return createEmptySubgraph();
        }
        return forward.intersection(reverse);
    }

    @Override
    public Graph forward(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return forward(singleton(origin));
    }

    private void forwardCore(NodeSet origin, EphemeralGraph result) {
        ArrayDeque<Node> frontier = new ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            if (isNativeNode(node) && isNodePresent(node.id()) && visited.add(node.id())) {
                result.addNode(node);
                frontier.add(node);
            }
        }
        while (!frontier.isEmpty()) {
            Node next = frontier.poll();
            getOutEdgesFromNode(next).ifPresent(outEdgeSet -> {
                for (Edge edge : outEdgeSet) {
                    Node target = edge.to();
                    if (visited.add(target.id())) {
                        result.addNode(target);
                        frontier.add(target);
                    }
                    result.addEdge(edge);
                }
            });
        }
    }

    @Override
    public Graph forward(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        validateLineage(origin);
        return forward(origin.nodes());
    }

    @Override
    public Graph forward(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        EphemeralGraph result = createEmptySubgraph();
        forwardCore(origin, result);
        return result;
    }

    @Override
    public Graph reverse(Node origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        return reverse(singleton(origin));
    }

    private void reverseCore(NodeSet origin, EphemeralGraph result) {
        ArrayDeque<Node> frontier = new ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();
        for (Node node : origin) {
            Objects.requireNonNull(node, "origin elements cannot be null");
            if (isNativeNode(node) && isNodePresent(node.id()) && visited.add(node.id())) {
                result.addNode(node);
                frontier.add(node);
            }
        }
        while (!frontier.isEmpty()) {
            Node next = frontier.poll();
            getInEdgesToNode(next).ifPresent(inEdgeSet -> {
                for (Edge edge : inEdgeSet) {
                    Node source = edge.from();
                    if (visited.add(source.id())) {
                        result.addNode(source);
                        frontier.add(source);
                    }
                    result.addEdge(edge);
                }
            });
        }
    }

    @Override
    public Graph reverse(Graph origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        validateLineage(origin);
        return reverse(origin.nodes());
    }

    @Override
    public Graph reverse(NodeSet origin) {
        Objects.requireNonNull(origin, "origin cannot be null");
        EphemeralGraph result = createEmptySubgraph();
        reverseCore(origin, result);
        return result;
    }

    @Override
    public Graph induce(Edge edge) {
        Objects.requireNonNull(edge, "edge cannot be null");
        return induce(singleton(edge));
    }

    @Override
    public Graph induce(Graph graph) {
        Objects.requireNonNull(graph, "graph cannot be null");
        return induce(graph.edges());
    }

    @Override
    public Graph induce(EdgeSet edges) {
        Objects.requireNonNull(edges, "edges cannot be null");
        Graph result = createCopy();
        NodeSet resultNodes = result.nodes();
        for (Edge edge : edges) {
            Objects.requireNonNull(edge, "edges elements cannot be null");
            if (resultNodes.contains(edge.from()) && resultNodes.contains(edge.to())) {
                result.addEdge(edge);
            }
        }
        return result;
    }

    @Override
    public NodeSet singleton(Node node) {
        return new EphemeralImmutableSingletonNodeSet(node);
    }

    @Override
    public EphemeralNode createNode() {
        return new EphemeralNode(this.universe, idGenerator.createNodeId());
    }

    @Override
    public EdgeSet singleton(Edge edge) {
        return new EphemeralImmutableSingletonEdgeSet(edge);
    }

    private boolean isNativeNode(Node node) {
        if (node instanceof EphemeralNode en) {
            return en.universe() == this.universe;
        }
        if (node instanceof UniverseNode un) {
            return un.universe() == this.universe;
        }
        if (node instanceof ShadowNode sn) {
            return sn.universe() == this.universe;
        }
        return false;
    }

    @Override
    public EphemeralEdge createEdge(Node source, Node target) {
        if (!isNativeNode(source)) {
            throw new IllegalArgumentException("Source node is not native to EphemeralGraph.");
        }
        if (!isNativeNode(target)) {
            throw new IllegalArgumentException("Target node is not native to EphemeralGraph.");
        }
        return new EphemeralEdge(this.universe, idGenerator.createEdgeId(), source, target);
    }

    @Override
    public boolean adjacent(Node source, Node target) {
        if (!isNativeNode(source) || !isNodePresent(source.id())) { return false; }
        if (!isNativeNode(target) || !isNodePresent(target.id())) { return false; }

        Optional<EdgeSet> out = getOutEdgesFromNode(source);
        if (out.isEmpty()) { return false; }

        for (Edge e : out.get()) {
            if (e.to().equals(target)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public EdgeSet edges(Node source, Node target) {
        if (!isNativeNode(source) || !isNodePresent(source.id())) { return EMPTY_EDGES; }
        if (!isNativeNode(target) || !isNodePresent(target.id())) { return EMPTY_EDGES; }

        Optional<EdgeSet> out = getOutEdgesFromNode(source);
        if (out.isEmpty()) { return EMPTY_EDGES; }

        BitSet positiveIds = new BitSet();
        Set<Edge> localEdgesSet = new HashSet<>();
        for (Edge e : out.get()) {
            if (e.to().equals(target)) {
                if (e.id() > 0) {
                    positiveIds.set(e.id());
                } else {
                    localEdgesSet.add(e);
                }
            }
        }
        if (positiveIds.isEmpty() && localEdgesSet.isEmpty()) {
            return EMPTY_EDGES;
        }
        return new ShadowEdgeSet(this, new UniverseEdgeSet(this.universe, positiveIds), localEdgesSet).toImmutable();
    }

    @Override
    public int degree(Node node, Direction direction) {
        Objects.requireNonNull(node, "node cannot be null");
        Objects.requireNonNull(direction, "direction cannot be null");

        if (!isNativeNode(node) || !isNodePresent(node.id())) {
            return 0;
        }

        int count = 0;

        // 1. Count local ephemeral edge occurrences
        if (direction == Direction.OUT || direction == Direction.BOTH) {
            EphemeralEdgeSet outs = outEdges.get(node.id());
            if (outs != null) {
                count += outs.size();
            }
        }
        if (direction == Direction.IN || direction == Direction.BOTH) {
            EphemeralEdgeSet ins = inEdges.get(node.id());
            if (ins != null) {
                count += ins.size();
            }
        }

        // 2. Count Universe baseline edge occurrences (respecting transaction tombstones)
        if (node.id() > 0) {
            if (direction == Direction.OUT || direction == Direction.BOTH) {
                int[] universeOut = universe.outboundEdges(node.id());
                if (universeOut != null) {
                    for (int edgeId : universeOut) {
                        if (!tombstonedEdgeIds.get(edgeId)) {
                            count++;
                        }
                    }
                }
            }
            if (direction == Direction.IN || direction == Direction.BOTH) {
                int[] universeIn = universe.inboundEdges(node.id());
                if (universeIn != null) {
                    for (int edgeId : universeIn) {
                        if (!tombstonedEdgeIds.get(edgeId)) {
                            count++;
                        }
                    }
                }
            }
        }

        return count;
    }

}

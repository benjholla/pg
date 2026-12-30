package dev.chpg.pg.multiverse.universe;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.multiverse.MultiverseIdGenerator;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Map;
import java.util.HashMap;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Central Registry and stateful columnar storage engine for a pg-multiverse instance.
 */
public final class Universe {

    private final int universeId;
    private final UniverseIdGenerator idGenerator;

    // Initial capacity for all columnar arrays
    private static final int INITIAL_CAPACITY = 1024;

    private final BitSet activeNodes = new BitSet();
    private final BitSet activeEdges = new BitSet();

    // =========================================================================
    // TOPOLOGY ARRAYS (STRUCTURAL COLUMNAR STORAGE)
    // =========================================================================
    // Array index = Edge ID | Array value = Node ID
    private int[] edgeSources = new int[INITIAL_CAPACITY];
    private int[] edgeTargets = new int[INITIAL_CAPACITY];

    // =========================================================================
    // ADJACENCY MATRICES (STRUCTURAL COLUMNAR STORAGE)
    // =========================================================================
    // Node ID -> Array of Edge IDs
    private int[][] nodeOutEdges = new int[INITIAL_CAPACITY][];
    private int[][] nodeInEdges = new int[INITIAL_CAPACITY][];

    // =========================================================================
    // PROPERTY COLUMNAR STORAGE
    // =========================================================================
    private final Map<String, BitSet> columnarNodeTags = new ConcurrentHashMap<>();
    private final Map<String, BitSet> columnarEdgeTags = new ConcurrentHashMap<>();

    private final Map<String, AttributeValue[]> columnarNodeAttributes = new ConcurrentHashMap<>();
    private final Map<String, AttributeValue[]> columnarEdgeAttributes = new ConcurrentHashMap<>();

    /**
     * Instantiates a completely isolated Universe with its own ID space and modCount.
     */
    public Universe() {
        this.universeId = MultiverseIdGenerator.INSTANCE.createUniverseId();
        this.idGenerator = new UniverseIdGenerator();
    }

    /**
     * Optional constructor if you need to inject a specifically configured generator.
     *
     * @param idGenerator the ID generator to inject
     */
    public Universe(UniverseIdGenerator idGenerator) {
        this.universeId = MultiverseIdGenerator.INSTANCE.createUniverseId();
        this.idGenerator = Objects.requireNonNull(idGenerator, "IdGenerator cannot be null");
    }

    // =========================================================================
    // 1. IDENTITY & CONCURRENCY DELEGATION
    // =========================================================================

    /**
     * Exposes the isolated ID generator for this specific Universe instance.
     *
     * @return the isolated ID generator
     */
    public UniverseIdGenerator idGenerator() {
        return this.idGenerator;
    }

    /**
     * Returns the globally unique ID of this Universe.
     *
     * @return the unique integer universe ID
     */
    public int universeId() {
        return this.universeId;
    }

    /**
     * Returns the current modification count of this Universe.
     * Iterators and Flyweight Sets must snapshot this value upon creation and
     * validate against it during iteration to provide fail-fast concurrency.
     *
     * @return the current modification count
     */
    public long modCount() {
        return this.idGenerator.getModCount();
    }

    /**
     * Increments the Universe modification count.
     * Must be called whenever topology or global BitSet properties are altered.
     *
     * @return the incremented modification count
     */
    public long incrementModCount() {
        return this.idGenerator.incrementAndGetModCount();
    }

    // =========================================================================
    // STRUCTURAL TOPOLOGY ENGINE
    // =========================================================================

    private void ensureTopologyCapacity(int nodeId, int edgeId) {
        // Resize edge definition arrays
        if (edgeId >= edgeSources.length) {
            int newCap = Math.max(edgeSources.length * 2, edgeId + 1);
            edgeSources = Arrays.copyOf(edgeSources, newCap);
            edgeTargets = Arrays.copyOf(edgeTargets, newCap);
        }
        // Resize adjacency matrix outer arrays
        if (nodeId >= nodeOutEdges.length) {
            int newCap = Math.max(nodeOutEdges.length * 2, nodeId + 1);
            nodeOutEdges = Arrays.copyOf(nodeOutEdges, newCap);
            nodeInEdges = Arrays.copyOf(nodeInEdges, newCap);
        }
    }

    private int[] appendEdgeId(int[] currentArray, int edgeId) {
        if (currentArray == null) {
            return new int[]{edgeId};
        }
        int len = currentArray.length;
        int[] newArray = Arrays.copyOf(currentArray, len + 1);
        newArray[len] = edgeId;
        return newArray;
    }

    /**
     * Performs a fast, zero-boxing array splice to remove an edge ID from a node's adjacency matrix.
     *
     * @param currentArray the current adjacency array
     * @param edgeId the edge ID to remove
     * @return the new array with the edge ID removed, or null if the array becomes empty
     */
    private int[] removeEdgeId(int[] currentArray, int edgeId) {
        if (currentArray == null) { return null; }

        int len = currentArray.length;
        int targetIndex = -1;
        for (int i = 0; i < len; i++) {
            if (currentArray[i] == edgeId) {
                targetIndex = i;
                break;
            }
        }

        if (targetIndex == -1) { return currentArray; }
        if (len == 1) { return null; }

        int[] newArray = new int[len - 1];
        System.arraycopy(currentArray, 0, newArray, 0, targetIndex);
        System.arraycopy(currentArray, targetIndex + 1, newArray, targetIndex, len - targetIndex - 1);
        return newArray;
    }

    /**
     * Wires an edge into the structural topology.
     * Called exclusively by the engine when a new edge is allocated.
     *
     * @param edgeId the primitive ID of the edge
     * @param sourceId the source node ID
     * @param targetId the target node ID
     */
    public void wireEdge(int edgeId, int sourceId, int targetId) {
        if (edgeId <= 0 || sourceId <= 0 || targetId <= 0) {
            throw new IllegalArgumentException("Universe IDs must be strictly positive.");
        }
        ensureTopologyCapacity(Math.max(sourceId, targetId), edgeId);

        // 1. Define the edge endpoints
        this.edgeSources[edgeId] = sourceId;
        this.edgeTargets[edgeId] = targetId;

        // 2. Wire the Adjacency Matrices
        this.nodeOutEdges[sourceId] = appendEdgeId(this.nodeOutEdges[sourceId], edgeId);
        this.nodeInEdges[targetId] = appendEdgeId(this.nodeInEdges[targetId], edgeId);

        incrementModCount();
    }

    /**
     * Returns an exact-sized array of outbound edge IDs for the given node, or null.
     *
     * @param nodeId the node ID
     * @return an exact-sized array of outbound edge IDs
     */
    public int[] outboundEdges(int nodeId) {
        if (nodeId <= 0 || nodeId >= this.nodeOutEdges.length) { return null; }
        return this.nodeOutEdges[nodeId];
    }

    /**
     * Returns an exact-sized array of inbound edge IDs for the given node, or null.
     *
     * @param nodeId the node ID
     * @return an exact-sized array of inbound edge IDs
     */
    public int[] inboundEdges(int nodeId) {
        if (nodeId <= 0 || nodeId >= this.nodeInEdges.length) { return null; }
        return this.nodeInEdges[nodeId];
    }

    // =========================================================================
    // STRUCTURAL TOPOLOGY METHODS
    // =========================================================================

    /**
     * Checks if a node ID is currently active in the structural topology.
     *
     * @param nodeId the node ID
     * @return true if active, false if deleted or never existed
     */
    public boolean hasNode(int nodeId) {
        return nodeId > 0 && activeNodes.get(nodeId);
    }

    /**
     * Checks if an edge ID is currently active in the structural topology.
     *
     * @param edgeId the edge ID
     * @return true if active, false if deleted or never existed
     */
    public boolean hasEdge(int edgeId) {
        return edgeId > 0 && activeEdges.get(edgeId);
    }

    /**
     * Removes a node from the structural topology, cascading deletions to all connected edges,
     * masks it from the active topology, and clears properties and adjacency references to prevent memory leaks.
     *
     * @param nodeId the primitive ID of the node to remove
     * @return true if the node was removed, false if it was already dead or did not exist
     */
    public boolean removeNode(int nodeId) {
        if (nodeId <= 0 || !activeNodes.get(nodeId)) {
            return false;
        }

        // 1. Cascade deletions to all connected edges (Inbound and Outbound)
        if (nodeId < nodeOutEdges.length && nodeOutEdges[nodeId] != null) {
            int[] outs = Arrays.copyOf(nodeOutEdges[nodeId], nodeOutEdges[nodeId].length);
            for (int edgeId : outs) {
                removeEdge(edgeId);
            }
        }

        if (nodeId < nodeInEdges.length && nodeInEdges[nodeId] != null) {
            int[] ins = Arrays.copyOf(nodeInEdges[nodeId], nodeInEdges[nodeId].length);
            for (int edgeId : ins) {
                removeEdge(edgeId);
            }
        }

        // 2. Mask from active topology
        activeNodes.clear(nodeId);

        // 3. Clear properties and free adjacency array references
        clearNodeTags(nodeId);
        clearNodeAttributes(nodeId);

        if (nodeId < nodeOutEdges.length) { nodeOutEdges[nodeId] = null; }
        if (nodeId < nodeInEdges.length) { nodeInEdges[nodeId] = null; }

        incrementModCount();
        return true;
    }

    /**
     * Removes an edge from the structural topology, severs adjacency wires,
     * and clears properties to prevent memory leaks.
     *
     * @param edgeId the primitive ID of the edge to remove
     * @return true if the edge was removed, false if it was already dead or did not exist
     */
    public boolean removeEdge(int edgeId) {
        if (edgeId <= 0 || !activeEdges.get(edgeId)) {
            return false; // Already dead or never existed
        }

        // 1. Mask from active topology
        activeEdges.clear(edgeId);

        // 2. Sever the Adjacency Matrix wires
        int sourceId = edgeSources[edgeId];
        int targetId = edgeTargets[edgeId];

        if (sourceId > 0 && sourceId < nodeOutEdges.length) {
            nodeOutEdges[sourceId] = removeEdgeId(nodeOutEdges[sourceId], edgeId);
        }
        if (targetId > 0 && targetId < nodeInEdges.length) {
            nodeInEdges[targetId] = removeEdgeId(nodeInEdges[targetId], edgeId);
        }

        // 3. Clear properties to prevent memory leaks
        clearEdgeTags(edgeId);
        clearEdgeAttributes(edgeId);

        incrementModCount();
        return true;
    }

    /**
     * Resolves the source node ID for a given edge.
     *
     * @param edgeId the primitive ID of the edge
     * @return the source node ID
     */
    public int edgeSource(int edgeId) {
        if (edgeId <= 0 || edgeId >= this.edgeSources.length || this.edgeSources[edgeId] <= 0) {
            throw new IllegalArgumentException("Edge ID is invalid or unallocated: " + edgeId);
        }
        return this.edgeSources[edgeId];
    }

    /**
     * Resolves the target node ID for a given edge.
     *
     * @param edgeId the primitive ID of the edge
     * @return the target node ID
     */
    public int edgeTarget(int edgeId) {
        if (edgeId <= 0 || edgeId >= this.edgeTargets.length || this.edgeTargets[edgeId] <= 0) {
            throw new IllegalArgumentException("Edge ID is invalid or unallocated: " + edgeId);
        }
        return this.edgeTargets[edgeId];
    }

    // =========================================================================
    // 2. GRAPH VIEWS & TRANSACTIONAL PROMOTION
    // =========================================================================

    /**
     * Creates a read-optimized UniverseGraph from this universe.
     *
     * @return A read-optimized, BitSet-backed view of the topology.
     */
    public UniverseGraph asGraph() {
        return new UniverseGraph(this, (BitSet) this.activeNodes.clone(), (BitSet) this.activeEdges.clone());
    }

    /**
     * Promotes a write-optimized EphemeralGraph into a read-optimized UniverseGraph.
     * Deep-clones state, translates negative IDs to positive IDs, rewires topology,
     * and resets the ephemeral sandbox deltas.
     *
     * @param ephemeralGraph The sandbox graph to promote and reset.
     * @return A read-optimized, BitSet-backed view of the promoted topology.
     */
    public UniverseGraph promote(EphemeralGraph ephemeralGraph) {
        Objects.requireNonNull(ephemeralGraph, "EphemeralGraph cannot be null");
        if (ephemeralGraph.universe() != this) {
            throw new IllegalArgumentException("Cannot promote an EphemeralGraph belonging to a different Universe.");
        }

        // Local translation map: Ephemeral ID (Negative) -> Universe ID (Positive)
        Map<Integer, Integer> nodeTranslationMap = new HashMap<>();
        boolean addedNewNodes = false;

        // --- PHASE 1: DELETIONS (TOMBSTONES) ---
        // Process edge deletes first to minimize redundant cascading when nodes are deleted
        BitSet deadEdges = ephemeralGraph.getTombstonedEdgeIds();
        for (int i = deadEdges.nextSetBit(0); i >= 0; i = deadEdges.nextSetBit(i + 1)) {
            this.removeEdge(i);
        }

        BitSet deadNodes = ephemeralGraph.getTombstonedNodeIds();
        for (int i = deadNodes.nextSetBit(0); i >= 0; i = deadNodes.nextSetBit(i + 1)) {
            this.removeNode(i);
        }

        // --- PHASE 2: UPDATES (EXISTING ELEMENT MUTATIONS) ---
        ephemeralGraph.flushPropertiesTo(this);

        // --- PHASE 3: INSERTIONS (BRAND NEW TOPOLOGY) ---
        // Iterate ONLY over localNodes() to avoid re-ingesting the entire Universe baseline
        for (Node node : ephemeralGraph.localNodes()) {
            int newId = this.idGenerator.createNodeId();
            nodeTranslationMap.put(node.id(), newId);
            this.activeNodes.set(newId);
            addedNewNodes = true;

            for (String tag : node.tags()) {
                this.addNodeTag(newId, tag);
            }
            for (Map.Entry<String, AttributeValue> entry : node.attributes().entrySet()) {
                this.setNodeAttribute(newId, entry.getKey(), entry.getValue());
            }
        }

        // Iterate ONLY over localEdges()
        for (Edge edge : ephemeralGraph.localEdges()) {
            int fromId = edge.from().id();
            int toId = edge.to().id();

            Integer uSourceId = fromId < 0 ? nodeTranslationMap.get(fromId) : (this.hasNode(fromId) ? fromId : null);
            Integer uTargetId = toId < 0 ? nodeTranslationMap.get(toId) : (this.hasNode(toId) ? toId : null);

            if (uSourceId == null || uTargetId == null) {
                throw new IllegalStateException("EphemeralGraph topology invariant violated: Edge references missing or deleted endpoint.");
            }

            int newEdgeId = this.idGenerator.createEdgeId();
            this.activeEdges.set(newEdgeId);
            this.wireEdge(newEdgeId, uSourceId, uTargetId);

            for (String tag : edge.tags()) {
                this.addEdgeTag(newEdgeId, tag);
            }
            for (Map.Entry<String, AttributeValue> entry : edge.attributes().entrySet()) {
                this.setEdgeAttribute(newEdgeId, entry.getKey(), entry.getValue());
            }
        }

        // --- PHASE 4: RESET SANDBOX DELTAS ---
        ephemeralGraph.resetDeltas();
        if (addedNewNodes) {
            incrementModCount();
        }

        // Return a fresh view tied to the newly updated global active sets
        return new UniverseGraph(this, (BitSet) this.activeNodes.clone(), (BitSet) this.activeEdges.clone());
    }

    @Override
    public String toString() {
        return "Universe[id=" + this.universeId +
               ", allocatedNodes=" + this.idGenerator.allocatedNodeCount() +
               ", allocatedEdges=" + this.idGenerator.allocatedEdgeCount() + "]";
    }

    // =========================================================================
    // NODE TAG ENGINE
    // =========================================================================

    /**
     * Returns the number of tags on a node.
     *
     * @param nodeId the node ID
     * @return the number of tags
     */
    public int nodeTagCount(int nodeId) {
        if (nodeId <= 0) { return 0; }
        int count = 0;
        for (BitSet bits : columnarNodeTags.values()) {
            if (bits.get(nodeId)) { count++; }
        }
        return count;
    }

    /**
     * Checks if a node has a specific tag.
     *
     * @param nodeId the node ID
     * @param tag the tag
     * @return true if the node has the tag, false otherwise
     */
    public boolean hasNodeTag(int nodeId, String tag) {
        if (nodeId <= 0 || tag == null) { return false; }
        BitSet bits = columnarNodeTags.get(tag);
        return bits != null && bits.get(nodeId);
    }

    /**
     * Adds a tag to a node.
     *
     * @param nodeId the node ID
     * @param tag the tag
     * @return true if the tag was added, false if it already existed
     */
    public boolean addNodeTag(int nodeId, String tag) {
        Objects.requireNonNull(tag, "Tag cannot be null");
        if (nodeId <= 0) {
            throw new IllegalArgumentException("Node ID must be strictly positive: " + nodeId);
        }
        BitSet bits = columnarNodeTags.computeIfAbsent(tag, k -> new BitSet());
        if (bits.get(nodeId)) { return false; }
        bits.set(nodeId);
        incrementModCount();
        return true;
    }

    /**
     * Removes a tag from a node.
     *
     * @param nodeId the node ID
     * @param tag the tag
     * @return true if the tag was removed, false if it did not exist
     */
    public boolean removeNodeTag(int nodeId, String tag) {
        if (nodeId <= 0 || tag == null) { return false; }
        BitSet bits = columnarNodeTags.get(tag);
        if (bits == null || !bits.get(nodeId)) { return false; }
        bits.clear(nodeId);
        incrementModCount();
        return true;
    }

    /**
     * Clears all tags from a node.
     *
     * @param nodeId the node ID
     */
    public void clearNodeTags(int nodeId) {
        if (nodeId <= 0) { return; }
        boolean modified = false;
        for (BitSet bits : columnarNodeTags.values()) {
            if (bits.get(nodeId)) {
                bits.clear(nodeId);
                modified = true;
            }
        }
        if (modified) { incrementModCount(); }
    }

    /**
     * Returns an iterator over the tags of a node.
     *
     * @param nodeId the node ID
     * @return an iterator over the tags
     */
    public Iterator<String> nodeTagsIterator(int nodeId) {
        return new Iterator<String>() {
            private long expectedModCount = modCount();
            private final Iterator<Map.Entry<String, BitSet>> internal = columnarNodeTags.entrySet().iterator();
            private String nextTag = null;
            private String lastReturnedTag = null;

            private void checkForComodification() {
                if (modCount() != expectedModCount) {
                    throw new java.util.ConcurrentModificationException("Universe engine was modified during node tags iteration.");
                }
            }

            private void advance() {
                if (nodeId <= 0) { return; }
                while (nextTag == null && internal.hasNext()) {
                    Map.Entry<String, BitSet> entry = internal.next();
                    if (entry.getValue().get(nodeId)) {
                        nextTag = entry.getKey();
                    }
                }
            }

            @Override public boolean hasNext() {
                checkForComodification();
                if (nextTag == null) { advance(); }
                return nextTag != null;
            }

            @Override public String next() {
                checkForComodification();
                if (!hasNext()) { throw new NoSuchElementException(); }
                lastReturnedTag = nextTag;
                nextTag = null;
                return lastReturnedTag;
            }

            @Override public void remove() {
                checkForComodification();
                if (lastReturnedTag == null) {
                    throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                }
                removeNodeTag(nodeId, lastReturnedTag);
                lastReturnedTag = null;
                expectedModCount = modCount();
            }
        };
    }

    // =========================================================================
    // NODE ATTRIBUTE ENGINE
    // =========================================================================

    private void ensureNodeAttributeCapacity(String key, int requiredIndex) {
        columnarNodeAttributes.compute(key, (k, arr) -> {
            if (arr == null) { return new AttributeValue[Math.max(INITIAL_CAPACITY, requiredIndex + 1)]; }
            if (requiredIndex >= arr.length) {
                int newCapacity = Math.max(arr.length * 2, requiredIndex + 1);
                return Arrays.copyOf(arr, newCapacity);
            }
            return arr;
        });
    }

    /**
     * Returns the number of attributes on a node.
     *
     * @param nodeId the node ID
     * @return the number of attributes
     */
    public int nodeAttributeCount(int nodeId) {
        if (nodeId <= 0) { return 0; }
        int count = 0;
        for (AttributeValue[] arr : columnarNodeAttributes.values()) {
            if (nodeId < arr.length && arr[nodeId] != null) { count++; }
        }
        return count;
    }

    /**
     * Checks if a node has a specific attribute.
     *
     * @param nodeId the node ID
     * @param key the attribute key
     * @return true if the node has the attribute, false otherwise
     */
    public boolean hasNodeAttribute(int nodeId, String key) {
        if (nodeId <= 0 || key == null) { return false; }
        AttributeValue[] arr = columnarNodeAttributes.get(key);
        return arr != null && nodeId < arr.length && arr[nodeId] != null;
    }

    /**
     * Gets an attribute from a node.
     *
     * @param nodeId the node ID
     * @param key the attribute key
     * @return the attribute value, or null if not found
     */
    public AttributeValue getNodeAttribute(int nodeId, String key) {
        if (nodeId <= 0 || key == null) { return null; }
        AttributeValue[] arr = columnarNodeAttributes.get(key);
        if (arr == null || nodeId >= arr.length) { return null; }
        return arr[nodeId];
    }

    /**
     * Sets an attribute on a node.
     *
     * @param nodeId the node ID
     * @param key the attribute key
     * @param value the attribute value
     * @return the previous attribute value, or null if it did not exist
     */
    public AttributeValue setNodeAttribute(int nodeId, String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        if (nodeId <= 0) {
            throw new IllegalArgumentException("Node ID must be strictly positive: " + nodeId);
        }
        ensureNodeAttributeCapacity(key, nodeId);
        AttributeValue[] arr = columnarNodeAttributes.get(key);
        AttributeValue old = arr[nodeId];
        arr[nodeId] = value;
        incrementModCount();
        return old;
    }

    /**
     * Removes an attribute from a node.
     *
     * @param nodeId the node ID
     * @param key the attribute key
     * @return the removed attribute value, or null if it did not exist
     */
    public AttributeValue removeNodeAttribute(int nodeId, String key) {
        if (nodeId <= 0 || key == null) { return null; }
        AttributeValue[] arr = columnarNodeAttributes.get(key);
        if (arr == null || nodeId >= arr.length) { return null; }
        AttributeValue old = arr[nodeId];
        if (old != null) {
            arr[nodeId] = null;
            incrementModCount();
        }
        return old;
    }

    /**
     * Clears all attributes from a node.
     *
     * @param nodeId the node ID
     */
    public void clearNodeAttributes(int nodeId) {
        if (nodeId <= 0) { return; }
        boolean modified = false;
        for (AttributeValue[] arr : columnarNodeAttributes.values()) {
            if (nodeId < arr.length && arr[nodeId] != null) {
                arr[nodeId] = null;
                modified = true;
            }
        }
        if (modified) { incrementModCount(); }
    }

    /**
     * Returns an entry set of the attributes on a node.
     *
     * @param nodeId the node ID
     * @return an entry set of the attributes
     */
    public Set<Map.Entry<String, AttributeValue>> nodeAttributeEntrySet(int nodeId) {
        return new java.util.AbstractSet<Map.Entry<String, AttributeValue>>() {
            @Override public int size() { return nodeAttributeCount(nodeId); }

            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) { return false; }
                if (!(entry.getKey() instanceof String key)) { return false; }
                AttributeValue val = getNodeAttribute(nodeId, key);
                return val != null && val.equals(entry.getValue());
            }

            @Override
            public boolean remove(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) { return false; }
                if (!(entry.getKey() instanceof String key)) { return false; }
                AttributeValue val = getNodeAttribute(nodeId, key);
                if (val != null && val.equals(entry.getValue())) {
                    removeNodeAttribute(nodeId, key);
                    return true;
                }
                return false;
            }

            @Override
            public void clear() {
                clearNodeAttributes(nodeId);
            }

            @Override public Iterator<Map.Entry<String, AttributeValue>> iterator() {
                return new Iterator<Map.Entry<String, AttributeValue>>() {
                    private long expectedModCount = modCount();
                    private final Iterator<Map.Entry<String, AttributeValue[]>> internal = columnarNodeAttributes.entrySet().iterator();
                    private String nextKey = null;
                    private AttributeValue nextVal = null;
                    private String lastReturnedKey = null;

                    private void checkForComodification() {
                        if (modCount() != expectedModCount) {
                            throw new java.util.ConcurrentModificationException("Universe engine was modified during node attributes iteration.");
                        }
                    }

                    private void advance() {
                        if (nodeId <= 0) { return; }
                        while (nextKey == null && internal.hasNext()) {
                            Map.Entry<String, AttributeValue[]> entry = internal.next();
                            AttributeValue[] arr = entry.getValue();
                            if (nodeId < arr.length && arr[nodeId] != null) {
                                nextKey = entry.getKey();
                                nextVal = arr[nodeId];
                            }
                        }
                    }

                    @Override public boolean hasNext() {
                        checkForComodification();
                        if (nextKey == null) { advance(); }
                        return nextKey != null;
                    }

                    @Override public Map.Entry<String, AttributeValue> next() {
                        checkForComodification();
                        if (!hasNext()) { throw new NoSuchElementException(); }
                        final String k = nextKey;
                        final AttributeValue v = nextVal;
                        lastReturnedKey = k;
                        nextKey = null;
                        nextVal = null;
                        return new AbstractMap.SimpleEntry<>(k, v) {
                            @Override
                            public AttributeValue setValue(AttributeValue value) {
                                Objects.requireNonNull(value, "Attribute value cannot be null");
                                AttributeValue old = setNodeAttribute(nodeId, k, value);
                                super.setValue(value);
                                expectedModCount = modCount();
                                return old;
                            }
                        };
                    }

                    @Override public void remove() {
                        checkForComodification();
                        if (lastReturnedKey == null) {
                            throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                        }
                        removeNodeAttribute(nodeId, lastReturnedKey);
                        lastReturnedKey = null;
                        expectedModCount = modCount();
                    }
                };
            }
        };
    }

    // =========================================================================
    // EDGE TAG ENGINE
    // =========================================================================

    /**
     * Returns the number of tags on an edge.
     *
     * @param edgeId the edge ID
     * @return the number of tags
     */
    public int edgeTagCount(int edgeId) {
        if (edgeId <= 0) { return 0; }
        int count = 0;
        for (BitSet bits : columnarEdgeTags.values()) {
            if (bits.get(edgeId)) { count++; }
        }
        return count;
    }

    /**
     * Checks if an edge has a specific tag.
     *
     * @param edgeId the edge ID
     * @param tag the tag
     * @return true if the edge has the tag, false otherwise
     */
    public boolean hasEdgeTag(int edgeId, String tag) {
        if (edgeId <= 0 || tag == null) { return false; }
        BitSet bits = columnarEdgeTags.get(tag);
        return bits != null && bits.get(edgeId);
    }

    /**
     * Adds a tag to an edge.
     *
     * @param edgeId the edge ID
     * @param tag the tag
     * @return true if the tag was added, false if it already existed
     */
    public boolean addEdgeTag(int edgeId, String tag) {
        Objects.requireNonNull(tag, "Tag cannot be null");
        if (edgeId <= 0) {
            throw new IllegalArgumentException("Edge ID must be strictly positive: " + edgeId);
        }
        BitSet bits = columnarEdgeTags.computeIfAbsent(tag, k -> new BitSet());
        if (bits.get(edgeId)) { return false; }
        bits.set(edgeId);
        incrementModCount();
        return true;
    }

    /**
     * Removes a tag from an edge.
     *
     * @param edgeId the edge ID
     * @param tag the tag
     * @return true if the tag was removed, false if it did not exist
     */
    public boolean removeEdgeTag(int edgeId, String tag) {
        if (edgeId <= 0 || tag == null) { return false; }
        BitSet bits = columnarEdgeTags.get(tag);
        if (bits == null || !bits.get(edgeId)) { return false; }
        bits.clear(edgeId);
        incrementModCount();
        return true;
    }

    /**
     * Clears all tags from an edge.
     *
     * @param edgeId the edge ID
     */
    public void clearEdgeTags(int edgeId) {
        if (edgeId <= 0) { return; }
        boolean modified = false;
        for (BitSet bits : columnarEdgeTags.values()) {
            if (bits.get(edgeId)) {
                bits.clear(edgeId);
                modified = true;
            }
        }
        if (modified) { incrementModCount(); }
    }

    /**
     * Returns an iterator over the tags of an edge.
     *
     * @param edgeId the edge ID
     * @return an iterator over the tags
     */
    public Iterator<String> edgeTagsIterator(int edgeId) {
        return new Iterator<String>() {
            private long expectedModCount = modCount();
            private final Iterator<Map.Entry<String, BitSet>> internal = columnarEdgeTags.entrySet().iterator();
            private String nextTag = null;
            private String lastReturnedTag = null;

            private void checkForComodification() {
                if (modCount() != expectedModCount) {
                    throw new java.util.ConcurrentModificationException("Universe engine was modified during edge tags iteration.");
                }
            }

            private void advance() {
                if (edgeId <= 0) { return; }
                while (nextTag == null && internal.hasNext()) {
                    Map.Entry<String, BitSet> entry = internal.next();
                    if (entry.getValue().get(edgeId)) {
                        nextTag = entry.getKey();
                    }
                }
            }

            @Override public boolean hasNext() {
                checkForComodification();
                if (nextTag == null) { advance(); }
                return nextTag != null;
            }

            @Override public String next() {
                checkForComodification();
                if (!hasNext()) { throw new NoSuchElementException(); }
                lastReturnedTag = nextTag;
                nextTag = null;
                return lastReturnedTag;
            }

            @Override public void remove() {
                checkForComodification();
                if (lastReturnedTag == null) {
                    throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                }
                removeEdgeTag(edgeId, lastReturnedTag);
                lastReturnedTag = null;
                expectedModCount = modCount();
            }
        };
    }

    // =========================================================================
    // EDGE ATTRIBUTE ENGINE
    // =========================================================================

    private void ensureEdgeAttributeCapacity(String key, int requiredIndex) {
        columnarEdgeAttributes.compute(key, (k, arr) -> {
            if (arr == null) { return new AttributeValue[Math.max(INITIAL_CAPACITY, requiredIndex + 1)]; }
            if (requiredIndex >= arr.length) {
                int newCapacity = Math.max(arr.length * 2, requiredIndex + 1);
                return Arrays.copyOf(arr, newCapacity);
            }
            return arr;
        });
    }

    /**
     * Returns the number of attributes on an edge.
     *
     * @param edgeId the edge ID
     * @return the number of attributes
     */
    public int edgeAttributeCount(int edgeId) {
        if (edgeId <= 0) { return 0; }
        int count = 0;
        for (AttributeValue[] arr : columnarEdgeAttributes.values()) {
            if (edgeId < arr.length && arr[edgeId] != null) { count++; }
        }
        return count;
    }

    /**
     * Checks if an edge has a specific attribute.
     *
     * @param edgeId the edge ID
     * @param key the attribute key
     * @return true if the edge has the attribute, false otherwise
     */
    public boolean hasEdgeAttribute(int edgeId, String key) {
        if (edgeId <= 0 || key == null) { return false; }
        AttributeValue[] arr = columnarEdgeAttributes.get(key);
        return arr != null && edgeId < arr.length && arr[edgeId] != null;
    }

    /**
     * Gets an attribute from an edge.
     *
     * @param edgeId the edge ID
     * @param key the attribute key
     * @return the attribute value, or null if not found
     */
    public AttributeValue getEdgeAttribute(int edgeId, String key) {
        if (edgeId <= 0 || key == null) { return null; }
        AttributeValue[] arr = columnarEdgeAttributes.get(key);
        if (arr == null || edgeId >= arr.length) { return null; }
        return arr[edgeId];
    }

    /**
     * Sets an attribute on an edge.
     *
     * @param edgeId the edge ID
     * @param key the attribute key
     * @param value the attribute value
     * @return the previous attribute value, or null if it did not exist
     */
    public AttributeValue setEdgeAttribute(int edgeId, String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        if (edgeId <= 0) {
            throw new IllegalArgumentException("Edge ID must be strictly positive: " + edgeId);
        }
        ensureEdgeAttributeCapacity(key, edgeId);
        AttributeValue[] arr = columnarEdgeAttributes.get(key);
        AttributeValue old = arr[edgeId];
        arr[edgeId] = value;
        incrementModCount();
        return old;
    }

    /**
     * Removes an attribute from an edge.
     *
     * @param edgeId the edge ID
     * @param key the attribute key
     * @return the removed attribute value, or null if it did not exist
     */
    public AttributeValue removeEdgeAttribute(int edgeId, String key) {
        if (edgeId <= 0 || key == null) { return null; }
        AttributeValue[] arr = columnarEdgeAttributes.get(key);
        if (arr == null || edgeId >= arr.length) { return null; }
        AttributeValue old = arr[edgeId];
        if (old != null) {
            arr[edgeId] = null;
            incrementModCount();
        }
        return old;
    }

    /**
     * Clears all attributes from an edge.
     *
     * @param edgeId the edge ID
     */
    public void clearEdgeAttributes(int edgeId) {
        if (edgeId <= 0) { return; }
        boolean modified = false;
        for (AttributeValue[] arr : columnarEdgeAttributes.values()) {
            if (edgeId < arr.length && arr[edgeId] != null) {
                arr[edgeId] = null;
                modified = true;
            }
        }
        if (modified) { incrementModCount(); }
    }

    /**
     * Returns an entry set of the attributes on an edge.
     *
     * @param edgeId the edge ID
     * @return an entry set of the attributes
     */
    public Set<Map.Entry<String, AttributeValue>> edgeAttributeEntrySet(int edgeId) {
        return new java.util.AbstractSet<Map.Entry<String, AttributeValue>>() {
            @Override public int size() { return edgeAttributeCount(edgeId); }

            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) { return false; }
                if (!(entry.getKey() instanceof String key)) { return false; }
                AttributeValue val = getEdgeAttribute(edgeId, key);
                return val != null && val.equals(entry.getValue());
            }

            @Override
            public boolean remove(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) { return false; }
                if (!(entry.getKey() instanceof String key)) { return false; }
                AttributeValue val = getEdgeAttribute(edgeId, key);
                if (val != null && val.equals(entry.getValue())) {
                    removeEdgeAttribute(edgeId, key);
                    return true;
                }
                return false;
            }

            @Override
            public void clear() {
                clearEdgeAttributes(edgeId);
            }

            @Override public Iterator<Map.Entry<String, AttributeValue>> iterator() {
                return new Iterator<Map.Entry<String, AttributeValue>>() {
                    private long expectedModCount = modCount();
                    private final Iterator<Map.Entry<String, AttributeValue[]>> internal = columnarEdgeAttributes.entrySet().iterator();
                    private String nextKey = null;
                    private AttributeValue nextVal = null;
                    private String lastReturnedKey = null;

                    private void checkForComodification() {
                        if (modCount() != expectedModCount) {
                            throw new java.util.ConcurrentModificationException("Universe engine was modified during edge attributes iteration.");
                        }
                    }

                    private void advance() {
                        if (edgeId <= 0) { return; }
                        while (nextKey == null && internal.hasNext()) {
                            Map.Entry<String, AttributeValue[]> entry = internal.next();
                            AttributeValue[] arr = entry.getValue();
                            if (edgeId < arr.length && arr[edgeId] != null) {
                                nextKey = entry.getKey();
                                nextVal = arr[edgeId];
                            }
                        }
                    }

                    @Override public boolean hasNext() {
                        checkForComodification();
                        if (nextKey == null) { advance(); }
                        return nextKey != null;
                    }

                    @Override public Map.Entry<String, AttributeValue> next() {
                        checkForComodification();
                        if (!hasNext()) { throw new NoSuchElementException(); }
                        final String k = nextKey;
                        final AttributeValue v = nextVal;
                        lastReturnedKey = k;
                        nextKey = null;
                        nextVal = null;
                        return new AbstractMap.SimpleEntry<>(k, v) {
                            @Override
                            public AttributeValue setValue(AttributeValue value) {
                                Objects.requireNonNull(value, "Attribute value cannot be null");
                                AttributeValue old = setEdgeAttribute(edgeId, k, value);
                                super.setValue(value);
                                expectedModCount = modCount();
                                return old;
                            }
                        };
                    }

                    @Override public void remove() {
                        checkForComodification();
                        if (lastReturnedKey == null) {
                            throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                        }
                        removeEdgeAttribute(edgeId, lastReturnedKey);
                        lastReturnedKey = null;
                        expectedModCount = modCount();
                    }
                };
            }
        };
    }
}

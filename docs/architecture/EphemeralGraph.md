# Architectural Brief: `EphemeralGraph` Memory, IDs & Hybrid Topology

## 1. Purpose

In `pg-multiverse`, `EphemeralGraph` is the transactional write-optimized workspace layered over a baseline `Universe`. It serves two roles simultaneously:

1. **Local Scratchpad:** Allocates temporary negative-ID nodes and edges (`EphemeralNode`, `EphemeralEdge`) in local `HashMap`-backed adjacency structures without mutating the persistent `Universe`.
2. **Hybrid Overlay:** Projects committed positive-ID `UniverseNode` and `UniverseEdge` elements through lightweight `ShadowNode` / `ShadowEdge` wrappers while buffering property mutations and topological deletions locally until `universe.promote(ephemeralGraph)` is called.

## 2. Dual-Polarity ID Architecture

* **Positive IDs (`> 0`):** Owned by `Universe` (allocated by `UniverseIdGenerator`, starting at `1`). Persistent elements live in the `Universe`'s `BitSet`-indexed global registries.
* **Negative IDs (`< 0`):** Owned by `EphemeralGraph` (allocated by `EphemeralIdGenerator`, starting at `-1` and decrementing down to `Integer.MIN_VALUE + 1`; `Integer.MIN_VALUE` is never allocated to avoid collision with serialization sentinels and underflow).
* **Separate Node and Edge Sequences:** `EphemeralIdGenerator` maintains independent `nextNodeId` and `nextEdgeId` counters.
* **Heavyweight Ephemeral Elements:** Unlike flyweight `UniverseNode`/`UniverseEdge` instances, `EphemeralNode` and `EphemeralEdge` carry their `Universe` reference, primitive negative `int id`, local `EphemeralTagSet`, and local `EphemeralAttributeMap` (plus `final Node from` and `final Node to` on `EphemeralEdge`). This keeps uncommitted mutations completely isolated from `Universe` global indices.

## 3. Hybrid Storage Layout & Overlay Semantics

Every `EphemeralGraph` maintains:

* **Baseline Projection (`universe`):** References the owning `Universe`. Baseline nodes and edges from `universe.asGraph()` are visible unless masked by tombstones (or when the graph was constructed as an isolated subgraph via `createGraph(...)` / `createEmptySubgraph()`).
* **Local 4-Pillar Adjacency Maps:**
  * `Map<Integer, EphemeralNode> localNodes`
  * `Map<Integer, EphemeralEdge> localEdges`
  * `Map<Integer, EphemeralEdgeSet> localOutEdges` (keyed by source node ID—supporting both negative `EphemeralNode` IDs and positive `UniverseNode` IDs for hybrid edges)
  * `Map<Integer, EphemeralEdgeSet> localInEdges` (keyed by target node ID—likewise supporting hybrid edges)
* **Tombstone Masks:** `removedUniverseNodes` and `removedUniverseEdges` mask deleted baseline elements without modifying the underlying `Universe`. Removing a baseline `UniverseNode` cascades removal of both its baseline incident edges and any local hybrid `EphemeralEdge`s attached to it.
* **Property Delta Buffers:** `pendingNodeTags`, `removedNodeTags`, `pendingNodeAttributes`, `removedNodeAttributes` (and matching edge maps) record transactional edits made through `ShadowNode` / `ShadowEdge` proxies.

## 4. Subgraphs and Lineage Isolation

* **Shared Generator Across Derived Subgraphs:** When set-theoretic or traversal operations (`forward`, `reverse`, `between`, `induce`, `createGraph`, etc.) produce a derived `EphemeralGraph`, the child shares the parent's `Universe` and `EphemeralIdGenerator` so negative IDs never collide across derived subgraphs in the same transaction family.
* **Universe Lineage Enforcement:** Multi-graph operations (`union`, `intersection`, `difference`) validate that all participating graphs belong to the same `Universe` (`this.universe == other.universe`), rejecting foreign engines (e.g., `GlobalGraph`) and foreign `Universe` instances immediately with `IllegalArgumentException`.

## 5. Transactional Promotion (`universe.promote(ephemeralGraph)`)

Calling `universe.promote(ephemeralGraph)` commits the staged transaction into the `Universe`:

1. Validates that `ephemeralGraph` belongs to this `Universe`.
2. Allocates persistent positive IDs for all live `EphemeralNode`s and copies their tags and attributes into `Universe` global `BitSet` indices.
3. Flushes buffered shadow property deltas (`pending*` / `removed*`) for live baseline nodes and edges (skipping any elements deleted or cascade-deleted during the transaction).
4. Rewires all live `EphemeralEdge` endpoints—mapping ephemeral endpoints to their new positive IDs and preserving baseline `UniverseNode` positive IDs—allocates persistent edge IDs, and copies edge tags and attributes.
5. Resets the ephemeral graph's delta state and returns a `UniverseGraph` reflecting the promoted topology.

## 6. Why Bit-Packing Was Rejected for Negative IDs

Embedding a sandbox ID into the upper bits of the 32-bit `int` ID was explicitly rejected:

1. **Capacity Limits:** Reserving even 8 bits caps concurrent sandboxes at 256 and caps element counts to ~8.38M per sandbox.
2. **Masking Overhead:** Every bitset or table lookup would require bit-masking before indexing.
3. **64-Bit Cost:** Moving IDs to `long` would double primitive array footprints and break `java.util.BitSet` indexing.

Instead, `pg-multiverse` keeps pure signed 32-bit `int` IDs and enforces isolation via `Universe` ownership checks on elements and graphs.
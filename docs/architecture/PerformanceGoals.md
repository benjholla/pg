# Performance Architecture & Goals

This document separates **current implementation complexity** from **future performance targets** across `pg-global` and `pg-multiverse`. For planned architectural optimizations, see [`docs/ROADMAP.md`](../ROADMAP.md).

**Variables:**
* **V** = Total number of nodes in the graph
* **E** = Total number of edges in the graph
* **D** = Degree of a specific node (incident edges)
* **K** = Size of a filtered or resulting subset
* **S** = Size of an incoming collection or second graph

---

## Part 1: Current Implementation Complexity

### 1. Core Topology & Queries (`Graph`)

| Operation | `GlobalGraph` (`pg-global`) | `UniverseGraph` (`pg-multiverse`) | `EphemeralGraph` (`pg-multiverse`) |
|---|---|---|---|
| `nodes()`, `edges()` | O(1) live view | O(1) `BitSet`-backed view | O(1) composite shadow view |
| `node(id)`, `edge(id)` | O(1) `HashMap` lookup | O(1) `BitSet` bit check | O(1) local map / `BitSet` + tombstone check |
| `nodes().contains(n)`, `edges().contains(e)` | O(1) | O(1) | O(1) |
| `edges(n, dir)` | O(1) view (`IN`/`OUT`); O(D) (`BOTH`) | O(D) bitset intersection / snapshot | O(D) baseline + local hybrid merge |
| `degree(n, dir)` | O(1) (`IN`/`OUT`/`BOTH`) | O(D) (`BitSet` intersection cardinality) | O(D) baseline + local hybrid count |

### 2. Structural Mutations (`Graph`)

| Operation | `GlobalGraph` | `UniverseGraph` | `EphemeralGraph` |
|---|---|---|---|
| `addNode(n)` | O(1) amortized | O(1) (`BitSet.set`) | O(1) amortized |
| `addEdge(e)` / `linkEdge(e)` | O(1) amortized | O(1) (`BitSet.set`) | O(1) amortized |
| `removeNode(n)` | O(D) (cascades incident edges) | O(D) (cascades incident edges via `Universe` adjacency `BitSet`s) | O(D) (cascades local + baseline incident edges via tombstones) |
| `removeEdge(e)` | O(1) amortized | O(1) (`BitSet.clear`) | O(1) amortized |
| `clear()` / `clearEdges()` | O(V + E) | O(V + E) (`BitSet.clear`) | O(V + E) (clears local maps + masks baseline) |

### 3. Set-Theoretic Algebra & Traversals (`Graph`)

All algebra and traversal operations return **new subgraphs** without mutating the receiver:

| Operation | Runtime | Memory |
|---|---|---|
| `forward`, `reverse`, `between` | O(V_sub + E_sub) (`ArrayDeque` BFS) | O(V_sub + E_sub) |
| `forwardStep`, `reverseStep` | O(D) per origin node | O(K) |
| `union(Graph)` | O(V + E + S) | O(V_res + E_res) |
| `intersection(Graph)` | O(min(V + E, S)) | O(V_res + E_res) |
| `difference(Graph)` | O(V + E) | O(V_res + E_res) |
| `induce(NodeSet)` / `induce(EdgeSet)` | O(K + E_incident) | O(V_res + E_res) |

### 4. Set Queries & Filtering (`NodeSet` / `EdgeSet`)

| Operation | `Global*Set` | `Universe*Set` | `Deferred*Set` |
|---|---|---|---|
| `one()` | O(1) iterator head | O(1) (`nextSetBit(0)`) | O(V) worst-case (lazy scan until first match) |
| `withAnyTag` / `withAllTags` / `withAttribute` | O(1) lazy view (`Deferred*Set`) | O(words) bitwise `BitSet` index algebra (or O(V) fallback) | O(1) predicate composition; O(V) on iteration |
| `union` / `intersect` / `difference` | O(V + S) | O(words) bitwise `BitSet` ops | O(V + S) |
| `materialize()` | O(V) immutable snapshot | O(words) cloned `BitSet` snapshot | O(V) single-pass snapshot |
| `ids()` / `toIdArray()` | O(V) | O(V) (boxed `ids()`, primitive `toIdArray()`) | O(V) single-pass extraction |

---

## Part 2: Future Performance Targets

These targets guide future optimization passes and JMH benchmarking in `pg-evaluation`:

1. **Zero-Allocation Hot Traversals:** Minimize iterator and flyweight object churn during large-scale `UniverseGraph` scans (including primitive `IntStream` ID pipelines and direct `BitSet` word iteration).
2. **Reduced Boxing in Adjacency & Registries:** Replace boxed `Map<Integer, ...>` structures in hot paths with primitive-specialized maps or dynamic primitive arrays where JMH benchmarks demonstrate measurable wins.
3. **O(1) Indexed `UniverseGraph` Degree Queries:** Explore cached/incremental degree maintenance or word-popcount fast paths for `UniverseGraph.degree(n, dir)`.
4. **Zero-Copy `Universe` Snapshots:** Direct `BitSet` `long[]` serialization via `FileChannel` for multi-million-node workspaces.

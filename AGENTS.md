# Engineering & Architectural Guidelines (`AGENTS.md`)

This document defines the architectural invariants, module boundaries, and engineering rules for contributors and automated agents working on `pg` (Target JDK 17; `pg-exporter` strictly targets `--release 8`).

For user documentation, see [`README.md`](README.md). For future vision and planned features (CHPG, `pgv`, DOT/JSON export, zero-copy `Universe` snapshots), see [`docs/ROADMAP.md`](docs/ROADMAP.md). For module-level architecture details, see [`docs/architecture/`](docs/architecture/).

---

## 1. Multi-Module Architecture

| Module | Dependencies | Responsibility |
|---|---|---|
| `pg-api` | None | Pure property-graph interfaces (`Graph`, `Node`, `Edge`, `GraphElement`, `NodeSet`, `EdgeSet`, `TagSet`, `AttributeMap`, `AttributeValue`, `Direction`, factories) plus generic immutable/empty/deferred set primitives. Contains no concrete graph engine logic and prescribes no ID assignment strategy. |
| `pg-global` | `pg-api` | Reference implementation (`GlobalGraph`, `GlobalNode`, `GlobalEdge`, `GlobalNodeSet`, `GlobalEdgeSet`) backed by standard Java collections (`HashMap`) and globally unique positive IDs from `GlobalIdGenerator`. |
| `pg-multiverse` | `pg-api` | Isolated multi-universe engine with `Universe` (scoped persistent registry with `BitSet` tag/attribute/adjacency indices and `universeModCount`), `UniverseGraph` (persistent `BitSet`-backed subgraph view), flyweight `UniverseNode`/`UniverseEdge`, transactional `EphemeralGraph` (negative-ID scratchpad + hybrid baseline overlay), and `ShadowNode`/`ShadowEdge` proxies. |
| `pg-io` | `pg-api` | High-throughput `FileChannel`/`ByteBuffer` serializer and deserializer for the DirectGraphBuffer (`.dgb`) binary format (`DirectGraphBufferWriter`, `DirectGraphBufferReader`, `IntIntMap`). |
| `pg-exporter` | None (Java 8) | Standalone, zero-dependency Java 8 adapter (`DgbExporter`, `ExportGraph`, `ExportNode`, `ExportEdge`, `ExportAttributeValue`) that exports external graphs to `.dgb` files readable by `pg-io`. Must compile cleanly under `options.release = 8`. |
| `pg-algorithm` | `pg-api` | Backend-agnostic graph algorithms: Cooper–Harvey–Kennedy dominance/post-dominance (`FastDominanceAnalysis`) and control dependence (`ControlDependenceAnalysis`). |
| `pg-evaluation` | All modules (test/benchmark) | Cross-engine equivalence tests, `pg-exporter`↔`pg-io` integration tests, and JMH benchmarks. |

---

## 2. Core Interface Stability (`pg-api`)

The public interfaces in the following files are **STRICTLY STABLE**:

* `pg-api/src/main/java/dev/chpg/pg/api/TagSet.java`
* `pg-api/src/main/java/dev/chpg/pg/api/AttributeMap.java`
* `pg-api/src/main/java/dev/chpg/pg/api/AttributeValue.java`
* `pg-api/src/main/java/dev/chpg/pg/api/GraphElement.java`
* `pg-api/src/main/java/dev/chpg/pg/api/Node.java`
* `pg-api/src/main/java/dev/chpg/pg/api/NodeSet.java`
* `pg-api/src/main/java/dev/chpg/pg/api/Edge.java`
* `pg-api/src/main/java/dev/chpg/pg/api/EdgeSet.java`
* `pg-api/src/main/java/dev/chpg/pg/api/Graph.java`

**Rule:** Preserve these public method signatures, types, and contracts. Do not modify, refactor, or deprecate them without an exceptional architectural necessity explicitly raised and approved first.

Additional API invariants:
* **Primitive Identity:** Element identity is strictly a primitive `int id()`. Do not wrap IDs in an `ElementId` record or wrapper class.
* **No Generics on `pg-api`:** Keep `Graph`, `Node`, `Edge`, `NodeSet`, and `EdgeSet` monomorphic; rely on runtime `instanceof` checks at engine boundaries.
* **Strict `AttributeValue` Safety:** `AttributeValue` is a sealed interface permitting only `String`, `Boolean`, `Integer`, `Long`, `Double`, and `byte[]` (with non-null enforcement and defensive copying of `byte[]`).
* **No Varargs in New Query APIs:** Avoid introducing varargs/collection overloads that cause hidden array allocations on hot paths; varargs in existing structural constructors (`Node...`, `Edge...`) and existing filter signatures must defensively validate/copy inputs.

---

## 3. Engine Architecture & Boundary Rules

### Primitive ID Routing & Ownership Guardrails
* Concrete engines route internally via primitive `int` IDs (`Map<Integer, ...>` or `BitSet`), never using raw `Node`/`Edge` interfaces as map keys.
* Always validate element type (and `Universe` / transaction ownership in `pg-multiverse`) **before** extracting `.id()`:
  * **`pg-global`:** Validate concrete type (`instanceof GlobalNode` / `GlobalEdge`).
  * **`pg-multiverse`:** Validate concrete type **and** `Universe` ownership (`universe() == this.universe`), plus transaction ownership for `ShadowNode`/`ShadowEdge`.
* **Dual-Polarity IDs (`pg-multiverse`):**
  * Positive IDs (`>= 1`) identify persistent `Universe` elements (`UniverseNode`, `UniverseEdge`, and `Shadow*` wrappers).
  * Negative IDs (`-1` down to `Integer.MIN_VALUE + 1`) identify uncommitted `EphemeralNode`/`EphemeralEdge` elements.
  * `Integer.MIN_VALUE` is never allocated by any ID generator because it serves as the reserved sentinel in `IntIntMap` / `.dgb`.

### Command-Query Separation
* **Queries & Subtractions (Safe / Silent Ignore):** `contains`, `removeNode`, `removeEdge`, `remove`, `removeAll` safely return `false` for foreign element types (and never crash on `null` in `contains`/`remove` unless explicitly specified).
* **Additive Mutations & Traversal Anchors (Fail-Fast):** `addNode`, `addEdge`, `linkEdge`, `addAll*`, `linkAllEdges`, `edges(node, dir)`, `degree(node, dir)`, `forward`, `reverse`, `between`, `induce`, `singleton` must reject foreign types, wrong-universe elements, or `null` arguments immediately (`IllegalArgumentException` or `NullPointerException`). Bulk mutations must validate before mutating (atomic failure).
* **Fail-Fast Concurrency (`pg-multiverse`):** Every structural or property mutation to `Universe` increments `universeModCount`; iterators and streams over `Universe`-backed sets snapshot `modCount` and throw `ConcurrentModificationException` on concurrent mutation.

### Collection Wrappers, Equality & Iteration
* **Composition over Inheritance:** Custom `NodeSet`/`EdgeSet` implementations wrap internal `Set` or `BitSet` storage rather than extending `HashSet`.
* **Immutable vs. Unmodifiable Live Vocabulary:**
  * `Immutable*Set`: Frozen snapshot whose backing storage can never escape or change after construction.
  * `UnmodifiableLive*Set`: Unmodifiable view (`add`/`remove`/`clear` throw `UnsupportedOperationException`) that dynamically reflects mutations to the underlying `Graph`.
* **Element Equality:** Strictly defined by engine type family and primitive `int id()` (with symmetric `equals()` between `UniverseNode`/`ShadowNode` and `UniverseEdge`/`ShadowEdge`). Hash code is `Integer.hashCode(id)`.
* **Set Equality:** Respect the `java.util.Set` contract (`equals`, `hashCode`) with a fast-path `if (this == o) return true;`.
* **Zero-Allocation Iterator Delegation:** Where type safety is guaranteed on insertion (e.g., `GlobalNodeSet`, `EphemeralNodeSet`), delegate directly to the backing collection's iterator rather than allocating anonymous wrapper iterators.

---

## 4. Build, Verification, License & Hygiene Rules

* **Verification:** Before committing or opening a PR, run:
  ```bash
  ./gradlew build javadoc compileBenchmarkJava
  ```
  All tests, Checkstyle rules (`checkstyleMain`, `checkstyleTest`, `checkstyleBenchmark`), Javadoc doclint checks, and JMH benchmark compilation must pass cleanly.
* **Java 8 Isolation (`pg-exporter`):** Never use Java 9+ language features or standard library APIs inside `pg-exporter`.
* **MIT License & Dependency Policy:** Preserve MIT license compatibility. Verify licenses and maintenance health before adding any dependency; prefer zero runtime dependencies in `pg-api` and `pg-exporter`.
* **Repository Hygiene:** Never commit temporary outputs, patch/diff files, scratch notes, debugging helpers, or backup files. Keep documentation accurate and never conflate user docs, architecture docs, roadmap/planning docs, and engineering rules.

# Roadmap & Future Vision

This document captures planned capabilities, long-term architectural vision, and future performance initiatives for `pg`. Everything listed here is **aspirational or planned**—not yet implemented in the current codebase. For what is implemented today, see [README.md](../README.md) and the architecture briefs under [`docs/architecture/`](architecture/).

---

## 1. Compound Hierarchical Property Graph (CHPG)

`pg` is designed as a schema-free flat property graph storage and query engine. A planned higher-level layer—the **Compound Hierarchical Property Graph (CHPG)**—will act as a semantic wrapper over `pg-api` to support program analysis workflows:

* **Semantic Coordinate Systems:** Discovering and exploiting natural projections (naming conventions, containment hierarchies, architectural boundaries) on top of flat graph topology.
* **Strict Decoupling:** Tag hierarchies, schemas, and containment rules will live strictly above `pg-api` so the core storage engines remain schema-agnostic and fast.

## 2. Visualization Pipeline (`pgv`) & Interoperability Formats

* **Highlight Schemes & Presentation Layer:** Pure graph elements (`pg-api`) will continue to have zero knowledge of colors, layouts, or UI state. Analysis code will supply styling/highlight rules at export time.
* **Additional Interoperability Formats:** Extending `pg-io` beyond `.dgb` binary serialization to export human-readable and visualization-oriented formats such as Graphviz DOT and JSON payloads for an external TypeScript visualizer (`pgv`) targeting Jupyter Notebooks, VS Code, and web apps.

## 3. Zero-Copy Universe Snapshots

* **Direct `Universe` Persistence:** A `pg-multiverse`-native binary snapshot format writing raw `BitSet` `long[]` words directly via `java.nio.channels.FileChannel`, preserving persistent positive IDs while omitting uncommitted ephemeral state.

## 4. Storage & Runtime Performance Initiatives

See [Performance Architecture & Goals](architecture/PerformanceGoals.md) for current complexity versus future targets:

* **Primitive-Backed Adjacency & Indices:** Exploring primitive arrays / open-addressed primitive collections inside `pg-multiverse` (and optionally a dense-array variant) to reduce boxing overhead and improve CPU L1/L2 cache locality.
* **Zero-Allocation Primitive Streaming:** Evaluating primitive `IntStream` ID streaming and allocation-free iteration paths on `BitSet`-backed sets.
* **Alternative Graph Backends:** Implementing `pg-api` over external storage engines (e.g., a database-backed graph translating set-theoretic operations to SQL or Cypher) without changing downstream algorithms in `pg-algorithm`.

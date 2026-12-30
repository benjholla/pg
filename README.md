# pg

[![Java CI with Gradle](https://github.com/benjholla/pg/actions/workflows/build.yml/badge.svg)](https://github.com/benjholla/pg/actions/workflows/build.yml)
[![Checkstyle](https://github.com/benjholla/pg/actions/workflows/checkstyle.yml/badge.svg)](https://github.com/benjholla/pg/actions/workflows/checkstyle.yml)

`pg` is a lightweight, high-performance directed property graph library for Java 17. It provides a clean set-theoretic query algebra (`union`, `intersection`, `difference`, `forward`, `reverse`, `between`, `induce`) decoupled from concrete storage engines.

## Why `pg`?

Many graph libraries either target distributed databases with heavy query runtimes or expose generic-heavy academic abstractions without native property graph support. `pg` focuses on fast, isolated in-memory property graphs with:

* **Set-Theoretic Subgraph Algebra:** Operations such as `union`, `intersection`, `difference`, `forward`, `reverse`, `forwardStep`, `reverseStep`, `between`, and `induce` return new subgraphs without mutating the source graph. (The fluent algebra was inspired by [EnSoft Atlas](https://www.ensoftcorp.com/products/atlas/) and its MIT-licensed [SandboxGraph](https://github.com/EnSoftCorp/toolbox-commons/blob/master/com.ensoftcorp.open.commons%2Fsrc%2Fcom%2Fensoftcorp%2Fopen%2Fcommons%2Fsandbox%2FSandboxGraph.java), reimagined for modern Java and completely decoupled from Eclipse.)
* **Clean Property Graph Model:** Every `Node` and `Edge` has a primitive `int` ID, a `TagSet` of string markers, and a type-safe `AttributeMap` backed by the sealed `AttributeValue` hierarchy (`String`, `Boolean`, `Integer`, `Long`, `Double`, `byte[]`).
* **Decoupled Storage Engines:** Algorithms and I/O code program strictly against `pg-api` interfaces and work transparently across both `pg-global` and `pg-multiverse`.
* **Strict Topology Guardrails:** Explicit type/lineage checks and strict `linkEdge` semantics reject foreign elements and missing endpoints immediately instead of silently corrupting graph state.

## Modules

| Module | Java Target | Description |
|---|---|---|
| `pg-api` | Java 17 | Pure property-graph contract (`Graph`, `Node`, `Edge`, `NodeSet`, `EdgeSet`, `TagSet`, `AttributeMap`, `AttributeValue`, `Direction`, factories, and deferred/immutable set primitives). Zero runtime dependencies. |
| `pg-global` | Java 17 | Reference implementation (`GlobalGraph`) backed by standard Java collections and globally unique positive IDs. Simple, forgiving baseline for everyday use and testing. |
| `pg-multiverse` | Java 17 | High-scale isolated multi-universe engine (`Universe`, `UniverseGraph`, `EphemeralGraph`, and transactional `ShadowNode`/`ShadowEdge` overlays) using `BitSet`-indexed persistent storage and dual-polarity IDs. |
| `pg-io` | Java 17 | High-throughput `FileChannel`/`ByteBuffer` serializer and deserializer for the DirectGraphBuffer (`.dgb`) binary format. See [`pg-io/README.md`](pg-io/README.md). |
| `pg-exporter` | Java 8 | Standalone, zero-dependency Java 8 adapter (`DgbExporter`) for exporting legacy graphs directly to `.dgb` files readable by `pg-io`. |
| `pg-algorithm` | Java 17 | Graph analysis algorithms implemented strictly against `pg-api`: Cooper–Harvey–Kennedy dominance/post-dominance (`FastDominanceAnalysis`) and control dependence (`ControlDependenceAnalysis`). |
| `pg-evaluation` | Java 17 | Cross-engine equivalence tests, `pg-exporter`↔`pg-io` integration tests, and JMH microbenchmarks. |

## Core Abstractions

* **`GraphElement`**: Base interface for `Node` and `Edge`. Provides primitive `int id()`, `TagSet tags()`, and `AttributeMap attributes()`.
* **`Node` / `Edge`**: Directed vertices and edges (`from()` → `to()`).
* **`NodeSet` / `EdgeSet`**: `java.util.Set` extensions supporting tag/attribute filtering (`withAnyTag`, `withAllTags`, `withAttribute`), set algebra (`union`, `intersect`, `difference`), deferred/materialized views, and primitive ID extraction (`ids()`, `toIdArray()`).
* **`Graph`**: Directed property graph exposing topology queries, structural mutations (`addNode`, `addEdge`, `linkEdge`, `removeNode`, `removeEdge`), and non-mutating set-theoretic subgraph operations.
* **`Universe` & `EphemeralGraph`** (`pg-multiverse`): `Universe` owns persistent positive-ID elements and global `BitSet` indices; `EphemeralGraph` provides a transactional negative-ID scratchpad and hybrid overlay that can be promoted into its `Universe` via `universe.promote(ephemeralGraph)`.

## Quick Start

*Note: This example is validated by [`ReadmeExampleTest.java`](pg-multiverse/src/test/java/dev/chpg/pg/multiverse/ephemeral/ReadmeExampleTest.java).*

```java
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.ephemeral.EphemeralFactory;

public class Example {
    public static void main(String[] args) {
        Universe universe = new Universe();
        EphemeralFactory factory = new EphemeralGraph(universe).factory();

        // Create nodes
        Node alice = factory.createNode();
        alice.tags().add("Person");
        alice.attributes().put("name", "Alice");

        Node bob = factory.createNode();
        bob.tags().add("Person");
        bob.attributes().put("name", "Bob");

        Node charlie = factory.createNode();
        charlie.tags().add("Person");
        charlie.attributes().put("name", "Charlie");

        // Create edges
        Edge knows1 = factory.createEdge(alice, bob);
        knows1.tags().add("knows");

        Edge knows2 = factory.createEdge(bob, charlie);
        knows2.tags().add("knows");

        // Instantiate a graph
        Graph graph = factory.createGraph(alice, bob, charlie);
        graph.addEdge(knows1);
        graph.addEdge(knows2);

        // Perform set-theoretic operations
        // E.g., Find nodes and edges starting from Alice (forward transitive traversal)
        Graph aliceNetwork = graph.forward(alice);
        System.out.println("Nodes reachable from Alice: " + aliceNetwork.nodes().size()); // 3 (Alice, Bob, Charlie)

        // Take a single step backwards from Charlie
        Graph reverseFromCharlie = graph.reverseStep(charlie);
        System.out.println("One step back from Charlie includes: " + reverseFromCharlie.nodes().size()); // 2 (Bob, Charlie)

        // Combine (Union) subgraphs
        Graph combined = aliceNetwork.union(reverseFromCharlie);
        System.out.println("Combined nodes: " + combined.nodes().size());
    }
}
```

## Installation

Publish locally with `./gradlew publishToMavenLocal` (current version: `1.0.0-SNAPSHOT`), then declare the modules you need under the `dev.chpg` group:

**Gradle:**
```groovy
dependencies {
    implementation 'dev.chpg:pg-api:1.0.0-SNAPSHOT'
    implementation 'dev.chpg:pg-multiverse:1.0.0-SNAPSHOT' // or pg-global
    // Optional modules:
    // implementation 'dev.chpg:pg-io:1.0.0-SNAPSHOT'
    // implementation 'dev.chpg:pg-algorithm:1.0.0-SNAPSHOT'
    // implementation 'dev.chpg:pg-exporter:1.0.0-SNAPSHOT' // Java 8 standalone exporter
}
```

**Maven:**
```xml
<dependency>
    <groupId>dev.chpg</groupId>
    <artifactId>pg-api</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>
<dependency>
    <groupId>dev.chpg</groupId>
    <artifactId>pg-multiverse</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>
```

## Building, Testing & Benchmarks

* **Full build, tests, and Checkstyle:**
  ```bash
  ./gradlew build
  ```
* **Javadoc & benchmark compilation:**
  ```bash
  ./gradlew javadoc compileBenchmarkJava
  ```
* **JaCoCo coverage reports:**
  ```bash
  ./gradlew test jacocoTestReport
  ```
  HTML reports are generated under `<module>/build/reports/jacoco/test/html/index.html`.
* **JMH benchmarks and HTML report:**
  ```bash
  ./gradlew :pg-evaluation:benchmark
  ./gradlew :pg-evaluation:jmhReport
  ```
  Reports are written to `pg-evaluation/build/reports/benchmarks/index.html`.

## Documentation

* **Module Guides:**
  * [`pg-io/README.md`](pg-io/README.md) — DirectGraphBuffer (`.dgb`) binary format specification
* **Architecture & Implementation Docs:**
  * [EphemeralGraph Architecture](docs/architecture/EphemeralGraph.md)
  * [Shadow Elements & Transactional Overlays](docs/architecture/ShadowElements.md)
  * [Performance Architecture & Goals](docs/architecture/PerformanceGoals.md)
* **Planning & Future Vision:**
  * [Roadmap](docs/ROADMAP.md)
* **Contributing:**
  * [Contributing Guidelines](CONTRIBUTING.md)
  * [Engineering Conventions (`AGENTS.md`)](AGENTS.md)

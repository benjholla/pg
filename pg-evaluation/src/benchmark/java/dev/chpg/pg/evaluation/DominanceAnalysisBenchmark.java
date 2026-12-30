package dev.chpg.pg.evaluation;

import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;
import dev.chpg.pg.algorithm.ControlDependenceAnalysis;
import dev.chpg.pg.algorithm.FastDominanceAnalysis;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;

import java.util.concurrent.TimeUnit;
import java.util.Random;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class DominanceAnalysisBenchmark {

    @Param({"GLOBAL", "EPHEMERAL"})
    public String setType;

    private static class GraphFixture {
        final Graph graph;
        final Node root;
        final Node exitNode;

        GraphFixture(String setType) {
            if ("GLOBAL".equals(setType)) {
                GlobalGraph g = new GlobalGraph();
                this.graph = g;
                this.root = g.factory().createNode();
                g.addNode(this.root);
                this.exitNode = buildRandomGraph(g, this.root, 1000, 2000);
            } else {
                EphemeralGraph eg = new EphemeralGraph(new Universe());
                this.graph = eg;
                this.root = eg.factory().createNode();
                eg.addNode(this.root);
                this.exitNode = buildRandomGraph(eg, this.root, 1000, 2000);
            }
        }
    }

    private Graph graph;
    private Node root;
    private Node exitNode;
    private FastDominanceAnalysis trialPostDomAnalysis;

    @Setup(Level.Trial)
    public void setup() {
        GraphFixture fixture = new GraphFixture(setType);
        this.graph = fixture.graph;
        this.root = fixture.root;
        this.exitNode = fixture.exitNode;
        this.trialPostDomAnalysis = new FastDominanceAnalysis(graph, exitNode, true);
    }

    private static Node buildRandomGraph(Graph g, Node rootNode, int numNodes, int numEdges) {
        Node[] nodes = new Node[numNodes];
        nodes[0] = rootNode;

        for (int i = 1; i < numNodes; i++) {
            nodes[i] = g.factory().createNode();
            g.addNode(nodes[i]);
            // Ensure graph is somewhat connected
            g.addEdge(g.factory().createEdge(nodes[i / 2], nodes[i]));
        }

        Random rand = new Random(42);
        for (int i = 0; i < numEdges - numNodes + 1; i++) {
            Node src = nodes[rand.nextInt(numNodes)];
            Node dst = nodes[rand.nextInt(numNodes)];
            g.addEdge(g.factory().createEdge(src, dst));
        }

        return nodes[numNodes - 1];
    }

    @State(Scope.Thread)
    public static class AnalysisMutationState {
        public FastDominanceAnalysis analysis;

        @Setup(Level.Invocation)
        public void setupAnalysis(DominanceAnalysisBenchmark benchmark) {
            GraphFixture fixture = new GraphFixture(benchmark.setType);
            analysis = new FastDominanceAnalysis(fixture.graph, fixture.root, false);
        }
    }

    // Benchmark 1: Pure analytical speed
    @Benchmark
    public FastDominanceAnalysis benchmarkAnalysis() {
        return new FastDominanceAnalysis(graph, root, false);
    }

    // Benchmark 2: Transactional mutation speed (isolated fresh graph per invocation)
    @Benchmark
    public void benchmarkMutation(AnalysisMutationState state) {
        state.analysis.injectEdges(); // Measures Graph overlay speed
    }

    @State(Scope.Thread)
    public static class CDMutationState {
        public ControlDependenceAnalysis analysis;

        @Setup(Level.Invocation)
        public void setupCD(DominanceAnalysisBenchmark benchmark) {
            GraphFixture fixture = new GraphFixture(benchmark.setType);
            FastDominanceAnalysis postDom = new FastDominanceAnalysis(fixture.graph, fixture.exitNode, true);
            analysis = new ControlDependenceAnalysis(fixture.graph, fixture.root, fixture.exitNode, postDom);
        }
    }

    // Benchmark 3: Pure control dependence speed
    @Benchmark
    public ControlDependenceAnalysis benchmarkCDAnalysis() {
        return new ControlDependenceAnalysis(graph, root, exitNode, trialPostDomAnalysis);
    }

    // Benchmark 4: CD mutation speed (isolated fresh graph per invocation)
    @Benchmark
    public void benchmarkCDMutation(CDMutationState state) {
        state.analysis.injectEdges(); // Measures Graph overlay speed
    }
}

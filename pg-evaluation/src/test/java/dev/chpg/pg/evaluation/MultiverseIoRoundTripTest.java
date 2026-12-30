package dev.chpg.pg.evaluation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.exporter.DgbExporter;
import dev.chpg.pg.exporter.ExportAttributeValue;
import dev.chpg.pg.exporter.ExportEdge;
import dev.chpg.pg.exporter.ExportGraph;
import dev.chpg.pg.exporter.ExportNode;
import dev.chpg.pg.global.GlobalGraph;
import dev.chpg.pg.io.DirectGraphBufferReader;
import dev.chpg.pg.io.DirectGraphBufferWriter;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseGraph;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MultiverseIoRoundTripTest {

    @Test
    void ephemeralAndUniverseGraphsRoundTripThroughDgb(@TempDir Path tempDir) throws IOException {
        Universe u1 = new Universe();
        EphemeralGraph eg = new EphemeralGraph(u1);
        Node n1 = eg.factory().createNode();
        n1.tags().add("Start");
        n1.attributes().put("s", AttributeValue.value("hello"));
        n1.attributes().put("i", AttributeValue.value(42));
        n1.attributes().put("l", AttributeValue.value(1234567890123L));
        n1.attributes().put("b", AttributeValue.value(true));
        n1.attributes().put("d", AttributeValue.value(2.71828));
        n1.attributes().put("raw", AttributeValue.value(new byte[]{10, 20, 30}));

        Node n2 = eg.factory().createNode();
        n2.tags().add("End");
        Edge e = eg.factory().createEdge(n1, n2);
        e.tags().add("Flow");
        eg.addEdge(e);

        // 1. Write EphemeralGraph (negative IDs) and read into a fresh EphemeralGraph
        Path ephFile = tempDir.resolve("ephemeral.dgb");
        try (FileChannel ch = FileChannel.open(ephFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            DirectGraphBufferWriter.write(eg, ch);
        }

        Universe u2 = new Universe();
        EphemeralGraph loadedEph = new EphemeralGraph(u2);
        try (FileChannel ch = FileChannel.open(ephFile, StandardOpenOption.READ)) {
            DirectGraphBufferReader.read(ch, loadedEph, loadedEph.factory(), loadedEph.factory());
        }
        assertEquals(2, loadedEph.nodes().size());
        assertEquals(1, loadedEph.edges().size());
        Node loadedStart = loadedEph.nodes().withAnyTag("Start").one().orElseThrow();
        assertEquals(AttributeValue.value("hello"), loadedStart.attributes().get("s"));
        assertEquals(AttributeValue.value(42), loadedStart.attributes().get("i"));
        assertEquals(AttributeValue.value(1234567890123L), loadedStart.attributes().get("l"));
        assertEquals(AttributeValue.value(true), loadedStart.attributes().get("b"));
        assertEquals(AttributeValue.value(2.71828), loadedStart.attributes().get("d"));
        assertArrayEquals(new byte[]{10, 20, 30},
                ((AttributeValue.ByteArrayValue) loadedStart.attributes().get("raw")).value());

        // 2. Promote to UniverseGraph (positive IDs), write, and read into GlobalGraph
        UniverseGraph ug = u1.promote(eg);
        Path uniFile = tempDir.resolve("universe.dgb");
        try (FileChannel ch = FileChannel.open(uniFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            DirectGraphBufferWriter.write(ug, ch);
        }

        GlobalGraph loadedGlobal = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(uniFile, StandardOpenOption.READ)) {
            DirectGraphBufferReader.read(ch, loadedGlobal, loadedGlobal.factory(), loadedGlobal.factory());
        }
        assertEquals(2, loadedGlobal.nodes().size());
        assertEquals(1, loadedGlobal.edges().size());
        assertTrue(loadedGlobal.edges().one().orElseThrow().tags().contains("Flow"));
    }

    @Test
    void dgbExporterAllAttributeTypesRoundTripIntoPgIoReader(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("all-types.dgb");
        Map<String, ExportAttributeValue> attrs = new LinkedHashMap<>();
        attrs.put("str", ExportAttributeValue.ofString("alpha"));
        attrs.put("boolTrue", ExportAttributeValue.ofBoolean(true));
        attrs.put("boolFalse", ExportAttributeValue.ofBoolean(false));
        attrs.put("intVal", ExportAttributeValue.ofInt(-7));
        attrs.put("longVal", ExportAttributeValue.ofLong(9876543210L));
        attrs.put("doubleVal", ExportAttributeValue.ofDouble(-12.5));
        attrs.put("bytesVal", ExportAttributeValue.ofByteArray(new byte[]{9, 8, 7, 6}));

        ExportGraph exportGraph = new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return Collections.singletonList(new ExportNode() {
                    @Override
                    public int id() {
                        return 10;
                    }

                    @Override
                    public Iterable<String> tags() {
                        return Collections.singletonList("AllTypes");
                    }

                    @Override
                    public Map<String, ExportAttributeValue> attributes() {
                        return attrs;
                    }
                });
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        };

        new DgbExporter().export(exportGraph, file.toString());

        GlobalGraph target = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            DirectGraphBufferReader.read(ch, target, target.factory(), target.factory());
        }

        assertEquals(1, target.nodes().size());
        Node loaded = target.nodes().one().orElseThrow();
        assertTrue(loaded.tags().contains("AllTypes"));
        assertEquals(AttributeValue.value("alpha"), loaded.attributes().get("str"));
        assertEquals(AttributeValue.value(true), loaded.attributes().get("boolTrue"));
        assertEquals(AttributeValue.value(false), loaded.attributes().get("boolFalse"));
        assertEquals(AttributeValue.value(-7), loaded.attributes().get("intVal"));
        assertEquals(AttributeValue.value(9876543210L), loaded.attributes().get("longVal"));
        assertEquals(AttributeValue.value(-12.5), loaded.attributes().get("doubleVal"));
        assertArrayEquals(new byte[]{9, 8, 7, 6},
                ((AttributeValue.ByteArrayValue) loaded.attributes().get("bytesVal")).value());
    }
}

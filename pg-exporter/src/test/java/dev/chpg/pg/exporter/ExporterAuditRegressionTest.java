package dev.chpg.pg.exporter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExporterAuditRegressionTest {

    @Test
    void exportAttributeValueNullRejectionDefensiveCloningAndEquality() {
        assertThrows(NullPointerException.class, () -> ExportAttributeValue.ofString(null));
        assertThrows(NullPointerException.class, () -> ExportAttributeValue.ofByteArray(null));

        byte[] source = new byte[]{1, 2, 3};
        ExportAttributeValue bytesVal = ExportAttributeValue.ofByteArray(source);
        source[0] = 99; // Mutating caller array must not affect stored value
        assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) bytesVal.getValue());

        byte[] returned = (byte[]) bytesVal.getValue();
        returned[1] = 88; // Mutating returned array must not affect stored value
        assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) bytesVal.getValue());

        ExportAttributeValue sameBytes = ExportAttributeValue.ofByteArray(new byte[]{1, 2, 3});
        ExportAttributeValue diffBytes = ExportAttributeValue.ofByteArray(new byte[]{1, 2, 4});
        assertEquals(bytesVal, sameBytes);
        assertEquals(bytesVal.hashCode(), sameBytes.hashCode());
        assertNotEquals(bytesVal, diffBytes);

        assertEquals(ExportAttributeValue.ofString("hi"), ExportAttributeValue.ofString("hi"));
        assertEquals(ExportAttributeValue.ofInt(7), ExportAttributeValue.ofInt(7));
        assertEquals(ExportAttributeValue.ofLong(7L), ExportAttributeValue.ofLong(7L));
        assertEquals(ExportAttributeValue.ofBoolean(true), ExportAttributeValue.ofBoolean(true));
        assertEquals(ExportAttributeValue.ofDouble(3.14), ExportAttributeValue.ofDouble(3.14));
        assertNotEquals(ExportAttributeValue.ofInt(7), ExportAttributeValue.ofLong(7L));
    }

    @Test
    void exporterRejectsInvalidInputsWithoutTruncatingExistingFile(@TempDir Path tempDir) throws IOException {
        Path existing = tempDir.resolve("existing.dgb");
        Files.write(existing, "untouched".getBytes(StandardCharsets.UTF_8));
        String pathStr = existing.toString();

        DgbExporter exporter = new DgbExporter();
        assertThrows(NullPointerException.class, () -> exporter.export(null, pathStr));
        assertThrows(NullPointerException.class, () -> exporter.export(emptyGraph(), null));

        // Reserved node ID Integer.MIN_VALUE rejected before touching file
        ExportGraph reservedIdGraph = new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return Collections.singletonList(new ExportNode() {
                    @Override
                    public int id() {
                        return Integer.MIN_VALUE;
                    }

                    @Override
                    public Iterable<String> tags() {
                        return null;
                    }

                    @Override
                    public Map<String, ExportAttributeValue> attributes() {
                        return null;
                    }
                });
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        };
        assertThrows(IllegalArgumentException.class, () -> exporter.export(reservedIdGraph, pathStr));

        // Null attribute value rejected before touching file
        ExportGraph nullAttrValGraph = new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return Collections.singletonList(new ExportNode() {
                    @Override
                    public int id() {
                        return 1;
                    }

                    @Override
                    public Iterable<String> tags() {
                        return null;
                    }

                    @Override
                    public Map<String, ExportAttributeValue> attributes() {
                        Map<String, ExportAttributeValue> m = new LinkedHashMap<>();
                        m.put("k", null);
                        return m;
                    }
                });
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        };
        assertThrows(NullPointerException.class, () -> exporter.export(nullAttrValGraph, pathStr));

        // Verify original file contents were never truncated
        byte[] content = Files.readAllBytes(existing);
        assertEquals("untouched", new String(content, StandardCharsets.UTF_8));
    }

    @Test
    void exporterWritesEmptyGraphCleanly(@TempDir Path tempDir) throws IOException {
        Path out = tempDir.resolve("empty.dgb");
        new DgbExporter().export(emptyGraph(), out.toString());
        assertTrue(Files.exists(out));
        // Header (12) + dictSize (4) + footer (6) = 22 bytes
        assertEquals(22L, Files.size(out));
    }

    private static ExportGraph emptyGraph() {
        return new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return Collections.emptyList();
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        };
    }
}

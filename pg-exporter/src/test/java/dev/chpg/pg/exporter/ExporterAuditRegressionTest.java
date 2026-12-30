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
        assertEquals(bytesVal, bytesVal);
        assertNotEquals(bytesVal, "not-an-export-value");
        assertTrue(bytesVal.toString().contains("BYTE_ARRAY"));
        assertTrue(ExportAttributeValue.ofString("hi").toString().contains("hi"));
    }

    @Test
    void exporterRejectsInvalidInputsWithoutTruncatingExistingFile(@TempDir Path tempDir) throws IOException {
        Path existing = tempDir.resolve("existing.dgb");
        Files.write(existing, "untouched".getBytes(StandardCharsets.UTF_8));
        String pathStr = existing.toString();

        DgbExporter exporter = new DgbExporter();
        assertThrows(NullPointerException.class, () -> exporter.export(null, pathStr));
        assertThrows(NullPointerException.class, () -> exporter.export(emptyGraph(), null));

        // Null nodes() / edges() iterables rejected
        assertThrows(NullPointerException.class, () -> exporter.export(new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return null;
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        }, pathStr));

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

        // Oversized string (> 1 MiB) rejected before touching file
        final String oversizedStr = repeatChar('A', 1024 * 1024 + 1);
        ExportGraph oversizedStrGraph = new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return Collections.singletonList(new ExportNode() {
                    @Override
                    public int id() {
                        return 1;
                    }

                    @Override
                    public Iterable<String> tags() {
                        return Collections.singletonList(oversizedStr);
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
        assertThrows(IllegalArgumentException.class, () -> exporter.export(oversizedStrGraph, pathStr));

        // Oversized byte array (> 16 MiB) rejected before touching file
        final byte[] oversizedBytes = new byte[16 * 1024 * 1024 + 1];
        ExportGraph oversizedBytesGraph = new ExportGraph() {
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
                        return Collections.singletonMap("blob", ExportAttributeValue.ofByteArray(oversizedBytes));
                    }
                });
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.emptyList();
            }
        };
        assertThrows(IllegalArgumentException.class, () -> exporter.export(oversizedBytesGraph, pathStr));

        // Verify original file contents were never truncated
        byte[] content = Files.readAllBytes(existing);
        assertEquals("untouched", new String(content, StandardCharsets.UTF_8));
    }

    @Test
    void exporterWritesAllTypesNullMetadataAndNonCollectionIterables(@TempDir Path tempDir) throws IOException {
        Path out = tempDir.resolve("all-types-exporter.dgb");
        final Map<String, ExportAttributeValue> allAttrs = new LinkedHashMap<>();
        allAttrs.put("s", ExportAttributeValue.ofString("val"));
        allAttrs.put("bt", ExportAttributeValue.ofBoolean(true));
        allAttrs.put("bf", ExportAttributeValue.ofBoolean(false));
        allAttrs.put("i", ExportAttributeValue.ofInt(42));
        allAttrs.put("l", ExportAttributeValue.ofLong(9999999999L));
        allAttrs.put("d", ExportAttributeValue.ofDouble(1.25));
        allAttrs.put("ba", ExportAttributeValue.ofByteArray(new byte[]{1, 2, 3}));

        // Pure non-Collection Iterable for tags to exercise the loop fallback in countIterable
        final Iterable<String> customTagIterable = () -> Collections.singletonList("CustomTag").iterator();

        ExportNode n1 = new ExportNode() {
            @Override
            public int id() {
                return 1;
            }

            @Override
            public Iterable<String> tags() {
                return customTagIterable;
            }

            @Override
            public Map<String, ExportAttributeValue> attributes() {
                return allAttrs;
            }
        };
        ExportNode n2 = new ExportNode() {
            @Override
            public int id() {
                return 2;
            }

            @Override
            public Iterable<String> tags() {
                return null;
            }

            @Override
            public Map<String, ExportAttributeValue> attributes() {
                return null;
            }
        };
        ExportEdge e1 = new ExportEdge() {
            @Override
            public int id() {
                return 10;
            }

            @Override
            public int sourceId() {
                return 1;
            }

            @Override
            public int targetId() {
                return 2;
            }

            @Override
            public Iterable<String> tags() {
                return null;
            }

            @Override
            public Map<String, ExportAttributeValue> attributes() {
                return null;
            }
        };

        ExportGraph graph = new ExportGraph() {
            @Override
            public Iterable<? extends ExportNode> nodes() {
                return java.util.Arrays.asList(n1, n2);
            }

            @Override
            public Iterable<? extends ExportEdge> edges() {
                return Collections.singletonList(e1);
            }
        };

        new DgbExporter().export(graph, out.toString());
        assertTrue(Files.size(out) > 22L);
    }

    @Test
    void exporterWritesEmptyGraphCleanly(@TempDir Path tempDir) throws IOException {
        Path out = tempDir.resolve("empty.dgb");
        new DgbExporter().export(emptyGraph(), out.toString());
        assertTrue(Files.exists(out));
        // Header (12) + dictSize (4) + footer (6) = 22 bytes
        assertEquals(22L, Files.size(out));
    }

    private static String repeatChar(char c, int count) {
        char[] arr = new char[count];
        java.util.Arrays.fill(arr, c);
        return new String(arr);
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

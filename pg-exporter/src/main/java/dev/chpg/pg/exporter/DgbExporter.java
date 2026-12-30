package dev.chpg.pg.exporter;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A utility for exporting an {@link ExportGraph} to the DirectGraphBuffer (.dgb) binary format.
 * <p>
 * <b>What it represents:</b> A serializer that converts in-memory graph models into a high-performance binary file.
 * <p>
 * <b>Why it exists:</b> To provide a mechanism to save graph data to disk for persistent storage, sharing, or loading into other tools.
 * <p>
 * <b>When to use it:</b> Use this when you have constructed an {@link ExportGraph} and need to write it to a {@code .dgb} file.
 * <p>
 * <b>Thread safety:</b> Instances of this class are stateless and thread-safe for concurrent use across multiple exports.
 */
public class DgbExporter {

    private static final int MAGIC_HEADER = 0x44474201;
    private static final int MAX_STRING_BYTES = 1024 * 1024;          // 1 MiB (matches pg-io reader limit)
    private static final int MAX_BYTE_ARRAY_BYTES = 16 * 1024 * 1024; // 16 MiB (matches pg-io reader limit)
    private static final int RESERVED_NODE_ID = Integer.MIN_VALUE;
    private static final byte[] MAGIC_FOOTER = new byte[]{0x45, 0x4F, 0x46, 0x44, 0x47, 0x42};

    /**
     * Constructs a new {@code DgbExporter}.
     */
    public DgbExporter() {}

    /**
     * Exports the given graph to the specified file path in the {@code .dgb} format.
     *
     * @param graph      the graph to export
     * @param outputPath the path where the {@code .dgb} file should be written
     * @throws IOException if an I/O error occurs during the export process
     * @throws NullPointerException if {@code graph}, {@code outputPath}, or any required element/tag/attribute entry is null
     * @throws IllegalArgumentException if a node uses the reserved ID {@link Integer#MIN_VALUE}, or a string/byte[] exceeds format limits
     */
    public void export(ExportGraph graph, String outputPath) throws IOException {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(outputPath, "outputPath cannot be null");

        Iterable<? extends ExportNode> nodes = Objects.requireNonNull(graph.nodes(), "graph.nodes() cannot be null");
        Iterable<? extends ExportEdge> edges = Objects.requireNonNull(graph.edges(), "graph.edges() cannot be null");

        Map<String, Integer> dictionary = new LinkedHashMap<>();

        // ==========================================
        // PASS 1: VALIDATE, COUNT & COMPUTE DICTIONARY (before opening/truncating outputPath)
        // ==========================================
        int nodeCount = 0;
        for (ExportNode node : nodes) {
            Objects.requireNonNull(node, "ExportNode cannot be null");
            if (node.id() == RESERVED_NODE_ID) {
                throw new IllegalArgumentException(
                    "Node ID cannot be Integer.MIN_VALUE (reserved sentinel in .dgb format)."
                );
            }
            harvestStrings(node.tags(), node.attributes(), dictionary);
            nodeCount++;
        }

        int edgeCount = 0;
        for (ExportEdge edge : edges) {
            Objects.requireNonNull(edge, "ExportEdge cannot be null");
            harvestStrings(edge.tags(), edge.attributes(), dictionary);
            edgeCount++;
        }

        // ==========================================
        // PASS 2: BINARY STREAMING
        // ==========================================
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(outputPath), 1024 * 1024))) { // 1MB Buffer

            // 1. Header
            out.writeInt(MAGIC_HEADER);
            out.writeInt(nodeCount);
            out.writeInt(edgeCount);

            // 2. Write Dictionary
            out.writeInt(dictionary.size());
            for (String str : dictionary.keySet()) {
                byte[] bytes = str.getBytes(StandardCharsets.UTF_8);
                out.writeInt(bytes.length);
                out.write(bytes);
            }

            // 3. Write Nodes
            for (ExportNode node : nodes) {
                out.writeInt(node.id());
                writeTags(node.tags(), dictionary, out);
                writeAttributes(node.attributes(), dictionary, out);
            }

            // 4. Write Edges
            for (ExportEdge edge : edges) {
                out.writeInt(edge.id());
                out.writeInt(edge.sourceId());
                out.writeInt(edge.targetId());
                writeTags(edge.tags(), dictionary, out);
                writeAttributes(edge.attributes(), dictionary, out);
            }

            // 5. Write Footer
            out.write(MAGIC_FOOTER);
        }
    }

    // --- Helper Methods ---

    private void addDictionaryString(String str, Map<String, Integer> dict) {
        Objects.requireNonNull(str, "Dictionary string (tag, attribute key, or string value) cannot be null");
        if (!dict.containsKey(str)) {
            int utf8Len = str.getBytes(StandardCharsets.UTF_8).length;
            if (utf8Len > MAX_STRING_BYTES) {
                throw new IllegalArgumentException(
                    "String length " + utf8Len + " bytes exceeds the 1MB .dgb ceiling limit."
                );
            }
            dict.put(str, dict.size());
        }
    }

    private void harvestStrings(Iterable<String> tags, Map<String, ExportAttributeValue> attributes,
                                Map<String, Integer> dict) {
        if (tags != null) {
            for (String tag : tags) {
                addDictionaryString(tag, dict);
            }
        }
        if (attributes != null) {
            for (Map.Entry<String, ExportAttributeValue> entry : attributes.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "Attribute key cannot be null");
                ExportAttributeValue val = Objects.requireNonNull(entry.getValue(), "Attribute value cannot be null for key: " + key);
                addDictionaryString(key, dict);

                if (val.getType() == ExportAttributeValue.Type.STRING) {
                    String strVal = (String) val.getValue();
                    addDictionaryString(strVal, dict);
                } else if (val.getType() == ExportAttributeValue.Type.BYTE_ARRAY) {
                    byte[] bytes = (byte[]) val.getValue();
                    if (bytes.length > MAX_BYTE_ARRAY_BYTES) {
                        throw new IllegalArgumentException(
                            "Byte array length " + bytes.length + " bytes exceeds the 16MB .dgb ceiling limit for key: " + key
                        );
                    }
                }
            }
        }
    }

    private void writeTags(Iterable<String> tags, Map<String, Integer> dict, DataOutputStream out) throws IOException {
        if (tags == null) {
            out.writeInt(0);
            return;
        }
        int count = countIterable(tags);
        out.writeInt(count);
        for (String tag : tags) {
            out.writeInt(dict.get(tag));
        }
    }

    private void writeAttributes(Map<String, ExportAttributeValue> attributes, Map<String, Integer> dict, DataOutputStream out) throws IOException {
        if (attributes == null) {
            out.writeInt(0);
            return;
        }
        out.writeInt(attributes.size());
        for (Map.Entry<String, ExportAttributeValue> entry : attributes.entrySet()) {
            out.writeInt(dict.get(entry.getKey())); // Write Key ID

            ExportAttributeValue val = entry.getValue();
            out.writeByte(val.getType().marker);    // Write Type Marker

            // Write Value Payload
            switch (val.getType()) {
                case STRING:
                    out.writeInt(dict.get((String) val.getValue()));
                    break;
                case INTEGER:
                    out.writeInt((Integer) val.getValue());
                    break;
                case LONG:
                    out.writeLong((Long) val.getValue());
                    break;
                case BOOLEAN:
                    out.writeByte(((Boolean) val.getValue()) ? 1 : 0);
                    break;
                case DOUBLE:
                    out.writeDouble((Double) val.getValue());
                    break;
                case BYTE_ARRAY:
                    byte[] bytes = (byte[]) val.getValue();
                    out.writeInt(bytes.length);
                    out.write(bytes);
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported ExportAttributeValue type: " + val.getType());
            }
        }
    }

    private int countIterable(Iterable<?> it) {
        if (it == null) {
            return 0;
        }
        if (it instanceof Collection) {
            return ((Collection<?>) it).size();
        }
        int count = 0;
        for (Object ignored : it) {
            count++;
        }
        return count;
    }
}

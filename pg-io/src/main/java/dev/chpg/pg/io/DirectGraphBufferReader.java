package dev.chpg.pg.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.EdgeFactory;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.GraphElement;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.api.NodeFactory;

/**
 * Reader for the DirectGraphBuffer (.dgb) serialization format.
 *
 * Rationale:
 * This format provides a blistering fast, bare-metal binary graph deserializer.
 *
 * An 8MB chunk size perfectly hits the mechanical sweet spot, allowing the Linux kernel
 * read-ahead prefetcher to run flawlessly while remaining within the CPU L3 cache.
 *
 * The chunking logic is strictly bounded to the payload region (excluding the 6-byte magic footer)
 * and controlled by ensureBytes() to handle dynamic metadata sizes.
 */
public class DirectGraphBufferReader {

    private static final int DEFAULT_BUFFER_SIZE = 8 * 1024 * 1024; // 8MB
    private static final int FOOTER_LENGTH = 6;
    private static final int MAX_SUPPORTED_NODES = 1 << 29;

    private static final byte TYPE_STRING = 0;
    private static final byte TYPE_BOOLEAN = 1;
    private static final byte TYPE_INT = 2;
    private static final byte TYPE_LONG = 3;
    private static final byte TYPE_DOUBLE = 4;
    private static final byte TYPE_BYTE_ARRAY = 5;

    /**
     * Reads a DirectGraphBuffer from the channel into the target graph using the default 8MB buffer size.
     * @param channel the file channel to read from
     * @param targetGraph the graph to populate
     * @param nodeFactory the factory to create nodes
     * @param edgeFactory the factory to create edges
     * @throws IOException if an I/O error occurs
     */
    public static void read(FileChannel channel, Graph targetGraph, NodeFactory nodeFactory, EdgeFactory edgeFactory) throws IOException {
        read(channel, targetGraph, nodeFactory, edgeFactory, DEFAULT_BUFFER_SIZE);
    }

    /**
     * Reads a DirectGraphBuffer from the channel into the target graph using the specified buffer size.
     * @param channel the file channel to read from
     * @param targetGraph the graph to populate
     * @param nodeFactory the factory to create nodes
     * @param edgeFactory the factory to create edges
     * @param bufferSize the size of the read buffer (must be at least 12 bytes)
     * @throws IOException if an I/O error occurs
     */
    public static void read(FileChannel channel, Graph targetGraph, NodeFactory nodeFactory, EdgeFactory edgeFactory, int bufferSize) throws IOException {
        Objects.requireNonNull(channel, "channel cannot be null");
        Objects.requireNonNull(targetGraph, "targetGraph cannot be null");
        Objects.requireNonNull(nodeFactory, "nodeFactory cannot be null");
        Objects.requireNonNull(edgeFactory, "edgeFactory cannot be null");
        if (bufferSize < DirectGraphBufferWriter.MIN_BUFFER_SIZE) {
            throw new IllegalArgumentException(
                "bufferSize must be at least " + DirectGraphBufferWriter.MIN_BUFFER_SIZE + " bytes: " + bufferSize
            );
        }

        // 1. Footer Validation (Jump to end)
        long fileSize = channel.size();
        if (fileSize < FOOTER_LENGTH) {
            throw new CorruptedGraphBufferException("File is too small to be a valid DirectGraphBuffer.");
        }

        channel.position(fileSize - FOOTER_LENGTH);
        ByteBuffer footerBuffer = ByteBuffer.allocate(FOOTER_LENGTH);
        while (footerBuffer.hasRemaining()) {
            int r = channel.read(footerBuffer);
            if (r == -1) {
                throw new CorruptedGraphBufferException("Failed to read magic footer.");
            }
        }

        if (!DirectGraphBufferWriter.matchesMagicFooter(footerBuffer.array())) {
            throw new CorruptedGraphBufferException("Invalid magic footer. Corrupted or incomplete DirectGraphBuffer.");
        }

        // 2. Rewind and Read Header (strictly bounded to [0, payloadLimit))
        channel.position(0);
        long payloadLimit = Math.max(0L, channel.size() - FOOTER_LENGTH);
        BoundedBufferReader reader = new BoundedBufferReader(channel, ByteBuffer.allocate(bufferSize), payloadLimit);
        reader.ensureBytes(12);

        int header = reader.getInt();
        if (header != DirectGraphBufferWriter.MAGIC_HEADER) {
            throw new CorruptedGraphBufferException(
                String.format("Invalid magic header. Expected 0x%08X but found 0x%08X. This is not a valid DirectGraphBuffer file.",
                              DirectGraphBufferWriter.MAGIC_HEADER, header)
            );
        }

        int totalNodes = reader.getInt();
        int totalEdges = reader.getInt();
        if (totalNodes < 0) {
            throw new CorruptedGraphBufferException("Total node count cannot be negative: " + totalNodes);
        }
        if (totalEdges < 0) {
            throw new CorruptedGraphBufferException("Total edge count cannot be negative: " + totalEdges);
        }
        if (totalNodes > MAX_SUPPORTED_NODES) {
            throw new CorruptedGraphBufferException("Total node count exceeds supported maximum: " + totalNodes);
        }

        // 3. Read Dictionary
        String[] dictionary = readDictionary(reader);

        // Validate minimum payload bytes required for nodes (12B each) and edges (20B each) BEFORE allocating IntIntMap
        long minTopologyBytes = totalNodes * 12L + totalEdges * 20L;
        if (minTopologyBytes > reader.remainingPayloadBytes()) {
            throw new CorruptedGraphBufferException(
                "Header counts (nodes=" + totalNodes + ", edges=" + totalEdges + ") imply more bytes ("
                + minTopologyBytes + ") than exist in the remaining payload (" + reader.remainingPayloadBytes() + ")."
            );
        }

        // Pre-allocate custom IntIntMap
        IntIntMap translationMap = new IntIntMap(totalNodes);

        // 4. Node Phase (Pass 1)
        readNodes(reader, targetGraph, nodeFactory, totalNodes, dictionary, translationMap);

        // 5. Edge Phase (Pass 2)
        readEdges(reader, targetGraph, edgeFactory, totalEdges, dictionary, translationMap);

        // 6. Verify exact consumption of payload (no trailing unparsed garbage before footer)
        if (reader.remainingPayloadBytes() != 0) {
            throw new CorruptedGraphBufferException(
                "Unexpected trailing payload bytes before magic footer: " + reader.remainingPayloadBytes() + " bytes remaining."
            );
        }
    }

    private static String[] readDictionary(BoundedBufferReader reader) throws IOException {
        reader.ensureBytes(4);
        int dictionarySize = reader.getInt();

        if (dictionarySize < 0) {
            throw new CorruptedGraphBufferException("Dictionary size cannot be negative: " + dictionarySize);
        }
        if (dictionarySize * 4L > reader.remainingPayloadBytes()) {
            throw new CorruptedGraphBufferException("Dictionary size " + dictionarySize + " implies more bytes than exist in the physical file.");
        }

        CharsetDecoder utf8Decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

        String[] dictionary = new String[dictionarySize];

        for (int i = 0; i < dictionarySize; i++) {
            reader.ensureBytes(4);
            int strLen = reader.getInt();

            if (strLen < 0) {
                throw new CorruptedGraphBufferException("String length cannot be negative: " + strLen);
            }
            if (strLen > DirectGraphBufferWriter.MAX_STRING_BYTES) {
                throw new CorruptedGraphBufferException("String length " + strLen + " bytes exceeds the 1MB ceiling limit.");
            }
            if (strLen > reader.remainingPayloadBytes()) {
                throw new CorruptedGraphBufferException("String length " + strLen + " exceeds available bytes in the physical file.");
            }

            byte[] strBytes = reader.readChunkedBytes(strLen, "dictionary entry " + i);
            try {
                dictionary[i] = utf8Decoder.decode(ByteBuffer.wrap(strBytes)).toString();
            } catch (CharacterCodingException e) {
                throw new CorruptedGraphBufferException("Invalid UTF-8 encoding in dictionary entry " + i + ": " + e.getMessage());
            }
        }
        return dictionary;
    }

    private static void readNodes(BoundedBufferReader reader, Graph targetGraph, NodeFactory nodeFactory, int totalNodes, String[] dictionary, IntIntMap translationMap) throws IOException {
        for (int i = 0; i < totalNodes; i++) {
            reader.ensureBytes(4);
            int fileNodeId = reader.getInt();
            if (fileNodeId == IntIntMap.EMPTY) {
                throw new CorruptedGraphBufferException("Node ID cannot be Integer.MIN_VALUE (reserved sentinel).");
            }
            if (translationMap.containsKey(fileNodeId)) {
                throw new CorruptedGraphBufferException("Duplicate node ID detected in .dgb file: " + fileNodeId);
            }

            Node newNode = nodeFactory.createNode();

            readTagsAndAttributes(reader, newNode, dictionary, fileNodeId);

            targetGraph.addNode(newNode);
            translationMap.put(fileNodeId, newNode.id());
        }
    }

    private static void readEdges(BoundedBufferReader reader, Graph targetGraph, EdgeFactory edgeFactory, int totalEdges, String[] dictionary, IntIntMap translationMap) throws IOException {
        for (int i = 0; i < totalEdges; i++) {
            reader.ensureBytes(12);
            int fileEdgeId = reader.getInt();
            int fileFromId = reader.getInt();
            int fileToId = reader.getInt();

            int actualFromId = translationMap.get(fileFromId);
            if (actualFromId == IntIntMap.EMPTY) {
                throw new CorruptedGraphBufferException("Edge ID " + fileEdgeId + " references missing source node ID: " + fileFromId);
            }

            int actualToId = translationMap.get(fileToId);
            if (actualToId == IntIntMap.EMPTY) {
                throw new CorruptedGraphBufferException("Edge ID " + fileEdgeId + " references missing target node ID: " + fileToId);
            }

            Optional<Node> fromNodeOpt = targetGraph.node(actualFromId);
            Optional<Node> toNodeOpt = targetGraph.node(actualToId);

            if (!fromNodeOpt.isPresent() || !toNodeOpt.isPresent()) {
                throw new CorruptedGraphBufferException("Edge references non-existent node ID.");
            }

            Edge newEdge = edgeFactory.createEdge(fromNodeOpt.get(), toNodeOpt.get());

            readTagsAndAttributes(reader, newEdge, dictionary, fileEdgeId);

            targetGraph.addEdge(newEdge);
        }
    }

    private static void readTagsAndAttributes(BoundedBufferReader reader, GraphElement element, String[] dictionary, int elementId) throws IOException {
        reader.ensureBytes(4);
        int tagCount = reader.getInt();
        if (tagCount < 0) {
            throw new CorruptedGraphBufferException("Tag count cannot be negative: " + tagCount + " for element ID: " + elementId);
        }
        if (tagCount * 4L > reader.remainingPayloadBytes()) {
            throw new CorruptedGraphBufferException("Tag count " + tagCount + " implies more bytes than exist in the remaining payload for element ID: " + elementId);
        }
        for (int j = 0; j < tagCount; j++) {
            reader.ensureBytes(4);
            int dictId = reader.getInt();
            if (dictId < 0 || dictId >= dictionary.length) {
                throw new CorruptedGraphBufferException("Dictionary ID out of bounds: " + dictId + ". The dictionary only contains " + dictionary.length + " entries. The .dgb file is corrupted while parsing tags for element ID: " + elementId);
            }
            element.tags().add(dictionary[dictId]);
        }

        reader.ensureBytes(4);
        int attrCount = reader.getInt();
        if (attrCount < 0) {
            throw new CorruptedGraphBufferException("Attribute count cannot be negative: " + attrCount + " for element ID: " + elementId);
        }
        if (attrCount * 5L > reader.remainingPayloadBytes()) {
            throw new CorruptedGraphBufferException("Attribute count " + attrCount + " implies more bytes than exist in the remaining payload for element ID: " + elementId);
        }
        for (int j = 0; j < attrCount; j++) {
            reader.ensureBytes(5); // key dictId (4) + type marker (1)
            int keyDictId = reader.getInt();
            if (keyDictId < 0 || keyDictId >= dictionary.length) {
                throw new CorruptedGraphBufferException("Dictionary ID out of bounds: " + keyDictId + ". The dictionary only contains " + dictionary.length + " entries. The .dgb file is corrupted while parsing attributes for element ID: " + elementId);
            }
            String key = dictionary[keyDictId];

            byte marker = reader.get();
            AttributeValue attrValue;

            if (marker == TYPE_STRING) {
                reader.ensureBytes(4);
                int valDictId = reader.getInt();
                if (valDictId < 0 || valDictId >= dictionary.length) {
                    throw new CorruptedGraphBufferException("Dictionary ID out of bounds: " + valDictId + ". The dictionary only contains " + dictionary.length + " entries. The .dgb file is corrupted while parsing attributes for element ID: " + elementId);
                }
                attrValue = AttributeValue.value(dictionary[valDictId]);
            } else if (marker == TYPE_BOOLEAN) {
                reader.ensureBytes(1);
                byte b = reader.get();
                if (b != 0 && b != 1) {
                    throw new CorruptedGraphBufferException("Invalid boolean byte value " + b + " for element ID: " + elementId);
                }
                attrValue = AttributeValue.value(b == 1);
            } else if (marker == TYPE_INT) {
                reader.ensureBytes(4);
                attrValue = AttributeValue.value(reader.getInt());
            } else if (marker == TYPE_LONG) {
                reader.ensureBytes(8);
                attrValue = AttributeValue.value(reader.getLong());
            } else if (marker == TYPE_DOUBLE) {
                reader.ensureBytes(8);
                attrValue = AttributeValue.value(reader.getDouble());
            } else if (marker == TYPE_BYTE_ARRAY) {
                reader.ensureBytes(4);
                int len = reader.getInt();
                byte[] data = readByteArrayTieredStrategy(len, reader, elementId);
                attrValue = AttributeValue.value(data);
            } else {
                throw new CorruptedGraphBufferException("Invalid attribute type marker detected: " + marker + ". Expected a value between 0 and 5 while parsing attributes for GraphElement ID: " + elementId);
            }

            element.attributes().put(key, attrValue);
        }
    }

    /**
     * Reads a byte array using a chunked strategy.
     * Continuously pulls from the buffer and refills it until the entire array is read,
     * cleanly handling data boundaries that span across chunks.
     */
    private static byte[] readByteArrayTieredStrategy(int len, BoundedBufferReader reader, int elementId) throws IOException {
        if (len < 0) {
            throw new CorruptedGraphBufferException("Byte array length cannot be negative: " + len + " for element ID: " + elementId);
        }
        if (len > DirectGraphBufferWriter.MAX_BYTE_ARRAY_BYTES) {
            throw new CorruptedGraphBufferException("Byte array length " + len + " bytes exceeds the 16MB ceiling limit for element ID: " + elementId);
        }
        if (len > reader.remainingPayloadBytes()) {
            throw new CorruptedGraphBufferException("Byte array length " + len + " exceeds available bytes in the physical file for element ID: " + elementId);
        }

        return reader.readChunkedBytes(len, "byte array for element ID: " + elementId);
    }

    /**
     * Buffered reader strictly capped at {@code payloadLimit} so the trailing 6-byte magic footer
     * is never visible to payload parsing.
     */
    private static final class BoundedBufferReader {
        private final FileChannel channel;
        private final ByteBuffer buffer;
        private final long payloadLimit;
        private long channelBytesRead = 0L;

        BoundedBufferReader(FileChannel channel, ByteBuffer buffer, long payloadLimit) throws IOException {
            this.channel = channel;
            this.buffer = buffer;
            this.payloadLimit = payloadLimit;
            this.buffer.clear();
            fillFromChannel();
            this.buffer.flip();
        }

        long remainingPayloadBytes() {
            return (payloadLimit - channelBytesRead) + buffer.remaining();
        }

        void ensureBytes(int requiredBytes) throws IOException {
            if (buffer.remaining() < requiredBytes) {
                compactAndRefill();
                if (buffer.remaining() < requiredBytes) {
                    throw new CorruptedGraphBufferException(
                        "Unexpected end of file. Required " + requiredBytes + " bytes but only " +
                        buffer.remaining() + " were available. The .dgb file is truncated."
                    );
                }
            }
        }

        byte get() {
            return buffer.get();
        }

        int getInt() {
            return buffer.getInt();
        }

        long getLong() {
            return buffer.getLong();
        }

        double getDouble() {
            return buffer.getDouble();
        }

        byte[] readChunkedBytes(int len, String context) throws IOException {
            byte[] data = new byte[len];
            int offset = 0;
            while (offset < len) {
                int remainingInBuffer = buffer.remaining();
                if (remainingInBuffer == 0) {
                    compactAndRefill();
                    remainingInBuffer = buffer.remaining();
                    if (remainingInBuffer == 0) {
                        throw new CorruptedGraphBufferException("Unexpected end of file while reading " + context);
                    }
                }
                int bytesToRead = Math.min(len - offset, remainingInBuffer);
                buffer.get(data, offset, bytesToRead);
                offset += bytesToRead;
            }
            return data;
        }

        private void compactAndRefill() throws IOException {
            buffer.compact();
            fillFromChannel();
            buffer.flip();
        }

        private void fillFromChannel() throws IOException {
            long unreadInChannel = payloadLimit - channelBytesRead;
            if (unreadInChannel <= 0) {
                return;
            }
            int originalLimit = buffer.limit();
            int maxToRead = (int) Math.min(buffer.remaining(), unreadInChannel);
            buffer.limit(buffer.position() + maxToRead);
            try {
                while (buffer.hasRemaining()) {
                    int n = channel.read(buffer);
                    if (n == -1) {
                        break;
                    }
                    channelBytesRead += n;
                }
            } finally {
                buffer.limit(originalLimit);
            }
        }
    }
}

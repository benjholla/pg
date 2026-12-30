package dev.chpg.pg.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IoAuditRegressionTest {

    @Test
    void hugeHeaderNodeCountRejectedBeforeIntIntMapAllocation(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("dos-nodes.dgb");
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.allocate(32);
            buf.putInt(DirectGraphBufferWriter.MAGIC_HEADER);
            buf.putInt(500_000_000); // Would allocate ~8GB if not bounds-checked
            buf.putInt(0);
            buf.putInt(0); // dictionarySize = 0
            buf.put(DirectGraphBufferWriter.magicFooter());
            buf.flip();
            ch.write(buf);
        }

        GlobalGraph target = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            assertThrows(CorruptedGraphBufferException.class,
                    () -> DirectGraphBufferReader.read(ch, target, target.factory(), target.factory()));
        }
    }

    @Test
    void trailingGarbageBeforeFooterIsRejected(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("trailing.dgb");
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.allocate(32);
            buf.putInt(DirectGraphBufferWriter.MAGIC_HEADER);
            buf.putInt(0); // nodes
            buf.putInt(0); // edges
            buf.putInt(0); // dict
            buf.putInt(0xDEADBEEF); // trailing garbage!
            buf.put(DirectGraphBufferWriter.magicFooter());
            buf.flip();
            ch.write(buf);
        }

        GlobalGraph target = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            assertThrows(CorruptedGraphBufferException.class,
                    () -> DirectGraphBufferReader.read(ch, target, target.factory(), target.factory()));
        }
    }

    @Test
    void dictionaryStringLargerThanBufferSizeRoundTripsCleanly(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("small-buf.dgb");
        String longTag = "T".repeat(250);
        String longVal = "V".repeat(300);

        GlobalGraph src = new GlobalGraph();
        Node n = src.factory().createNode();
        n.tags().add(longTag);
        n.attributes().put("payload", AttributeValue.value(longVal));
        src.addNode(n);

        // Buffer size = 16 bytes (much smaller than 250 / 300 byte dictionary strings)
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            DirectGraphBufferWriter.write(src, ch, 16);
        }

        GlobalGraph dst = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            DirectGraphBufferReader.read(ch, dst, dst.factory(), dst.factory(), 16);
        }

        assertEquals(1, dst.nodes().size());
        Node loaded = dst.nodes().one().orElseThrow();
        assertTrue(loaded.tags().contains(longTag));
        assertEquals(AttributeValue.value(longVal), loaded.attributes().get("payload"));
    }

    @Test
    void malformedUtf8InDictionaryIsRejected(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("bad-utf8.dgb");
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.allocate(64);
            buf.putInt(DirectGraphBufferWriter.MAGIC_HEADER);
            buf.putInt(0);
            buf.putInt(0);
            buf.putInt(1); // dict size = 1
            buf.putInt(2); // 2 invalid UTF-8 bytes
            buf.put(new byte[]{(byte) 0xFF, (byte) 0xFE});
            buf.put(DirectGraphBufferWriter.magicFooter());
            buf.flip();
            ch.write(buf);
        }

        GlobalGraph dst = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            assertThrows(CorruptedGraphBufferException.class,
                    () -> DirectGraphBufferReader.read(ch, dst, dst.factory(), dst.factory()));
        }
    }

    @Test
    void invalidBooleanByteAndDuplicateNodeIdAreRejected(@TempDir Path tempDir) throws IOException {
        // 1. Invalid boolean byte (2 instead of 0/1)
        Path badBool = tempDir.resolve("bad-bool.dgb");
        try (FileChannel ch = FileChannel.open(badBool, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            byte[] key = "flag".getBytes(StandardCharsets.UTF_8);
            ByteBuffer buf = ByteBuffer.allocate(128);
            buf.putInt(DirectGraphBufferWriter.MAGIC_HEADER);
            buf.putInt(1); // 1 node
            buf.putInt(0); // 0 edges
            buf.putInt(1); // 1 dict entry
            buf.putInt(key.length);
            buf.put(key);
            buf.putInt(1); // nodeId
            buf.putInt(0); // tagCount
            buf.putInt(1); // attrCount
            buf.putInt(0); // keyDictId
            buf.put((byte) 1); // TYPE_BOOLEAN
            buf.put((byte) 2); // invalid boolean byte
            buf.put(DirectGraphBufferWriter.magicFooter());
            buf.flip();
            ch.write(buf);
        }

        GlobalGraph dst1 = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(badBool, StandardOpenOption.READ)) {
            assertThrows(CorruptedGraphBufferException.class,
                    () -> DirectGraphBufferReader.read(ch, dst1, dst1.factory(), dst1.factory()));
        }

        // 2. Duplicate fileNodeId
        Path dupNode = tempDir.resolve("dup-node.dgb");
        try (FileChannel ch = FileChannel.open(dupNode, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.allocate(128);
            buf.putInt(DirectGraphBufferWriter.MAGIC_HEADER);
            buf.putInt(2); // 2 nodes
            buf.putInt(0); // 0 edges
            buf.putInt(0); // 0 dict entries
            buf.putInt(42);
            buf.putInt(0);
            buf.putInt(0);
            buf.putInt(42); // duplicate nodeId!
            buf.putInt(0);
            buf.putInt(0);
            buf.put(DirectGraphBufferWriter.magicFooter());
            buf.flip();
            ch.write(buf);
        }

        GlobalGraph dst2 = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(dupNode, StandardOpenOption.READ)) {
            assertThrows(CorruptedGraphBufferException.class,
                    () -> DirectGraphBufferReader.read(ch, dst2, dst2.factory(), dst2.factory()));
        }
    }

    @Test
    void intIntMapCapacityGuardAndEmptyValueRejection() {
        IntIntMap map = new IntIntMap(8); // targetCapacity 16 -> capacity 16
        assertThrows(IllegalArgumentException.class, () -> map.put(1, IntIntMap.EMPTY));
        assertFalse(map.containsKey(1));

        // Fill up to capacity - 1 (15 entries), next distinct key must fail cleanly instead of infinite loop
        for (int i = 0; i < 15; i++) {
            map.put(i, i + 100);
            assertTrue(map.containsKey(i));
        }
        // Overwriting an existing key still succeeds
        map.put(0, 999);
        assertEquals(999, map.get(0));

        // Inserting a 16th distinct key would eliminate the empty probe slot and must throw
        assertThrows(IllegalStateException.class, () -> map.put(100, 200));
    }

    @Test
    void writerValidatesBeforeTruncatingExistingFile(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("existing.dgb");
        byte[] original = "keep-me".getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);

        GlobalGraph g = new GlobalGraph();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            assertThrows(IllegalArgumentException.class, () -> DirectGraphBufferWriter.write(g, ch, 8));
        }
        assertEquals("keep-me", Files.readString(file));
    }
}

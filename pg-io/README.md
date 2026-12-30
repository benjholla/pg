# pg-io

The `pg-io` module handles binary serialization and deserialization of property graphs. It depends strictly on `pg-api` and works transparently across any `Graph` implementation (`pg-global`, `pg-multiverse`, or custom backends).

## DirectGraphBuffer (`.dgb`)

`pg-io` implements the **DirectGraphBuffer** (`.dgb`) binary format via `DirectGraphBufferWriter` and `DirectGraphBufferReader`. External Java 8 systems can also produce `.dgb` files directly using the standalone `pg-exporter` module (`DgbExporter`).

### File Format Specification

* **Byte Order:** Big-Endian (standard `java.nio.ByteBuffer` / `java.io.DataOutputStream` network byte order).
* **String Encoding:** Strict UTF-8 (malformed byte sequences are rejected on read).
* **Minimum Valid File Size:** 22 bytes (`12`-byte header + `4`-byte dictionary count + `6`-byte footer for an empty graph).

```mermaid
classDiagram
    class DirectGraphBufferFile {
        +HeaderBlock header
        +DictionaryBlock dictionary
        +NodesBlock nodes
        +EdgesBlock edges
        +FooterBlock footer
    }

    class HeaderBlock {
        +int32 magic (0x44474201)
        +int32 totalNodes
        +int32 totalEdges
    }

    class DictionaryBlock {
        +int32 dictionarySize
        +DictionaryEntry[] entries
    }

    class DictionaryEntry {
        +int32 strLen
        +byte[] stringUtf8
    }

    class NodesBlock {
        +NodeEntry[] nodes
    }

    class NodeEntry {
        +int32 nodeId
        +Tags tags
        +Attributes attributes
    }

    class EdgesBlock {
        +EdgeEntry[] edges
    }

    class EdgeEntry {
        +int32 edgeId
        +int32 sourceId
        +int32 targetId
        +Tags tags
        +Attributes attributes
    }

    class Tags {
        +int32 tagCount
        +int32[] dictIds
    }

    class Attributes {
        +int32 attrCount
        +AttributeEntry[] entries
    }

    class AttributeEntry {
        +int32 keyDictId
        +byte typeMarker
        +Payload payload
    }

    class Payload {
        <<union>>
        +Type 0 String (int32 valDictId)
        +Type 1 Boolean (byte 1=true, 0=false)
        +Type 2 Int (int32 value)
        +Type 3 Long (int64 value)
        +Type 4 Double (float64 value)
        +Type 5 ByteArray (int32 length, byte[] data)
    }

    class FooterBlock {
        +byte[6] magic (0x45 0x4F 0x46 0x44 0x47 0x42)
    }

    DirectGraphBufferFile *-- HeaderBlock
    DirectGraphBufferFile *-- DictionaryBlock
    DirectGraphBufferFile *-- NodesBlock
    DirectGraphBufferFile *-- EdgesBlock
    DirectGraphBufferFile *-- FooterBlock
    DictionaryBlock *-- DictionaryEntry
    NodesBlock *-- NodeEntry
    EdgesBlock *-- EdgeEntry
    NodeEntry *-- Tags
    NodeEntry *-- Attributes
    EdgeEntry *-- Tags
    EdgeEntry *-- Attributes
    Attributes *-- AttributeEntry
    AttributeEntry *-- Payload
```

### Limits, Sentinels & Validation

Both writer (`DirectGraphBufferWriter` / `DgbExporter`) and reader (`DirectGraphBufferReader`) enforce strict bounds and integrity checks:

* **Magic Header:** `0x44 0x47 0x42 0x01` (`"DGB"` + format version `1`).
* **Magic Footer:** `0x45 0x4F 0x46 0x44 0x47 0x42` (`"EOFDGB"`).
* **Reserved Node ID Sentinel:** `Integer.MIN_VALUE` (`-2147483648`) is reserved internally by `IntIntMap` and rejected on both write and read. Both positive and negative signed 32-bit node IDs (except `Integer.MIN_VALUE`) are supported and must be unique within the file.
* **String Ceiling:** Each dictionary UTF-8 string is capped at **1 MiB** (`1,048,576` bytes).
* **Byte Array Ceiling:** Each `ByteArray` attribute value is capped at **16 MiB** (`16,777,216` bytes).
* **Boolean Encoding:** Boolean payloads must be strictly `0` (`false`) or `1` (`true`); any other byte throws `CorruptedGraphBufferException`.
* **Buffer Size Floor:** Custom buffer sizes passed to `read`/`write` must be at least `12` bytes (default: `8 MiB`). Values larger than the configured buffer are streamed in chunks.
* **Payload Framing & DoS Defense:**
  * On **read**, the reader jumps to `channel.size() - 6` to verify the magic footer, then strictly caps payload reading at `payloadLimit = channel.size() - 6` so footer bytes can never leak into payload parsing.
  * Before allocating `IntIntMap` or arrays, the reader verifies that declared header counts (`totalNodes`, `totalEdges`), dictionary counts, tag/attribute counts, and byte lengths cannot exceed the remaining physical payload bytes.
  * After reading all nodes and edges, any unconsumed trailing bytes before the magic footer are rejected with `CorruptedGraphBufferException`.
* **Non-Destructive Write Pre-Validation:** On **write**, inputs, node IDs, and dictionary/byte-array limits are validated before calling `channel.truncate(0)` so invalid writes do not destroy existing files.

### Implementation Notes

* **Interface-Driven:** `DirectGraphBufferWriter` and `DirectGraphBufferReader` interact strictly with `pg-api` interfaces (`Graph`, `Node`, `Edge`, `NodeFactory`, `EdgeFactory`).
* **Two-Pass Contiguous Layout:** All nodes are written and read before all edges, ensuring every edge endpoint can be resolved in O(1) during pass 2.
* **Buffered `FileChannel` I/O:** Uses an 8 MiB `ByteBuffer` by default with `ByteBuffer.compact()` and chunked reads/writes for large strings and byte arrays.
* **`IntIntMap` ID Translation:** Because target graph factories assign their own IDs on load, `DirectGraphBufferReader` maps file node IDs to freshly created target node IDs using an open-addressed primitive `IntIntMap` pre-sized to a power of two at `<= 0.5` load factor, avoiding boxed `HashMap<Integer, Integer>` allocations.

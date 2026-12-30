package dev.chpg.pg.api;

import java.util.Arrays;

/**
 * <b>What it represents:</b> A strictly typed, memory-safe property value within the graph ecosystem.
 * <p>
 * <b>Why it exists:</b> To provide a memory-safe, predictable, and serialization-friendly type system for graph properties while preventing object-header bloat.
 * <p>
 * <b>When to use it:</b> Use {@code AttributeValue} exclusively when mapping key-value properties onto a {@link Node} or {@link Edge} via an {@link AttributeMap}.
 * <p>
 * <b>Common usage patterns:</b>
 * <ul>
 * <li>Creating values via static factories: {@code AttributeValue.value("Alice")}</li>
 * <li>Extracting values using modern Java pattern matching (switch expressions).</li>
 * </ul>
 * <p>
 * <b>Thread safety:</b> All implementations of {@code AttributeValue} are immutable records and are inherently thread-safe.
 * <p>
 * <b>Performance characteristics:</b> Restricted to primitives and String/byte[] to ensure exact 1:1 mapping during binary serialization without reflection overhead.
 * <p>
 * This sealed interface purposefully restricts graph attributes to a highly curated 
 * subset of Java primitives and core types: {@code String}, {@code boolean}, {@code int}, 
 * {@code long}, {@code double}, and {@code byte[]}.
 * <p>
 * <b>Architectural Rationale for Subset Selection:</b>
 * <ul>
 * <li><b>Heap Optimization (The Object Padding Fallacy):</b> Because these values must be 
 * wrapped in objects (records) to satisfy the interface, they are subject to the JVM's 
 * 8-byte memory alignment. A hypothetical {@code ShortValue} or {@code ByteValue} record
 * would consume the exact same amount of heap space (typically 24 bytes, or 16 bytes with compressed oops enabled) as an
 * {@code IntegerValue}. Excluding smaller primitives prevents API bloat without sacrificing
 * memory efficiency.</li>
 * <li><b>Pattern Matching Simplicity:</b> Restricting the number of permitted implementations 
 * drastically reduces the exhaustive branch requirements for downstream consumers. When 
 * extracting properties via Java {@code switch} expressions, developers only need to handle 
 * a maximum of 6 branches rather than the full suite of Java primitives.</li>
 * <li><b>JSON &amp; Transport Interoperability:</b> This specific subset perfectly mirrors
 * native JSON data types (String, Number, Boolean). This guarantees a frictionless, 
 * 1-to-1 serialization pipeline in the {@code pg-io} module.</li>
 * </ul>
 * <p>
 * <b>The Character Exclusion (Why {@code StringValue} instead of {@code CharValue}?):</b>
 * <ul>
 * <li><b>The Surrogate Pair Safety Net:</b> A single 16-bit {@code char} cannot physically represent 
 * many modern Unicode characters (e.g., emojis, complex mathematical symbols), which require 
 * 32 bits (a surrogate pair). Forcing text through {@code StringValue} guarantees that multi-byte
 * characters are preserved perfectly without silent data truncation.</li>
 * <li><b>Encoding Translation Delegation:</b> Java holds text in memory as UTF-16, but external 
 * systems (JSON, web viewers) expect UTF-8. By requiring {@code String}, the library delegates 
 * the complex byte-shifting of UTF-8 translation entirely to the standard JDK libraries during 
 * serialization.</li>
 * <li><b>Compact Strings (JDK 9+):</b> Modern JVMs optimize {@code String} to be backed by a 
 * {@code byte[]} rather than a {@code char[]}. For standard ASCII text, a {@code StringValue} is
 * actually more memory-efficient per character than forcing the JVM to allocate a 16-bit 
 * {@code char} wrapper and bypass its native string optimizations.</li>
 * </ul>
 * <p>
 * <b>Implementation Note:</b> For complex application objects, standard 32-bit floats, single characters, or
 * external schemas that do not fit natively into this subset, consumers must map them to 
 * standard types (e.g., passing a {@code char} as a 1-character {@code String}) or serialize 
 * them and utilize the {@code ByteArrayValue} escape hatch.
 */
public sealed interface AttributeValue permits
    AttributeValue.StringValue,
    AttributeValue.BooleanValue,
    AttributeValue.IntegerValue,
    AttributeValue.LongValue,
    AttributeValue.DoubleValue,
    AttributeValue.ByteArrayValue {


    /**
     * Creates a new {@link StringValue} instance.
     *
     * @param value the string value
     * @return an AttributeValue containing the string
     */
    static StringValue value(String value) {
        java.util.Objects.requireNonNull(value, "value cannot be null");
        return new StringValue(value);
    }

    /**
     * Creates a new {@link BooleanValue} instance.
     *
     * @param value the boolean value
     * @return an AttributeValue containing the boolean
     */
    static BooleanValue value(boolean value) { return new BooleanValue(value); }

    /**
     * Creates a new {@link IntegerValue} instance.
     *
     * @param value the integer value
     * @return an AttributeValue containing the integer
     */
    static IntegerValue value(int value) { return new IntegerValue(value); }

    /**
     * Creates a new {@link LongValue} instance.
     *
     * @param value the long value
     * @return an AttributeValue containing the long
     */
    static LongValue value(long value) { return new LongValue(value); }

    /**
     * Creates a new {@link DoubleValue} instance.
     *
     * @param value the double value
     * @return an AttributeValue containing the double
     */
    static DoubleValue value(double value) { return new DoubleValue(value); }

    /**
     * Creates a new {@link ByteArrayValue} instance.
     *
     * @param value the byte array value
     * @return an AttributeValue containing the byte array
     */
    static ByteArrayValue value(byte[] value) {
        java.util.Objects.requireNonNull(value, "value cannot be null");
        return new ByteArrayValue(value);
    }

    /**
     * Unsupported. Prevents silent widening of char to int.
     *
     * @param value the char value
     * @return nothing, throws exception
     */
    static AttributeValue value(char value) {
        throw new IllegalArgumentException("char is not a supported AttributeValue. Use String instead.");
    }

    /**
     * Unsupported. Prevents silent widening of short to int.
     *
     * @param value the short value
     * @return nothing, throws exception
     */
    static AttributeValue value(short value) {
        throw new IllegalArgumentException("short is not a supported AttributeValue. Use int instead.");
    }

    /**
     * Unsupported. Prevents silent widening of byte to int.
     *
     * @param value the byte value
     * @return nothing, throws exception
     */
    static AttributeValue value(byte value) {
        throw new IllegalArgumentException("byte is not a supported AttributeValue. Use int instead.");
    }

    /**
     * Unsupported. Prevents silent widening of float to double.
     *
     * @param value the float value
     * @return nothing, throws exception
     */
    static AttributeValue value(float value) {
        throw new IllegalArgumentException("float is not a supported AttributeValue. Use double instead.");
    }

    // 1. Strings
    /**
     * Represents a string attribute value.
     *
     * @param value the underlying string
     */
    record StringValue(String value) implements AttributeValue {
        /**
         * Constructs a new StringValue, rejecting null strings.
         *
         * @param value the underlying string
         */
        public StringValue {
            java.util.Objects.requireNonNull(value, "value cannot be null");
        }
    }

    // 2. Primitives
    /**
     * Represents a boolean attribute value.
     *
     * @param value the underlying boolean
     */
    record BooleanValue(boolean value) implements AttributeValue {}

    /**
     * Represents an integer attribute value.
     *
     * @param value the underlying integer
     */
    record IntegerValue(int value) implements AttributeValue {}

    /**
     * Represents a long attribute value.
     * <p>
     * <b>Warning:</b> When serialized to JSON for web clients, values outside the safe integer range
     * (between -(2^53 - 1) and 2^53 - 1) will lose precision because JavaScript treats all numbers as double-precision floats.
     *
     * @param value the underlying long
     */
    record LongValue(long value) implements AttributeValue {}

    /**
     * Represents a double attribute value.
     *
     * @param value the underlying double
     */
    record DoubleValue(double value) implements AttributeValue {}

    // 3. The Escape Hatch
    /**
     * Represents a raw byte array attribute value. Used as an escape hatch for complex types.
     *
     * @param value the underlying byte array
     */
    record ByteArrayValue(byte[] value) implements AttributeValue {

        /**
         * Constructs a new ByteArrayValue, defensively copying the provided array.
         *
         * @param value the byte array to wrap
         */
        public ByteArrayValue {
            java.util.Objects.requireNonNull(value, "value");
            value = value.clone();
        }

        /**
         * Returns a defensive copy of the underlying byte array.
         *
         * @return a clone of the byte array
         */
        @Override
        public byte[] value() {
            return value.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) { return true; }
            if (o instanceof ByteArrayValue that) {
                return Arrays.equals(this.value, that.value);
            }
            return false;
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }
    }
}

package dev.chpg.pg.multiverse.ephemeral;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.multiverse.universe.UniverseNode;
import dev.chpg.pg.multiverse.universe.UniverseEdge;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A transaction-aware map view for properties on shadowed universe elements.
 */
public class ShadowAttributeMap extends AbstractMap<String, AttributeValue> implements AttributeMap {

    @Override
    public void clear() {
        getPendingAttributes().clear();
        for (String key : backingAttributes.keySet()) {
            getOrComputeRemovedAttributes().add(key);
        }
    }

    @Override
    public void replaceAll(java.util.function.BiFunction<? super String, ? super AttributeValue, ? extends AttributeValue> function) {
        AttributeMap.super.replaceAll(function);
    }

    // Explicitly delegate all compute-like default methods to AttributeMap default implementation to bypass AbstractMap logic.
    @Override
    public AttributeValue compute(String key, java.util.function.BiFunction<? super String, ? super AttributeValue, ? extends AttributeValue> remappingFunction) {
        return AttributeMap.super.compute(key, remappingFunction);
    }
    @Override
    public AttributeValue computeIfAbsent(String key, java.util.function.Function<? super String, ? extends AttributeValue> mappingFunction) {
        return AttributeMap.super.computeIfAbsent(key, mappingFunction);
    }
    @Override
    public AttributeValue computeIfPresent(String key, java.util.function.BiFunction<? super String, ? super AttributeValue, ? extends AttributeValue> remappingFunction) {
        return AttributeMap.super.computeIfPresent(key, remappingFunction);
    }
    @Override
    public AttributeValue merge(String key, AttributeValue value, java.util.function.BiFunction<? super AttributeValue, ? super AttributeValue, ? extends AttributeValue> remappingFunction) {
        return AttributeMap.super.merge(key, value, remappingFunction);
    }

    @Override
    public AttributeValue putIfAbsent(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        return AttributeMap.super.putIfAbsent(key, value);
    }

    @Override
    public void putAll(Map<? extends String, ? extends AttributeValue> m) {
        Objects.requireNonNull(m, "Attribute map cannot be null");
        for (Entry<? extends String, ? extends AttributeValue> entry : m.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "Attribute key cannot be null");
            Objects.requireNonNull(entry.getValue(), "Attribute value cannot be null");
        }
        for (Entry<? extends String, ? extends AttributeValue> entry : m.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public boolean replace(String key, AttributeValue oldValue, AttributeValue newValue) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(oldValue, "Old attribute value cannot be null");
        Objects.requireNonNull(newValue, "New attribute value cannot be null");
        AttributeValue current = get(key);
        if (!Objects.equals(current, oldValue)) {
            return false;
        }
        put(key, newValue);
        return true;
    }

    @Override
    public AttributeValue replace(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        AttributeValue current = get(key);
        if (current != null) {
            put(key, value);
        }
        return current;
    }

    private final EphemeralGraph transaction;
    private final AttributeMap backingAttributes;
    private final int id;
    private final boolean isNode;

    /**
     * Constructs a shadow attribute map for a universe node.
     * @param transaction the ephemeral transaction
     * @param backingNode the backing universe node
     */
    public ShadowAttributeMap(EphemeralGraph transaction, UniverseNode backingNode) {
        this.transaction = Objects.requireNonNull(transaction, "Transaction cannot be null");
        this.backingAttributes = Objects.requireNonNull(backingNode, "Backing node cannot be null").attributes();
        this.id = backingNode.id();
        this.isNode = true;
    }

    /**
     * Constructs a shadow attribute map for a universe edge.
     * @param transaction the ephemeral transaction
     * @param backingEdge the backing universe edge
     */
    public ShadowAttributeMap(EphemeralGraph transaction, UniverseEdge backingEdge) {
        this.transaction = Objects.requireNonNull(transaction, "Transaction cannot be null");
        this.backingAttributes = Objects.requireNonNull(backingEdge, "Backing edge cannot be null").attributes();
        this.id = backingEdge.id();
        this.isNode = false;
    }

    private Map<String, AttributeValue> getPendingAttributes() {
        return isNode ? transaction.getPendingNodeAttributes(id) : transaction.getPendingEdgeAttributes(id);
    }
    private Map<String, AttributeValue> getOrComputePendingAttributes() {
        return isNode ? transaction.getOrComputePendingNodeAttributes(id) : transaction.getOrComputePendingEdgeAttributes(id);
    }

    private Set<String> getRemovedAttributes() {
        return isNode ? transaction.getRemovedNodeAttributes(id) : transaction.getRemovedEdgeAttributes(id);
    }
    private Set<String> getOrComputeRemovedAttributes() {
        return isNode ? transaction.getOrComputeRemovedNodeAttributes(id) : transaction.getOrComputeRemovedEdgeAttributes(id);
    }

    @Override
    public AttributeValue put(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");

        // Clear any tombstone for this key
        boolean wasTombstoned = getRemovedAttributes().remove(key);

        // Buffer the overwrite/addition
        AttributeValue previousPending = getOrComputePendingAttributes().put(key, value);

        // Return standard map semantics (previous value if existed)
        if (previousPending != null) {
            return previousPending;
        }
        return wasTombstoned ? null : backingAttributes.get(key);
    }

    @Override
    public AttributeValue get(Object key) {
        if (!(key instanceof String strKey)) {
            return null;
        }
        // 1. Is it explicitly deleted in this transaction?
        if (getRemovedAttributes().contains(strKey)) {
            return null;
        }
        // 2. Is there a pending uncommitted overwrite?
        AttributeValue pending = getPendingAttributes().get(strKey);
        if (pending != null) {
            return pending;
        }
        // 3. Fall back to the core universe engine
        return backingAttributes.get(strKey);
    }

    @Override
    public AttributeValue remove(Object key) {
        if (!(key instanceof String strKey)) {
            return null;
        }
        if (getRemovedAttributes().contains(strKey)) {
            return null;
        }
        AttributeValue pendingVal = getPendingAttributes().remove(strKey);
        AttributeValue universeVal = backingAttributes.get(strKey);

        // If it exists in the backing universe, drop a tombstone to mask it
        if (universeVal != null) {
            getOrComputeRemovedAttributes().add(strKey);
        }

        return pendingVal != null ? pendingVal : universeVal;
    }

    @Override
    public boolean containsKey(Object key) {
        if (!(key instanceof String strKey)) {
            return false;
        }
        if (getRemovedAttributes().contains(strKey)) {
            return false;
        }
        return getPendingAttributes().containsKey(strKey) ||
               backingAttributes.containsKey(strKey);
    }

    private Map<String, AttributeValue> buildComposite() {
        Map<String, AttributeValue> composite = new HashMap<>();
        for (Map.Entry<String, AttributeValue> entry : backingAttributes.entrySet()) {
            composite.put(entry.getKey(), entry.getValue());
        }
        for (String tombstone : getRemovedAttributes()) {
            composite.remove(tombstone);
        }
        composite.putAll(getPendingAttributes());
        return composite;
    }

    @Override
    public Set<Map.Entry<String, AttributeValue>> entrySet() {
        return new AbstractSet<Map.Entry<String, AttributeValue>>() {
            @Override
            public int size() {
                return buildComposite().size();
            }

            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) {
                    return false;
                }
                if (!(entry.getKey() instanceof String key)) {
                    return false;
                }
                AttributeValue val = ShadowAttributeMap.this.get(key);
                return val != null && val.equals(entry.getValue());
            }

            @Override
            public boolean remove(Object o) {
                if (!(o instanceof Map.Entry<?, ?> entry)) {
                    return false;
                }
                if (!(entry.getKey() instanceof String key)) {
                    return false;
                }
                AttributeValue val = ShadowAttributeMap.this.get(key);
                if (val != null && val.equals(entry.getValue())) {
                    ShadowAttributeMap.this.remove(key);
                    return true;
                }
                return false;
            }

            @Override
            public void clear() {
                ShadowAttributeMap.this.clear();
            }

            @Override
            public Iterator<Map.Entry<String, AttributeValue>> iterator() {
                Iterator<Map.Entry<String, AttributeValue>> delegate = buildComposite().entrySet().iterator();
                return new Iterator<Map.Entry<String, AttributeValue>>() {
                    private String lastKey = null;

                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public Map.Entry<String, AttributeValue> next() {
                        Map.Entry<String, AttributeValue> e = delegate.next();
                        final String k = e.getKey();
                        lastKey = k;
                        return new AbstractMap.SimpleEntry<>(k, e.getValue()) {
                            @Override
                            public AttributeValue setValue(AttributeValue value) {
                                Objects.requireNonNull(value, "Attribute value cannot be null");
                                AttributeValue old = ShadowAttributeMap.this.put(k, value);
                                super.setValue(value);
                                return old;
                            }
                        };
                    }

                    @Override
                    public void remove() {
                        if (lastKey == null) {
                            throw new IllegalStateException("next() has not been called, or remove() has already been called.");
                        }
                        delegate.remove();
                        ShadowAttributeMap.this.remove(lastKey);
                        lastKey = null;
                    }
                };
            }
        };
    }
}

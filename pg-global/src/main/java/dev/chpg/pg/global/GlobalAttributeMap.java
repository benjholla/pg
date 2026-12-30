package dev.chpg.pg.global;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.AttributeValue;

/**
 * Attributes map arbitrary keys to object values.
 */
public final class GlobalAttributeMap implements AttributeMap {

    private final Map<String, AttributeValue> delegate;

    /**
     * Constructs a new, empty {@code GlobalAttributeMap}.
     */
    public GlobalAttributeMap() {
        this.delegate = new HashMap<>();
    }

    /**
     * Constructs a new {@code GlobalAttributeMap} containing the mappings from the specified map.
     *
     * @param m the map whose mappings are to be placed in this map
     */
    public GlobalAttributeMap(Map<? extends String, ? extends AttributeValue> m) {
        this.delegate = new HashMap<>();
        this.putAll(m);
    }

    @Override
    public int size() {
        return delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    @Override
    public boolean containsKey(Object key) {
        return delegate.containsKey(key);
    }

    @Override
    public boolean containsValue(Object value) {
        return delegate.containsValue(value);
    }

    @Override
    public AttributeValue get(Object key) {
        return delegate.get(key);
    }

    @Override
    public AttributeValue remove(Object key) {
        return delegate.remove(key);
    }

    @Override
    public void clear() {
        delegate.clear();
    }

    @Override
    public Set<String> keySet() {
        return delegate.keySet();
    }

    @Override
    public Collection<AttributeValue> values() {
        return delegate.values();
    }

    @Override
    public Set<Entry<String, AttributeValue>> entrySet() {
        return new java.util.AbstractSet<Entry<String, AttributeValue>>() {
            private final Set<Entry<String, AttributeValue>> backing = delegate.entrySet();

            @Override
            public java.util.Iterator<Entry<String, AttributeValue>> iterator() {
                java.util.Iterator<Entry<String, AttributeValue>> it = backing.iterator();
                return new java.util.Iterator<Entry<String, AttributeValue>>() {
                    @Override
                    public boolean hasNext() {
                        return it.hasNext();
                    }

                    @Override
                    public Entry<String, AttributeValue> next() {
                        Entry<String, AttributeValue> entry = it.next();
                        return new Entry<String, AttributeValue>() {
                            @Override
                            public String getKey() {
                                return entry.getKey();
                            }

                            @Override
                            public AttributeValue getValue() {
                                return entry.getValue();
                            }

                            @Override
                            public AttributeValue setValue(AttributeValue value) {
                                Objects.requireNonNull(value, "Attribute value cannot be null");
                                return entry.setValue(value);
                            }

                            @Override
                            public boolean equals(Object o) {
                                return entry.equals(o);
                            }

                            @Override
                            public int hashCode() {
                                return entry.hashCode();
                            }
                        };
                    }

                    @Override
                    public void remove() {
                        it.remove();
                    }
                };
            }

            @Override
            public int size() {
                return backing.size();
            }

            @Override
            public boolean contains(Object o) {
                return backing.contains(o);
            }

            @Override
            public boolean remove(Object o) {
                return backing.remove(o);
            }

            @Override
            public void clear() {
                backing.clear();
            }
        };
    }

    @Override
    public AttributeValue put(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        return delegate.put(key, value);
    }

    @Override
    public void putAll(Map<? extends String, ? extends AttributeValue> m) {
        Objects.requireNonNull(m, "Attribute map cannot be null");
        for (Map.Entry<? extends String, ? extends AttributeValue> entry : m.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "Attribute key cannot be null");
            Objects.requireNonNull(entry.getValue(), "Attribute value cannot be null");
        }
        delegate.putAll(m);
    }

    @Override
    public AttributeValue putIfAbsent(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        return delegate.putIfAbsent(key, value);
    }

    @Override
    public AttributeValue replace(String key, AttributeValue value) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(value, "Attribute value cannot be null");
        return delegate.replace(key, value);
    }

    @Override
    public boolean replace(String key, AttributeValue oldValue, AttributeValue newValue) {
        Objects.requireNonNull(key, "Attribute key cannot be null");
        Objects.requireNonNull(oldValue, "Attribute old value cannot be null");
        Objects.requireNonNull(newValue, "Attribute new value cannot be null");
        return delegate.replace(key, oldValue, newValue);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) { return true; }
        return delegate.equals(o);
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public String toString() {
        return delegate.toString();
    }

}

package dev.chpg.pg.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ApiAuditRegressionTest {

    private static final class SimpleTagSet extends HashSet<String> implements TagSet {
        private static final long serialVersionUID = 1L;
    }

    private static final class SimpleAttributeMap extends HashMap<String, AttributeValue> implements AttributeMap {
        private static final long serialVersionUID = 1L;

        @Override
        public AttributeValue compute(String key,
                java.util.function.BiFunction<? super String, ? super AttributeValue, ? extends AttributeValue> remappingFunction) {
            return AttributeMap.super.compute(key, remappingFunction);
        }

        @Override
        public AttributeValue remove(Object key) {
            if (!containsKey(key)) {
                throw new IllegalStateException("remove() must not be called for absent key in compute()");
            }
            return super.remove(key);
        }
    }

    private static final class StubNode implements Node {
        private final int id;
        private final SimpleTagSet tags = new SimpleTagSet();
        private final SimpleAttributeMap attrs = new SimpleAttributeMap();

        StubNode(int id) {
            this.id = id;
        }

        @Override
        public int id() {
            return id;
        }

        @Override
        public TagSet tags() {
            return tags;
        }

        @Override
        public AttributeMap attributes() {
            return attrs;
        }
    }

    private static final class StubEdge implements Edge {
        private final int id;
        private final Node from;
        private final Node to;
        private final SimpleTagSet tags = new SimpleTagSet();
        private final SimpleAttributeMap attrs = new SimpleAttributeMap();

        StubEdge(int id, Node from, Node to) {
            this.id = id;
            this.from = from;
            this.to = to;
        }

        @Override
        public int id() {
            return id;
        }

        @Override
        public Node from() {
            return from;
        }

        @Override
        public Node to() {
            return to;
        }

        @Override
        public TagSet tags() {
            return tags;
        }

        @Override
        public AttributeMap attributes() {
            return attrs;
        }
    }

    @Test
    void stringValueRejectsNull() {
        assertThrows(NullPointerException.class, () -> AttributeValue.value((String) null));
        assertThrows(NullPointerException.class, () -> new AttributeValue.StringValue(null));
    }

    @Test
    void attributeMapComputeOnAbsentKeyReturningNullDoesNotRemove() {
        SimpleAttributeMap map = new SimpleAttributeMap();
        assertNull(map.compute("missing", (k, v) -> null));
        assertFalse(map.containsKey("missing"));

        AttributeValue inserted = map.compute("k", (k, v) -> AttributeValue.value("v1"));
        assertEquals(AttributeValue.value("v1"), inserted);
        assertEquals(AttributeValue.value("v1"), map.get("k"));

        assertNull(map.compute("k", (k, v) -> null));
        assertFalse(map.containsKey("k"));
    }

    @Test
    void genericImmutableNodeAndEdgeSetsHandleNullContainsAndRejectAllMutators() {
        StubNode n1 = new StubNode(1);
        StubNode n2 = new StubNode(2);
        StubEdge e1 = new StubEdge(10, n1, n2);

        GenericImmutableNodeSet nodeSet = new GenericImmutableNodeSet(Set.of(n1));
        assertFalse(nodeSet.contains(null));
        assertEquals(1, nodeSet.size());
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.add(n2));
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.remove(n1));
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.addAll(Set.of(n2)));
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.retainAll(Set.of(n2)));
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.removeAll(Set.of(n1)));
        assertThrows(UnsupportedOperationException.class, () -> nodeSet.removeIf(n -> true));
        assertThrows(UnsupportedOperationException.class, nodeSet::clear);

        GenericImmutableEdgeSet edgeSet = new GenericImmutableEdgeSet(Set.of(e1));
        assertFalse(edgeSet.contains(null));
        assertEquals(1, edgeSet.size());
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.add(e1));
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.remove(e1));
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.addAll(Set.of(e1)));
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.retainAll(Set.of(e1)));
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.removeAll(Set.of(e1)));
        assertThrows(UnsupportedOperationException.class, () -> edgeSet.removeIf(e -> true));
        assertThrows(UnsupportedOperationException.class, edgeSet::clear);
    }

    @Test
    void immutableEmptySetsShortCircuitFiltersAndRejectAllMutators() {
        StubNode n1 = new StubNode(1);
        StubEdge e1 = new StubEdge(10, n1, n1);

        NodeSet emptyNodes = NodeSet.empty();
        assertTrue(emptyNodes.withAnyTag("A", "B").isEmpty());
        assertTrue(emptyNodes.withAllTags("A", "B").isEmpty());
        assertTrue(emptyNodes.withAttribute("k").isEmpty());
        assertTrue(emptyNodes.withAttribute("k", AttributeValue.value(1)).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.add(n1));
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.remove(n1));
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.addAll(Collections.singleton(n1)));
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.retainAll(Collections.emptySet()));
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.removeAll(Collections.emptySet()));
        assertThrows(UnsupportedOperationException.class, () -> emptyNodes.removeIf(n -> true));
        assertThrows(UnsupportedOperationException.class, emptyNodes::clear);

        EdgeSet emptyEdges = EdgeSet.empty();
        assertTrue(emptyEdges.withAnyTag("A", "B").isEmpty());
        assertTrue(emptyEdges.withAllTags("A", "B").isEmpty());
        assertTrue(emptyEdges.withAttribute("k").isEmpty());
        assertTrue(emptyEdges.withAttribute("k", AttributeValue.value(1)).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.add(e1));
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.remove(e1));
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.addAll(Collections.singleton(e1)));
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.retainAll(Collections.emptySet()));
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.removeAll(Collections.emptySet()));
        assertThrows(UnsupportedOperationException.class, () -> emptyEdges.removeIf(e -> true));
        assertThrows(UnsupportedOperationException.class, emptyEdges::clear);
    }

    @Test
    void deferredSetsDefensivelyCloneVarargsAndRejectAllMutators() {
        StubNode n1 = new StubNode(1);
        n1.tags().add("Alpha");
        n1.attributes().put("k", AttributeValue.value("v"));

        StubNode n2 = new StubNode(2);
        n2.tags().add("Beta");

        NodeSet baseNodes = new GenericImmutableNodeSet(Set.of(n1, n2));
        String[] tags = new String[]{"Alpha"};
        NodeSet filteredNodes = baseNodes.withAnyTag(tags);
        tags[0] = "Beta"; // mutating caller array must not affect deferred predicate

        assertEquals(Set.of(1), filteredNodes.ids());
        assertArrayEquals(new int[]{1}, filteredNodes.toIdArray());
        assertTrue(filteredNodes.contains(n1));
        assertFalse(filteredNodes.contains(n2));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.add(n2));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.remove(n1));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.addAll(Set.of(n2)));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.retainAll(Set.of(n1)));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.removeAll(Set.of(n1)));
        assertThrows(UnsupportedOperationException.class, () -> filteredNodes.removeIf(n -> true));
        assertThrows(UnsupportedOperationException.class, filteredNodes::clear);

        StubEdge e1 = new StubEdge(11, n1, n2);
        e1.tags().add("Alpha");
        StubEdge e2 = new StubEdge(12, n2, n1);
        e2.tags().add("Beta");

        EdgeSet baseEdges = new GenericImmutableEdgeSet(Set.of(e1, e2));
        String[] edgeTags = new String[]{"Alpha"};
        EdgeSet filteredEdges = baseEdges.withAllTags(edgeTags);
        edgeTags[0] = "Beta";

        assertEquals(Set.of(11), filteredEdges.ids());
        assertArrayEquals(new int[]{11}, filteredEdges.toIdArray());
        assertTrue(filteredEdges.contains(e1));
        assertFalse(filteredEdges.contains(e2));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.add(e2));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.remove(e1));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.addAll(Set.of(e2)));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.retainAll(Set.of(e1)));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.removeAll(Set.of(e1)));
        assertThrows(UnsupportedOperationException.class, () -> filteredEdges.removeIf(e -> true));
        assertThrows(UnsupportedOperationException.class, filteredEdges::clear);

        Iterator<Node> it = filteredNodes.iterator();
        assertTrue(it.hasNext());
        assertEquals(n1, it.next());
        assertThrows(UnsupportedOperationException.class, it::remove);
    }
}

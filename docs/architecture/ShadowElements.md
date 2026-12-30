# Architectural Brief: Shadow Elements

## Overview

In `pg-multiverse`, an `EphemeralGraph` layers uncommitted mutations on top of a baseline `Universe`. To prevent mutations made inside a transaction from leaking directly into the `Universe` before `promote()`, baseline elements accessed through an `EphemeralGraph` are wrapped in **Shadow Elements** (`ShadowNode` and `ShadowEdge`).

Shadow elements are lightweight transactional proxies that combine committed `Universe` state with the enclosing `EphemeralGraph`'s uncommitted delta buffers.

## 1. Zero-Copy Wrapping & Identity

When a baseline `UniverseNode` or `UniverseEdge` is read or queried through an `EphemeralGraph`, the engine wraps it in a `ShadowNode` or `ShadowEdge`:

* **Minimal Footprint:** Each shadow element holds only two references: the owning `EphemeralGraph` transaction and its backing `UniverseNode` (or `UniverseEdge`).
* **ID Parity & Symmetric Equality:** A `ShadowNode` returns the exact positive `int id()` of its backing `UniverseNode` (and `ShadowEdge` returns its backing `UniverseEdge`'s positive ID). `equals()` and `hashCode()` are symmetric between `UniverseNode`/`ShadowNode` and `UniverseEdge`/`ShadowEdge` based on type family and primitive ID, while graph/set boundaries enforce `Universe` and transaction ownership.

## 2. Transactional Property Interception

### Tags (`ShadowTagSet`)

`ShadowTagSet` intercepts all `TagSet` reads and writes for a shadowed element:

* **Reads (`contains`, `size`, `iterator`):** Merges the backing `Universe` tag set with the transaction's pending tag additions while subtracting the transaction's tag tombstones.
* **Writes (`add`, `addAll`):** Validates non-null tags, clears any matching tombstone, and buffers the tag in the transaction's pending-additions map. Returns `true` only if the tag was not already effectively present.
* **Deletes (`remove`, `clear`, `iterator().remove()`, `retainAll`, `removeIf`):** Removes any pending addition and, if the tag exists in the backing `Universe`, records a tombstone so the tag is masked within this transaction without mutating the `Universe`.

### Attributes (`ShadowAttributeMap`)

`ShadowAttributeMap` intercepts all `AttributeMap` operations:

* **Reads (`get`, `containsKey`, `size`, `entrySet`):** Checks the tombstone log first, then pending overwrites, and finally falls back to the backing `Universe` attribute map.
* **Writes (`put`, `putAll`, `putIfAbsent`, `replace`, `Entry.setValue`):** Rejects `null` keys and values, computes the effective previous value (returning `null` if the key was previously tombstoned), clears any tombstone, and records the new value in the pending-writes map.
* **Deletes (`remove`, `clear`, `keySet().remove`, `entrySet().remove`):** Computes the effective previous value, removes any pending write, and records a tombstone if the key exists in the backing `Universe`.
* **Default Bulk Ops:** Delegates `compute`, `computeIfAbsent`, `computeIfPresent`, `merge`, and `replaceAll` through `AttributeMap`'s default implementations so every mutation passes through transactional `put`/`remove`.

## 3. Shadow Sets and Iterators

### `ShadowNodeSet` and `ShadowEdgeSet`

Composite read-only `NodeSet` / `EdgeSet` views that merge a `Universe`-backed baseline set with an `EphemeralGraph`'s local additions and tombstones:

* **Exact Membership:** `contains(Object)` checks tombstones, local ephemeral elements, and—for `UniverseNode`/`ShadowNode` (or `UniverseEdge`/`ShadowEdge`) belonging to the same `Universe`—verifies membership against the underlying `backingSet` (not merely global `Universe` existence), so filtered/subset views remain exact.
* **Unmodifiable Contract:** Mutating methods (`add`, `remove`, `addAll`, `retainAll`, `removeAll`, `removeIf`, `clear`) throw `UnsupportedOperationException`; topology changes must go through `EphemeralGraph`.
* **Set Algebra Firewall:** `union`, `intersect`, and `difference` validate compatible element/set types and `Universe` ownership, rejecting foreign engines and foreign universes with `IllegalArgumentException`.

### `ShadowNodeIterator` and `ShadowEdgeIterator`

Lazy iterators that traverse the backing `Universe` elements, skip tombstoned IDs, and wrap each yielded baseline element in a `ShadowNode` / `ShadowEdge` on demand before advancing to local ephemeral elements.

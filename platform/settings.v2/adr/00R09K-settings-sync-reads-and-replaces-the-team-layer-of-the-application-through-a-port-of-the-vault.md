# 00R09K. Settings Sync reads and replaces the team layer of the application through a port of the vault

Date: 2026-12-02T19:21:21Z

## Status

Accepted ([IJPL-263554](https://youtrack.jetbrains.com/issue/IJPL-263554)).

## Context

Settings Sync must read the values that the team layer of the application stores. After a merge with the values of
another device, it must put the result back.

The vault is the source of truth for a layer
([ADR 0057](./0057-the-vault-is-the-source-of-truth-and-a-provider-is-a-persistence-port.md)). The file
`app.settings.json` gets a write only after a debounce
([ADR 0061](./0061-the-vault-persists-on-a-debounced-save-signal.md)). While a save is pending, the vault drops
what the file watcher reports for that file. So the file is the wrong place for Settings Sync:

- A read of the file can miss the last write.
- A write of the file is lost when a save is pending, and the next save replaces the file.

The public key API is not sufficient either. A read through a key gives the value that the key reads, so it cannot
tell a stored value from the default. A collect needs that difference. It sends each stored value as it is, also a
value that equals the default, and a key with no stored value gets no entry
([ADR 00R5XI](../../settings-sync-core/adr/00R5XI-settings-sync-carries-the-application-values-of-the-keys-with-a-sync-category.md)). A
listener of the key API watches one key, but Settings Sync must learn about each change of the whole layer.

## Decision

**The vault gives an internal port, `AppTeamLayerPort`, for the team layer of the application. Settings Sync reads
the layer and replaces it only through this port.**

- `read` returns the layer. It takes no lock.
- `update` replaces the layer with the result of a transform. The read of the layer, the transform and the
  replacement run under the write lock of the vault. The vault then notifies the listeners of the changed keys and
  schedules the save of the file, as for a write of a key.
- `addChangeListener` uses the coordinates in the vault's change events to detect changes to this layer.
- The port is `@Internal` and lives in the vault module. It gives no other layer and no other context.

## Consequences

- A change from another device does not race with a pending save, and a write of the user between the read and the
  replacement is not lost.
- The port can store a value of a key that no loaded plugin declares. Settings Sync does not use this ability,
  because it writes only the values of the active keys.
- The port runs no validator and no read-only check. The caller decides which values it stores. A value that the
  serializer of a key cannot read gives the default at a read
  ([ADR 0178](./0178-an-enum-is-stored-by-its-constant-name-with-no-conversion.md)).
- The transform runs under the write lock. So it must be fast, and it must not write a setting.
- The change listener fires after an `update` that changes the layer. A write that stores an equal value can also
  fire it.
- A caller that reports changes must compare the layer with what it already knows.
- The resulting behavior is in the [Settings Sync spec](../spec/settings-sync.spec.md).

## Rejected alternatives

### Settings Sync writes `app.settings.json`, and the file watcher installs it

It needs no change of the vault. But the vault drops the report of the watcher while a save is pending, so a change
from another device can be lost. A read of the file can also miss a write that is not saved yet.

### The public key API

It needs no new entry point. But a read through a key cannot tell a stored value from the default, and a listener of
a key does not watch the whole layer.

### A separate layer for the synced values, with its own file

It gives the application a local tier for Settings Sync, as
[ADR 0076](./0076-settings-have-three-localities-a-write-goes-to-local-by-default-and-team-editing-is-a-per-machine-mode.md)
has for a project. But it changes where a write at the application lands, which
[ADR 0149](./0149-the-application-layer-has-no-local-locality.md) decided. It still needs a merge per key, so it
needs the same kind of port.

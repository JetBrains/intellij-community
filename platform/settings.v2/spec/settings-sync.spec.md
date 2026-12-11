---
name: Settings Sync
description: Requirements for the sync of the application values of the keys between the IDE instances of one account.
style: plain-1
targets:
  - ../shared/src/com/intellij/platform/settings/v2/impl/AppTeamLayerPort.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/AppSettingsTransfer.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsVaultImpl.kt
---

# Settings Sync

Status: Draft
Date: 2026-12-02

## Summary

Settings Sync carries settings between the IDE instances of one account. To carry the values of the keys, it must
read and replace the values that the team layer of the application stores. This spec covers the access to that
layer: a port of the vault, and a path for each stored value. See [Setting Keys](setting-keys.spec.md) for the sync
category of a key.

## Goals

- Give the team layer of the application to the code that carries its values to another device, with no race
  against a save of its file.
- Address each stored value of the layer, also a value of a key that no loaded plugin declares.

## Non-goals

- Project values, file values and environmental values.
- The import of settings from another IDE or from a settings archive.
- A change of the Settings Sync page.

## Requirements

### Port of the team layer

- The vault must give the team layer of the application through an internal port.
  See [ADR 00R09K](../adr/00R09K-settings-sync-reads-and-replaces-the-team-layer-of-the-application-through-a-port-of-the-vault.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- A read through the port must return the stored values of the team layer only. It must not return a value of the
  environmental layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update through the port must replace the layer in one step, and must schedule the save of its file.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update must wait for a running application reload and transform the reloaded layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update must keep a write whose save is pending.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update must be able to remove a stored value. The key then resolves its default.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update must fire the listener of each key that it changes.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- A change to the team layer must fire its listener, whatever its source.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- A change to another layer must not fire the team layer listener.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt
- An update that leaves the team layer unchanged must not fire its listener.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAppTeamLayerPortTest.kt

### Value paths

- A stored value must have one path. The path of a plain key is its identity. The path of a child key of a slotted
  storage is the identity of each map key and its slot, the outermost first, and then the identity of the child key.
  [@test] ../test/src/com/intellij/platform/settings/v2/AppSettingsTransferTest.kt
- A path must resolve to a loaded key only when the storage chain of the key is the map keys of the path.
  [@test] ../test/src/com/intellij/platform/settings/v2/AppSettingsTransferTest.kt
- The removal of the last value of a slot must remove the slot, and the removal of the last slot must remove the
  storage entry.
  [@test] ../test/src/com/intellij/platform/settings/v2/AppSettingsTransferTest.kt
- Two values that are equal for a key must have the same text, whatever the wrapper of a number is.
  [@test] ../test/src/com/intellij/platform/settings/v2/AppSettingsTransferTest.kt

## Open Questions / Risks

- No production code uses the port and the paths yet. The provider that gives the values to Settings Sync is not a
  part of this spec yet.

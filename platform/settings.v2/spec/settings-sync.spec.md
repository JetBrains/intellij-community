---
name: Settings Sync
description: Requirements for the sync of the application values of the keys between the IDE instances of one account.
style: plain-1
targets:
  - ../shared/src/com/intellij/platform/settings/v2/impl/AppTeamLayerPort.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/AppSettingsTransfer.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsVaultImpl.kt
  - ../settingsSync/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncProvider.kt
  - ../settingsSync/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSync.kt
  - ../settingsSync/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettings.kt
  - ../settingsSync/src/com/intellij/platform/settings/v2/settingsSync/appSettingsSyncRules.kt
  - ../settingsSync/resources/intellij.platform.settings.v2.settingsSync.xml
---

# Settings Sync

Status: Draft
Date: 2026-12-02

## Summary

Settings Sync carries settings between the IDE instances of one account. This spec covers the values of the keys.
A provider of Settings Sync gives it the values that the team layer of the application stores, for each key that
declares a sync category. The provider reaches the layer through a port of the vault. The core provider contract is in
[Settings Sync Providers](../../settings-sync-core/spec/settings-providers.spec.md). See
[Setting Keys](setting-keys.spec.md) for the sync category of a key.

## Goals

- Keep the sync of a setting when it moves from a `PersistentStateComponent` to a key.
- Keep the changes of two devices that change different keys at the same time.
- Keep the six sync categories and the choices of the user.

## Non-goals

- A sync between the XML storage and the key storage of one setting. See
  [ADR 00R5XJ](../../settings-sync-core/adr/00R5XJ-settings-sync-carries-no-value-between-the-xml-storage-and-the-key-storage-of-one-setting.md).
- Project values, file values and environmental values.
- The import of settings from another IDE or from a settings archive.
- The import of the XML values of the account into the keys, when the sync starts with the settings of the account.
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
- Two equal values for one key must have the same text, regardless of the number wrapper or map entry order.
  [@test] ../test/src/com/intellij/platform/settings/v2/AppSettingsTransferTest.kt

### Synced state

- The provider must have the id `settingsV2`, and its file must be `app.settings.jsonl`.
  See [ADR 00R5XI](../../settings-sync-core/adr/00R5XI-settings-sync-carries-the-application-values-of-the-keys-with-a-sync-category.md).
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- The file must have one line per entry, in the order of the paths. A line must hold the path and the JSON value.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt
- The read of a file must not fail. A line that is no entry must stay in the state and in the file as it is.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt
- For a path that several lines hold, the last line must win.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt

### Active keys

- A key must be active only when it declares a sync category that is on, and it accepts the application context.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- A key with the category `NONE`, an environmental key, and a key that no loaded plugin declares must never be
  active.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt

### Collect

- The state must hold each stored value of each active key, also a value that equals the default of its key.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- The state must hold the stored value of a child key of a slotted storage for each slot, also for a slot that this
  device does not use, such as the slot of another OS.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- The state must keep the recorded entry of each key that is not active, and each line that the provider cannot
  read. The provider must not read the layer for such a key.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- At the first collect of an IDE session, a recorded entry of an active key with no stored value must stay in the
  state, and the layer must get its value. The same holds for a key that was not active at the collect before.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- At a later collect, an active key with no stored value must have no entry. So a reset of a key to its default
  removes its entry.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt

### Apply

- The layer must take the value of an entry of an active key that differs from the state that this IDE gave last.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- The incoming state must count as one unit, as the file of a `PersistentStateComponent` does. An active key with
  no entry has no stored value on the account.
- The layer must lose the stored value of an active key whose entry another device removed.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- An apply must write the local OS value to its slot and keep the other OS slots.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- An apply must not change a local value of an entry that the other devices did not change.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- For each map, an apply must keep the order of its existing entries and append new entries in incoming order.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- An apply must not change the value of a key that is not active.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
- When the sync starts with the settings of the account, the state of the account must replace the values of the
  active keys. The layer must lose the stored value of an active key that has no entry on the account.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/AppSettingsSyncRulesTest.kt
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- When the sync starts with the settings of an account that holds no state of the keys, the layer must stay as it
  is. The next push must hold its values.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt

### Merge

- A merge must take, for each entry, the side that differs from the base. When both sides differ, the newer side
  must win. See [Settings Sync Providers](../../settings-sync-core/spec/settings-providers.spec.md) for the newer side.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt
- A merge with no base must keep the entries of both sides.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt
- A merge must treat a line that the provider cannot read as an entry.
  [@test] ../test/src/com/intellij/platform/settings/v2/settingsSync/SyncedAppSettingsTest.kt

### Report of local changes

- The provider must report a change of the layer to Settings Sync when the state differs from the state that
  Settings Sync has from this IDE. It must report only while Settings Sync is on.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- A provider change report must hold no state. Settings Sync collects the provider state when it handles the report.
  See [Settings Sync Providers](../../settings-sync-core/spec/settings-providers.spec.md) for event ordering.
- A local change and a change of another key on the account must both stay, in each order in which Settings Sync
  gets the report and the change of the account.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- The provider must wait until the layer stayed unchanged for a short time before a report.
- A change of the choice of the categories must lead to a report.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt
- The provider must start to listen to the layer at the first collect, not before.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt

### Remote development

- On a remote development host, the provider must not send local values of settings v2 keys.
  [@test] ../../settings-sync-core/tests/com/intellij/settingsSync/core/SettingsV2SyncTest.kt

## Error Handling

- A failure in a collect must be logged. The collect must then return the recorded state.
- A failure in an apply must be logged. The layer must then stay as it was.
- A failure in the provider must not reach Settings Sync. Settings Sync turns itself off on such a failure.

## Open Questions / Risks

- A reset can be lost when the IDE closes before its report. The first collect after a restart cannot tell it from
  a value that never reached the layer.
  [IJPL-265322](https://youtrack.jetbrains.com/issue/IJPL-265322) tracks the fix.
- When the sync starts with the settings of the account, an active key that the account never held loses its
  value. Examples are a key of a plugin that only this device has, and a key of a newer IDE version. The file of a
  `PersistentStateComponent` that only this device has stays in the same case.
- When the account holds no state of the keys, the values of this device reach the account only with the next push.
  The start of the sync does not push them.
- A local change of a key that the provider did not report yet is lost when Settings Sync applies a change of the
  account to the same key first. When Settings Sync gets the report first, the IDE side wins the merge.
- The settings log merges the state file as text before it asks the provider. Two changes on neighbor lines give a
  conflict, and the settings log then asks the provider. The result for two changes on lines that are not neighbors
  is not known.
- An entry of a key of a plugin that is not loaded is relayed and not applied. Whether the layer gets its value when
  the plugin loads later in the same session is not specified.
- A setting can travel in the file of a roaming component and in the state of the keys at the same time, when a
  writer of the key also writes the component. The two have different conflict rules: the later file wins as a
  whole, and the keys merge per entry. So after two changes of one setting at the same time, the component and the
  key of one device can hold different values. This follows from the two rules.

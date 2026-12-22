---
name: Settings Sync Providers
description: Requirements for provider state in Settings Sync core.
style: plain-1
targets:
  - ../src/com/intellij/settingsSync/core/SettingsProvider.kt
  - ../src/com/intellij/settingsSync/core/SettingsSyncBridge.kt
  - ../src/com/intellij/settingsSync/core/SettingsSyncFiltering.kt
  - ../src/com/intellij/settingsSync/core/SettingsChangeListener.kt
  - ../src/com/intellij/settingsSync/core/SettingsSyncIdeMediator.kt
  - ../src/com/intellij/settingsSync/core/SettingsSyncIdeMediatorImpl.kt
  - ../src/com/intellij/settingsSync/core/GitSettingsLog.kt
  - ../src/com/intellij/settingsSync/core/config/SettingsSyncPanelFactory.kt
---

# Settings Sync Providers

Status: Draft
Date: 2026-12-16

## Summary

Settings Sync providers store and sync state that the standard component mechanism cannot handle. This spec covers provider collection, reporting, merging, and remote development.

## Goals

- Keep provider state in the settings log.
- Apply provider changes in event order.

## Non-goals

- Provider-specific value models and serialization.
- Settings v2 key behavior. See [the Settings v2 bridge spec](../../settings.v2/spec/settings-sync.spec.md).

## Requirements

- Settings Sync must pass each provider its recorded state at collect time, or `null` when the log has none.
  [@test] ../tests/com/intellij/settingsSync/core/SettingsProviderTest.kt
- A provider change event must carry only the provider id.
- Settings Sync must collect provider state when it handles the event, after earlier events.
  [@test] ../tests/com/intellij/settingsSync/core/SettingsProviderTest.kt
- Settings Sync must store and push the collected provider state.
  [@test] ../tests/com/intellij/settingsSync/core/SettingsProviderTest.kt
- The queue must hold at most one pending provider change event per provider.
- An unknown provider or a provider with no state must not change the recorded state.
- For a provider conflict, Settings Sync must pass the IDE state as the newer state.
- On a remote development host, Settings Sync must apply plugin state and sync settings, but not other files or provider values.
- On a remote development host, Settings Sync must send only plugin state and `settingsSync.xml`. See [ADR 01S62X](../adr/01S62X-a-remote-development-host-sends-only-the-plugin-state-and-the-sync-settings-to-the-account.md).
  [@test] ../tests/com/intellij/settingsSync/core/SettingsProviderTest.kt
- On a remote development host, Settings Sync must not ask a provider for its state.
- On a remote development host, the snapshot at the start of the sync must hold only plugin state.
- Settings Sync must drop a local change that has nothing left to send, and it must log no error.
- On a remote development host, the settings page must allow changes only to plugin sync settings.

## Error Handling

- A provider collection failure must be logged and must not turn Settings Sync off.

## Open Questions / Risks

- The local settings log of a host can hold XML states from earlier sessions. Settings Sync does not remove them.
- The settings v2 provider blocks its own outgoing values. See [the Settings v2 bridge spec](../../settings.v2/spec/settings-sync.spec.md).

## References

- [ADR 00R5XI](../adr/00R5XI-settings-sync-carries-the-application-values-of-the-keys-with-a-sync-category.md)
- [ADR 00R5XJ](../adr/00R5XJ-settings-sync-carries-no-value-between-the-xml-storage-and-the-key-storage-of-one-setting.md)
- [ADR 01S62X](../adr/01S62X-a-remote-development-host-sends-only-the-plugin-state-and-the-sync-settings-to-the-account.md)
- [Settings v2 bridge spec](../../settings.v2/spec/settings-sync.spec.md)
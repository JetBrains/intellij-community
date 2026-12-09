---
name: Settings Writes
description: Requirements for where a write lands, atomic batches, and when a write reaches storage.
style: plain-1
targets:
  - ../src/com/intellij/platform/settings/v2/SettingsVault.kt
  - ../src/com/intellij/platform/settings/v2/SettingsMutationBuilder.kt
  - ../src/com/intellij/platform/settings/v2/ProjectSettingsSeeder.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/providers/ProjectSettingsSeederImpl.kt
  - ../src/com/intellij/platform/settings/v2/SettingsApi.kt
  - ../src/com/intellij/platform/settings/v2/SettingsBlockingApi.kt
  - ../src/com/intellij/platform/settings/v2/LayerProvider.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsVaultImpl.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsAppLifecycleListener.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/ShutdownSaver.kt
  - ../shared/essential/src/com/intellij/platform/settings/v2/impl/ModalShutdownSaver.kt
  - ../shared/essential/src/com/intellij/platform/settings/v2/impl/SettingsProjectListener.kt
  - ../shared/essential/src/com/intellij/platform/settings/v2/impl/ProjectSettingsCacheService.kt
---

# Settings Writes

Status: Draft
Date: 2026-09-28

## Summary

A write stores a value for a key at a context. The vault applies the write to its in-memory model at once, so a
read right after it sees the new value. The vault then saves the layer through its provider after a short delay.
A batch applies several writes and slot operations as one atomic change.

## Goals

- Make a write visible to the next read at once.
- Let several related writes apply together or not at all.
- Save a burst of writes to one store only once.

## Non-goals

- Slot writes and slot operations in detail. The [Multidimensional Settings](multidimensional-settings.spec.md)
  spec owns them.
- Which locality a write picks. The [Layer Locality](layer-locality.spec.md) spec owns that.

## Requirements

### Where a write lands

- A valid mutation at a context of a project that is not open must be dropped with a warning. The other mutations
  of its batch still apply. An invalid mutation fails the whole batch, at any context. The context can be the
  project or a file of it. A closed project and the default project are such projects. A read at such a context
  resolves through the application layers. See [ADR 0155](../adr/0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsNotOpenProjectTest.kt
- A mutation whose project closes while it waits for its context to be ready must be dropped with a warning too. The
  wait must not hold the later writes. A project that closes before any reload of it started gives the wait no
  signal. Such a mutation and the later asynchronous writes wait on. See
  [ADR 00RW6Y](../adr/00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A write must start at its context and walk up the chain until a layer accepts it.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteFallthroughTest.kt
- At each context the write must try the localities in preference order, then the providers from the latest one.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsMultiProviderTest.kt
- A layer takes a write when its provider offers the locality at that context. This is the only write check on the
  context. An empty set of localities means that the provider takes no write there. See [ADR 0129](../adr/0129-a-layer-filters-keys-and-offers-localities-per-context.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerWriteLocalitiesTest.kt
- A write must skip the contexts that the context filter of the key rejects. See [ADR 0128](../adr/0128-a-key-filters-contexts-with-a-predicate.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKeyFilterTest.kt
- A write must skip the providers that the layer filter of the key rejects.
  See [ADR 0019](../adr/0019-a-key-and-a-layer-each-filter-the-other.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKeyFilterTest.kt
- A write must skip the providers whose key filter rejects the key.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerKeyFilterTest.kt
- A write that a file layer refuses must climb to a wider context. Then it affects the siblings too.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteFallthroughTest.kt
- A write at a file context with no file layer at all, as in the light mode, must climb to the project layer, and
  the project layer must persist it as a write at the project context. See
  [ADR 0164](../adr/0164-file-settings-are-off-in-the-light-mode-until-the-move-to-the-full-mode.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsClimbedWritePersistenceTest.kt
- A write that no layer in the whole chain takes must fail with `IllegalStateException`. The message names the key
  and the context. It does not name a layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerWriteLocalitiesTest.kt
- A write must suspend until it is applied. A read after it must return the written value.
  See [ADR 0032](../adr/0032-reads-are-synchronous-and-writes-suspend.md) and
  [ADR 0058](../adr/0058-mutations-apply-as-atomic-declarative-batches-under-one-lock.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsResolutionTest.kt
- An interface element must show the stored state. A write is asynchronous, so the UI does not wait for it and does
  not lag. Until the write lands, the element can show the old value. It follows the storage through a read or a
  change listener. See [ADR 0032](../adr/0032-reads-are-synchronous-and-writes-suspend.md).
- `SettingsBlockingApi.set` must block until the write is applied, for a caller that cannot suspend. See
  [ADR 0032](../adr/0032-reads-are-synchronous-and-writes-suspend.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBlockingApiTest.kt
- A write must wait until its context is ready. See [Layer Loading](layer-loading.spec.md) and
  [ADR 0063](../adr/0063-a-write-waits-for-its-scope-to-be-ready-and-a-read-never-waits.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReadinessGateTest.kt

### What a write stores

- A write must store its value only when the key reads another value at the context of the write. Otherwise it
  must change no layer, save nothing and fire no listener. See [ADR 00OKD4](../adr/00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- A write must remove the stored value of its target layer when, without that stored value, the key reads the new
  value. The layer then holds no value of the key. A write of the default over a stored value restores the
  default, and a write of the value of a wider layer drops the override. See [ADR 00OKD4](../adr/00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersFileLayerTest.kt
- A removal must fire the listeners as a change of the stored value does, and must save the layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- `store` must never remove a stored value.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- A write of the default of a key with no stored value must store nothing.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- A write at a context of the value that a wider context holds must store nothing.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- The vault must compare the value that the key reads with the new value through `equals`, at the moment when it
  applies the write. A value of a type with no value equality must be stored on each write.
- Each `set` entry of a batch must be checked on its own, against the values before the batch.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- An asynchronous write must be checked at its turn, not at the call.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- A skipped write must still fail on a read-only key, on an invalid value and on a slot with no pin.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- `SettingsKey.store` and the `store` entry of a batch must store the value in any case.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsWriteIfDiffersTest.kt
- The `setIfUnset` entry of a batch must store its value only when no layer that the key reads at the context
  stores a value of the key, and only when the value differs from the value that the key reads. The vault must
  check it when it applies the batch. See [ADR 00PYHB](../adr/00PYHB-a-set-if-unset-write-stores-a-value-only-into-a-key-with-no-stored-value-and-only-a-value-that-differs.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsSetIfUnsetTest.kt
- A stored value that does not parse must count as a stored value for `setIfUnset`.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsSetIfUnsetTest.kt

### The creation seed

- The creation seed must write the environmental project file of a project that is not open, before the call
  returns. See [ADR 0146F1](../adr/0146F1-a-creation-seed-writes-the-environmental-project-file-of-a-project-before-its-first-open.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The seed must merge its entries into the stored file. The other stored entries must stay.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The seed must store its values in any case, as `store` does.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The seed must be dropped with a warning when the project has no base path, or when a project with the same base
  path is open.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The seed must be dropped with a warning when the stored file does not parse. It must not replace the stored
  content.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- A seed of a read-only key must fail with `ReadOnlySettingsException`, and an invalid value with
  `SettingsValidationException`.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The seed must reject a key that the environmental layer or the project context does not accept, and a slotted
  key.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt
- The first load of a project on the directory must install the seeded values.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsCreationSeedTest.kt

### Asynchronous writes

- `SettingsKey.setAsync` and `SettingsMutationBuilder.applyAsync` must return at once, on any thread, also on the EDT. The vault applies the write later.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAsyncWriteTest.kt
- The asynchronous writes must land one by one, in the order of the calls. See
  [ADR 00O7S2](../adr/00O7S2-the-asynchronous-writes-land-in-the-order-of-the-calls-through-one-queue-of-the-vault.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAsyncWriteTest.kt
- An asynchronous batch must stay one atomic change.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAsyncWriteTest.kt
- A failed asynchronous write must be logged. The writes after it must still apply.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAsyncWriteTest.kt
- A read right after an asynchronous write may return the old value. A consumer follows the key through a change
  listener.
- `flush(scope)` must first wait for the asynchronous writes that were queued before it, then save.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsAsyncWriteTest.kt
- A suspend write has no order against the asynchronous writes.

### Batches

- `context.mutate()` must start a batch. `apply()` commits it. A batch that is never applied writes nothing.
  See [ADR 0058](../adr/0058-mutations-apply-as-atomic-declarative-batches-under-one-lock.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- An entry must use the current context of the batch, or its own context when it passes one.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- `context()` must change the context for the entries that follow, and not for earlier ones.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- A batch must check every write before it applies any. One rejected entry must fail the batch.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- A batch must apply its entries in order, under one lock, with no other write between them.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- A batch can hold writes and slot operations at different contexts.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt
- A read during a batch must see the model before the batch or after it, never a part of it. See
  [ADR 0136](../adr/0136-a-write-swaps-an-immutable-model-and-a-read-takes-no-lock.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsBulkMutationTest.kt

### Persistence

- The vault must save a changed store after a short quiet period. A burst of writes saves once.
  See [ADR 0061](../adr/0061-the-vault-persists-on-a-debounced-save-signal.md).
- The vault must hand the provider the current layers of the store. The provider only serializes them.
  See [ADR 0057](../adr/0057-the-vault-is-the-source-of-truth-and-a-provider-is-a-persistence-port.md) and
  [ADR 0133](../adr/0133-a-provider-persists-what-the-vault-holds.md).
- While a save is pending, the vault must ignore changes that the provider reports for that store.
  See [ADR 0061](../adr/0061-the-vault-persists-on-a-debounced-save-signal.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsPendingSaveTest.kt
- A failed save must be logged. The next write to that store saves again.
- A provider must report whether it saved or dropped a store. On a drop, the vault must remove the dropped layers
  from its model and fire the listeners. See
  [ADR 0122](../adr/0122-a-save-to-a-storage-context-that-does-not-exist-is-dropped.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/FileLayerProviderTest.kt
- A drop must remove every layer of the store, also one that a write changed during the save, and clear the
  pending save of the store. See [ADR 0150](../adr/0150-a-dropped-save-removes-every-layer-of-its-store.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsDroppedSaveTest.kt
- `flush(scope)` must save every pending store that the scope covers, and return when they are on disk.
  See [ADR 0080](../adr/0080-flush-drains-a-scope-from-the-vault.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFlushTest.kt
- While the config import is pending, a flush must return with no file of the application layer on disk. The
  [file layers spec](./file-layers.spec.md) holds the rule. This requirement wins over the other requirements of
  this section about a save of the application layer. See
  [ADR 00MG3C](../adr/00MG3C-settings-v2-runs-no-migration-and-writes-no-application-config-file-while-the-config-import-is-pending.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsPendingConfigImportTest.kt
- A flush of a project must also save the file configs under that project.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFlushTest.kt
- The platform must flush the application scope before the application closes.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsShutdownSaveTest.kt
- The save at the application close must run through the shutdown saver when the product has one. The shutdown
  saver is an optional service that decides how the save runs. The saver of
  `intellij.platform.settings.v2.shared.essential` runs the save under a modal progress that the user cannot cancel.
  See [ADR 0181](../adr/0181-the-vault-module-depends-only-on-core-platform-modules-and-the-code-that-needs-more-lives-in-the-shared-essential-module.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsShutdownSaveTest.kt
- With no shutdown saver, the save at the application close must run with a blocking call on the thread of the
  close, with no progress. A product that has only the `core.platform` modules has no saver. Such a product must
  be headless. In a product that is not headless, the vault must log an error before the save.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsShutdownSaveTest.kt
- The platform must flush a project before the project closes.
- A settings save of the IDE must flush the pending saves: a save of the application flushes the application
  scope, and a save of a project flushes that project.
  See [ADR 00H6KQ](../adr/00H6KQ-the-settings-save-of-the-ide-flushes-the-pending-saves-of-the-vault.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsIdeSaveTest.kt

## Error Handling

- A write of a read-only key fails with `ReadOnlySettingsException`.
- A write of an invalid value fails with `SettingsValidationException`.
- A write of a slotted key with no pinned slot fails with `UnpinnedDiscriminatorException`.
- A write of a key whose identity another key holds fails. See [Key Registry](key-registry.spec.md).
- A failure of the save at the application close is logged, and the close continues.

## Open Questions / Risks

- A mutation while a project opens, before the platform lists the project as open, is dropped. See
  [ADR 0155](../adr/0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md). For a created
  project before its first open, the creation seed covers the window. See
  [ADR 0146F1](../adr/0146F1-a-creation-seed-writes-the-environmental-project-file-of-a-project-before-its-first-open.md).
- A write that climbs past a refusing layer silently widens its scope. It is not settled whether it should fail
  instead.
- An external edit of a config file while a save is pending is lost.
- A caller cannot learn when its own write reaches the disk, other than through `flush`.
- A write that reads a value and computes from it inside a batch is not supported.
- A `set` entry of a batch compares with the values before the batch. So a slot operation and a write into that
  slot in one batch can skip the write. [IJPL-263615](https://youtrack.jetbrains.com/issue/IJPL-263615) decides it.
- A plain write cannot keep a local value that equals the team value, and it removes a stored one. So the user
  cannot pin a value against another state of the team file, such as a stale branch or a later revert of the team
  value. There the key reads the old team value. See
  [ADR 00OKD4](../adr/00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md)
  and [IJPL-263237](https://youtrack.jetbrains.com/issue/IJPL-263237).
- An asynchronous write that waits for its context delays every asynchronous write behind it, and a flush too.

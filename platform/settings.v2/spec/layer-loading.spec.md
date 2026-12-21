---
name: Layer Loading
description: Requirements for how the vault loads and reloads layers, and how a caller waits for the load.
style: plain-1
targets:
  - ../src/com/intellij/platform/settings/v2/SettingsVault.kt
  - ../src/com/intellij/platform/settings/v2/LayerProvider.kt
  - ../src/com/intellij/platform/settings/v2/SettingsContext.kt
  - ../src/com/intellij/platform/settings/v2/SettingsApi.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsVaultImpl.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/SettingsVaultInitializer.kt
  - ../shared/src/com/intellij/platform/settings/v2/impl/providers/BaseLayerService.kt
  - ../shared/essential/src/com/intellij/platform/settings/v2/impl/ProjectSettingsLoadActivity.kt
---

# Layer Loading

Status: Draft
Date: 2026-09-30

## Summary

The vault is the one source of truth for settings in memory. It loads the layers by asking each provider for its
data of a scope, such as the application or a project. A provider can also report a change it sees in its own store.
While a scope reloads, its contexts are dirty: a read still works, but a write waits until its context is ready.

## Goals

- Load every layer of a scope in one step, and drop the layers that no longer exist.
- Never let a write land on data that is half loaded.
- Let a read-then-decide flow wait for the load.

## Non-goals

- The startup cache. The [Snapshot Cache](snapshot-cache.spec.md) spec owns it.

## Requirements

### Reload

- The vault must start at the application load, in every product mode. This is before a project opens, so the
  vault also starts with no open project. The startup waits only for the creation of the vault, not for its load.
  See [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md).
  [@test] ../../../../remote-dev/settings/v2/lambdaTests/src/com/intellij/platform/settings/v2/lambdaTests/SettingsVaultStartTest.kt
- The vault must start in every product that has the `core.platform` module set, also in a product without the
  `essential` module set. A module of `core.platform` must be able to read a key there.
  See [ADR 0182](../adr/0182-the-api-module-is-embedded-in-core-platform-and-the-vault-module-is-a-content-module-of-the-same-set.md).
  [@test] ../../build-scripts/tests/testSrc/org/jetbrains/intellij/build/SettingsV2CoreDependenciesTest.kt
- A caller that uses the vault before `SettingsVaultInitializer` runs must get a working vault. The vault then
  starts at that use.
- The vault must reload the application scope when it starts, and a project scope when the project opens. The
  reload must run also when the load of the snapshot cache fails.
- Every product mode that opens a project must reload its project scope: the monolith, a backend, a frontend and
  each light mode. See
  [ADR 00SB2Z](../adr/00SB2Z-every-product-mode-loads-its-own-project-scope-and-the-project-provider-decides-the-source.md).
  [@test] ../../../../remote-dev/settings/v2/lambdaTests/src/com/intellij/platform/settings/v2/lambdaTests/FrontendProjectLayerTest.kt
  [@test] ../../../../remote-dev/rdct-tests/ijLight/test/com/jetbrains/rdct/ijLight/UnifiedIdeSettingsUpgradeTest.kt
- `reload(scope)` must ask every provider for its data of the scope. See
  [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md). It asks a
  provider as soon as it holds the mutex of the widest kind of the provider, so a reload that no other reload blocks
  asks every provider at once. See
  [ADR 0162](../adr/0162-reloads-take-one-mutex-per-context-kind-from-the-application-down.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadMutexTest.kt
- A provider must declare the range of context kinds that it supplies layers at: its widest kind and its narrowest
  kind. The narrowest kind can be open. A provider that declares nothing covers every kind. See
  [ADR 0159](../adr/0159-a-provider-declares-the-context-kinds-it-supplies-layers-at.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerKindRangeTest.kt
- The vault must log an error for a layer that a provider returns outside its range of kinds, and drop that layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerKindRangeTest.kt
- A provider must return only the layers of the contexts that the scope covers: the scope and its descendants. A
  reload must not install a layer outside its scope again.
- A reload must install the returned layers kind by kind. The bucket of a kind installs when every provider whose
  range includes the kind has answered. The buckets install in the order in which their providers answer.
  See [ADR 0160](../adr/0160-a-reload-installs-the-layers-kind-by-kind.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKindByKindReloadTest.kt
- After the bucket of the application kind or of the project kind installs, the settings migrations of that kind
  must start. The [Settings Migrations](settings-migrations.spec.md) spec owns them.
- Each bucket must install its layers, then drop its stale layers, under one lock.
  See [ADR 0065](../adr/0065-a-reload-evicts-stale-layers-by-mark-sweep.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKindByKindReloadTest.kt
- A reload must not install a returned layer while a save is pending for its store. The vault keeps the held
  layer, as it does for a reported change. See
  [ADR 0061](../adr/0061-the-vault-persists-on-a-debounced-save-signal.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
- A stale layer is one under the scope that a returning provider did not supply again.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
- A reload that drops a stale layer must fire the listeners of the keys that the layer held. A contextual listener
  fires only when its resolved value changes. A key-only listener fires at the context of the dropped layer.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadListenerTest.kt
- A reload must not drop a layer that has a pending save.
- A provider that fails must be logged, and its layers must stay. The vault does not know why the load failed, so
  it does not treat the files as missing.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
- `reload` must return only when the loaded data is in the model.
- A reload must have no timeout. It waits for every provider to answer.
  See [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md).
- A reload must take one mutex per context kind, from `APPLICATION` down to `FILE`. It takes the mutex of the next
  kind before it releases the mutex of the current kind, and it takes each next mutex as soon as it can. It asks a
  provider under the mutex of the widest kind of the provider, and installs a bucket under the mutex of its kind. So the asks and the installs of one kind keep
  their order. See [ADR 0162](../adr/0162-reloads-take-one-mutex-per-context-kind-from-the-application-down.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadMutexTest.kt
- A reload must end when the scope of its caller is cancelled. The context then stops being dirty.
  See [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadMutexTest.kt
- A provider that registers later must load the application scope on its own.
- A provider that unloads must take its layers along. The listeners of the keys that those layers held must fire.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsProviderUnloadTest.kt

### Reported changes

- A provider can push a layer that changed in its store. An empty layer removes the entry.
  See [ADR 0057](../adr/0057-the-vault-is-the-source-of-truth-and-a-provider-is-a-persistence-port.md).
- After several changes of one store, the vault must hold the last state of that store. A read of an older state
  must not replace a read of a newer state. See [ADR 0180](../adr/0180-the-refreshes-of-one-storage-unit-run-one-at-a-time-through-a-conflated-queue.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/LayerRefreshOrderTest.kt
- The vault must hold back a push while the context of its store is dirty. It must apply the held pushes in
  arrival order when the context of the store gets ready, also when the reload fails or is cancelled.
  See [ADR 0123](../adr/0123-a-push-during-a-reload-waits-until-the-reload-installs.md) and
  [ADR 0160](../adr/0160-a-reload-installs-the-layers-kind-by-kind.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKindByKindReloadTest.kt
- The vault must drop the held pushes under a project scope when a reload of that scope installs its project bucket,
  or ends, and the project is not open. They belong to the closed project, so they must not apply after the reload
  of the project that opens again. A push held for a project that closes before any reload of it started stays held.
  It applies after the first reload of the project that opens again.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
  See [ADR 00RW6Y](../adr/00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md).
- A push for a store whose context is ready must apply at once.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReloadSweepTest.kt
- The vault must log an error for a pushed layer outside the range of kinds of its provider, and drop that push.
  See [ADR 0159](../adr/0159-a-provider-declares-the-context-kinds-it-supplies-layers-at.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsLayerKindRangeTest.kt
- The vault must drop a push while a save is pending for that store. For a held push, the vault checks this when
  it applies the push, not when the push arrives.
  See [ADR 0061](../adr/0061-the-vault-persists-on-a-debounced-save-signal.md) and
  [ADR 0066](../adr/0066-pushes-during-a-reload-are-not-suppressed.md).
- A push equal to the held layer must change nothing and fire no listener.
- A provider must push nothing when its store is malformed, for example a file in the middle of an edit, so the
  vault keeps the layer it holds. A reload drops that layer, as for a missing store. See
  [ADR 0145](../adr/0145-a-reload-treats-a-malformed-config-as-missing.md).

### Readiness

- A context must be dirty while a reload runs for it or for an ancestor, until that reload installs the bucket of
  the kind of the context and the buckets of every wider kind. A reloading descendant does not count. See [ADR 0160](../adr/0160-a-reload-installs-the-layers-kind-by-kind.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsKindByKindReloadTest.kt
- A context must be dirty until each context of its chain whose kind loads on its own has passed its first reload.
  The application and a project load on their own. A file does not. See
  [ADR 00RW6Y](../adr/00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A reload must count its own scope as passed when it installs the bucket of the kind of the scope. The scope is the
  widened scope of [ADR 0115](../adr/0115-a-write-waits-only-for-a-reload-of-its-own-context-or-an-ancestor.md). A
  project scope must not wait for the file bucket.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A reload whose provider fails must count its scope as passed when it installs the bucket of the kind of the scope,
  because the failure of a provider is isolated and the bucket installs as usual. A cancelled reload must count its
  scope as passed at its end.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A scope must get ready by its first reload in the same step as by the install of its bucket. The held pushes and
  the queued notifications keep their order.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A context of a project that has not passed its own first reload must not be ready. A reload of the application
  does not count. This includes the default project. Its `awaitReady()` does not return.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A project must lose its passed first reload when the project is disposed at the end of its close. So a context of
  a closed project is not ready, and a project that opens again waits for its new first reload.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- `isReady()` must be the opposite of `isDirty()`. `awaitReady()` must suspend until the context is ready.
  See [ADR 0064](../adr/0064-readiness-is-exposed-per-context.md).
- `awaitReady()` at a project context must not return in code that the open of the project waits for. The first
  reload of a project starts with the post-startup activities of the project. See
  [ADR 00RW6Y](../adr/00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md).
- `readWhenReady(key)` must wait for readiness, then read.
  See [ADR 0131](../adr/0131-a-read-that-waits-for-readiness-is-a-separate-suspend-call.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReadinessGateTest.kt
- A write must suspend until every context it writes to is ready.
  See [ADR 0063](../adr/0063-a-write-waits-for-its-scope-to-be-ready-and-a-read-never-waits.md).
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReadinessGateTest.kt
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt
- A write must not wait for a reload of a descendant context.
  [ADR 0115](../adr/0115-a-write-waits-only-for-a-reload-of-its-own-context-or-an-ancestor.md)
- The vault must widen a reload scope to the widest storage context that a provider maps it to.
  [ADR 0115](../adr/0115-a-write-waits-only-for-a-reload-of-its-own-context-or-an-ancestor.md)
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsReadinessGateTest.kt
- A plain read must never wait for readiness.
  See [ADR 0063](../adr/0063-a-write-waits-for-its-scope-to-be-ready-and-a-read-never-waits.md).
- A reload of one project must not make the contexts of another project dirty. The first reload of one project must
  not hold the contexts of another project.
  [@test] ../test/src/com/intellij/platform/settings/v2/SettingsFirstReloadReadinessTest.kt

## Error Handling

- A provider that throws during a load is logged and skipped. The other providers still load.
- A read of a changed store that fails is logged. A later change of that store must still reach the vault.
- A provider that throws from `storageContext` fails the operation that asks it. The vault does not catch it.
  See [ADR 0158](../adr/0158-a-failure-of-the-storage-context-mapping-of-a-provider-propagates.md).

## Open Questions / Risks

- A scope whose first reload never comes blocks every write, held push and queued notification under it. A product
  mode that runs no reload of a scope never gets its contexts ready. See
  [ADR 00RW6Y](../adr/00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md).
- A provider that never answers blocks the reload, every write under its scope at a kind of its range, and the
  same kinds of every later reload. See [ADR 0162](../adr/0162-reloads-take-one-mutex-per-context-kind-from-the-application-down.md). The case
  is rare, but it is a real problem that needs a fix later. [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md)
  rejects a timeout and per-provider readiness as the fix.
- The reload on a VCS change is not built yet.
  [ADR 0116](../adr/0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md) plans it, and
  [ADR 0063](../adr/0063-a-write-waits-for-its-scope-to-be-ready-and-a-read-never-waits.md) relies on it to protect
  a branch switch. Until then, a branch switch arrives as pushes, and the readiness gate does not protect it. The
  vault drops a push while a save is pending for that store. A write just before the switch can then save the old
  model over the file of the new branch.
- A newer reload could cancel the asks of an older overlapping reload, instead of the reload mutexes. See
  [IJPL-259868](https://youtrack.jetbrains.com/issue/IJPL-259868).
- A slow provider with a wide range of kinds delays every context that it covers.

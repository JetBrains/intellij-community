---
name: settings-v2-migration
description: Move PSC to settings v2. Explicit invocation only.
disable-model-invocation: true
---

# Migrating a `PersistentStateComponent` to settings v2

Use this skill to move the settings of one feature from a `PersistentStateComponent` to settings v2 keys.

Read first:

- [Settings v2 rules](../../../platform/settings.v2/AGENTS.md). They bind every change under `platform/settings.v2/`.
- The specs in [`platform/settings.v2/spec/`](../../../platform/settings.v2/spec): setting keys, settings writes,
  change listeners, key registry, multidimensional settings, settings migrations, settings sync.
- The API in `platform/settings.v2/src/com/intellij/platform/settings/v2/`: `SettingsKey`, `SettingsApi`,
  `SettingsMutationBuilder`, `SettingsMigration`, `SettingsKeyPromoter`, `Serializer`, `Locality`, `PerOsSettings`,
  `SettingsSyncCategory`.

Look for a feature that already uses the keys, and read how it does each step.

## Pipeline

1. **Inventory.** List each property of the state of the component: its type, its default, who reads it, who writes
   it, and on which thread. List the settings page, the actions, and each other writer. Find the references to the
   component class outside the module: descriptors, `ide-settings-model.json`, generated lists. Find the state of
   the same setting in other components, for example a map that remembers a value of the setting per UI theme.
   Record the `category` of the `@State` and the roaming type of each storage.
2. **Classify each property.** Use [Decisions](#decisions). The result is a table: key name, type, default,
   locality, storage, sync category, or "not a setting". Show the table to the user, and wait for the answer before
   you write code.
3. **Keys.** Declare the keys in the feature module, and promote them with a `settings.v2.keyPromoter`. Add the
   module dependency on `intellij.platform.settings.v2` with the `module-dependencies` guide of the `plugin-modules` skill.
4. **Reads.** Each consumer reads the keys, not the state of the component.
5. **Writes.** Each writer writes the keys. See [Writes](#writes).
6. **Reactions.** Each consumer that must react to a change follows the keys. See [Reactive, not copied](#reactive-not-copied).
7. **Settings page.** Bind each input to its keys. See [Settings page](#settings-page).
8. **Migration.** Import the state of the component into the keys once. See [Migration](#migration).
9. **Tests.** Functional tests of the migration, the writes, and the settings page. See [Tests](#tests).

## Asynchronous and reactive use

Settings v2 is asynchronous and reactive: a writer starts a write, a reader reads the key, and a consumer reacts
to the change of the key. A migration uses the engine this way. A migration that only stores its values in the keys
and keeps the old synchronous flow around them gets none of the benefits.

- After a write, a read returns the old value until the write lands. This is a change of behavior, and it is
  accepted. Code that sets a value and reads it back reacts to the change of the key.
- Do not hide that delay. No field that holds the written value for the getter, and no wait for the write: such a
  field is a second source of truth, and `flush` also saves every pending store to disk.
- The main usage pattern of a feature must be the correct one. Other people and agents take an existing migration
  as their model, so a workaround in it spreads fast.
- A workaround is allowed where the proper way is too expensive, for example it needs a refactoring of code far
  outside the feature. State the reason of each workaround next to it, in a comment or in the docs, in plain words.

## The keys are the source of truth

After the migration the keys hold the setting. The component can keep a copy of the values for compatibility, as a
temporary step.

- Each read goes through the keys. This covers the consumers, the code of the feature, and the old API when it
  stays as a facade.
- A read uses the context that the caller has: a project or a file. Then a project or a directory can override the
  value. A setting that clearly belongs to the application, such as the scale of the UI, reads the application
  context.
- Every writer writes the key. Do not tell one writer from another to decide whether to store a value, for example
  a user from a UI theme switch.
- Do not keep the component as the runtime value and the keys as a copy of it. The signs of this shape: a mirror
  that copies each change of the component into a key, a pull of the stored keys into the component at startup, a
  flag that tells a state load from a change by the user.

### The write of the component is a temporary step

A writer also writes the component only for remote development: the synchronization between the frontend and the
backend works on the component. Mark the write with IJPL-262873, the issue that removes it.

These are not reasons:

- Settings Sync. It carries the value of a key that declares a sync category. See [Sync category](#sync-category).
- An older build that runs on the same configuration. Settings v2 comes with a major update.

## Decisions

The user decides the classification. The hints below help you to prepare the table. Report each decision that you
made alone.

### Is the property a setting?

A setting is a value that the user configures. A value that the UI produces as a side effect is stored state: the
bounds of a window, a "was shown" flag. Stored state is out of scope of settings v2
([ADR 0054](../../../platform/settings.v2/adr/0054-non-settings-state-is-out-of-scope-by-design.md)). Such a
property does not become a key. It stays in the `PersistentStateComponent`, and the feature reads and writes it
there as before
([ADR 0176](../../../platform/settings.v2/adr/0176-the-stored-state-of-a-migrated-component-stays-in-its-persistent-state-component.md)).

### Locality

- The default is `SHAREABLE`. A plain user preference is shareable, also when the component had roaming off.
- `ENVIRONMENTAL` is only for a value that is bound to one machine or one checkout, such as an absolute path.
- Do not map `RoamingType.DISABLED` to `ENVIRONMENTAL` mechanically. Find out why roaming was off.

### Sync category

Settings Sync carries the application value of a key only when the key declares a sync category, for example
`syncCategory = SettingsSyncCategory.UI`
([ADR 00R00Y](../../../platform/settings.v2/adr/00R00Y-a-key-declares-its-sync-category-and-a-key-with-no-category-does-not-sync.md)).
The default is `NONE`, and the value then stays on the device. A forgotten category gives no error: the setting
stops to sync.

The locality does not decide this. A shareable key with no category does not sync.

Settings Sync carries the file of a component only when both of these are true:

- The `@State` declares a `category` other than `OTHER`.
- The storage of the file is roamable. Its roaming type is `RoamingType.DEFAULT` or `PER_OS`, and its file is not
  `StoragePathMacros.NON_ROAMABLE_FILE` or `StoragePathMacros.CACHE_FILE`.

A setting that syncs today keeps its category, and no other setting starts to sync:

| The old setting | The key |
| --- | --- |
| A category and a roamable storage | The category with the same name |
| A category and a storage that is not roamable | No category, unless the user decides that the setting starts to sync |
| No category | No category |
| A property that becomes an environmental key | No category. The key refuses one. |
| A property that becomes a child key of a map key, such as a per-OS key | The category goes on the child key |
| Stored state that is not a setting | No key. It stays in the component, and the file of the component syncs as before. |

- Only the value that the application layer stores syncs. A key with a category that does not accept the
  application context never syncs.
- A storage with `RoamingType.PER_OS` syncs only between the devices of one OS. A plain key with a category syncs
  between all devices. A per-OS key with a category keeps a value for each OS, and each device reads the value of
  its OS. Ask the user which one the setting needs.
- A key declares the category also when a writer still writes a roaming component for remote development. The
  feature reads the key, so a change that comes only in the file of the component does not reach the feature.
- A component can have a toggle of its own inside a category, as the editor font has inside `UI`. A key has no such
  toggle. Report such a setting to the user.
- Settings Sync carries no value between the file of a component and a key
  ([ADR 00R5XJ](../../../platform/settings-sync-core/adr/00R5XJ-settings-sync-carries-no-value-between-the-xml-storage-and-the-key-storage-of-one-setting.md)).
  So the setting does not sync between an IDE that stores it in the component and an IDE that stores it in the key.

### A value that depends on the OS

A value that is right only for one OS goes into the platform per-OS storage: declare the key with
`storageKey = PER_OS_SETTINGS`. Do not make it environmental, and do not declare a map key of your own for the OS.

### A value per value of another setting

A setting can hold one value for each value of another setting: an editor color scheme per UI theme, an option per
language. Such a setting is a child key of a map key, and the other setting is the discriminator. See the
multidimensional settings spec. A change of the discriminator then writes nothing, and only the resolved value
changes.

The signs: a map in the state of this component or of another one, or a writer that changes the setting when the
other setting changes.

### A dictionary with an open set of names

Some data has names that no key declares, because code creates them at run time: the colors and the text attributes
that plugins add to a color scheme. Store such data as one key with a map value, name to value. The settings with a
fixed name next to it stay ordinary keys.

- Do not use a map key with a slot for each name. A map key describes a hierarchy of keys. Its slots are an internal
  detail of the storage: do not list them and do not read their raw data.
- To read an entry, go through `KEY.values(context)` and take the first map that holds the name. A narrow layer then
  keeps the entries of a wider layer that it does not hold
  ([ADR 0045](../../../platform/settings.v2/adr/0045-merging-map-values-is-a-consumer-fold-over-values.md)).
- To write an entry, first compare the new value with the value that this lookup gives. Write nothing when they are
  equal. The check of the engine compares whole maps, so it does not see that a wider layer already gives the entry.
- Then read the map, change the entry, and write the map.

### Context

A setting of an application-level component gets `contextFilter = SettingsContextFilters.APP_ONLY`. Widen it only
when a project or a directory may override the value, and the user agrees.

### Key shape and names

- One key per setting. The name is `<feature>.<setting>` in lower camel case.
- A name states the unit when the value has one.
- Two properties that are one concept become one key.
- Declare a key with a ready default value, and let the key infer the serializer. This covers the scalars and an
  enum. Use a default factory or an explicit serializer only when the key needs it, for example a default that
  needs the running IDE, or a `null` default.
- A nullable key keeps "no value" apart from each real value. Use it when `null` has a meaning.

### Remote development

Keep the remote development wiring of the component as it is, for example an `applicationSettings` line in the
descriptor.

### External customization

`platform/platform-impl/resources/settings/ide-settings-model.json` can name the component. Do not edit it by hand.
Report it to the user.

### A gap of the settings engine

Do not change the settings engine or its API inside a migration. Work around the gap inside the feature, and report
it to the user. A change of the engine goes through a YouTrack issue and a discussion with the code owners.

## Writes

- A write suspends. A writer that cannot suspend, such as an action or a settings page on the EDT, uses the
  asynchronous calls: `KEY.setAsync(value)` for one key at the application context, and
  `context.mutate()…applyAsync()` for a batch. They return at once, and the writes land in the order of the calls.
  Do not build a launcher or a write queue in the feature.
- Values that belong together go in one batch (`SettingsContext.mutate()`), so a reader never sees a part of them.
- An interface element shows the stored state. It can show the old value for a moment after a write. This is
  expected. Do not block the EDT to hide it.
- A writer only writes. It does not refresh the consumers of the value.
- A read at startup can come before the migration. It then gets the default. So code that decides something at
  startup follows the key, and does not read it only once.
- A default that reads the component is only for a key that the IDE reads very early at startup, where a wrong
  first value does visible harm even once, such as the scale of the UI. `UISettingsKeys` is the model. Every other
  key has a plain default.
- A write stores a value only when the key reads another value. So a write of the current default stores nothing,
  and the feature needs no "if the value differs" guard. `store` stores a value in any case. Use it only when the
  value must be in the layer, for example to pin it against a later change of the default.

## Reactive, not copied

Do not copy the old logic of the component into the new code. The old code changes a field and then calls a refresh,
in one synchronous step. That shape is wrong for the keys: a write is asynchronous, and a value can also change
with no writer of the feature, for example through a migration, a config file edit, or a sync.

- A consumer that must react to a value follows its key through a listener
  (`key.addListener(disposable, context, listener)`).
- No "write, then refresh" function. No callback or flag that tells a writer what to refresh.
- A changed value takes effect when the key changes, not at the next start. The exception is a value that
  technically cannot change in a running IDE, such as a change of the set of plugins.
- A reaction that needs more than the key and the context gets it at the time of the reaction, not from the writer.
- A consumer that already shows a value, and gets a change of only that value, takes the new value. It does not
  rebuild itself.
- A listener has no thread contract. It moves to the thread that it needs.
- A consumer that shows several keys reads all of them in each reaction. The vault applies a batch in one step, and
  it calls the listeners after that step. So a reaction to a batch sees all its values, and a reaction to separate
  writes can show a mix of new and old values.

## Settings page

- An input shows the value of its keys.
- `apply()` collects the writes of the changed inputs into one batch and applies it with `applyAsync()`. It does
  not wait.
- An input follows its keys through a listener, and updates when the stored value changes. The update touches only
  that input, so the unsaved edits of the other inputs stay.
- One binding function of the page does these three things for an input. It takes the key, a reader and a writer.
  An input that holds the value of its key with no conversion uses an overload that takes only the typed key, and
  reads and writes that key. A default argument cannot replace the overload: with a conversion the key type differs
  from the input type. `bindSetting` in `PresentationAssistantConfigurable` is the model.

## Migration

- Do not touch the `PersistentStateComponent`. Do not change, split or remove the component, its `@State`, its
  state class or its registration. Only the code of the feature that read its state moves to the keys.
- Other code can still write the state of the component, such as an external customization.
- Register one `settings.v2.appMigration` or `settings.v2.projectMigration` with an `id`. It gets the component,
  takes its state, and writes the keys in one batch.
- A migration can run again. So the migration writes each value through the `setIfUnset` entry of the batch. The
  entry stores a value only into a key that holds no stored value, and it skips a value that equals the default.

## Tests

- Write functional tests: the migration from a state of the component, a repeated migration run after a newer
  write, a write through each writer, the settings page (Apply, an update from the key, an unsaved edit that
  survives).
- A test starts from a clean state of the keys of the feature.
- One test pins the sync category of the keys of the feature.

## Reference migration

The Presentation Assistant is a complete migration. Read it before your first migration, and take the shape of each
part from it. All paths are under `community/platform/platform-impl/presentation-assistant/`, and the sources are in
`src/com/intellij/platform/ide/impl/presentationAssistant/`.

| Part | Where |
| --- | --- |
| The keys, their defaults and localities, a per-OS key, the key promoter | `PresentationAssistantSettings.kt` |
| The migration that imports the old state of the component | `PresentationAssistantSettingsImport.kt` |
| The component that stays, for the stored state that is not a setting | `PresentationAssistant.kt` |
| A consumer that follows the keys through listeners | `PresentationAssistant.kt`, `ActionInfoPopupGroup.kt` |
| The settings page | `PresentationAssistantConfigurable.kt` |
| A writer that cannot suspend | `TogglePresentationAssistantAction.kt`, `PresentationAssistantQuickSettingsGroup.kt` |
| The registration of the promoter and of the migration | `resources/intellij.platform.ide.presentationAssistant.xml` |
| The tests of the page, of the reactions to a change, and of the import | `tests/src/com/intellij/platform/ide/impl/presentationAssistant/` |

The UI settings are a second migration, of another shape: the old API stays as a facade over the keys. Take it as
the model when much code reads and writes the settings through the old class. The sources are in
`community/platform/editor-ui-api/src/com/intellij/ide/ui/`.

| Part | Where |
| --- | --- |
| The keys, with a default that reads the old component | `UISettingsKeys.kt` |
| The old class as a facade: each property reads and writes its key | `UISettings.kt` |
| The migration that stores only a value that differs from the default | `NotRoamableUiSettingsImport.kt` |
| The registration of the promoter and of the migration | `community/platform/editor-ui-api/resources/intellij.platform.editor.ui.xml` |
| The tests of the keys, of the facade, of the page, of the listeners, and of the import | `community/platform/platform-tests/testSrc/com/intellij/ide/ui/` |

## Report

At the end, tell the user:

- each decision that you made alone;
- each gap of the settings engine that you worked around, and how;
- what you left out and why.

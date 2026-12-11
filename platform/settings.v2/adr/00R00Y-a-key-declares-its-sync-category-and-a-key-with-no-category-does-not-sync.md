# 00R00Y. A key declares its sync category, and a key with no category does not sync

Date: 2026-12-02T19:16:11Z

## Status

Accepted ([IJPL-263554](https://youtrack.jetbrains.com/issue/IJPL-263554)).

## Context

Settings Sync carries the file of a `PersistentStateComponent` only when its `@State` declares a category:
`SettingsCategory.UI`, `KEYMAP`, `CODE`, `TOOLS`, `SYSTEM` or `PLUGINS`. The user turns each of these six categories
on or off. A component with the category `OTHER`, which is the default, does not sync.

A key has no such declaration. Its only travel metadata is its locality. At the application, a shareable value lands
in the team file, because the application layer has no local locality
([ADR 0149](./0149-the-application-layer-has-no-local-locality.md)). So the locality alone does not tell what
Settings Sync carries there.

Settings move from components to keys one at a time. A setting that syncs today must keep its toggle after the move.
A setting of a component that does not sync must not start to sync because of the move. A plain preference becomes a
shareable key also when its component had roaming off, so the locality cannot carry this difference.

While few settings are migrated, the categories stay the only sync control of the user. So the behavior of Settings
Sync does not change during the migration. After the migration, the sync of the keys can change. One direction: the
team values travel through VCS, and the user chooses which other keys travel through Settings Sync.

## Decision

**A key declares the category under which Settings Sync carries its application value, in
`SettingsKey.syncCategory`. The default is `NONE`, and a key with `NONE` does not sync.**

- The type is the enum `SettingsSyncCategory` of the API module. Its other values have the names of the six
  categories of a component: `UI`, `KEYMAP`, `CODE`, `TOOLS`, `SYSTEM` and `PLUGINS`.
- A key with a category other than `NONE` must be shareable and not read-only. A declaration that breaks this rule
  fails when the key is constructed.
- So an environmental key and a team-written key take no category. A sync category is for a preference of one user.
  A team-written value belongs to a project, and it reaches the team through VCS
  ([ADR 0159O3](./0159O3-a-team-written-key-reads-as-a-shareable-key-and-its-write-lands-only-in-the-team-layer.md)).
- The category applies to the value that the application layer stores. A value of a project or of a file never
  syncs.
- A child key of a map key declares its own category. The category of the map key has no effect.

## Consequences

- A migrated setting keeps its toggle when its key declares the category of its old `@State`.
- A key that declares no category does not sync, as a component with no category today. A migration that forgets
  the category stops the sync of its setting.
- No value leaves the device through Settings Sync without a toggle of the user.
- The category is a part of the key. So a plugin cannot change the category of a key of another plugin.
- The user cannot exclude one key. The toggles stay per category. A later model can let the user choose single keys,
  and the category can then become unnecessary.
- A later decision can permit a category on a team-written key, and no existing key breaks then. A later refusal
  would break each key that declares one.
- The resulting behavior is in the [setting keys spec](../spec/setting-keys.spec.md).

## Rejected alternatives

### A key with no category syncs in a general group

A shareable key would sync with no declaration, so a developer could not forget it. But the general group has no
toggle, and a toggle needs a change of the Settings Sync page. A setting of a component with roaming off would also
start to sync, unless its migration opts out.

### The `SettingsCategory` enum of the component store

It needs no new type, and a migration copies the category of the `@State` as it is. The cost is a dependency of the
API module on `intellij.platform.projectModel`. That module is in `core.platform`, so the dependency is allowed
([ADR 0181](./0181-the-vault-module-depends-only-on-core-platform-modules-and-the-code-that-needs-more-lives-in-the-shared-essential-module.md)).
But the API module then names a type of the engine that it replaces. The value `OTHER` also says less than `NONE`
about a key that does not sync.

### One toggle for all keys, and a list of excluded keys

It is the model of VS Code. A migrated setting would leave its category, so a user who turned that category off
would start to sync the setting. It also needs a change of the Settings Sync page.

This applies while settings move from components to keys. This model can come back when no setting depends on the
category of its old `@State`.

### A category per plugin

It needs no metadata on the key. But the functional categories, such as the keymap, have no equivalent.

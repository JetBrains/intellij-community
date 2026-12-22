# 01S62X. A remote development host sends only the plugin state and the sync settings to the account

Date: 2026-12-22T20:58:10Z

## Status

Accepted ([IJPL-265178](https://youtrack.jetbrains.com/issue/IJPL-265178)).

## Context

On a remote development host, Settings Sync must sync only the plugins
([IJPL-173541](https://youtrack.jetbrains.com/issue/IJPL-173541)). That change blocked only the incoming direction.
A host applies only the plugin state and `settingsSync.xml`. Its settings page locks each category except the
plugins and the plugin subcategories.

The outgoing direction did not change. A host sent its XML files and its provider states to the account. So the
values of a host, such as the editor font, replaced the values of the local IDEs
([IJPL-190838](https://youtrack.jetbrains.com/issue/IJPL-190838)).

The plugin toggles of the settings page are stored in `settingsSync.xml`. Since IJPL-173541, a change of these
toggles on a host reaches the account and each IDE of the account.

The local state reaches the settings log through three sources:

- An `IdeChange` event. An XML write, an XML delete and `RiderBackendSettingsProvider` send it.
- A `ProviderChange` event. The bridge asks the mediator for the provider state with `collectProviderSettings`.
- The snapshot at the start of the sync. `getInitialSnapshot` makes it, and it goes directly to `GitSettingsLog`.

## Decision

**On a remote development host, Settings Sync sends only the plugin state and `settingsSync.xml` to the account.**

- The bridge filters each local change, from an `IdeChange` event or a `ProviderChange` event, with
  `toOutgoingSnapshot`. It keeps only the plugin state and `settingsSync.xml`.
- The bridge drops a local change that has nothing left after the filter. It logs no error.
- On a host, `collectProviderSettings` asks no provider for its state.
- On a host, the snapshot at the start of the sync holds only the plugin state. A host sends `settingsSync.xml`
  only when the IDE writes the file, for example after a change of the plugin toggles.
- The incoming direction does not change.
- The resulting behavior is in the [Settings Sync providers spec](../spec/settings-providers.spec.md).

## Consequences

- A change of the plugin toggles on a host reaches the account and each IDE of the account, as before.
- The start of the sync on a host does not replace the categories of the account with the copy of the host.
- A host applies the incoming `settingsSync.xml`, so its other categories are copies of the account. When a host
  writes the file, it usually sends these categories back with no change.
- When a host is the first IDE of an empty account, its default categories can become the categories of the account.
  A local IDE has the same behavior.
- The filter covers `RiderBackendSettingsProvider` with no change in the Rider module.
- The settings v2 provider keeps its own guard for its outgoing values. It is now a second guard.
- The local settings log of a host can hold XML states from earlier sessions. This decision does not remove them.

## Rejected alternatives

### A host sends only the plugin state

A change of the plugin toggles on a host would last only until the next incoming change. Then `applyToIde` writes
the `settingsSync.xml` of the account over the local file. The user sees the change go back with no message.

### A host keeps its plugin toggles local

A host would not apply the incoming `settingsSync.xml`. A change of the toggles on a host would not reach the other
IDEs. The documentation describes one set of toggles for the account, so this behavior surprises the user.

### The settings page locks the plugin toggles on a host

This is simple, but it removes a function that a host has had since IJPL-173541.

### A host sends only the plugin part of `settingsSync.xml`

This needs a merge of the categories of the host and of the account. It adds complexity and gives the same result,
because the other categories of a host are copies of the account.

### Each source in the mediator checks the host mode

`RiderBackendSettingsProvider` sends its own `IdeChange` event, so it would need its own check in the Rider module.
Each new source of an `IdeChange` event would need a check too. One filter in the bridge covers all of them.

# 00R5XI. Settings Sync carries the application values of the keys with a sync category

Date: 2026-12-02T21:23:43Z

## Status

Accepted ([IJPL-263554](https://youtrack.jetbrains.com/issue/IJPL-263554)).

## Context

Settings Sync carries the XML files of `PersistentStateComponent` between the IDE instances of one account. It does
not see the values of the keys. So a setting that moves from a component to a key stops to sync.

The application stores the shareable values of the keys in one file, `app.settings.json`
([ADR 0149](../../settings.v2/adr/0149-the-application-layer-has-no-local-locality.md)). Settings Sync resolves a conflict in an ordinary
file by taking the whole file of one side. One file holds every key, so that rule would discard all the changes of
one device.

Settings Sync has an extension point for a state that is no file of a component, `SettingsProvider`. It gives the
provider a three-way merge. An IDE that does not have a provider keeps the file of that provider and sends it back
unchanged.

A key declares its sync category
([ADR 00R00Y](../../settings.v2/adr/00R00Y-a-key-declares-its-sync-category-and-a-key-with-no-category-does-not-sync.md)). The layer is
reached through a port of the vault
([ADR 00R09K](../../settings.v2/adr/00R09K-settings-sync-reads-and-replaces-the-team-layer-of-the-application-through-a-port-of-the-vault.md)).

A plain write stores a value only when the key reads another value, and a write of the default removes the stored
value
([ADR 00OKD4](../../settings.v2/adr/00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md)).
So the layer holds a value that equals the default only in a special case, such as a value that the code pinned.

## Decision

**A provider of Settings Sync carries the application values of the keys that declare a sync category. It carries one
entry per stored value, and it merges two states entry by entry.**

- The provider lives in the optional module `intellij.platform.settings.v2.settingsSync`. The module loads only with
  `intellij.settingsSync.core`.
- The state is the file `.metainfo/settingsV2/app.settings.jsonl` of the settings log and of the cloud snapshot. It
  has one line per entry, in the order of the paths. A line holds the path of a stored value and its JSON value.
- A key is active when its category is on in the settings of Settings Sync, and it accepts the application context.
  The category of a key maps to the `SettingsCategory` of the same name.
- The state takes each stored value of an active key as it is. The provider does not compare a value with the
  default of its key. So the state also holds a value that the serializer of the key cannot read, and a value in a
  slot that this device does not use, such as the slot of another OS.
- The provider neither reads nor changes the value of a key that is not active. It keeps the entry that the settings
  log holds for it. This covers a key with the category `NONE`, a key whose category is off, and a key that no loaded
  plugin declares.
- The provider keeps each line of the file that it cannot read.
- A state that Settings Sync gives to the IDE is one unit, as the file of a component is. An active key with no
  entry has no stored value on the account, so the layer loses its value. This also holds when the sync starts with
  the settings of the account.
- A merge takes, for each entry, the side that differs from the base. When both sides differ, the IDE side wins.
- The provider reports a change of the layer to Settings Sync after the layer stayed unchanged for a short time.
  The report holds no state. Settings Sync asks the provider for the state when it handles the report.
- The provider catches and logs a failure of its own code, and leaves the settings as they were.

## Consequences

- A setting that moves to a key keeps its sync when the key declares the category of its old `@State`.
- When two devices change different keys at the same time, both changes stay. When Settings Sync gets the report
  before the change of the account, the settings log merges the two states, and the merge needs their common state
  as the base. Settings Sync core gives that base since
  [IJPL-264647](https://youtrack.jetbrains.com/issue/IJPL-264647).
- A reset to the default on one device removes the stored value, and so the entry. Each other device then goes back
  to its default.
- A stored value that equals the default travels as each other value. Examples are a value that the code pinned,
  and a value that equals a default that changed later. Each other device then stores that value too.
- When the sync starts with the settings of the account, the state of the account replaces the values of the active
  keys. An active key that the account never held loses its value. Examples are a key of a plugin that only this
  device has, and a key of a newer IDE version. The file of a component that only this device has stays in the same
  case.
- When the account holds no state of the keys, as after a backup from an older IDE version, the values of this
  device stay. The next push sends them to the account.
- An IDE without the module relays the file. So an older IDE version does not lose the values of a newer one.
- The cloud protocol and the layout of the snapshot do not change.
- Settings Sync core gets one new method on `SettingsProvider`. It gives the state of the settings log to the
  provider at a collect. Without it, the provider cannot keep the entries that it must not change.
- Settings Sync core gets one new event, `SyncSettingsEvent.ProviderChange`. It is the report of a provider.
  Settings Sync collects the state of that provider when it handles the event.
- Settings Sync asks for a collect at its start and for each report. The provider cannot tell the two cases. So
  the first collect of an IDE session is the one that gives a recorded value to the layer, not the first collect
  after each start of Settings Sync.
- A local change of a key that is not reported yet is lost when Settings Sync applies a change of the account to
  the same key first. When Settings Sync gets the report first, the merge keeps the local change.
- The provider cannot apply an entry of a key of a plugin that is not loaded. The entry waits in the state.
- The provider keeps, in memory, the state that the settings log holds for this IDE. Each collect and each apply
  gives it again. It also keeps the paths that were active at the last collect.
- The resulting behavior is in the [Settings Sync spec](../../settings.v2/spec/settings-sync.spec.md).

## Rejected alternatives

### Settings Sync treats `app.settings.json` as one more file

It is the smallest change. But a conflict takes the whole file of one side, so one device loses all its changes. The
file has no category per key. The vault also drops what the file watcher reports while a save is pending, so a value
from another device can be lost.

### A general group that syncs each shareable key

A key would sync with no declaration. But the group has no toggle, and a setting of a component with roaming off
would start to sync. See
[ADR 00R00Y](../../settings.v2/adr/00R00Y-a-key-declares-its-sync-category-and-a-key-with-no-category-does-not-sync.md).

### The state leaves out a stored value that equals the default

It was the rule here when a write always stored the value. The layer then held values that equal the default, and
such an entry would fix the default of one IDE version on each other device. A write now stores no such value, so
the rule has almost no effect. It also stops the sync of a key whose default reads other state that follows the
key. An example is a default that reads a component, when each writer of the key also writes that component. The
stored value of such a key always equals its default, so the key would never sync. The rule also needs the default
that ships with the IDE, so the port would have to give the other layers of the application.

### A value that only this device has stays when the sync starts with the settings of the account

It follows the rule for the files: a file that the account does not hold stays on the device. But the provider gets
the same input in two cases. In the first case, the sync starts with the settings of the account, and the settings
log drops the state that the provider gave. In the second case, another device removes an entry that the settings log
did not hold before the start. In both cases the incoming state has no entry for the key. With this rule, the IDE
ignored the removal of the second case, and an end-to-end test showed it. The fix would need a second change of the
extension point.

### A report holds the whole state of the layer

It needs no new event in Settings Sync core, and the provider of Rider reports in this way. But Settings Sync
handles its events in the order of their arrival, and it writes a reported state to the settings log with no merge.
The provider collected the state at the report. When a change of the account was already in the queue, Settings Sync
applied that change first. The older reported state then replaced the change of the account in the settings log and
on the account. An end-to-end test showed this loss. The code shows a second loss, which no test checked: the apply
took the local change for a change of the account, and removed it from the layer.

### One JSON object for the whole state

It is the format of the layer file. But the settings log merges a file as text before it asks the provider. A change
of two neighbor lines of one object can give a text that is no JSON. With one entry per line, each text merge gives
a file that the provider can read.

# 00R5XJ. Settings Sync carries no value between the XML storage and the key storage of one setting

Date: 2026-12-02T21:23:44Z

## Status

Accepted ([IJPL-263554](https://youtrack.jetbrains.com/issue/IJPL-263554)).

## Context

Settings move from a `PersistentStateComponent` to keys one subsystem at a time, over several releases. So two IDE
versions on one account can store one setting in two places: the older IDE in the XML file of the component, the
newer IDE in a key.

All IDE versions of one product share one snapshot of the account. Nothing in Settings Sync depends on the version
of the IDE.

A migration reads the old component and writes the keys. It never changes the old XML
([ADR 0170](../../settings.v2/adr/0170-the-platform-runs-each-migration-once-per-scope-and-the-migration-ledger-records-each-success.md)),
and the component stays
([ADR 0176](../../settings.v2/adr/0176-the-stored-state-of-a-migrated-component-stays-in-its-persistent-state-component.md)).

## Decision

**Settings Sync carries no value between the XML storage and the key storage of one setting. The XML of the account
syncs with the XML of a device, and the key values of the account sync with the key values of a device.**

- The provider of the key values never reads and never writes a file of a component.
- A migrated subsystem does not write its key values back into its old component to make them sync. A setting that
  must sync declares the sync category of its key
  ([ADR 00R00Y](../../settings.v2/adr/00R00Y-a-key-declares-its-sync-category-and-a-key-with-no-category-does-not-sync.md)).
- Settings Sync runs no migration when it gets XML from the account.

## Consequences

- For a migrated subsystem, the account splits into two groups. The devices with an older IDE sync with each other
  through the XML. The devices with the newer IDE sync through the key values. No change travels between the groups.
- The split is per subsystem. A subsystem that moves in a later release splits the account at that release.
- The newer IDE does not break the older group. It keeps the XML in the settings log and in the snapshot that it
  pushes. The older IDE keeps the file of the provider in the same way.
- A subsystem pays nothing for the sync when it migrates.
- A subsystem can still write its old component for another reason, such as remote development. When that component
  is roaming, the setting travels in the XML and in the key values at the same time. Its key still declares the sync
  category, because the feature reads the key.
- A device that upgrades imports its own XML into the keys, and the provider then sends those values to the account.
  This is the import of the device, not a sync between the storages.
- A newer IDE must not delete the old XML through the component store. Such a deletion reaches each older IDE of
  the account.
- When the sync starts with the settings of an account that holds only XML, a newer IDE gets no value of a migrated
  setting. Its migration ran before the XML came. An import step would be necessary, and this decision does not
  cover it.
- The resulting behavior is in the [Settings Sync spec](../../settings.v2/spec/settings-sync.spec.md).

## Rejected alternatives

### The newer IDE imports the XML of the account at each pull

A change in an older IDE would reach a newer IDE. But a change in a newer IDE would not reach an older IDE, and one
value would have two writers.

### A migrated subsystem also writes its old component

Each direction would work while the old component stays. But each migrated subsystem pays for the reverse mapping
during a fixed number of releases, and two writers of one value add conflicts.

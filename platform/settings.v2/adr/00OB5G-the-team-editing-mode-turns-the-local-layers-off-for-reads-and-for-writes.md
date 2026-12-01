# 00OB5G. The team-editing mode turns the local layers off, for reads and for writes

Date: 2026-12-01T08:23:41Z

## Status

Accepted ([IJPL-263244](https://youtrack.jetbrains.com/issue/IJPL-263244)). Amends
[ADR 0076](./0076-settings-have-three-localities-a-write-goes-to-local-by-default-and-team-editing-is-a-per-machine-mode.md).

## Context

In the team-editing mode a shareable write tries the team layer first
([ADR 0076](./0076-settings-have-three-localities-a-write-goes-to-local-by-default-and-team-editing-is-a-per-machine-mode.md)).
A read does not know the mode: it takes the local layer before the team layer. So in the mode a read and a write
use different orders of the localities.

This has two effects.

- A user who has a local value writes a team value and still reads the local one. The write looks lost.
- A write that stores a value only when it differs from the value that the key reads cannot work. The local layer
  holds Y, and a write of Y is skipped, so the value never reaches the team layer.

The user of the mode is rare: a person who sets up the shared settings of a team. The flow is: turn the mode on,
set the values, push, turn the mode off.

## Decision

**While `EDIT_TEAM_LAYER` is `true` at a context, the vault uses no local layer for a shareable key at that context:
a read, a write and a slot operation skip each local layer.**

- The local layers stay in the model and in their files. The vault only skips them.
- A read at a context takes the mode that this context resolves. It then skips the local layers of every context of
  its chain.
- A shareable write tries only the team locality. It does not fall back to the local one.
- An environmental key does not depend on the mode. The mode itself is environmental, so its read does not recurse.
- The mode is a dependency of every shareable key. A change of the mode makes each listener of a shareable key a
  candidate, as a switch of a discriminator does. A contextual listener fires only when its value changes. A
  key-only listener fires for every shareable key.

## Consequences

- In each mode a write lands where a read looks first. A write can compare its value with the value that the key
  reads.
- In the mode the user sees the values that the team gets, with no personal value over them.
- When the mode turns off, a local value shows again, also over a team value that the user just wrote.
- A user who forgets the mode misses the personal values and writes every change to the team files. An indicator of
  the mode can come when it is needed.
- Each read of a shareable key also reads the mode, so it costs one more lookup.
- The migration ledger is a shareable key. In the mode a check and an update use no local ledger. So a migration
  that only the local ledger lists runs again, and its values and the ledger entry go to the team files. This is the
  team migration of
  [ADR 0172](./0172-a-check-merges-the-migration-ledgers-of-all-localities-and-an-update-writes-the-closest-one.md),
  and its step that removes the local configs is no longer needed. The check runs at a reload of the project
  layers, not at a change of the mode. A user who leaves the mode on and opens the project again gets the same run.
- The application layer has no local locality
  ([ADR 0149](./0149-the-application-layer-has-no-local-locality.md)), so the mode changes nothing there.
- A "move this setting to the team" action still needs a locality selector for one write.
- The resulting behavior is in the [layer locality spec](../spec/layer-locality.spec.md) and the
  [change listeners spec](../spec/change-listeners.spec.md).

## Rejected alternatives

- **Keep the team-first write, and compare a write with the value of its target layer.** A conditional write then
  needs a second rule of comparison, and a team write still looks lost behind a local value.
- **A reload at a change of the mode.** A reload fires a listener only for a key whose data changed in a layer. At
  a change of the mode no data changes, only the resolution.
- **Remove the local layers from the model while the mode is on.** A read needs no check of the mode then. The
  vault must load the layers again when the mode turns off, and a save of a store must not drop the hidden layers.

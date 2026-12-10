# 0159O3. A team-written key reads as a shareable key and its write lands only in the team layer

Date: 2026-12-10T12:10:52Z

## Status

Accepted ([IJPL-264495](https://youtrack.jetbrains.com/issue/IJPL-264495)).

## Context

A key declares one of two policies
([ADR 0074](./0074-a-layers-locality-and-a-keys-locality-are-two-enums.md)). A shareable key lives in the team
layer or in the local layer, and its plain write lands in the local layer
([ADR 0076](./0076-settings-have-three-localities-a-write-goes-to-local-by-default-and-team-editing-is-a-per-machine-mode.md)).
An environmental key lives only in the environmental layer.

Some values describe the project itself, not a preference of one user. The module data of a directory is the
first one: its SDK and its dependencies. A change of such a value is a change of the project, so it must reach the
team. With a shareable key it lands in the local layer, and the team never sees it. The team-editing mode does not
help, because it is a mode of a machine, not a property of a key.

A personal override of such a value still has a real case. A project takes a dependency from a remote repository,
and one user points it to a local checkout.

## Decision

**A key can declare a third policy, `TEAM_WRITTEN`. Such a key reads as a shareable key does, and its write lands
only in a team layer.**

- A read is the read of a shareable key. The key reads the team and the local layers, and the local layer wins.
  The team-editing mode turns the local layers off, as for a shareable key.
- A write tries only the team locality, in each mode. It never lands in a local layer.
- At a context that offers no team layer, a write goes to the wider context, as every write does when its context
  takes no value.
- A local value of such a key appears only when a user writes it into the local file.

## Consequences

- A change of a team-written key goes to VCS with the team file.
- A local value that a user wrote by hand keeps its effect. It hides the team value, also a team value that a later
  write stores. The owner of the key can show it: the API tells which layer a value comes from.
- The engine cannot remove or change a local value of such a key. Only the user can, in the local file.
- A team-written key reads a locality that it cannot write. For the other policies, a key writes each locality that
  it reads ([ADR 0126](./0126-a-key-reads-only-from-the-layers-of-the-localities-it-accepts.md)).
- For a team-written key, a write does not always land where a read looks first. A write still compares its value
  with the value that the key reads
  ([ADR 00OKD4](./00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md)).
  So a write of the value of the local override is skipped, and the team layer keeps its old value.
- The resulting behavior is in the [layer locality spec](../spec/layer-locality.spec.md).

## Rejected alternatives

### A key that lives only in the team layer

It forbids the personal override, and nothing needs that ban. Agreed with Dmitry Jemerov.

### A write that falls back to the local layer at a context with no team layer

It mirrors the fallback of a shareable write, and it needs no separate set of localities for a write. But a value
of the project would then become a personal value with no sign, and the team would not see the change.

### The team-editing mode for such values

The mode belongs to a machine. Each user would have to turn it on before a change of the module data, and it
would move every other write to the team layer too.

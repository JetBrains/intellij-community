# 0146F1. A creation seed writes the environmental project file of a project before its first open

Date: 2026-12-09T22:03:02Z

## Status

Accepted ([IJPL-264551](https://youtrack.jetbrains.com/issue/IJPL-264551)).

## Context

The New Project wizard creates a `Project` instance and configures it before the platform opens it. On an attach,
the platform discards that instance, and another project opens on the same directory.

A choice that the user makes in the wizard, such as an enabled technology, has no settings place in that window.
[ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md) drops a mutation at a context
of a project that is not open. The [settings writes spec](../spec/settings-writes.spec.md) lists this window as an
open question.

A vault path for such a write would need three exceptions at once. The drop rule of
[ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md) would need one. The project
layer offers no locality at such a context
([ADR 0129](./0129-a-layer-filters-keys-and-offers-localities-per-context.md)). The save of the project layer
resolves its service through the open projects, so it is dropped
([ADR 0122](./0122-a-save-to-a-storage-context-that-does-not-exist-is-dropped.md)).

The environmental project file, `<basePath>/.jetbrains/project.settings.env.json`, is addressed by the base path.
The created instance and the project that opens later on the same directory share it.

## Decision

**An internal seed API, `seedProjectSettings(newProject) { ... }`, writes the environmental project file of a
created project before its first open. The seed goes through the file code of the project layer, not through the
vault.**

- The seed reads the stored file, merges its entries into it, and writes the file before it returns. The other
  entries of the file stay.
- The seed takes a plain key of the environmental locality whose context filter accepts the project context. It
  stores a value in any case, as `store` does
  ([ADR 00OKD4](./00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md)).
  There is no resolution chain at a project that is not open, so a compare has no base.
- The seed is dropped with a warning when the project has no base path, or when a project with the same base path
  is open. An open project persists its model over the file
  ([ADR 0133](./0133-a-provider-persists-what-the-vault-holds.md)), so a file write there is lost. The caller
  handles an open project itself, with a normal write at its context.
- The first reload of the project installs the seeded file as its environmental layer, as it installs any stored
  file. The vault does not change: the decision of
  [ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md) stays as it is.

## Consequences

- A wizard choice survives into the opened project. It also survives an IDE restart between the creation and the
  open, and an attach, where another instance opens the directory.
- The seed must run before the first reload of its project. The open-project check drops a later seed.
- The seed supports no slotted key, no removal and no slot operation. A need adds one as a new decision.
- The resulting behavior is in the [settings writes spec](../spec/settings-writes.spec.md).

## Rejected alternatives

### A carry of the creation fact as user data on the created instance

The wizard stores the fact as user data on the created `Project`. Every open flow hands it to the project that
opens: a plain open, an attach, and the light-mode interceptor. The consumer replays the fact at the open project.
Rejected: the attach flow needs a second `Project` in its signature, the carry spans three open flows, and the
fact dies with the process between the creation and the open.

### A vault mutation at the created project

A marked context, such as a creation overlay of the project context, rides the normal write path. Rejected: it
fails three independent gates. The drop rule of
[ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md), the empty localities of
the project layer ([ADR 0129](./0129-a-layer-filters-keys-and-offers-localities-per-context.md)), and the dropped
save ([ADR 0122](./0122-a-save-to-a-storage-context-that-does-not-exist-is-dropped.md)) would all need an
exception. Each exception weakens an invariant that the vault keeps on purpose.

### Relaxing the drop rule for every write at a project that is not open

Rejected: a late write of a closed project would leak into the application settings again. That leak is the
reason the drop of [ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md) exists.

### A file write by the caller, outside settings v2

The wizard code writes the JSON file itself. Rejected: the file format, the key identities and the merge belong
to settings v2. A copy of them in a caller breaks on the next format change.

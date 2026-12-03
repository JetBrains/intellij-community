# 00RW6Y. A context is ready only after the first reload of each scope of its chain

Date: 2026-12-03T06:50:59Z

## Status

Accepted ([IJPL-263790](https://youtrack.jetbrains.com/issue/IJPL-263790)). Supersedes
[ADR 0144](./0144-a-write-before-the-first-reload-of-its-scope-is-not-gated.md).

## Context

A context is dirty only while a reload of it or of an ancestor has not installed its buckets
([ADR 0160](./0160-a-reload-installs-the-layers-kind-by-kind.md)). Before the first reload of a scope, no reload
record exists. So `awaitReady()` returns at once, a write does not wait, and a read-then-decide flow reads a default
or a cached value.

- The vault starts the application reload in its init, after it loads the snapshot cache
  ([ADR 0116](./0116-the-vault-drives-loading-with-no-timeout-and-a-provider-returns-its-layers.md)).
- A project reload starts in a startup activity, after the cache load of the project. Other startup activities run at
  the same time.

[ADR 0144](./0144-a-write-before-the-first-reload-of-its-scope-is-not-gated.md) accepted this window, because no real
case was known. Now a real case is known. Code at a project context calls `awaitReady()` before the first project
reload starts, and it reads a value that the reload replaces later.

An earlier start of the reload does not close the window. An API user can hook as early as the engine itself, for
example in a startup activity or an application service. So code can always run before the first reload starts.

## Decision

**A context is ready only when no unfinished reload keeps it dirty and every scope of its chain has passed its first
reload. The application and a project are such scopes. A file is not.**

- The vault keeps the set of the scopes that passed their first reload, by the identity of the scope context.
- A reload adds its own scope, after the widening of
  [ADR 0115](./0115-a-write-waits-only-for-a-reload-of-its-own-context-or-an-ancestor.md), when it installs the bucket
  of the kind of that scope. A project scope does not wait for the file bucket, which waits for indexing
  ([ADR 0163](./0163-the-file-layer-finds-the-directory-configs-through-the-file-name-index.md)).
- A failed or a cancelled reload adds its scope at its end.
- The add is part of the readiness change of the bucket. So the held pushes
  ([ADR 0123](./0123-a-push-during-a-reload-waits-until-the-reload-installs.md)) and the queued notifications
  ([ADR 0161](./0161-a-listener-notification-waits-until-the-context-it-carries-is-ready.md)) keep their order.
- A project leaves the set when the project is disposed at the end of its close. So a project that opens again waits
  for its new first reload.
- A reload of a project that is not open when its project bucket installs does not count its scope. The vault drops
  the pushes that it holds under that scope, because they belong to the closed project.
- A scope that is not in the set is not ready. There is no special case for a closed project, for the default
  project, or for a context of an unknown project.

## Consequences

- A write, a held push and a queued notification wait for the first reload of every scope of their context. Before,
  they applied at once.
- `awaitReady()` at a project context waits until the project bucket of the first project reload installs.
- A write at a closed project or at the default project is dropped before the readiness wait
  ([ADR 0155](./0155-a-mutation-at-a-context-of-a-project-that-is-not-open-is-dropped.md)). `awaitReady()` there
  never returns.
- A scope whose first reload never comes blocks every write, held push and queued notification under it. This is
  the cost that [ADR 0144](./0144-a-write-before-the-first-reload-of-its-scope-is-not-gated.md) did not accept.
  A product mode that runs no project reload never gets a project context ready.
- The asynchronous writes run one at a time through one queue
  ([ADR 00O7S2](./00O7S2-the-asynchronous-writes-land-in-the-order-of-the-calls-through-one-queue-of-the-vault.md)).
  So an asynchronous write that waits for a first reload holds every later asynchronous write and every `flush`
  behind it, also the `flush` at the close of a project. A write whose project closes during the wait is dropped,
  and the queue goes on. This needs a reload of the project or the end of one: a project that closes before any
  reload of it started gives the wait no signal, so the write and the queue wait on.
- [ADR 0031](./0031-a-startup-snapshot-speeds-up-reads-and-is-never-a-write-target.md) holds again without the
  window: a write lands on a layer that the vault loaded from the disk.
- The resulting behavior is in the [layer loading spec](../spec/layer-loading.spec.md) and the
  [settings writes spec](../spec/settings-writes.spec.md).

## Rejected alternatives

### Keep the window

It is [ADR 0144](./0144-a-write-before-the-first-reload-of-its-scope-is-not-gated.md). A real case reads a value that
the first reload replaces.

### Start the first reload earlier

An API user can hook as early as the engine. So code can still run before the first reload starts, and the window
stays.

### Treat a scope as ready when its project is not open

A check of the open projects at each readiness check costs a lookup on a hot path. A project that is about to open
is not open either, so the check opens the window again for it.

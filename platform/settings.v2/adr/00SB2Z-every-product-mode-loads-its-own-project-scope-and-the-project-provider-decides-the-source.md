# 00SB2Z. Every product mode loads its own project scope and the project provider decides the source

Date: 2026-12-03T12:12:36Z

## Status

Accepted ([IJPL-263866](https://youtrack.jetbrains.com/issue/IJPL-263866)). Amends
[ADR 0166](./0166-the-light-compatible-backend-code-lives-in-the-backend-baseline-module.md).

## Context

[ADR 0166](./0166-the-light-compatible-backend-code-lives-in-the-backend-baseline-module.md) put the project load
activity, the per-project snapshot cache and the project close listener into
`intellij.platform.settings.v2.backend.baseline`. That module loads in the monolith, on a backend and in the light
monolith mode. A client light session and a remote development frontend do not load it. So they run no project
reload, and they never flush or cache a project.

A context is ready only after the first reload of each scope of its chain
([ADR 00RW6Y](./00RW6Y-a-context-is-ready-only-after-the-first-reload-of-each-scope-of-its-chain.md)). So in a
process with no project reload, no project context ever gets ready, and every write at a project waits for good. A
client light session is such a process, and it reads its project configs from the files like a monolith.

Each side has its own vault, and every read is local
([ADR 0084](./0084-each-side-has-its-own-vault-and-every-read-is-local.md)). So every process that opens a project
owns the load of its own project scope. What differs per product mode is where the project layer comes from.

## Decision

**The project load, the per-project snapshot cache and the project close flush run in every product mode. They live
in `intellij.platform.settings.v2.shared.essential`. The project layer provider decides the source of the project
layer through a delegate.**

- The delegate is a project service of the vault module. The project layer provider always forwards the load, the
  write and the localities of the project layer to the delegate of the project.
- The default delegate is the file-based project layer service. It reads, writes and watches the project config
  files, as before.
- A product mode can register a superseding delegate under a second service key of the vault module. When it is
  registered, the lookup returns it instead of the default delegate, and the project layer touches no project file.
- The superseding delegate is a plain service registration, not a service override. A module with a service override
  cannot load at the upgrade of a light session to a frontend without a restart
  ([ADR 0179](./0179-one-context-factory-serves-every-product-mode-and-an-extension-point-gives-it-the-content-roots.md)).
- The frontend registers a placeholder superseding delegate. It returns no layers and persists nothing. How a
  frontend gets the project layer of the backend is a separate decision.

## Consequences

- A client light session loads, caches and flushes its project settings from its own files. Its project contexts get
  ready after the first project reload.
- A remote development frontend reloads its project scopes, and the placeholder gives an empty project layer. A
  frontend reads and writes no local project file.
- A project write on a frontend goes to no project file. It stays in the model, and the project snapshot cache saves
  it at the close. The next session seeds it from the cache, and its first project reload drops it, because the
  placeholder supplies no layer. A reload in the same session drops it too.
- The upgrade of a client light session to a frontend registers the superseding delegate while a project is open.
  Nothing reloads the project scope then. So the project layers that the light session loaded from the files stay in
  the model until the next reload of the project scope. A watcher of a project file that the light session started
  pushes nothing while the superseding delegate is registered. A project save that is pending at the upgrade goes to
  the superseding delegate, so the project file does not get it.
- The vault installs a newly added layer provider with no reload of the other providers. So a provider that later
  mirrors the project layers of the backend does not remove the layers from the files by its add alone. That work
  must give the upgrade a reload of the project scope.
- The project snapshot cache runs on a frontend too. It caches the layers of the project contexts of the frontend.
- The resulting behavior is in the [layer loading spec](../spec/layer-loading.spec.md), the
  [file layers spec](../spec/file-layers.spec.md) and the [snapshot cache spec](../spec/snapshot-cache.spec.md).

## Rejected alternatives

### Count a project scope as loaded where no project reload runs

An application service tells the vault that a scope counts as loaded with no reload. A frontend split module
registers it. A client light session loads neither the backend baseline module nor the frontend split module, so it
gets no such service and no reload. The service arrives only at the upgrade to a frontend, and nothing then releases
the held pushes and the queued notifications.

### Override a service to change the source of the project layer

A module with a service override cannot load at the upgrade of a light session without a restart.

### A delegate extension point, with a reload of the open projects on a change

The first extension of an application extension point is the delegate, and the vault reloads the project scope of
each open project when an extension is added or removed. A delegate belongs to one project, so a project service
fits it better. The reload at the upgrade belongs to the providers that mirror the backend layers
([IJPL-263816](https://youtrack.jetbrains.com/issue/IJPL-263816)).

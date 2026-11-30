# 00MG3C. Settings v2 runs no migration and writes no application config file while the config import is pending

Date: 2026-11-30T08:15:13Z

## Status

Accepted ([IJPL-263292](https://youtrack.jetbrains.com/issue/IJPL-263292)).

## Context

At the first start of a new IDE version, the config import copies the config directory of the previous version into
the new config directory. A marker file in the new config directory, `migrate.config`, asks for the import when the
directory already exists. Only a start with a UI runs the import and removes the marker. A headless process skips
the import and keeps the marker. The same file can also ask for other things: a clean config, an import that
replaces the whole directory, a migration of the plugins, or system properties for the next start.

A tool that updates the IDE can create the new config directory with the marker, and then run a headless command
before the first start with a UI. An update of the plugins is such a command. In that headless process the config
directory is empty, and the config of the previous version comes only later.

The platform ran the application migrations in that process
([ADR 0170](./0170-the-platform-runs-each-migration-once-per-scope-and-the-migration-ledger-records-each-success.md)).
Each migration found no value to move, and the migration ledger recorded it as run. The write of the ledger created
`app.settings.json`, and with it the `options` directory
([ADR 0152](./0152-a-config-file-is-created-on-its-first-write.md)). The config import copies a top-level entry of
the old config directory only when the new config directory has no entry with that name. So the next start with a UI
did not import `options`, and the user lost every setting of the previous version. The ledger also listed the
migrations as run, so they did not run on the settings of the previous version.

## Decision

**While the config import is pending, settings v2 runs no migration and writes no config file of the application
layer.**

- The config import is pending in a headless process that skipped the config import, when the marker in its
  config directory asks to merge the config of the previous version. The bootstrap decides it once, at its end.
  The state does not change while the process runs.
- A marker that asks for something else does not make the config import pending. An import that replaces the
  whole directory, and a clean config, do not keep a file of this process. The other markers bring no settings.
  A frontend process has a config directory of its own, next to the config directory of the local IDE. The only
  marker that the platform writes into that directory asks for a migration of the plugins.
- A marker that the platform cannot read counts as a request to merge, because the next start with a UI then
  merges by default.
- The bootstrap of some headless commands writes the marker itself, to ask the next start for the import. The
  config import is pending in such a process too.
- The config import is never pending in a remote development host. No start with a UI follows such a host, so the
  state would never end.
- While the config import is pending, a migration check launches no migration, of the application and of a project.
- While the config import is pending, the application layer writes no config file. The vault keeps a written value
  in its model until the application layer loads its config file again: at a reload, or at a change of the file
  on disk. No config file holds the value, so that load drops it.
- The other layers write as usual. Their files are normally outside the config directory.

## Consequences

- The config directory stays as the tool made it, so the next start with a UI imports the whole config of the
  previous version. The migrations then run on the imported settings.
- A headless command cannot store an application setting while the config import is pending. A headless process
  that lives long, such as a server for an external tool, stores none for its whole life.
- A headless command that opens a project while the config import is pending runs no project migration. It reads
  the keys of the project without the values that a migration would bring. The project ledger stays as it was, so
  the migrations run when the project opens after the import.
- A flush reports a store of the application layer as saved, although no file holds it. So, while the config
  import is pending, a flush and a save of the IDE do not put the application layer on disk. This narrows
  [ADR 0080](./0080-flush-drains-a-scope-from-the-vault.md) and
  [ADR 00H6KQ](./00H6KQ-the-settings-save-of-the-ide-flushes-the-pending-saves-of-the-vault.md) for that state.
- The snapshot cache can hold the unsaved value until the next start. The first reload of that start replaces it
  with the imported config.
- A marker that appears after the bootstrap does not make the config import pending. A process that already
  saved its data keeps its saves.
- The vault module reads the state from a flag of the core platform, because it depends only on modules of
  `core.platform`
  ([ADR 0181](./0181-the-vault-module-depends-only-on-core-platform-modules-and-the-code-that-needs-more-lives-in-the-shared-essential-module.md)).
- The state does not protect the config import from a file that another component writes into the config directory.
- The resulting behavior is in the [settings migrations spec](../spec/settings-migrations.spec.md), in the
  [file layers spec](../spec/file-layers.spec.md) and in the [settings writes spec](../spec/settings-writes.spec.md).

## Rejected alternatives

### The config import copies `options` when the new directory holds only `app.settings.json`

The migration ledger of the headless process would still list the migrations as run, so the import would also have
to drop that file. The config import would know a file of settings v2. The rule would break again with the next
file that a headless process writes into `options`.

### The check reads the marker each time

A marker can appear while the process runs. A live check would then stop the saves of a process that already
wrote its files, and each save would read a file.

### Each marker makes the config import pending

A headless process never removes the marker. A marker that only sets system properties, or that asks for a
migration of the plugins, would then stop the saves of each headless start, although no import follows.

### Only the migrations stop

A later writer of an application setting in a headless process would create `app.settings.json` again, and the
config import would skip `options` again.

### A missing config directory also makes the config import pending

A headless process creates its config directory. The next start then finds the directory and no marker, so it
does not import. The data of the headless process is the config from then on, and it must be saved. A headless
command whose bootstrap writes the marker is different: the next start imports, so the config import is pending.

### The vault keeps the pending save of a skipped write

The written value would then survive a reload of the application layer. But each later save would try the store
again, and the vault drops a push for a store that has a pending save. So the layer would never follow a change
of its file.

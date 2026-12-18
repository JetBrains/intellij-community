# A workspace service keeps the start options of the terminal

## Context

A JetBrains Light workspace shows several member projects in one frame. Its host project owns the Terminal tool
window, and it has no folder of the user. Each project had its own Start directory and shell path in
`TerminalProjectOptionsProvider`. The issue is https://youtrack.jetbrains.com/issue/IJPL-263507.
The [settings spec](../../../specs/settings/spec.md) states the behavior. The
[startup decisions](../2026-12-15-ijpl-263507-one-order-finds-the-start-directory-in-each-workspace/design.md) of the
same issue state how a tab uses the start options.

The platform has a workspace level of services, see the KDoc of `Workspace`. A usual project has a workspace of one
project. A workspace service stores its state in the store of the host project, which is the store of the project for
a usual project. The guidance of the platform moves a setting of a UI element of the frame to the workspace.

`TerminalProjectOptionsProvider` mixed the storage, the default values and the trust, and it showed all of them as
API. Its getters blocked on the customizers and on the Eel, also on the EDT.

## Decisions

### D1. A workspace service, `TerminalWorkspaceOptionsProvider`, gives the Start directory and the shell command line.

A tab of a workspace does not belong to one member, and one value for the frame is simple to keep in mind. A usual
project runs the same code with a workspace of one project, so no reader checks for the host. The shell command line
moves with the Start directory, because the environment of the Start directory decides where it is stored. See
[the workspace](../../../specs/settings/spec.md#requirement-the-workspace-each-project-of-a-workspace-gives-the-start-options-of-the-workspace).
Revisit it when the workspace gets a page of its own in the Settings window.

### D2. The default value of the Start directory is the default value of the primary project, the first project of `Workspace.projects`.

The workspace order is stable, and the user sees it. An empty workspace has no folder, so it gives the user home. See
[the default value](../../../specs/settings/spec.md#requirement-the-default-value-the-primary-project-gives-the-default-value-of-the-start-directory).
Revisit it when the workspace gets a folder of its own.

### D3. An interface gives the start options, an implementation holds the rules, and a separate state component stores the values.

`TerminalWorkspaceOptionsProvider` is the public interface. `TerminalWorkspaceOptionsProviderImpl` holds the rules:
the default values, the store of the shell command line and the trust. `TerminalWorkspaceOptionsStorage` holds only
the stored values and their copy from the project state. A client reads and writes through the interface only. The
start option members of `TerminalProjectOptionsProvider` delegate to the interface for the plugins outside the
repository, and they are deprecated. The provider keeps the environment variables, because the trust and the path
macros are per project.

### D4. A shell command line of the workspace applies only when each project of the workspace is trusted.

A usual project keeps the workspace store in a file of its folder. That file can come with the project from another
person, and an untrusted project must not choose the shell (IDEA-283824). A JetBrains Light workspace keeps its store
in a folder of the IDE, and its members pass the trust check before they join. So the check needs no access to the host
project. See
[the trust](../../../specs/settings/spec.md#requirement-the-trust-a-shell-command-line-of-the-workspace-applies-only-in-a-trusted-workspace).

### D5. At its first load, the workspace of a standalone project copies the old start options of the project.

The platform does not move a state to the workspace. A usual project keeps its values this way. The copy runs once.
A JetBrains Light workspace copies nothing, because the old values belong to one project, not to the workspace. The
default project copies nothing, because its workspace must store nothing. The provider keeps its old fields with the
values from before the update, and the fields are deprecated. The platform has no public check for the workspace of a
standalone project, so the storage checks for `WorkspaceAsProject`. See
[the copy](../../../specs/settings/spec.md#requirement-the-copy-a-standalone-project-moves-its-old-start-options-to-its-workspace-once).

### D6. The split-mode migration of the project options from the backend goes away.

It blocked `loadState` of the provider on an RPC, and it kept the start options in the project state. It shipped in
2026.2, so a user who still has values only on the backend sets them again.

### D7. A value that needs a customizer or the Eel comes from a suspend function, and the Terminal computes it on each request.

The default values call the plugins and the Eel, so a getter of them blocked the caller. A suspend function makes the
cost visible to each caller. With no cache, a new value of a customizer applies at once, and no stale value stays.
Only the stored Start directory is a property, because it does no I/O. One blocking function serves the Java callers.

### D8. The Start directory is a `Path`, the shell value is a shell command line, and `updateStartOptions` writes both at once.

A `Path` tells a directory from a command line, and the Settings window checks the path before Apply. The shell value
holds options, so the API calls it a shell command line. The environment of the new Start directory decides the store
of the shell command line. So one call writes both values, and no caller depends on an order of two setters.

### D9. The environment of the start options is the Eel of the Start directory, else of its default value.

A customizer decides the default Start directory, so it also decides the environment of a workspace with no Start
directory. See
[the environment](../../../specs/settings/spec.md#requirement-the-storage-the-environment-of-the-start-options-decides-the-store-of-the-shell-command-line).

### D10. The page of the default project shows no Start directory.

The platform copies the state of a project service of the default project to a new project, but not the state of a
workspace service. The state would go to the shared `misc.xml` of the new project, and no project reads it there. A
Start directory for all new projects also has little use, because each project has its own folder. The shell field
stays, because the default project is local, and the application stores the shell command line of a local environment. See
[the default project](../../../specs/settings/spec.md#requirement-the-settings-window-the-page-of-the-default-project-shows-no-start-directory).

### D11. The Settings window reads the start options when the page shows, off the EDT.

The default values need the customizers and the Eel, and the EDT must not wait for them. The shell field already
detected its default value this way. See
[the Settings window](../../../specs/settings/spec.md#requirement-the-settings-window-the-settings-window-reads-the-start-options-in-the-background).

## Alternatives rejected

- **D1:**
  - **The host keeps the value in its provider, and each reader checks for the host.** Each new reader needs the same
    check, and a workspace keeps a second rule.
  - **A Start directory for each member, and a tab uses the value of one member.** The user cannot see which member
    decides.
  - **An application-level Start directory.** A usual project needs its own folder.
- **D2:**
  - **The member that joined first.** The members open in parallel, so that order changes between two starts.
- **D3:**
  - **Keep the provider members as the API.** They mix the storage, the defaults and the trust, and they give no
    workspace value.
  - **One class for the interface and the persistent state.** A client then sees the stored state, and the rules and
    the storage change together.
  - **A write function only in the implementation.** A client that must write then needs an internal API, so the
    interface has `updateStartOptions`.
  - **Remove the provider members now.** Plugins outside the repository read them.
- **D4:**
  - **The trust of the host project.** It needs `Workspace.hostProject`, which new code must not use.
  - **No trust check.** An untrusted usual project could choose the shell.
- **D5:**
  - **The old state name for the state component.** A state name must be unique across the project and the workspace
    containers, and the provider keeps the environment variables under that name.
  - **No copy.** Each user of a usual IDE loses the configured Start directory and shell path.
  - **A copy from the first member of a JetBrains Light workspace.** The workspace then shows values that the user set
    for one project, suddenly and only at some starts.
- **D7:**
  - **Blocking getters with a cache for each project.** A getter on the EDT still waits for the first value, and the
    cache keeps an old answer of a customizer.
- **D8:**
  - **A `List<String>` shell command.** The stored text keeps the quotes of the user, and the start of the process
    parses it, see `LocalTerminalStartCommandBuilder`.
  - **Two setters.** The second setter then depends on the value of the first one.
- **D9:**
  - **The Eel of the primary project.** It needs no customizer, but it ignores a customizer that gives a folder in
    another environment.
- **D10:**
  - **Copy the workspace state of the default project in the platform.** It changes the configuration store of another
    team for one rare use.
- **D11:**
  - **`BackgroundPreparableConfigurable`.** It is internal to the platform, and the Settings window skips it when it
    prepares a page on the EDT.

## Consequences

- The Settings window shows the start options of the workspace on each project page. A stale page that changes one start
  option can write an old value of the other one back.
- A slow customizer of the default value now delays each new tab. The KDoc of `TerminalWorkingDirectoryCustomizer` asks
  for a fast answer.
- A Java caller of a suspend function of the interface needs `runBlockingMaybeCancellable` on a background thread.
- The Shell Script plugin asks for the shell command line in a read action, where no customizer can run. So it reads the
  value of the environment of its project with the internal `getShellCommandLine(eelDescriptor)`. A local project takes
  the local value, also when the Start directory is in another environment.

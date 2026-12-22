---
name: Settings
description: The start options of a terminal tab in a workspace, their default values, where the IDE stores them, their trust, and their fields in the Settings window.
style: openspec-1
targets:
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/settings/TerminalWorkspaceOptionsProvider.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/settings/impl/TerminalWorkspaceOptionsProviderImpl.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/settings/impl/TerminalWorkspaceOptionsStorage.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalDefaultStartingDirectory.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalProjectOptionsProvider.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/settings/TerminalOptionsConfigurable.kt
---

# Settings

Status: Active
Date: 2026-12-16

## Purpose

The start options are the Start directory and the shell command line of Settings | Tools | Terminal. A new terminal
tab reads them, see the [startup spec](../startup/spec.md). A JetBrains Focus workspace shows several projects in one
frame, and it has one set of start options for all of them. The trust of the projects decides whether a stored shell
command line can start a process. The issue is https://youtrack.jetbrains.com/issue/IJPL-263507.

## Non-goals

- The other options of the Terminal page, such as the font, the engine and the environment variables.
- How a tab uses the start options. The [startup spec](../startup/spec.md) states it.

## Concepts

- **A workspace** shows one or more projects in one frame, see `Workspace`. A usual project has a workspace of one
  project. A JetBrains Focus workspace lists its member projects in the workspace order. Its host project owns the
  frame and the Terminal tool window. `Workspace.projects` does not list the host.
- **The primary project** of a workspace is the first project of `Workspace.projects`.
- **The start options** are the Start directory and the shell command line. The workspace service
  `TerminalWorkspaceOptionsProvider` gives them, so each project of a workspace has the same start options.
- **The Start directory** is `TerminalWorkspaceOptionsProvider.startingDirectory`. An empty value means its default
  value. The Settings window does not store a value equal to the default value.
- **The default value of a project** is the first `TerminalWorkingDirectoryCustomizer.getDefaultStartWorkingDirectory`,
  else the deprecated `LocalTerminalCustomizer.getDefaultFolder`, else the project folder. The welcome project gives
  the user home. The Terminal computes it on each request, see `findProjectDefaultStartingDirectory`.
- **The environment of the start options** is the Eel of the Start directory, else of its default value.
- **The shell command line** is `TerminalWorkspaceOptionsProvider.getShellCommandLine`. For a local environment,
  `TerminalLocalOptions` of the application stores it, so each workspace on a computer has the same value. For another
  environment, the workspace stores it. The internal `getShellCommandLine(eelDescriptor)` gives the value of an
  environment without the Start directory.
- **The store of a workspace** is the store of its host project. A usual project keeps it in its `.idea/workspace.xml`.
  A JetBrains Focus workspace keeps it in a folder of the IDE configuration.
- **The default project** is the project of File | New Projects Setup | Settings for New Projects.

## Requirements

### Requirement: The workspace: each project of a workspace gives the start options of the workspace

Each project of a workspace SHALL give the same start options. Each project page SHALL edit them.

#### Scenario: A member of a workspace
- **WHEN** a member of a workspace reads the start options
- **THEN** it gets the start options of the workspace
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a workspace keeps the start options in the store of its host, and no member stores them`)

#### Scenario: A member page
- **WHEN** the user changes the Start directory on the page of one member
- **THEN** a tab of the workspace starts in that directory

### Requirement: The default value: the primary project gives the default value of the Start directory

The default value of the Start directory SHALL be the default value of the primary project. With no primary project,
it SHALL be the local user home.

#### Scenario: A usual project
- **WHEN** no customizer gives a default value
- **THEN** the default value is the folder of the project
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`the folder of the project is the default Start directory`)

#### Scenario: A customizer
- **WHEN** a customizer gives a default value, also a changed one
- **THEN** the default value of the Start directory is the current answer of the customizer
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a customizer gives the default Start directory`, `the default Start directory follows a changed customizer`)

#### Scenario: A contextual directory
- **WHEN** a customizer gives a contextual directory
- **THEN** the default value of the Start directory stays the value of the default customizers
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a contextual directory is not the default Start directory`)

#### Scenario: A JetBrains Focus workspace
- **WHEN** the host is not a project of the workspace
- **THEN** the default value is the folder of the primary project
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`the primary project of a workspace gives the default Start directory`)

#### Scenario: A workspace with no project
- **WHEN** a workspace has no project
- **THEN** the default value is the local user home
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a workspace with no project gives the local user home as the default Start directory`)

### Requirement: The storage: the store of the workspace keeps the start options

The store of the workspace SHALL keep the Start directory and the shell command line of a non-local environment.

#### Scenario: A usual project
- **WHEN** the user sets the start options of a usual project
- **THEN** the `.idea/workspace.xml` of the project keeps them
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a usual project keeps the start options in its workspace file`)

#### Scenario: A JetBrains Focus workspace
- **WHEN** the user sets the start options of a workspace whose host is not a project of it
- **THEN** the store of the host keeps them, and the store of no member keeps them
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a workspace keeps the start options in the store of its host, and no member stores them`)

### Requirement: The storage: the environment of the start options decides the store of the shell command line

The application SHALL keep the shell command line of a local environment. The workspace SHALL keep it for another
environment.

#### Scenario: A shell command line for a Start directory
- **WHEN** the user sets a Start directory and a shell command line
- **THEN** a local Start directory stores the shell command line for the application, and another one for the workspace
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`the shell command line is stored for the environment of the Start directory`)

#### Scenario: No shell command line of the user
- **WHEN** the user sets no shell command line
- **THEN** a new tab uses the default shell command line of the environment
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`the effective shell command line is the shell command line of the user`, `the effective shell command line is the default one without a shell command line of the user`, `the default shell command line of a Windows environment is PowerShell`)

### Requirement: The trust: a shell command line of the workspace applies only in a trusted workspace

A shell command line of the workspace SHALL apply only when each project of the workspace is trusted.

#### Scenario: An untrusted usual project
- **WHEN** the Start directory is in WSL, and the project of a workspace of one project is not trusted
- **THEN** a new tab uses the default shell command line
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a shell command line of the workspace does not apply in an untrusted project`)

#### Scenario: An untrusted member
- **WHEN** the Start directory is in WSL, and one member of the workspace is not trusted
- **THEN** a new tab uses the default shell command line
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a shell command line of the workspace does not apply when a member of the workspace is untrusted`)

#### Scenario: A copied shell command line
- **WHEN** a standalone project copied its old shell command line, and the project is not trusted
- **THEN** the copied shell command line does not apply
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a copied shell command line of an untrusted project does not apply`)

#### Scenario: A workspace with no project
- **WHEN** a workspace has no project
- **THEN** the shell command line of the workspace applies
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a shell command line of the workspace applies in a workspace with no project`)

#### Scenario: A local Start directory
- **WHEN** the Start directory is local, and the project is not trusted
- **THEN** the shell command line of the application applies
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a shell command line of the workspace does not apply in an untrusted project`)

### Requirement: The copy: a standalone project moves its old start options to its workspace once

At its first load, the workspace of a standalone project SHALL take the old start options of the project. A later
load SHALL NOT copy them again. Another workspace SHALL copy nothing.

#### Scenario: A project with a configured Start directory
- **WHEN** a project with a configured Start directory opens for the first time after the update
- **THEN** its workspace has the same Start directory, and a later load keeps a change of the user
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a standalone project copies its old start options once`)

#### Scenario: Another workspace
- **WHEN** a workspace of member projects, also with no member, or the workspace of the default project loads
- **THEN** it copies nothing
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/settings/TerminalWorkspaceOptionsProviderTest.kt (`a workspace of member projects copies no project state`, `the default project copies no project state`)

### Requirement: The Settings window: the Settings window reads the start options in the background

The Settings window SHALL read the start options off the EDT, and it SHALL write both values at once.

#### Scenario: The page opens
- **WHEN** the Terminal page opens
- **THEN** the Start directory and the shell fields stay empty until the start options come

### Requirement: The Settings window: the page of the default project shows no Start directory

The page of the default project SHALL show no Start directory. Its workspace SHALL store no start options.

#### Scenario: Settings for New Projects
- **WHEN** the user opens the Terminal page of Settings for New Projects
- **THEN** the page shows the shell field and no Start directory field

## Open Questions / Risks

- The Settings window has no workspace page, so each project page shows the start options of the workspace. An edit on
  one page does not show on the other pages before Apply. The Apply of a second page writes both start
  options when the user changed one of them. So the other value can be old.
- A workspace with no member has no Terminal page in the Settings window.
- A Start directory equal to the default value is not stored. It then follows the primary project when the projects
  change.
- Suspected, not checked: a Start directory set in Settings for New Projects before the update still reaches a new
  project through the old project state. No page edits that value now.
- The trust scenarios differ only for a non-local Start directory. A local run of the tests takes the local branch, so
  only a WSL, Docker or SSH run checks the trust rule.

## References

- [The workspace keeps the start options](../../changes/archive/2026-12-15-ijpl-263507-the-workspace-keeps-the-start-options/design.md),
  why a workspace service keeps the start options, where it stores them, and how it checks the trust.
- The [startup spec](../startup/spec.md) states how a new tab uses the start options.

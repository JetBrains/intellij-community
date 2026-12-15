---
name: Startup
description: Where and with which shell the process of a new terminal tab starts, for each entry point, in a project and in a JetBrains Light workspace.
style: openspec-1
targets:
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/runner/LocalOptionsConfigurer.java
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/runner/TerminalStartDirectory.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalOptionsProvider.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/startup/TerminalWorkingDirectoryCustomizer.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalInternalUtils.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/action/TerminalNewTabAction.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/action/TerminalNewPredefinedSessionAction.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/impl/TerminalToolWindowSplitContentProvider.kt
---

# Startup

Status: Active
Date: 2026-12-16

## Purpose

The process of a new terminal tab starts in a start directory with a shell command line. The entry point of the tab
can request both. Without a request, the Terminal finds them from the start options of the workspace. A good start
directory saves the user a `cd` in each new tab, also in a JetBrains Light workspace with many projects. The issue is
https://youtrack.jetbrains.com/issue/IJPL-264142 and https://youtrack.jetbrains.com/issue/IJPL-263507.

## Non-goals

- The values of the start options, their storage and their trust. The [settings spec](../settings/spec.md) states them.
- The environment variables. This spec states only which project gives them.
- The New Terminal engine.

## Concepts

- **The requested directory** is the directory that the entry point gives to
  `TerminalToolWindowTabBuilder.workingDirectory`, or to `TerminalTabState.myWorkingDirectory` for the Classic engine.
- **The current directory** of a Reworked tab is the directory of its running process,
  `TerminalView.workingDirectoryFlow`. Before the process reports it, it is the requested directory of the tab. For a
  pending tab, it is the stored directory. `getTerminalCurrentDirectory` gives it.
- **A pending tab** is a restored tab that the tool window did not build yet.
- **The option** is the application option `TerminalOptionsProvider.openNewTabInCurrentDirectory`, "Open a new tab in
  the directory of the current tab". It is on by default. The Settings window shows it only for the Reworked engine.
- **A workspace**, **the primary project**, **the start options** and **the Start directory** come from the
  [settings spec](../settings/spec.md#concepts). So do **the default value** and **the shell command line**.
- **The contextual directory** of a project is the first `TerminalWorkingDirectoryCustomizer.getContextualStartWorkingDirectory`.
  Python gives the content root of the module of the file that is selected in the editor of the project. The Settings
  window does not show it.
- **The context project** of a process gives its environment variables and its exec options customizers.
- `LocalOptionsConfigurer.configureStartupOptions` finds the start directory on the side that starts the process. A
  current directory is a NIO path of the Eel of the process. In Remote Development, it is a path on the backend.

## Requirements

### Requirement: The requested directory: an existing requested directory wins

The process SHALL start in the requested directory when it exists. A requested file SHALL give its parent directory.

#### Scenario: An existing directory
- **WHEN** a tab requests an absolute directory that exists
- **THEN** its process starts in that directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testAcceptWorkingDirectoryIfAbsoluteAndExits`)

#### Scenario: A requested directory and a contextual directory
- **WHEN** a tab requests a directory, and a customizer gives a contextual directory
- **THEN** the process starts in the requested directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testRequestedWorkingDirectoryOverridesContextualDirectory`)

### Requirement: The requested directory: a requested directory that does not exist gives the default start directory

A requested directory that does not exist or is relative SHALL give the default start directory, with no error.
Then a requested Unix shell path SHALL give way to the default shell, see `fixShellCommand`.

#### Scenario: A relative directory with a custom shell
- **WHEN** a tab requests a relative directory and a custom Unix shell
- **THEN** the process starts in the default start directory with the default shell
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testAcceptWorkingDirectoryIfAbsoluteAndExits`)

### Requirement: The entry points: each entry point requests the directory of its context

Each entry point of a new tab SHALL request the directory that this table gives.

#### Scenario: The entry points
- **WHEN** the user opens a tab from an entry point
- **THEN** the tab requests the directory of the table
  | Entry point | Requested directory |
  | --- | --- |
  | The first show of the tool window with no stored tab, `onToolWindowShown` | None |
  | A show of an empty tool window | None |
  | The restore of a stored tab | The stored directory, see `computePersistedTab` |
  | New Tab, `TerminalNewTabAction` | See the group "The new tab" |
  | A shell of the predefined-session dropdown, `OpenShellAction` | See the group "The new tab" |
  | New Session in the context menu of a Classic tab, `JBTerminalWidgetListener.onNewSession` | None |
  | A split of a tab, `TerminalToolWindowSplitContentProvider` | See the group "The split" |
  | Open in Terminal, `RevealFileInReworkedTerminalAction` and `RevealFileInTerminalAction` | The nearest directory of the file |
  | Select In > Terminal, `SelectInTerminal` | The path of the file |
  | A drop of a file on the tool window, `TerminalToolWindowDropHandler` | The directory of the file |
  | A switch of the engine, the reload of a changed environment | None |
  | A plugin, through `TerminalToolWindowTabsManager.createTabBuilder` | What the plugin gives |

### Requirement: The new tab: New Tab and the predefined-session dropdown request the current directory of the selected tab

With the option on, New Tab and the dropdown SHALL request the current directory of the selected tab. The selected
tab is the selected Reworked tab of the split area of the action.

#### Scenario: A selected tab that did not start
- **WHEN** the selected tab has a requested directory and no process yet
- **THEN** a new tab requests that directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsManagerTest.kt (`a new tab starts in the requested directory of the selected tab that did not start`)

#### Scenario: A selected pending tab
- **WHEN** the selected tab is a pending tab
- **THEN** a new tab requests its stored directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsManagerTest.kt (`a new tab starts in the stored directory of the selected pending tab`)

#### Scenario: Both actions
- **WHEN** the user runs New Tab or a shell of the predefined-session dropdown
- **THEN** the tab builder gets the current directory of the selected tab
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsManagerTest.kt (`the + button and the predefined-session dropdown pass the directory of the selected tab`)

### Requirement: The new tab: with no current directory, a new tab requests no directory

A new tab SHALL request no directory when the option is off or no tab is selected. A selected Classic tab SHALL give
no directory.

#### Scenario: The option is off
- **WHEN** the option is off
- **THEN** a new tab requests no directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsManagerTest.kt (`a new tab gets no directory when the option is off`)

#### Scenario: No selected tab
- **WHEN** the split area has no selected tab, or the action has no content manager
- **THEN** a new tab requests no directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsManagerTest.kt (`a new tab gets no directory without a selected tab`)

#### Scenario: A Classic tab
- **WHEN** the selected tab is a Classic tab
- **THEN** a new tab requests no directory, and the EDT does not wait for the directory of the Classic process

### Requirement: The split: a split requests the current directory of the split tab

A split of a tab SHALL request the current directory of that tab. For a Classic tab, the directory SHALL come from
`TerminalWidget.getCurrentDirectory`.

#### Scenario: A split
- **WHEN** the user splits a tab
- **THEN** the new tab requests the current directory of the split tab

### Requirement: The default start directory: the first existing directory of the order wins

Without a requested directory, a tab SHALL start in the first existing directory of an order. The order is the
contextual directory, the Start directory and the default value. Then it is the folder of the primary project and the
user home.

#### Scenario: A contextual directory and a Start directory
- **WHEN** a customizer gives a contextual directory, and the user set a Start directory
- **THEN** the process starts in the contextual directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testContextualWorkingDirectoryOverridesConfiguredDirectory`)

#### Scenario: Several customizers
- **WHEN** a customizer gives no contextual directory, and a later one gives one
- **THEN** the process starts in the first contextual directory that is not null
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testContextualWorkingDirectoryIsSkippedWhenNull`, `testFirstNonNullContextualWorkingDirectoryWins`)

#### Scenario: A contextual directory that does not exist
- **WHEN** the contextual directory does not exist
- **THEN** the process starts in the Start directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testNonExistentContextualWorkingDirectoryFallsBackToConfiguredDirectory`)

#### Scenario: A configured Start directory of a workspace
- **WHEN** the user set a Start directory, and the projects of the workspace change
- **THEN** a tab starts in the Start directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a configured Start directory wins when the projects of the workspace change`)

#### Scenario: A deleted Start directory of a workspace
- **WHEN** the Start directory does not exist
- **THEN** a tab starts in the folder of the primary project
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a deleted Start directory gives the folder of the primary project`)

#### Scenario: A JetBrains Light workspace
- **WHEN** the host is not a project of the workspace, and the user set no Start directory
- **THEN** a tab starts in the folder of the primary project, not in the folder of the host
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a new tab starts in the folder of the primary project, not of the host`)

#### Scenario: A workspace with no project
- **WHEN** a workspace has no project, and the user set no Start directory
- **THEN** a tab starts in the user home
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a new tab of a workspace with no project starts in the user home`)

### Requirement: The contextual directory: the project of the selected editor gives the contextual directory

The contextual directory SHALL come from the project of the selected editor of the workspace. Else it SHALL come from
the primary project.

#### Scenario: No selected editor
- **WHEN** no editor is selected, and the primary project gives a contextual directory
- **THEN** a tab starts in the contextual directory of the primary project, also before a Start directory
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`the primary project gives the contextual directory without a selected editor`, `the contextual directory of the primary project wins over the Start directory`)

#### Scenario: A selected editor of another project
- **WHEN** the selected editor belongs to the second project, and that project gives a contextual directory
- **THEN** a tab starts in the contextual directory of the second project
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`the project of the selected editor gives the contextual directory`)

### Requirement: The shell: a tab with no requested shell starts the shell command line of the start options

A tab with no requested shell SHALL start the shell command line of the start options, else the default one.

#### Scenario: A shell command line of the user
- **WHEN** the user set a shell command line, and a tab requests no shell
- **THEN** the process starts that shell command line
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testBashDefaults`)

#### Scenario: An untrusted project
- **WHEN** the workspace stores the shell command line, and its project is not trusted
- **THEN** the process starts the default shell command line
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testShellCommandLineOfWorkspaceIsNotUsedInUntrustedProject`)

### Requirement: The context project: the project of the workspace that holds the working directory configures the process

The context project SHALL be the project of the workspace whose folder holds the working directory, the deepest one.
Without such a project, it SHALL be the project of the tab.

#### Scenario: A directory in a project of the workspace
- **WHEN** a process of the host starts in the folder of a member
- **THEN** the process gets the environment variables of the member
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a process in the folder of a member takes the environment variables of that member`)

#### Scenario: A directory outside the projects of the workspace
- **WHEN** a process of the host starts outside the folders of the members
- **THEN** the process gets the environment variables of the host
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/TerminalWorkspaceStartupTest.kt (`a process outside the folders of the projects takes the environment variables of the project of the tab`)

## Open Questions / Risks

- The current directory of a shell without the shell integration comes from OS heuristics. For WSL, it is always the
  initial directory.
- From the predefined-session dropdown, a current directory that does not exist gives the default start directory and
  the default shell. Suspected, not checked on Windows: from a WSL tab, `cmd.exe` or a shell of another WSL
  distribution gets a directory that it cannot use.
- `Workspace.projects` lists a member after it opens. A tab that starts at the open of a workspace can take the next
  member as the primary project.

## References

- [A new tab starts in the current directory](../../changes/archive/2026-12-15-ijpl-264142-a-new-tab-starts-in-the-current-directory/design.md),
  why New Tab and the dropdown follow the selected tab.
- [One order finds the start directory in each workspace](../../changes/archive/2026-12-15-ijpl-263507-one-order-finds-the-start-directory-in-each-workspace/design.md),
  why a workspace finds the start directory and the context project as a usual project does.
- The [settings spec](../settings/spec.md) states the start options that this spec reads.

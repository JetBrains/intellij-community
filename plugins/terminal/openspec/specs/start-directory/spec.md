---
name: Start directory
description: Where the process of a new terminal tab starts, for each entry point, in a project and in a JetBrains Light workspace.
style: openspec-1
targets:
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/runner/LocalOptionsConfigurer.java
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalProjectOptionsProvider.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalOptionsProvider.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/startup/TerminalWorkingDirectoryCustomizer.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalInternalUtils.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/action/TerminalNewTabAction.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/action/TerminalNewPredefinedSessionAction.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/impl/TerminalToolWindowSplitContentProvider.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/settings/TerminalOptionsConfigurable.kt
---

# Start directory

Status: Active
Date: 2026-12-15

## Purpose

The start directory is the working directory of the process of a new terminal tab. The entry point of the tab can
request a directory. Without a request, the Terminal finds the default start directory. A good start directory saves
the user a `cd` in each new tab, also in a JetBrains Light workspace with many projects. The issue is
https://youtrack.jetbrains.com/issue/IJPL-264142.

## Non-goals

- The shell path and the environment variables. This spec states only which project gives them.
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
- **The Start directory** is the setting of Settings | Tools | Terminal, `TerminalProjectOptionsProvider.startingDirectory`.
  An empty value means its default value. A value equal to the default value is not stored.
- **The default value** of the Start directory is the first `TerminalWorkingDirectoryCustomizer.getDefaultStartWorkingDirectory`,
  else the deprecated `LocalTerminalCustomizer.getDefaultFolder`, else the project folder. The welcome project gives
  the user home. A project computes it once, in the background.
- **The contextual directory** is the first `TerminalWorkingDirectoryCustomizer.getContextualStartWorkingDirectory`.
  Python gives the content root of the module of the file that is selected in the editor of the project. The Settings
  window does not show it.
- **A JetBrains Light workspace** shows several member projects in one frame. Its host project owns the Terminal tool
  window, so each tab of the tool window belongs to the host. The host has no folder of the user. The members are the
  frame guests of the host, see `IdeFrameGuests`. The active member is `IdeFrameGuests.activeProjectOf` of the host.
- **A hidden guest** of a frame, such as the files project of a JetBrains Light workspace, has no folder of the user.
- **The context project** of a process gives its environment variables, its shell path and its exec options
  customizers.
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

Without a requested directory, a tab of a project SHALL start in the first existing directory of an order. The order
is the contextual directory, the Start directory, the default value, the project folder and the user home.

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

#### Scenario: The default value in the Settings window
- **WHEN** a customizer gives a contextual directory
- **THEN** the default value of the Start directory stays the value of the default customizers
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testContextualWorkingDirectoryIsNotShownInDefaultStartingDirectory`)

### Requirement: The workspace: a tab of the host starts as a tab of the active member

Without a requested directory, a tab of the host SHALL use the default order of the active member.

#### Scenario: An active member
- **WHEN** a member is the active project of the frame, and it has a Start directory
- **THEN** a tab of the host starts in the Start directory of the member
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testNewTabOfFrameOwnerStartsInStartingDirectoryOfActiveFrameGuest`)

### Requirement: The workspace: a project with no folder of the user starts in the user home

Without a requested directory, a tab of a hidden guest SHALL start in the user home. A tab of a host with no active
member SHALL start there too.

#### Scenario: An empty workspace
- **WHEN** a workspace has no member
- **THEN** a tab of the host starts in the user home

### Requirement: The context project: the member that holds the working directory configures the process

The context project SHALL be the member whose folder holds the working directory, the deepest one. Without such a
member, it SHALL be the project of the tab.

#### Scenario: A directory in a member
- **WHEN** a process of the host starts in the folder of a member
- **THEN** the process gets the environment variables of the member
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testProcessInFolderOfFrameGuestTakesEnvOfFrameGuest`)

#### Scenario: A directory outside the members
- **WHEN** a process of the host starts outside the folders of the members
- **THEN** the process gets the environment variables of the host
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/runner/LocalOptionsConfigurerTest.kt (`testProcessOutsideFoldersOfFrameGuestsTakesEnvOfFrameOwner`)

## Open Questions / Risks

- The current directory of a shell without the shell integration comes from OS heuristics. For WSL, it is always the
  initial directory.
- From the predefined-session dropdown, a current directory that does not exist gives the default start directory and
  the default shell. Suspected, not checked on Windows: from a WSL tab, `cmd.exe` or a shell of another WSL
  distribution gets a directory that it cannot use.

## References

- [A new tab starts in the current directory](../../changes/archive/2026-12-15-ijpl-264142-a-new-tab-starts-in-the-current-directory/design.md),
  why New Tab and the dropdown follow the selected tab.

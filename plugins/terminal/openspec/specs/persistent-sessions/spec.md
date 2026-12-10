---
name: Persistent sessions
description: How the backend keeps the shell process of a Reworked terminal tab alive across a reconnect, and how a client attaches to it.
style: openspec-1
targets:
  - community/plugins/terminal/backend/src/com/intellij/terminal/backend/persistentSessions/TerminalPersistentSession.kt
  - community/plugins/terminal/backend/src/com/intellij/terminal/backend/persistentSessions/TerminalPersistentSessionApiImpl.kt
  - community/plugins/terminal/backend/src/com/intellij/terminal/backend/persistentSessions/TerminalPersistentSessionsManager.kt
  - community/plugins/terminal/backend/src/com/intellij/terminal/backend/persistentSessions/TerminalPersistentSessionsManagerApiImpl.kt
  - community/plugins/terminal/backend/src/com/intellij/terminal/backend/persistentSessions/TerminalMirrorEmulatorHolder.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/persistentSessions/TerminalPersistentProcessConnector.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/persistentSessions/TerminalPersistentSessionStart.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/persistentSessions/TerminalPersistentSessionsPolicy.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/ghostty/GhosttyTerminalSession.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/ghostty/GhosttyTerminalEmulatorHolder.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/TerminalSessionsManager.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/TerminalShellIntegrationController.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalTabCloseListenerImpl.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalProcessesClosingNotifier.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalTabsPersistence.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalToolWindowTabsManagerImpl.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/TerminalToolWindowEditorTabPersistenceProvider.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/persistentSessions/TerminalPersistentSessionApi.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/persistentSessions/TerminalPersistentSessionsManagerApi.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalProcessConnector.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalEelProcessConnector.kt
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalProcessTerminator.kt
  - community/plugins/terminal/emulator/src/com/intellij/terminal/emulator/impl/ghostty/GhosttySnapshot.kt
---

# Persistent sessions

Status: Active
Date: 2026-11-19

## Purpose

In Remote Development, the IDE backend owns the shell process of a Reworked terminal tab. So the process survives a
reconnect and a restart of the JetBrains Client. The backend parses all output of the process into its own emulator,
the mirror. When a client attaches, it gets a snapshot of the mirror and then the live output. The issue is
https://youtrack.jetbrains.com/issue/IJPL-247248.

## Non-goals

- The Classic terminal and the New Terminal.
- A JediTerm tab, and a tab in monolith or in IJ Light mode. Such a tab starts its process through Eel.
- A Code With Me guest. The guest has no Reworked terminal.
- A list or a limit of the sessions that no tab claims.

## Concepts

- **The persistent session** is `TerminalPersistentSession` on the backend. It owns one process and its mirror.
- **The mirror** is `TerminalMirrorEmulatorHolder`, the backend emulator that parses all output of the process.
- **The id** of a persistent session is a random UUID that the frontend makes for a tab. The tab storage keeps it.
- **The policy** is `TerminalPersistentSessionsPolicy`. It decides whether a tab gets an id.
- **The persistent connector** is `TerminalPersistentProcessConnector`. **The Eel connector** is
  `TerminalEelProcessConnector`. Both implement `TerminalProcessConnector`.
- **An attach** is one collection of the output flow of a persistent session. **The cut** is the point in the output
  where the attach takes its snapshot.
- **The holder** is `GhosttyTerminalEmulatorHolder`. **A swap** replaces the holder with a holder over an emulator that
  a snapshot restores.
- **A pending tab** is a restored tab with no view yet. It is a tool window tab that is not selected, or an editor tab
  that is not shown yet.
- **The lag limit** is 10 s. An attach whose client does not take the waiting output for this time is detached. An
  attach with no output to take stays.
- The registry key `terminal.persistent.sessions.on.backend` turns the feature on. It is on by default.
- The snapshot is a binary libghostty snapshot. Only the same libghostty build on both sides can decode it.

## Requirements

### Requirement: The eligible tabs: Only a restorable Ghostty tab of the tool window gets an id in Remote Development

A new restorable Ghostty tab of the tool window SHALL get an id when a backend exists. The registry key MUST be on.
The tab storage MUST keep the id, and the restore MUST pass it back.

#### Scenario: A new tab and a restored tab
- **WHEN** a new tab opens in Remote Development, and later the client restores it
- **THEN** the storage keeps the id, and the restored tab gets the same id
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsPersistenceTest.kt (`a new tab stores the id of its persistent session`, `a restored tab gets the stored id of its persistent session`)

#### Scenario: A tab that opted out of the restore
- **WHEN** a tab opts out of the restore
- **THEN** it has no id
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsPersistenceTest.kt (`a tab that opted out of restoring has no id of a persistent session`)

#### Scenario: Monolith
- **WHEN** a tab opens or is restored in monolith
- **THEN** it has no id, and the storage keeps none
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsPersistenceTest.kt (`in monolith, a new tab has no id of a persistent session, and the storage has none`, `in monolith, a restored tab does not get the stored id of its persistent session`)

### Requirement: The eligible tabs: A split gets a new id, and an editor tab keeps its id

A split of a tab MUST get a new id. A tab that moves to the editor MUST keep its id.

#### Scenario: A split
- **WHEN** the user splits a restored tab
- **THEN** the new tab gets a new id
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsPersistenceTest.kt (`a split of a restored tab gets a new id of a persistent session`)

#### Scenario: An editor tab
- **WHEN** a tab moves to the editor, or the client restores an editor tab of an older state without an id
- **THEN** the editor tab keeps its id, or it gets a new id
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/TerminalToolWindowTabsPersistenceTest.kt (`an editor tab keeps the id of its persistent session`, `an editor tab of an older state without an id gets a new id of a persistent session`)

### Requirement: The eligible tabs: A stored id that the policy no longer allows ends its session

When the policy no longer allows a stored id, the frontend MUST end the session of the id. Then it SHALL start the tab
through Eel.

#### Scenario: The registry key is off at the start
- **GIVEN** a tab with a stored id of a running session
- **WHEN** the tab starts, and the policy does not allow the id now
- **THEN** the session of the id ends, and the process of the tab starts through Eel
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a start through the manager with an id that the policy does not allow now ends its session and starts the process through Eel`, `the start of a tab with a stored id that the policy does not allow now ends the session of the id`)

### Requirement: The start: A start with the id of a running session attaches to it

A start with the id of a running session MUST attach to that session and start no process. A start with an unknown id
or the id of an exited session SHALL start a new process.

#### Scenario: A running session
- **WHEN** a start names the id of a running session
- **THEN** the start returns that session, and no process starts
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`startSession with the id of a running session returns it and starts no process`)

#### Scenario: A tab of the tool window
- **WHEN** a tab of the tool window starts in Remote Development
- **THEN** it runs on the persistent session with the id of the tab, and the shell shows its prompt and runs a command
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a started tab of the tool window runs on the persistent session with the id of the tab`, `a new session with a real shell gets the first prompt, runs a command, and Ctrl+C discards the typed text`)

#### Scenario: An unknown id or an exited session
- **WHEN** a start names an unknown id, or the id of a session whose process exited
- **THEN** the lookup returns no session, and the start starts a new process
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`getSession returns null for an unknown id`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a start with the id of an exited session starts a new process`)

### Requirement: The start: A cancelled start call does not stop the start

The cancellation of a start call MUST NOT stop the start on the backend. A second call with the same id SHALL get the
same process.

#### Scenario: A cancelled call
- **WHEN** a start call is cancelled, and a second call names the same id
- **THEN** the second call gets the process of the first start
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a cancelled startSession call does not stop the start, and a second call with the id gets the same process`)

### Requirement: The attach: Each attach starts with a snapshot and then gets each later chunk once

Each attach MUST start with a snapshot of the mirror. Then it SHALL get each chunk of output after the cut, exactly
once. The process output waits in the PTY until the first attach.

#### Scenario: The first attach
- **WHEN** a client attaches for the first time
- **THEN** it gets an empty snapshot, and then all output since the start of the process
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`the first attach gets an empty snapshot and then all output since the start of the process`)

#### Scenario: A second attach
- **WHEN** a second client attaches
- **THEN** its snapshot holds the output so far
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a second attach ends the first flow with Exited(null), and its snapshot holds the output so far`)

### Requirement: The attach: A new attach ends the previous attach and does not wait for it

A new attach MUST end the previous attach with `Exited(null)`. It MUST NOT wait for a client that does not read.

#### Scenario: A previous client that does not read
- **GIVEN** an attach whose client reads no output
- **WHEN** a second client attaches
- **THEN** the first flow ends with `Exited(null)`, and the second attach does not wait
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a second attach ends the first flow with Exited(null), and its snapshot holds the output so far`, `a first collector that does not read does not block a second attach`)

### Requirement: The attach: A client that takes no output for the lag limit is detached

The backend MUST detach an attach whose client does not take the waiting output for the lag limit. The process SHALL
continue, and the persistent connector SHALL attach again.

#### Scenario: A slow client
- **WHEN** output waits, and the client takes none of it for the lag limit
- **THEN** its flow ends without `Exited`, the process continues, and the persistent connector attaches again
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a client that takes no output for the lag limit does not stop the process, and its flow ends without Exited`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the connector attaches again after the backend detaches it for taking no output`)

### Requirement: The attach: The cut never falls inside a shell integration command

The cut MUST NOT fall inside an OSC 1341 command of the shell integration. The attach SHALL wait for the next chunk.

#### Scenario: Output that ends inside a command
- **WHEN** a client attaches while the output ends inside an OSC 1341 command
- **THEN** the snapshot comes after the end of the command
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`the cut waits for the end of a shell integration command`)

### Requirement: The attach: The session keeps no snapshot after it sends it

The persistent session MUST keep no reference to a snapshot after the flow emits it.

#### Scenario: An emitted snapshot
- **WHEN** the flow of an attach emits the snapshot
- **THEN** the session holds no reference to it
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`the session keeps no reference to the snapshot after the flow emits it`)

### Requirement: The restore: A snapshot restores the screens and the emulator settings of the session

A snapshot MUST restore the primary screen, the alternate screen and the history. The restored emulator SHALL keep the
settings of the session.

#### Scenario: A new session
- **WHEN** a snapshot arrives into a new session
- **THEN** the session shows the screen and the history, also with more than 1000 history rows
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`the first snapshot into a new session shows the screen and the history`, `a snapshot with more than 1000 history rows shows the history at the next projection`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a start with the id of a running session restores the screens of the process`)

#### Scenario: The alternate screen
- **WHEN** a snapshot holds the alternate screen, and later the program leaves it
- **THEN** the alternate screen is restored, and then the primary screen appears
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`the alternate screen of a snapshot is restored, and the primary screen appears when the program leaves it`)

#### Scenario: A live session
- **WHEN** a snapshot arrives into a session that shows output
- **THEN** the snapshot replaces the content, and later text adds to it
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a snapshot into a live session replaces the content, and later text adds to it`)

#### Scenario: The settings of the session
- **WHEN** a snapshot swaps the emulator
- **THEN** the restored emulator has the colors, the terminfo name, the cell size, the cursor shape and the size of the session
- **AND** the swap sends no color scheme report to the program
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`the restored emulator has the colors of the session, and the swap sends no color scheme report`, `the restored emulator reports the terminfo name and the cell size of the session`, `the restored emulator has the default cursor shape of the session`, `a resize before the snapshot gives the restored screen the current size`)

#### Scenario: An open synchronized-output block
- **WHEN** a snapshot holds an open synchronized-output block
- **THEN** the screen paints when the watchdog expires
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a snapshot inside an open synchronized-output block paints when the watchdog expires`)

### Requirement: The restore: A snapshot restores the shell integration and keeps a running command

A snapshot MUST carry the shell integration state of the mirror. The restore SHALL keep the block of a running
command, and it starts the current block at the cursor.

#### Scenario: The state in the snapshot
- **WHEN** the shell integration reports commands, and a command ends
- **THEN** the snapshot carries the last commands, and its current block is empty
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a snapshot carries the last shell integration commands of the output`, `the end of a command empties the current block of the snapshot`)

#### Scenario: A new session
- **WHEN** a snapshot arrives into a new session
- **THEN** the shell integration is restored, the current block starts at the cursor, and the directory of the last command is known
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a snapshot into a new session restores the shell integration, and the current block starts at the cursor`, `the restored shell integration reports the directory of the last command`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a start with the id of a running shell restores its shell integration`)

#### Scenario: A live session
- **WHEN** a snapshot arrives into a live session
- **THEN** a finished command ends with the last exit code, and the block of a command that still runs stays
- **AND** a later shell integration command reaches the controller
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a snapshot ends the running command of a live session with the last exit code, and starts the current block`, `a snapshot keeps the block of a command that still runs`, `a shell integration command after the swap reaches the controller`)

### Requirement: The queries: Only the emulator of the client answers a query of the program

The mirror MUST NOT reply to a query of the program. Only the emulator of the client SHALL answer it.

#### Scenario: A query of the process
- **WHEN** the process sends a query
- **THEN** the mirror sends no reply
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`the mirror sends no reply to a query of the process`)

### Requirement: The input: The input, the resizes and the clears reach the backend in their order

The client MUST send `Write`, `Resize` and `ClearBuffer` through one input channel, in their order. A clear of the
buffer SHALL reach the mirror before the Ctrl+L byte.

#### Scenario: Input and a resize
- **WHEN** the client writes and resizes
- **THEN** the input reaches the process, and the next snapshot has the new size
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a Write reaches the process`, `a Resize sets the size of the next snapshot`)

#### Scenario: A clear of the buffer
- **WHEN** the user clears the buffer
- **THEN** the mirror clears the history on the primary screen, and keeps the alternate screen and its history
- **AND** the next attach gets no cleared history
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`ClearBuffer clears the history on the primary screen`, `ClearBuffer keeps the history and the screen on the alternate screen`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`a clear of the buffer clears the history of the next attach`)

#### Scenario: A clear after a swap
- **WHEN** the user runs Terminal ClearBuffer after a swap
- **THEN** the connector gets `ClearBuffer` before Ctrl+L
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`Terminal ClearBuffer after the swap clears the buffer of the connector before it sends Ctrl+L`)

### Requirement: The input: A full input buffer drops its oldest item

When the input buffer of the client is full, the client MUST drop its oldest item. It SHALL log one warning until
the buffer empties.

#### Scenario: A full buffer
- **WHEN** the backend takes no input, and the client buffer fills
- **THEN** the oldest input is dropped, and one warning is logged
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the connector drops the oldest input that the backend does not take, and logs one warning`)

### Requirement: The end: A tab close ends the persistent session and its process

A close of a tab MUST end its persistent session and its process. This SHALL hold also during the start of the
session.

#### Scenario: A tab close
- **WHEN** the user closes a tab, also while its session starts
- **THEN** the persistent session and its process end
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the close of a tab through the manager ends the persistent session and its process`, `a tab close during startSession ends the new persistent session and its process`)

### Requirement: The end: The exit of the process ends the session

At the exit of the process, the flow MUST end with `Exited` and the exit code. The session SHALL go away, and the tab
session ends.

#### Scenario: An exit during an attach
- **WHEN** the process exits during an attach
- **THEN** `Exited` with the exit code is the last item, and the session goes away
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`at the exit of the process, Exited with the exit code is the last item, and the session goes away`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the exit of the process ends the session`)

#### Scenario: An exit before the attach
- **WHEN** the start finds the running session, and its process exits before the connector attaches
- **THEN** the output of the connector ends with no items
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the connector of a session that exited before the attach ends its output with no items`)

### Requirement: The end: A session with no attach ends once on request

A request to end a session MUST end it also when no client is attached. A second request SHALL do nothing.

#### Scenario: Two requests
- **WHEN** a session with no attach gets two requests to end
- **THEN** the first ends the session, and the second does nothing
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`terminateSession ends a session with no attach, and a second call does nothing`)

### Requirement: The end: The close of the backend project ends all sessions

The close of the backend project MUST end all persistent sessions of the project. A close of a client project MUST
NOT end a persistent session.

#### Scenario: A backend project close
- **WHEN** the backend project closes
- **THEN** all its persistent sessions end
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`a project close ends all sessions`)

#### Scenario: A hard reconnect
- **WHEN** the client closes its project and opens it again
- **THEN** each tab attaches to its running session by its stored id

### Requirement: The close questions: The backend tells whether a session runs a command

The backend MUST tell whether a persistent session runs a command. It SHALL answer false for an unknown id.

#### Scenario: A running command
- **WHEN** the shell runs a command, and later the command ends
- **THEN** the answer is true, and then false
- **AND** the answer for an unknown id is false
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/backend/persistentSessions/TerminalPersistentSessionsManagerTest.kt (`hasRunningCommands is true while the shell runs a command, and false for an unknown id`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`hasRunningCommands is true while the process runs a command, and false after it`)

### Requirement: The close questions: The close of a pending tab asks about its process and ends its session

The close of a pending tab MUST ask about its running process. A confirmed close SHALL end its session by the stored
id, and a declined close keeps the tab.

#### Scenario: A pending tab of the tool window
- **WHEN** the user closes a pending tab with a running process
- **THEN** the IDE asks, a confirmed close ends the session, and a declined close keeps the tab and the process
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the close of a pending tab asks about its running process, and the confirmed close ends its persistent session`, `a pending tab whose close the user declines stays, and its process continues to run`)

#### Scenario: A restored editor tab before its first show
- **WHEN** the user closes a restored editor tab before its first show
- **THEN** the IDE asks about its running process, and the close ends its session and its process
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the close of a restored editor tab before its first show asks about its running process`, `the close of a restored editor tab before its first show ends its persistent session and its process`)

#### Scenario: The policy does not allow persistent sessions now
- **WHEN** the user closes a pending tab, and the policy does not allow persistent sessions now
- **THEN** the close ends the session of the stored id
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/persistentSessions/TerminalPersistentSessionStartTest.kt (`the close of a pending tab ends its session also when the policy does not allow persistent sessions now`)

### Requirement: The close questions: A client project close asks only when the backend project closes too

At a client project close, the IDE SHALL ask about a persistent tab only when the backend project closes. The client
takes a close of one project of several, outside an exit, as that case.

#### Scenario: An exit of the client
- **WHEN** the client exits, or it closes its last project
- **THEN** the IDE does not ask about the processes of the persistent tabs

#### Scenario: A close of one project of several
- **WHEN** the client closes one of its open projects, outside an exit
- **THEN** the IDE asks about the running processes of the persistent tabs of that project

### Requirement: The failures: A failure of a snapshot keeps the session, and a failure of the output ends it

A snapshot that fails to encode or decode MUST keep the previous emulator and log an error. A failure of the output
of the connector SHALL end the session.

#### Scenario: An encode failure
- **WHEN** the mirror fails to encode a snapshot
- **THEN** the backend logs an error and sends `SnapshotFailed`, and the client keeps its emulator and gets the output

#### Scenario: A decode failure
- **WHEN** a snapshot fails to decode
- **THEN** an error is logged, and the previous emulator stays
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a snapshot that fails to decode logs an error and keeps the previous emulator`)

#### Scenario: An output failure
- **WHEN** the output of the connector fails
- **THEN** the session ends
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a failure of the output of the connector ends the session`)

## Open Questions / Risks

- A restore loses the blocks before the current one. The current block starts at the cursor, not at the prompt.
- The restore of the shell integration has gaps:
  - A live restore at an idle prompt does not apply the last `command_finished`. A command that ran during a disconnect
    gets no block.
  - The mirror keeps an old `command_finished` after a new `initialized`.
  - `SnapshotFailed` carries no state.
- Not checked: a swap with more than 1000 history rows, or into a model that trimmed lines, can collapse all blocks
  into one.
- Not measured: the snapshot size. A slow link with a long history and continuous output can loop on full snapshots.
- A hard reconnect loses the buffered input, because the project close disposes the connector. A reattach can repeat
  or lose one item.
- The sessions that no tab claims have no list, no limit and no UI.
- A close that stops after `projectClosingBeforeSave` leaves the frontend mark. Then no tab close in that project ends
  its backend process.
- A built tab with a stored id that closes before the start of its session ends no session. This happens while the
  view waits for its show or its layout, and after a failed session creation in the attach branch.
- A tab that never starts and stays open keeps a session that the policy no longer allows, until the backend project
  closes.
- A session with no attach does not see the exit of its process. It stays until an attach, an end request or the
  project close.
- The backend checks `maxScrollbackBytes` only for `>= 0`.
- libghostty maps each unlisted encode error to `INVALID_VALUE`, and `GhosttySnapshot.encode` reads it as an unfinished
  sequence. Then each chunk runs a full encode, and the attach gets no snapshot and only an info log line.
- The persistent connector completes `close()` when the backend returns from the end request. The backend does not
  wait for the exit.
- The unit tests run in monolith with a replaced policy. They cannot see the RPC serialization, `durable` or a hard
  reconnect. A Split Mode test of the Ultimate repository covers the hard reconnect.

## References

- [The backend keeps the process and a mirror](../../changes/archive/2026-11-19-ijpl-247248-the-backend-keeps-the-process-and-a-mirror/design.md),
  why the session is split this way, and the rejected alternatives.
- https://youtrack.jetbrains.com/issue/IJPL-247248

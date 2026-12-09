# Persistent terminal sessions

In Remote Development, the IDE backend owns the shell process of a Reworked terminal tab. So the process survives a reconnect and a
restart of the JetBrains Client. The backend also parses all output of the process into its own emulator, the mirror. When a client
attaches, it gets a snapshot of the mirror and then the live output. The feature is on for a Ghostty tab of the tool window, in
Remote Development with a backend, while the registry key `terminal.persistent.sessions.on.backend` is on. The key is on by default.
Otherwise the frontend starts the process through Eel, as before. The issue is https://youtrack.jetbrains.com/issue/IJPL-247248.

Covers: `backend/**/persistentSessions/**`, `frontend/**/persistentSessions/**`, `src/**/persistentSessions/**`,
`frontend/**/session/ghostty/GhosttyTerminal{Session,EmulatorHolder}.kt`, `frontend/**/session/TerminalSessionsManager.kt`,
`frontend/**/session/TerminalShellIntegrationController.kt`, `src/**/Terminal{Process,EelProcess}Connector.kt`,
`src/**/TerminalProcessTerminator.kt`, `emulator/**/ghostty/GhosttySnapshot.kt`, `frontend/**/toolwindow/impl/TerminalTabCloseListenerImpl.kt`,
`frontend/**/toolwindow/impl/TerminalProcessesClosingNotifier.kt`, `frontend/**/TerminalToolWindowEditorTabPersistenceProvider.kt`

## How it works

Terms:

- **The persistent session** is `TerminalPersistentSession` on the backend.
- **The mirror** is `TerminalMirrorEmulatorHolder`.
- **The persistent connector** is `TerminalPersistentProcessConnector`. **The Eel connector** is `TerminalEelProcessConnector`.
- **The holder** is `GhosttyTerminalEmulatorHolder`. **A swap** replaces the holder with a holder over an emulator that a snapshot restores.
- **An attach** is one collection of `TerminalPersistentSessionApi.getOutputFlow`. **The cut** is the point in the output where the
  attach takes its snapshot.
- **A pending tab** is a restored tab with no view yet: a tool window tab that is not selected, or an editor tab that is not shown yet.

The parts:

- **The id.** The tab builder in `TerminalToolWindowTabsManagerImpl` gives a new tab a random id when `TerminalPersistentSessionsPolicy`
  allows it. `TerminalTabsPersistence` and the editor tab persistence store the id. The restore passes the stored id back.
  `ShellStartupOptions.persistentSessionId` carries the id to `TerminalSessionsManager.startSession`.
- **The start.** `startPersistentTerminalSession` calls `getSession`. For a running session, it attaches and skips the configure. Otherwise
  it configures the options on the frontend and calls `startSession`. Both calls run in `durable`.
- **The backend.** `TerminalPersistentSessionsManager` is a project service with one `Deferred` start for each id. The start runs in the
  scope of the manager. `TerminalPersistentSession.start` starts the process with `startProcess` and the local Eel, and wraps it in the Eel
  connector.
- **The attach.** Under the session `mutex`, the attach ends the previous attach, resizes the mirror and tries the cut. The flow sends
  `Snapshot` or `SnapshotFailed`, then `Output` items. It ends with `Exited`, or with no item after a lag detach.
- **The read loop** of the backend starts at the first attach or at `terminate`. Under the `mutex`, it writes each chunk into the mirror and
  picks the target attach. It sends to that attach outside the `mutex`, through a channel of 16 items.
- **The input.** The persistent connector buffers the input in one channel of 1000 items. Each attach gets a new remote input channel
  with its own forwarder. `Write`, `Resize` and `ClearBuffer` keep their order in it.
- **The frontend session.** `GhosttyTerminalSession` reads and writes the process only through `TerminalProcessConnector`. A
  `TerminalProcessOutput.Snapshot` triggers a swap in `onSnapshot`. Then `TerminalShellIntegrationController.restore` applies the shell
  integration state of the snapshot. A clipboard write of the program goes to the clipboard writer during the write of text to the
  emulator (see clipboard.md). So a holder has no clipboard write at a swap.
- **The reattach.** The persistent connector attaches again in `durable` after a lost connection, and in its own loop after a lag detach.
- **The end.** `TerminalSessionsManager` owns the connector. At the cancellation of the session scope, it calls `close()`, except for a
  persistent connector at a project close. `close()` calls `terminateSession` once, through `TerminalProcessTerminator`. A pending tab has
  no connector, so its close calls `terminatePersistentSessionOfClosedTab` with the stored id. At the close of the backend project,
  `TerminalPersistentSessionsCloseListener` ends all sessions.
- **The questions.** A close of a built tab asks about its running commands through the view. A close of a pending tab asks the backend
  through `shouldConfirmClosingOfStoredTab`. `TerminalProcessesClosingNotifier` asks at the close of a project.

## Invariants

- In `GhosttyTerminalSession`, every emitter takes `emitLock` before `emulatorLock`, and nothing emits under `emulatorLock`. Only code under
  `emulatorLock` touches `holder`.
- A terminal session never ends its process. Only the owner of the connector does. `TerminalPersistentSessionStartTest` cancels a session
  scope and attaches again to the same process.
- At a project close, `TerminalSessionsManager` closes no persistent connector, and `terminatePersistentSessionOfClosedTab` ends nothing.
  Both read the mark that `TerminalProjectClosingListener` sets at `projectClosingBeforeSave`.
- After `Exited` or a null flow or channel, the persistent connector does not attach again, and `close()` ends nothing. Otherwise a tab that
  lost its session ends the process of the new owner.
- One `mutex` hold covers the mirror write and the choice of the target. So each chunk is in the snapshot or in the `Output` items of the
  attach, exactly once.
- The read loop of the backend always ends with `terminate`. Without the read loop, nothing reads the output.
- After the backend mark of a project close, no start begins. `launchStart` checks the mark under the mutex that `terminateAllSessions` takes.
- A tab calls `getRequestedProcessOptions` once. Each call makes a new id for a tab without a stored id, and two ids lose the session.
- The mirror has no `TerminalEmulator.listener`. So only the emulator of the client answers the queries of the program, and only the
  client writes a clipboard for the program.
- The snapshot envelope carries progress because the binary snapshot omits it. The cut captures both under the session mutex.
  The frontend restores progress before the first projection. A missing report clears progress; a failed restore keeps the previous state.
- The mirror and the holder resize the emulator only to another grid. A resize to the same grid ends a synchronized-output block.
- `ClearBuffer` goes into the input channel before the Ctrl+L byte, so the mirror clears before the shell redraws.
- The input forwarder of the persistent connector runs on `Dispatchers.Default`, not on the read dispatcher. A blocked emission must not
  hold back Ctrl+C.
- In monolith, no tab gets an id, so the local path stays on Eel. `TerminalToolWindowTabsPersistenceTest` checks it.
- `TerminalPersistentSessionsManagerTest` checks these rules:
  - A new attach ends the previous one with `Exited(null)`, and it never waits for a slow client.
  - The PTY holds the output until the first attach.
  - `startSession` is idempotent, and a cancelled call does not stop the start.
  - The cut never happens inside an OSC 1341 command.
  - The session keeps no reference to a snapshot after the flow emits it.
- `GhosttyTerminalSessionSnapshotTest` checks that the swap sends no mode 2031 report.

## Decisions

### PS-D1. The backend owns the process and the mirror, and the frontend keeps its own emulator and session.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the frontend emulator stays live, so the key encoding and the emulator features need no DTOs. The wire carries the bytes of the
program.
Rejected: a session-level split with `TerminalOutputEvent` DTOs over RPC. It rebuilds on the backend what the frontend has, and its wire
cost grows with the screen.
Rejected: a native host daemon. Its libghostty build can differ from the IDE, so it needs the VT formatter too.

### PS-D2. Every attach starts with a binary libghostty snapshot, also the first one.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the snapshot keeps the full emulator state. The restore path runs at each tab open, so its defects show early.
Rejected: a VT formatter replay. It formats only the active screen and loses the saved cursor, the Kitty stack and the dynamic colors.
Rejected: a ring buffer with a resume by sequence number. A snapshot covers every gap with less state.
Revisit when: hard reconnects with a long history are frequent. A resume keeps the blocks, the selection and the scroll position.

### PS-D3. The snapshot is one RPC item with no chunks.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the IntelliJ part of the transport has no size limit. Both sides have one build, so a later change is cheap.
Rejected: chunks. A stream sends about 100 items before it waits for credit, so chunks do not remove the wait at the head of the line.
Revisit when: a measurement of the snapshot size or of the attach time asks for chunks.

### PS-D4. Only the client emulator answers the queries of the program.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: no output is replayed, so no query gets two answers. While no client is attached, the program waits for its own timeout.
Rejected: the mirror answers, and the client is muted. Then the color scheme must reach the backend, and the session needs a remote
branch.
Revisit when: programs that send a query with no client attached fail. Then the mirror can reply behind one flag.

### PS-D5. The client resizes and clears at once and tells the mirror through the input channel, with no divergence check.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: each attach replaces the client state with the mirror state, so a drift lives only until the next attach. An ordinary RPC call races
the items of a stream, so `Resize` and `ClearBuffer` go through the input channel.
Rejected: a local clear only. The next restore shows the cleared history again, and it can hold a secret.
Rejected: the backend clears and echoes the clear into the stream. Then the client must not clear locally.
Rejected: digest items with a resync. They report the known small drifts of a resize and a clear as false alarms.

### PS-D6. `GhosttyTerminalSession` uses one process connector with a cold output flow on both paths.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the session has no remote check, and a test fake is one `flowOf`. A cold flow gives each read to the collector with no channel.

### PS-D7. A snapshot swaps the holder, and the new holder takes the configuration of the previous one.

2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: a new emulator and a decoded one take the same path. The session keeps only the state that outlives an emulator.
Rejected: a flag on the projector for a decoded emulator. Its first update of the primary screen reads the history from row 0 anyway.
Rejected: a shell-integration sink in the holder. The controller cannot remove a sink, so the sink of a closed holder stays.

### PS-D8. The snapshot carries the shell integration state as a structured value, and the controller merges it.

2026-11-26, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the snapshot does not keep the OSC 1341 history. The controller compares the state with its own, so a running command keeps its block.
Rejected: synthetic OSC 1341 text after the snapshot. The snapshot can end inside an escape sequence, and the text goes into it.
Rejected: a blind replay of the state. It ends a command that still runs.

### PS-D9. Only a restorable Ghostty tab of the tool window, in Remote Development with a backend, gets a persistent session.

2026-11-25, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the snapshot decodes into a Ghostty emulator, and IJ Light mode has no backend. A tab that opts out of the restore stores no id, so
its process would have no tab. A tab that moves to the editor keeps its id. A split gets a new id, because two tabs with one id take the
session from each other.
Rejected: a separate flag next to the id. One nullable `persistentSessionId` carries both facts, so they cannot contradict.
Rejected: an id for each tab, and a drop of the id at the start outside Remote Development. Then the storage keeps ids in monolith.

### PS-D10. The frontend makes the id, the tab storage keeps it, and the start attaches or starts.

2026-11-24, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: with an id from the client, `startSession` is idempotent. `durable` gives no at-most-once guarantee.
Rejected: an id from the backend. A `durable` retry after a lost answer starts a second process.

### PS-D11. A persistent session lives as long as its backend project, and a session without a client has no time limit.

2026-11-24, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the platform decides when the backend project closes. A stop of the backend runs no frontend code. The client close dialog says that
a stop of the backend ends the Terminal processes.
Rejected: the frontend decides the end. Only `remote-dev/cwm-guest` tells the close cases apart, and the client cannot see a stop of the
backend.
Rejected: keep an exited session with its last screen for some minutes. The tool window closes the tab when its session ends.
Rejected: a question about the running commands before "Close and Stop". It also comes before "Close and Keep Running", at each exit.
Revisit when: the exit dialog of the host can name the running terminal processes.

### PS-D12. A slow client stops the read loop for up to 10 s, and then the backend detaches it.

2026-11-26, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the PTY gets the backpressure of a slow client, as on the local path. The host keeps the RPC call of a closed client alive. Without
the limit, a closed client stops a process that prints. The end of the output flow is the detach.
Rejected: a detach call. A crash or a network loss sends no call.
Rejected: 3 s, as in `StateAwareTerminalSession`. The output waits until the snapshot crosses the link, so a big snapshot causes a loop of
reattaches.
Revisit when: the client confirms the snapshot. Then the limit can start after the transfer and be short.

### PS-D13. The frontend computes the start options, and the backend only starts the process through the local Eel.

2026-11-24, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the settings and the shell integration files of the client apply as before. The Eel of the frontend project addresses the backend
machine, so the native paths are valid there. An attach skips the configure, so it transfers no files.
Rejected: the backend computes the options. It has stale settings of the client.

### PS-D14. A failure of an emulator, of the mirror or of a snapshot keeps the session, and a failure of the connector output ends it.

2026-12-01, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: a session that ends closes its tab, and the close ends the process. A mirror that missed output is wrong only until the program draws
again. A failed encode sends `SnapshotFailed`, and a failed decode keeps the previous holder. Both log an error, because only a library
fault or a build mismatch causes them.
Rejected: collect the output again after any failure. `durable` already retries a lost connection. The other RPC failures come from the
RPC layer, and a new attach cannot fix them.
Rejected: end the attach after a failed encode. A second cut fails in the same way.

### PS-D15. The owner of the connector ends the process, once, in the terminal application scope.

2026-11-30, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the end of a process does not depend on the connector type. `TerminalProcessTerminator` logs the end for both connectors. A tab close
does not wait. Only the project close waits, at most 3 s for all processes.
Rejected: the teardown of the session ends the process. Then a persistent session needs a branch in the session.
Rejected: `TerminalCloseEvent`. Only tests sent it, so it was a second way to end a process.
Rejected: one `closeAndWait` call. A caller that must not wait calls only `close`.
Rejected: an abstract base class for the connectors. A test connector stays a plain implementation of the interface.

### PS-D16. The backend reads the PTY from the first attach, and the cut happens between two chunks.

2026-11-24, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the PTY keeps the early output, so the first attach gets all of it, also the first OSC 1341 sequence. The mirror keeps an unfinished
sequence of up to 1 MiB in the snapshot, so the cut needs no wait. A Kitty graphics chunk is about 4 KiB.
Rejected: a wait for the ground state of the parser. The continuation covers it.
Exception: the OSC 1341 parser of the emulator keeps its state outside libghostty. So `encodeSnapshot` returns null inside a command, and
the cut waits for the next chunk.

### PS-D17. Only `TerminalSessionsManager` decides about a cancelled start, and the backend start does not depend on the call.

2026-11-27, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: only the manager knows whether the project closes. A tab close during the start ends the session. A project close keeps it, so a hard
reconnect attaches to it. The backend start runs in the manager scope, so a cancelled call leaks no shell, and a retry waits for the same
start.
Rejected: the branch of the start decides. Then a hard reconnect ends a new session, and a tab close during an attach leaves the process.
Rejected: the end of the session inside the cancelled start. Its `durable` call holds the cancellation of the tab during a lost connection.

### PS-D18. The project close mark is user data of the project, set by declared listeners.

2026-11-27, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the close can create a manager after the close event, and that manager misses the event. The frontend sets the mark at
`projectClosingBeforeSave`, because `FileEditorManagerImpl` closes the editors at the first `projectClosing` event. The backend sets
it at `projectClosing`, which comes only after the vetoes.
Rejected: a field of the manager that subscribes in its constructor. A manager that the close creates misses the event.
Rejected: a manager at each project close. It also shows the modal progress of its close.

### PS-D19. A pending tab is not built for its close. Its close asks the backend and ends the session by the stored id.

2026-12-01, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: after a reconnect, only the selected tab gets a view, but every shell runs. The platform hooks
`ToolWindowEditorTabPersistenceProvider.releasePendingState` and `filterPendingStatesToClose` give the stored state of an editor tab.
Rejected: build the tab before the close. The build attaches and takes the session over only to ask a question.

### PS-D20. At the close of a client project, the terminal asks about a persistent tab only when the backend project closes too.

2026-11-24, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: an exit of the client and the close of its last project keep the backend project, and the process runs on. The rule copies
`UnattendedHostClientApplicationListener.canClose` (https://youtrack.jetbrains.com/issue/GTW-6701): outside an exit, more than one open project.
Rejected: a call to the remote-dev code. The terminal is in community.
Revisit when: the platform tells a module whether the close ends the backend project. If the two rules differ, the user gets a wrong question.

### PS-D21. When the policy no longer allows a stored id, the frontend ends its session and starts the tab through Eel.

2026-12-01, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: the registry key is the kill switch. Without the end, each old shell runs with its ports until the backend project closes.
`canReachPersistentSessions` keeps the stored id, the end and the question before it in Remote Development.
Rejected: the tab builder ends the session when it reads the id. The read of an option must have no side effect.
Rejected: attach to the old session. A client without Ghostty cannot restore a snapshot, and the key means that the user does not want it.

### PS-D22. The input buffer of the client drops its oldest item when it is full.

2026-11-27, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: during a disconnect, the mouse motion of a TUI fills the buffer, and the last keys of the user must stay. After a dropped `Resize`,
the forwarder sends the current size. A dropped `ClearBuffer` is not sent again, because a later clear removes newer output.
Rejected: drop the newest item. Then each key of the user is lost after the buffer fills.

## Known limitations

- A restore loses the blocks before the current one. The current block starts at the cursor, not at the prompt.
- The restore of the shell integration has gaps:
  - A live restore at an idle prompt does not apply the last `command_finished`. A command that ran during a disconnect gets no block.
  - The mirror keeps an old `command_finished` after a new `initialized`.
  - `SnapshotFailed` carries no state.
- Not checked: a swap with more than 1000 history rows, or into a model that trimmed lines, can collapse all blocks into one.
- Not measured: the snapshot size. A slow link with a long history and continuous output can loop on full snapshots.
- A hard reconnect loses the buffered input, because the project close disposes the connector. A reattach can repeat or lose one item.
- The sessions that no tab claims have no list, no limit and no UI.
- A clipboard write that the program sends while no client is attached is lost. The output then goes only into the mirror, and a
  snapshot carries no clipboard write.
- A close that stops after `projectClosingBeforeSave` leaves the frontend mark. Then no tab close in that project ends its backend process.
- A built tab with a stored id that closes before `TerminalSessionsManager.startSession` ends no session. This happens while the view waits
  for its show or its layout, and after a failed `createTerminalSession` in the attach branch.
- A tab that never starts and stays open keeps a session that the policy no longer allows, until the backend project closes.
- A session with no attach does not see the exit of its process. It stays until an attach, `terminateSession` or the project close.
- The RPC API has no access control, and the backend checks `maxScrollbackBytes` only for `>= 0`.
- libghostty maps each unlisted encode error to `INVALID_VALUE`, and `GhosttySnapshot.encode` reads it as an unfinished sequence. Then each
  chunk runs a full encode, and the attach gets no snapshot and only an info log line.
- The persistent connector completes `close()` when the backend returns from `terminateSession`. The backend does not wait for the exit.

## Traps

- `durable` retries only an `RpcClientException`, and it spins on `UnresolvedServiceException`. Its calls must be idempotent. Collect a flow
  inside its body.
- The host keeps the wire and the RPC call of a closed client for a seamless reconnect. So the backend flow does not end when the client
  goes away.
- The RPC closes a returned channel when the client disconnects. So each `getInputChannel` call returns a new channel.
- A hard reconnect closes the client project and opens it again. The tab then attaches by its stored id. A seamless reconnect keeps the RPC
  flows.
- `ProjectCloseListener.projectClosing` comes before `ProjectManagerListener.projectClosing`, and `FileEditorManagerImpl` closes all editors
  at the first one. The platform closes the editors of a closing project with no pre-close check.
- A blocked PTY read keeps a permit of the shared `Dispatchers.IO` limit of 64. A `limitedParallelism(1)` view takes its permit outside that
  limit.
- On macOS, a process cannot exit while its PTY keeps unread output, also after SIGKILL
  (https://youtrack.jetbrains.com/issue/IJPL-259859). A session with no attach has an unread PTY. So `terminate` starts the read loop, and
  the end of a local Unix process closes the PTY.
- The first call of `terminalApplicationScope()` creates its service, and that fails in a cancelled context. `TerminalProcessTerminator`
  gets the scope in a non-cancellable section.
- The snapshot format belongs to the libghostty build and has no build id. Only the same build on both sides protects the decode.
- The KDoc of `TerminalEmulator.encodeSnapshot` lists the state that a snapshot does not keep. The holder applies that state again.
- `IdeProductMode.isFrontend` is true for a Code With Me guest too. `shouldUseReworkedTerminal` excludes the guest.
- In pure IJ Light mode, `LiteRemoteApiProviderService.awaitConnectionAndResolve` waits with no end
  (https://youtrack.jetbrains.com/issue/IJPL-252054). So the `getInstance` functions of the API throw there.
- In monolith, the RPC calls the backend in the same process, and the policy gives no id. So the unit tests replace the policy, and they
  cannot see the RPC serialization, `durable` or a hard reconnect. `RemoteDevTerminalTest` covers the hard reconnect in Split Mode.

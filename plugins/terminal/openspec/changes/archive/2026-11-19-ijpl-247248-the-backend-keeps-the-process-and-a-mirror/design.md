# The backend keeps the process and a mirror of a terminal tab, and each attach starts with a snapshot

## Context

In Remote Development, the frontend started the shell process of a Reworked terminal tab through Eel. A reconnect or a
restart of the JetBrains Client lost the process. The issue is https://youtrack.jetbrains.com/issue/IJPL-247248.
The [persistent-sessions spec](../../../specs/persistent-sessions/spec.md) states the behavior. Its Concepts section
defines the terms.

## Decisions

### D1. The backend owns the process and the mirror, and the frontend keeps its own emulator and session.

The frontend emulator stays live, so the key encoding and the emulator features need no DTOs. The wire carries the
bytes of the program.

### D2. Every attach starts with a binary libghostty snapshot, also the first one.

The snapshot keeps the full emulator state. The restore path runs at each tab open, so its defects show early. See
[the attach](../../../specs/persistent-sessions/spec.md#requirement-the-attach-each-attach-starts-with-a-snapshot-and-then-gets-each-later-chunk-once).
Revisit it when hard reconnects with a long history are frequent. A resume keeps the blocks, the selection and the
scroll position.

### D3. The snapshot is one RPC item with no chunks.

The IntelliJ part of the transport has no size limit. Both sides have one build, so a later change is cheap. Revisit
it when a measurement of the snapshot size or of the attach time asks for chunks.

### D4. Only the client emulator answers the queries of the program.

No output is replayed, so no query gets two answers. While no client is attached, the program waits for its own
timeout. See
[the queries](../../../specs/persistent-sessions/spec.md#requirement-the-queries-only-the-emulator-of-the-client-answers-a-query-of-the-program).
Revisit it when programs that send a query with no client attached fail. Then the mirror can reply behind one flag.

### D5. The client resizes and clears at once and tells the mirror through the input channel, with no divergence check.

Each attach replaces the client state with the mirror state, so a drift lives only until the next attach. An ordinary
RPC call races the items of a stream, so `Resize` and `ClearBuffer` go through the input channel. See
[the input](../../../specs/persistent-sessions/spec.md#requirement-the-input-the-input-the-resizes-and-the-clears-reach-the-backend-in-their-order).

### D6. `GhosttyTerminalSession` uses one process connector with a cold output flow on both paths.

The session has no remote check, and a test fake is one `flowOf`. A cold flow gives each read to the collector with no
channel.

### D7. A snapshot swaps the holder, and the new holder takes the configuration of the previous one.

A new emulator and a decoded one take the same path. The session keeps only the state that outlives an emulator.

### D8. The snapshot carries the shell integration state as a structured value, and the controller merges it.

The snapshot does not keep the OSC 1341 history. The controller compares the state with its own, so a running command
keeps its block. See
[the restore](../../../specs/persistent-sessions/spec.md#requirement-the-restore-a-snapshot-restores-the-shell-integration-and-keeps-a-running-command).

### D9. Only a restorable Ghostty tab of the tool window, in Remote Development with a backend, gets a persistent session.

The snapshot decodes into a Ghostty emulator, and IJ Light mode has no backend. A tab that opts out of the restore
stores no id, so its process would have no tab. A split gets a new id, because two tabs with one id take the session
from each other. See
[the eligible tabs](../../../specs/persistent-sessions/spec.md#requirement-the-eligible-tabs-only-a-restorable-ghostty-tab-of-the-tool-window-gets-an-id-in-remote-development).

### D10. The frontend makes the id, the tab storage keeps it, and the start attaches or starts.

With an id from the client, the start is idempotent. `durable` gives no at-most-once guarantee.

### D11. A persistent session lives as long as its backend project, and a session without a client has no time limit.

The platform decides when the backend project closes. A stop of the backend runs no frontend code. The client close
dialog says that a stop of the backend ends the Terminal processes. Revisit it when the exit dialog of the host can
name the running terminal processes.

### D12. A slow client stops the read loop for up to 10 s, and then the backend detaches it.

The PTY gets the backpressure of a slow client, as on the local path. The host keeps the RPC call of a closed client
alive. Without the limit, a closed client stops a process that prints. The end of the output flow is the detach.
Revisit it when the client confirms the snapshot. Then the limit can start after the transfer and be short.

### D13. The frontend computes the start options, and the backend only starts the process through the local Eel.

The settings and the shell integration files of the client apply as before. The Eel of the frontend project addresses
the backend machine, so the native paths are valid there. An attach skips the configure, so it transfers no files.

### D14. A failure of an emulator, of the mirror or of a snapshot keeps the session, and a failure of the connector output ends it.

A session that ends closes its tab, and the close ends the process. A mirror that missed output is wrong only until
the program draws again. A failed encode sends `SnapshotFailed`, and a failed decode keeps the previous holder. Both
log an error, because only a library fault or a build mismatch causes them.

### D15. The owner of the connector ends the process, once, in the terminal application scope.

The end of a process does not depend on the connector type. `TerminalProcessTerminator` logs the end for both
connectors. A tab close does not wait. Only the project close waits, at most 3 s for all processes.

### D16. The backend reads the PTY from the first attach, and the cut happens between two chunks.

The PTY keeps the early output, so the first attach gets all of it, also the first OSC 1341 sequence. The mirror keeps
an unfinished sequence of up to 1 MiB in the snapshot, so the cut needs no wait. A Kitty graphics chunk is about
4 KiB. The exception is the OSC 1341 parser of the emulator, which keeps its state outside libghostty. So
`encodeSnapshot` returns null inside a command, and the cut waits for the next chunk.

### D17. Only `TerminalSessionsManager` decides about a cancelled start, and the backend start does not depend on the call.

Only the manager knows whether the project closes. A tab close during the start ends the session. A project close
keeps it, so a hard reconnect attaches to it. The backend start runs in the manager scope, so a cancelled call leaks
no shell, and a retry waits for the same start.

### D18. The project close mark is user data of the project, set by declared listeners.

The close can create a manager after the close event, and that manager misses the event. The frontend sets the mark
at `projectClosingBeforeSave`, because `FileEditorManagerImpl` closes the editors at the first `projectClosing` event.
The backend sets it at `projectClosing`, which comes only after the vetoes.

### D19. A pending tab is not built for its close. Its close asks the backend and ends the session by the stored id.

After a reconnect, only the selected tab gets a view, but every shell runs. The platform hooks
`ToolWindowEditorTabPersistenceProvider.releasePendingState` and `filterPendingStatesToClose` give the stored state of
an editor tab.

### D20. At the close of a client project, the terminal asks about a persistent tab only when the backend project closes too.

An exit of the client and the close of its last project keep the backend project, and the process runs on. The rule
copies `UnattendedHostClientApplicationListener.canClose` (https://youtrack.jetbrains.com/issue/GTW-6701): outside an
exit, more than one open project. Revisit it when the platform tells a module whether the close ends the backend
project. If the two rules differ, the user gets a wrong question.

### D21. When the policy no longer allows a stored id, the frontend ends its session and starts the tab through Eel.

The registry key is the kill switch. Without the end, each old shell runs with its ports until the backend project
closes. `canReachPersistentSessions` keeps the stored id, the end and the question before it in Remote Development.

### D22. The input buffer of the client drops its oldest item when it is full.

During a disconnect, the mouse motion of a TUI fills the buffer, and the last keys of the user must stay. After a
dropped `Resize`, the forwarder sends the current size. A dropped `ClearBuffer` is not sent again, because a later
clear removes newer output.

## Alternatives rejected

- **D1:**
  - **A session-level split with `TerminalOutputEvent` DTOs over RPC.** It rebuilds on the backend what the frontend
    has, and its wire cost grows with the screen.
  - **A native host daemon that owns the process.** Its libghostty build can differ from the IDE, so it needs the VT
    formatter too.
- **D2:**
  - **A VT formatter replay instead of the snapshot.** It formats only the active screen and loses the saved cursor,
    the Kitty stack and the dynamic colors.
  - **An output ring buffer with a resume by sequence number.** A snapshot covers every gap with less state.
- **D3:**
  - **A snapshot in chunks.** A stream sends about 100 items before it waits for credit, so chunks do not remove the
    wait at the head of the line.
- **D4:**
  - **The mirror answers the queries, and the client is muted.** Then the color scheme must reach the backend, and the
    session needs a remote branch.
- **D5:**
  - **A clear of the buffer on the client only.** The next restore shows the cleared history again, and it can hold a
    secret.
  - **The backend clears the buffer and echoes the clear into the stream.** Then the client must not clear locally.
  - **Digest items with a resync of the client state.** They report the known small drifts of a resize and a clear
    as false alarms.
- **D7:**
  - **A flag on the projector for a decoded emulator.** Its first update of the primary screen reads the history from
    row 0 anyway.
  - **A shell-integration sink in the holder.** The controller cannot remove a sink, so the sink of a closed holder
    stays.
- **D8:**
  - **Synthetic OSC 1341 text after the snapshot.** The snapshot can end inside an escape sequence, and the text goes
    into it.
  - **A blind replay of the shell integration state.** It ends a command that still runs.
- **D9:**
  - **A separate flag for a persistent tab next to the id.** One nullable `persistentSessionId` carries both facts,
    so they cannot contradict.
  - **An id for each tab, and a drop of the id at the start outside Remote Development.** Then the storage keeps ids
    in monolith.
- **D10:**
  - **The backend makes the id.** A `durable` retry after a lost answer starts a second process.
- **D11:**
  - **The frontend decides the end of a persistent session.** Only `remote-dev/cwm-guest` tells the close cases
    apart, and the client cannot see a stop of the backend.
  - **Keep an exited session with its last screen for some minutes.** The tool window closes the tab when its
    session ends.
  - **A question about the running commands before "Close and Stop".** It also comes before "Close and Keep Running",
    at each exit.
- **D12:**
  - **A detach call of the client.** A crash or a network loss sends no call.
  - **A lag limit of 3 s, as in `StateAwareTerminalSession`.** The output waits until the snapshot crosses the link,
    so a big snapshot causes a loop of reattaches.
- **D13:**
  - **The backend computes the start options.** It has stale settings of the client.
- **D14:**
  - **Collect the output again after any failure.** `durable` already retries a lost connection. The other RPC
    failures come from the RPC layer, and a new attach cannot fix them.
  - **End the attach after a failed encode.** A second cut fails in the same way.
- **D15:**
  - **The teardown of the session ends the process.** Then a persistent session needs a branch in the session.
  - **`TerminalCloseEvent` as a way to end a process.** Only tests sent it, so it was a second way to end a process.
  - **One `closeAndWait` call.** A caller that must not wait calls only `close`.
  - **An abstract base class for the connectors.** A test connector stays a plain implementation of the interface.
- **D16:**
  - **A cut that waits for the ground state of the parser.** The continuation covers it.
- **D17:**
  - **The branch of the start decides about a cancelled start.** Then a hard reconnect ends a new session, and a tab
    close during an attach leaves the process.
  - **The end of the session inside the cancelled start.** Its `durable` call holds the cancellation of the tab
    during a lost connection.
- **D18:**
  - **A field of the manager for the project close mark, with a subscription in its constructor.** A manager that the
    close creates misses the event.
  - **A manager at each project close.** It also shows the modal progress of its close.
- **D19:**
  - **Build a pending tab before its close.** The build attaches and takes the session over only to ask a question.
- **D20:**
  - **Ask the remote-dev code whether the backend project closes.** The terminal is in community.
- **D21:**
  - **The tab builder ends the session when it reads the id.** The read of an option must have no side effect.
  - **Attach to the old session when the policy no longer allows it.** A client without Ghostty cannot restore a
    snapshot, and the key means that the user does not want it.
- **D22:**
  - **Drop the newest input item.** Then each key of the user is lost after the buffer fills.

## Consequences

- The section "Open Questions / Risks" of the spec lists the limits that follow, such as the lost blocks of a restore.
- The frontend and the backend must run one libghostty build, because the snapshot format has no build id.

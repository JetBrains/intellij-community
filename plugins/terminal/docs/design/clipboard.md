# Clipboard write

A program in the terminal can replace the content of the clipboard of the user. It sends the text in an escape sequence: OSC 52,
OSC 1337 `Copy`, or a write of the Kitty clipboard protocol (OSC 5522). A program uses this when it has no access to the clipboard, for
example over SSH or in a container. Only the Reworked terminal with the Ghostty emulator supports it. The advanced setting
`terminal.allow.program.clipboard.write` turns it off. The issue is https://youtrack.jetbrains.com/issue/IJPL-255616.

Covers: `emulator/**/TerminalClipboard.kt`, `emulator/**/ghostty/GhosttyClipboardWrite.kt`,
`frontend/**/session/TerminalClipboardWriter.kt`

## How it works

- **The emulator.** libghostty-vt decodes the three sequences and calls one callback. `GhosttyClipboardWrite` reads the request, calls
  `TerminalListener.onClipboardWrite`, and replies before the callback returns. The reply is the status of an OSC 5522 write. OSC 52
  and OSC 1337 have no status.
- **The answer.** The listener of `GhosttyTerminalEmulatorHolder` asks `TerminalClipboardWriter.check`. The setting off gives `DENIED`.
  A selection on an OS with no system selection gives `UNSUPPORTED`.
- **The handoff.** The same listener gives an accepted write to `TerminalClipboardWriter.write` at once. So the write leaves the
  session during `TerminalEmulator.write`, before the session emits the output events.
- **The writer.** `TerminalClipboardWriterImpl` is an application service of the frontend. It has a conflated channel for each
  clipboard of the OS, which holds the latest pending write. One coroutine for each channel writes through `CopyPasteManager` on
  the EDT, in any modality.
- **The location.** `c` and an empty location are the system clipboard. `p` and `s` are the system selection.
- **Remote Development.** All of this runs in the JetBrains Client. The setting is an advanced setting of the client.

## Invariants

- The reply to the program is the final answer of `check`: the setting and the support of the location. `write` does not read the
  setting again. `DONE` means that the terminal accepted the write, not that the clipboard has it. See Known limitations.
  `ClipboardWriteTest` checks the statuses `DONE`, `EPERM` and `ENOSYS`.
- An emulator with no listener denies each write. So the mirror of a persistent session writes no clipboard.
- The listener does no clipboard work. It runs inside `TerminalEmulator.write`, under the `emulatorLock` of the session. So
  `TerminalClipboardWriter.check` and `write` must return at once. `write` is one `trySend` on a conflated channel.
- A write reaches the writer before `emitBatches`, and a holder keeps no write. So an emission that waits for a collector, or a
  snapshot swap, cannot delay or drop a write. `GhosttyTerminalSessionClipboardTest` checks it with a shell integration command in
  the same chunk and no collector.
- The writer keeps at most one pending write for each clipboard of the OS. One more write can be on its way to the EDT.
  `TerminalClipboardWriterTest` checks it for the system clipboard.
- `SELECTION` and `PRIMARY` are one clipboard, the system selection, so their writes share one channel. Then an older write to one
  of them cannot replace a newer write to the other. No test checks this rule: a headless JVM has no system selection.
- The clipboard gets only the text that the program sent. Text that is not valid UTF-8 writes nothing, and an OSC 5522 write gets
  `EINVAL`. `ClipboardWriteTest` checks it.
- A failed write of the clipboard does not end the writer. `TerminalClipboardWriterImpl.apply` rethrows nothing, also not a
  cancellation from the platform code. Only the cancellation of the service ends the coroutine.
- No log line of the clipboard write code holds clipboard text. `TerminalClipboardWrite.toString` omits the text. The trace log of
  the raw output is the exception, see Traps.

## Decisions

### CW-D1. A clipboard write does not go through the output event flow.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: a one-shot output event can be late or lost. It waits for a projection, and a synchronized-output block (DEC 2026) holds the
projection back for up to 1 s. A snapshot swap drops the events that no projection took. `StateAwareTerminalSession` drops the events
while the UI does not collect, for example after a freeze of the EDT above 3 s. The emulator replies use the same direct path.
Rejected: a `TerminalOutputEvent`, as the bell. The bell has the three losses.
Rejected: the scope of the session for the write. A shell that copies and exits ends the session before the EDT runs the write.

### CW-D2. The terminal does not ask the user about a write.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: a write leaks no data. A question on each copy makes the feature useless for a program that copies often, such as Neovim or tmux.
Rejected: a third value "ask" of the setting, with a notification. The reply to an OSC 5522 write must go out before the user answers.
Revisit when: the clipboard read (https://youtrack.jetbrains.com/issue/IJPL-260090) has "ask", and the users want it for a write too.

### CW-D3. The setting is an advanced setting of the frontend module.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: few users change it. An advanced setting does not sync in Remote Development, and the client writes the clipboard. The frontend
module registers it, so the settings of the host do not show a checkbox with no effect.
Rejected: an option of `TerminalOptionsProvider` on the Terminal page.

### CW-D4. The emulator accepts plain text only, and refuses any other request as a whole.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: the library sends an OSC 5522 write to the same callback, and the request has no protocol field. Its contract commits all entries
of a request together. A request is plain text when it has a `text/plain` entry, and each other entry has a name of plain text and
the same bytes. A Kitty alias, such as `UTF8_STRING`, is such an entry. The names are in `GhosttyClipboardWrite`.
Rejected: accept each entry that has the bytes of the `text/plain` entry, with no list of names. An HTML entry can hold the same bytes,
and then the program gets `DONE` for an HTML that is not in the clipboard.
Rejected: write the text of a request that also has HTML. It is a part of the full OSC 5522 support
(https://youtrack.jetbrains.com/issue/IJPL-260091), which needs the clipboard read too.

### CW-D5. The writer keeps the latest pending write of each clipboard of the OS, not a queue.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: the last write to a clipboard is the correct result. One write is at most 8 MiB of UTF-8 text, so the memory has a limit
also while the EDT is busy. A conflated channel for each clipboard gives this with no lock.
Rejected: one conflated channel for all writes. A write to the system selection then drops a pending write to the system clipboard.
Rejected: a `MutableSharedFlow`. It drops a write that comes before the collector starts.
Rejected: an unlimited queue. A busy EDT and a program that copies in a loop exhaust the heap.

### CW-D6. JediTerm gets no clipboard write.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: Ghostty is the main emulator and the default. JediTerm has no OSC 52 handler, and it needs a new JediTerm release.

### CW-D7. The size limits of the library stay, and no setting changes them.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: the parser of the library takes at most 8 MiB of base64 for one OSC 52, which is about 6 MiB of text. `GhosttyClipboardWrite`
sets a limit of 8 MiB of decoded data for one OSC 5522 write. The library default for OSC 5522 is 64 MiB.

### CW-D8. The mirror of a persistent session keeps the clipboard write callback.

2026-12-07, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: each emulator installs the callback, also one with no listener. The cost for the mirror is small. For an OSC 52, the library
decodes the base64 and the callback denies the write before it reads the content. For an OSC 5522 write, the library keeps at most
8 MiB until the write ends. The parser of the library keeps an unfinished OSC 52 of the same size with or without the callback, so
the memory limit of a mirror stays the same.
Rejected: leave the callback unset while the emulator has no listener. The library then skips the decode and refuses an OSC 5522
write at its start. It adds a second state of the emulator and a native call in the setter of the listener, for no visible gain.
Revisit when: a profile of the backend shows the decode of the clipboard writes, or the limit of one OSC 5522 write grows.

### CW-D9. A write to a selection does nothing on an OS with no system selection.

2026-12-08, https://youtrack.jetbrains.com/issue/IJPL-255616.
Why: macOS and Windows have no system selection. The primary selection holds the text that is selected now, and a program writes
it with no copy command. Vim with `clipboard=autoselect` writes it on each visual selection. The Ghostty application on macOS
also keeps `p` and `s` away from the system clipboard. An OSC 5522 write gets the true status `ENOSYS`.
Rejected: write the system clipboard for `p` and `s` on such an OS. A program that writes the selection on each select then
replaces the clipboard of the user, who did not ask for a copy.
Revisit when: the users report that a copy from a common program does not work on macOS or Windows.

## Known limitations

- An OSC 1337 `Copy` above 2048 bytes writes nothing. The parser of the library keeps `Copy=:` and the base64 in a buffer of that size,
  so the text limit is about 1.5 KiB. `ClipboardWriteTest` states the boundary. OSC 52 has no such limit.
- An OSC 52 with more than one location, such as `52;pc;`, writes nothing. xterm permits it. The parser of the library takes one
  location character only. `ClipboardWriteTest` states it.
- On macOS and Windows, an OSC 52 to `p` or `s` writes nothing, and the program gets no status. See CW-D9. It affects Neovim with
  the OSC 52 provider and the register `*`. The register `+` uses `c` and works.
- An OSC 52 to another xterm location writes the system clipboard. In xterm, `q` is the secondary selection and a digit is a cut
  buffer. The library has the standard clipboard for each location that is not `p` or `s`, and its callback does not pass the
  letter. A fix needs a change of the library. `ClipboardWriteTest` states it.
- An OSC 5522 write can get `DONE` and not reach the clipboard. The reply must go out inside the callback, before the EDT writes
  the clipboard. A newer write to the same clipboard replaces a pending write, and a failure of the OS is only logged.
- The reply to an OSC 5522 write can be late. `GhosttyTerminalSession` writes the replies of the emulator to the process after
  `emitBatches`, which waits while the output flow has no collector or a slow one. It needs a shell integration command in the
  same chunk. The writer has the text at once. Each reply of the emulator has this delay, not only the clipboard reply.
- An OSC 5522 write with a second representation, such as HTML, gets `ENOSYS`. See CW-D4.
- A snapshot between two packets of one OSC 5522 write loses the write. The snapshot of the library does not keep the packets that
  arrived. So the emulator of the client reports no write, and the program gets no reply. It needs a client that attaches in
  Remote Development inside the write. A fix needs a change of the library. An OSC 52 has no such loss, see Traps.
- The terminal does not answer a clipboard read: an OSC 52 `?` query gets no reply, and an OSC 5522 read gets `EPERM`
  (https://youtrack.jetbrains.com/issue/IJPL-260090).
- In Remote Development, a write that the program sends while no client is attached is lost. See the [persistent-sessions spec](../../openspec/specs/persistent-sessions/spec.md).

## Traps

- With trace logging on, `GhosttyTerminalSession.onText` logs the raw output of the process, also the base64 of an OSC 52.
- `CopyPasteManager.isSystemSelectionSupported` throws `HeadlessException` in a headless JVM. The writer answers `UNSUPPORTED` there.
- `CopyPasteManager` has no call that clears a clipboard. An OSC 52 with no payload sets an empty text.
- The callback fires only for a complete sequence. A snapshot that the mirror takes inside an OSC 52 keeps the unfinished sequence,
  and the emulator of the client reports the write after the rest arrives. `TerminalEmulatorSnapshotTest` checks it.

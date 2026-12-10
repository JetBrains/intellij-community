# The emulator answers a clipboard write of the program at once, and a writer of the frontend writes the plain text later

## Context

A program in the terminal writes the clipboard with OSC 52, OSC 1337 `Copy` or a write of the Kitty clipboard
protocol (OSC 5522). libghostty-vt decodes the three sequences and calls one callback inside `TerminalEmulator.write`.
The issue is https://youtrack.jetbrains.com/issue/IJPL-255616.
The [clipboard-protocols spec](../../../specs/clipboard-protocols/spec.md) states the behavior. Its Concepts section
defines the terms.

## Decisions

### D1. A clipboard write does not go through the output event flow.

A one-shot output event can be late or lost. It waits for a projection, and a synchronized-output block (DEC 2026)
holds the projection back for up to 1 s. A snapshot swap drops the events that no projection took.
`StateAwareTerminalSession` drops the events while the UI does not collect, for example after a freeze of the EDT
above 3 s. The emulator replies use the same direct path. See
[the handoff](../../../specs/clipboard-protocols/spec.md#requirement-the-handoff-an-accepted-write-reaches-the-writer-during-the-write-to-the-emulator).

### D2. The terminal does not ask the user about a write.

A write leaks no data. A question on each copy makes the feature useless for a program that copies often, such as
Neovim or tmux. Revisit it when the clipboard read (https://youtrack.jetbrains.com/issue/IJPL-260090) has "ask", and
the users want it for a write too.

### D3. The setting is an advanced setting of the frontend module.

Few users change it. An advanced setting does not sync in Remote Development, and the client writes the clipboard. The
frontend module registers it, so the settings of the host do not show a checkbox with no effect. See
[the setting](../../../specs/clipboard-protocols/spec.md#requirement-the-answer-the-setting-off-denies-each-write).

### D4. The emulator accepts plain text only, and refuses any other request as a whole.

The library sends an OSC 5522 write to the same callback, and the request has no protocol field. Its contract commits
all entries of a request together. See
[the content](../../../specs/clipboard-protocols/spec.md#requirement-the-content-an-osc-5522-write-is-plain-text-as-a-whole-or-the-terminal-refuses-it).

### D5. The writer keeps the latest pending write of each clipboard of the OS, not a queue.

The last write to a clipboard is the correct result. One write is at most 8 MiB of UTF-8 text, so the memory has a
limit also while the EDT is busy. A conflated channel for each clipboard gives this with no lock. See
[the pending write](../../../specs/clipboard-protocols/spec.md#requirement-the-writer-a-newer-write-replaces-a-pending-write-to-the-same-clipboard-of-the-os).

### D6. JediTerm gets no clipboard write.

Ghostty is the main emulator and the default. JediTerm has no OSC 52 handler, and it needs a new JediTerm release.

### D7. The size limits of the library stay, and no setting changes them.

The parser of the library takes at most 8 MiB of base64 for one OSC 52, which is about 6 MiB of text. OSC 5522 gets the
same 8 MiB, not the library default of 64 MiB, so a pending write of each protocol has about one size. See
[the size limits](../../../specs/clipboard-protocols/spec.md#requirement-the-sequences-the-size-limits-of-the-library-apply).

### D8. The mirror of a persistent session keeps the clipboard write callback.

Each emulator installs the callback, also one with no listener. The cost for the mirror is small. For an OSC 52, the
library decodes the base64, and the callback denies the write before it reads the content. For an OSC 5522 write, the
library keeps at most 8 MiB until the write ends. The parser keeps an unfinished OSC 52 of the same size with or
without the callback. So the memory limit of a mirror stays the same. Revisit it when a profile of the backend shows
the decode of the clipboard writes, or the limit of one OSC 5522 write grows. See
[the emulator with no listener](../../../specs/clipboard-protocols/spec.md#requirement-the-answer-an-emulator-with-no-listener-denies-each-write).

### D9. A write to a selection does nothing on an OS with no system selection.

macOS and Windows have no system selection. The primary selection holds the text that is selected now, and a program
writes it with no copy command. Vim with `clipboard=autoselect` writes it on each visual selection. The Ghostty
application on macOS also keeps `p` and `s` away from the system clipboard. So an OSC 5522 write gets a true status.
Revisit it when the users report that a copy from a common program does not work on macOS or Windows. See
[the selection](../../../specs/clipboard-protocols/spec.md#requirement-the-answer-a-write-to-a-selection-is-unsupported-on-an-os-with-no-system-selection).

## Alternatives rejected

- **D1:**
  - **A `TerminalOutputEvent`, as the bell.** The bell has the three losses.
  - **The scope of the session for the write.** A shell that copies and exits ends the session before the EDT runs
    the write.
- **D2:**
  - **A third value "ask" of the setting, with a notification.** The reply to an OSC 5522 write must go out before the
    user answers.
- **D3:**
  - **An option of `TerminalOptionsProvider` on the Terminal page.** Few users change the setting, and the frontend
    module keeps an advanced setting on the client.
- **D4:**
  - **Accept each entry that has the bytes of the `text/plain` entry, with no list of names.** An HTML entry can hold
    the same bytes. Then the program gets `DONE` for an HTML that is not in the clipboard.
  - **Write the text of a request that also has HTML.** It is a part of the full OSC 5522 support
    (https://youtrack.jetbrains.com/issue/IJPL-260091), which needs the clipboard read too.
- **D5:**
  - **One conflated channel for all writes.** A write to the system selection then drops a pending write to the system
    clipboard.
  - **A `MutableSharedFlow`.** It drops a write that comes before the collector starts.
  - **An unlimited queue.** A busy EDT and a program that copies in a loop exhaust the heap.
- **D8:**
  - **Leave the callback unset while the emulator has no listener.** The library then skips the decode and refuses an
    OSC 5522 write at its start. It adds a second state of the emulator and a native call in the setter of the
    listener, for no visible gain.
- **D9:**
  - **Write the system clipboard for `p` and `s` on such an OS.** A program that writes the selection on each select
    then replaces the clipboard of the user, who did not ask for a copy.

## Consequences

- The section "Open Questions / Risks" of the spec lists the limits that follow, such as `DONE` for a write that does
  not reach the clipboard.
- Three fixes need a change of the library: several OSC 52 locations, another xterm location, and a snapshot inside an
  OSC 5522 write.

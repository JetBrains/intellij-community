---
name: Clipboard protocols
description: How a program in a Reworked terminal tab writes the clipboard of the user with OSC 52, OSC 1337 Copy or OSC 5522.
style: openspec-1
targets:
  - community/plugins/terminal/emulator/src/com/intellij/terminal/emulator/TerminalClipboard.kt
  - community/plugins/terminal/emulator/src/com/intellij/terminal/emulator/impl/ghostty/GhosttyClipboardWrite.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/TerminalClipboardWriter.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/session/ghostty/GhosttyTerminalEmulatorHolder.kt
---

# Clipboard protocols

Status: Active
Date: 2026-12-07

## Purpose

A program in the terminal can replace the content of the clipboard of the user. It sends the text in an escape
sequence: OSC 52, OSC 1337 `Copy`, or a write of the Kitty clipboard protocol (OSC 5522). A program uses this when it
has no access to the clipboard, for example over SSH or in a container. Only the Reworked terminal with the Ghostty
emulator supports it. The issue is https://youtrack.jetbrains.com/issue/IJPL-255616.

## Non-goals

- The Classic terminal, the New Terminal, and a Reworked terminal tab with the JediTerm emulator.
- A clipboard read: https://youtrack.jetbrains.com/issue/IJPL-260090.
- A write of a representation that is not plain text, such as HTML. It is a part of the full OSC 5522 support,
  https://youtrack.jetbrains.com/issue/IJPL-260091.
- A question to the user before a write.

## Concepts

- **A clipboard write** is a request of the program to replace the content of a clipboard. `TerminalClipboardWrite`
  holds its location and its text.
- **The location** is the clipboard that a write names, `TerminalClipboardLocation`. `STANDARD` is the system
  clipboard. `PRIMARY` and `SELECTION` are both the system selection.
- **The system selection** is the selection clipboard of the OS, as on Linux. macOS and Windows have none.
- **The writer** is `TerminalClipboardWriter`, an application service of the frontend. It answers a write at once and
  writes the clipboard later.
- **The reply** is the status that an OSC 5522 write gets, such as `DONE` or `EPERM`. OSC 52 and OSC 1337 have no
  reply.
- **The setting** is the advanced setting `terminal.allow.program.clipboard.write`. It is on by default.
- In Remote Development, the emulator of the JetBrains Client handles the writes, and the client writes its own
  clipboard. The setting is a setting of the client.

## Requirements

### Requirement: The sequences: OSC 52, OSC 1337 Copy and an OSC 5522 write each write the clipboard

The Ghostty emulator SHALL give a write of each of the three protocols to its listener. The text MUST stay unchanged.

#### Scenario: OSC 52
- **WHEN** a program sends an OSC 52 to `c`, closed by BEL or by ST
- **THEN** the listener gets a write of the text to `STANDARD`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WritesTheStandardClipboard`, `osc52ClosedByStWritesTheClipboard`)

#### Scenario: OSC 1337 Copy
- **WHEN** a program sends an OSC 1337 `Copy`
- **THEN** the listener gets a write of the text to `STANDARD`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc1337CopyWritesTheStandardClipboard`)

#### Scenario: OSC 5522
- **WHEN** a program sends an OSC 5522 write of `text/plain`
- **THEN** the listener gets a write of the text to `STANDARD`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteOfPlainTextIsDone`)

#### Scenario: A text with Unicode and control characters
- **WHEN** a program sends a text with multibyte characters, a byte order mark or control characters
- **THEN** the listener gets the same text, with no normalization
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52KeepsUnicodeText`, `osc1337CopyKeepsUnicodeText`, `kittyWriteKeepsUnicodeText`)

### Requirement: The sequences: The location of an OSC 52 selects the clipboard

`c` and an empty location MUST write `STANDARD`. `p` MUST write `PRIMARY`, and `s` MUST write `SELECTION`. Each
other single character SHALL write `STANDARD`.

#### Scenario: The system clipboard
- **WHEN** a program sends an OSC 52 to `c`, or with an empty location
- **THEN** the listener gets a write to `STANDARD`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WritesTheStandardClipboard`, `osc52WithNoLocationWritesTheStandardClipboard`)

#### Scenario: The system selection
- **WHEN** a program sends an OSC 52 to `p` or to `s`
- **THEN** the listener gets a write to `PRIMARY` or to `SELECTION`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WritesThePrimarySelection`, `osc52WritesTheSelectionClipboard`)

#### Scenario: Another xterm location
- **WHEN** a program sends an OSC 52 to `q` or to a digit
- **THEN** the listener gets a write to `STANDARD`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WithAnotherXtermLocationWritesTheStandardClipboard`)

#### Scenario: Two locations
- **WHEN** a program sends an OSC 52 with two locations, such as `52;pc;`
- **THEN** the listener gets no write
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WithTwoLocationsWritesNothing`)

### Requirement: The sequences: The size limits of the library apply

One OSC 52 SHALL take at most 8 MiB of base64. One OSC 1337 `Copy` SHALL take at most 2048 bytes with its `Copy=:`
prefix. One OSC 5522 write SHALL take at most 8 MiB of decoded data.

#### Scenario: A large OSC 52
- **WHEN** a program sends an OSC 52 with 1 MiB of text
- **THEN** the listener gets the whole text
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WritesLargeText`)

#### Scenario: The limit of OSC 1337 Copy
- **WHEN** a program sends an OSC 1337 `Copy` of 2040 base64 characters, and then one of 2044
- **THEN** the listener gets the first text, and no write for the second
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc1337CopyWritesTheLongestTextThatFitsItsBuffer`, `osc1337CopyLongerThanItsBufferWritesNothing`)

### Requirement: The sequences: The terminal does not answer a clipboard read

An OSC 52 query MUST write nothing and get no reply.

#### Scenario: An OSC 52 query
- **WHEN** a program sends `52;c;?`
- **THEN** the listener gets no write, and the program gets no reply
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52QueryWritesNothingAndGetsNoReply`)

### Requirement: The content: An OSC 5522 write is plain text as a whole, or the terminal refuses it

An OSC 5522 write MUST have an entry with the name `text/plain`. Each other entry MUST have a name of plain text and the
same bytes. Else the whole write SHALL get `ENOSYS`, and the clipboard keeps its content.

The names of plain text are `text/plain`, `text/plain;charset=utf-8`, `UTF8_STRING`, `TEXT` and `STRING`. The case and
the white space around `;` and `=` do not matter.

#### Scenario: The aliases of plain text
- **WHEN** a write has a `text/plain` entry, and its Kitty aliases or a `text/plain; charset=UTF-8` entry with the same bytes
- **THEN** the listener gets the text, and the program gets `DONE`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteWithAliasesOfPlainTextIsDone`, `kittyWriteAcceptsPlainTextNameWithParameter`)

#### Scenario: HTML
- **WHEN** a write has an HTML entry, alone or next to a `text/plain` entry with the same or other bytes
- **THEN** the listener gets no write, and the program gets `ENOSYS`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteOfPlainTextAndHtmlIsRefusedAsAWhole`, `kittyWriteOfPlainTextAndHtmlWithTheSameBytesIsRefused`, `kittyWriteOfHtmlOnlyIsRefused`)

#### Scenario: No exact `text/plain` entry
- **WHEN** a write has only a `text/plain; charset=UTF-8` entry, or a name with white space inside the type
- **THEN** the listener gets no write, and the program gets `ENOSYS`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteOfPlainTextNameWithParameterAloneIsRefused`, `kittyWriteWithWhiteSpaceInsideTheTypeNameIsRefused`)

### Requirement: The content: A malformed payload writes nothing

An OSC 52 with invalid base64 MUST write nothing. A text that is not valid UTF-8 MUST write nothing in each protocol.
An OSC 5522 write of such a text SHALL get `EINVAL`.

#### Scenario: Invalid base64
- **WHEN** a program sends an OSC 52 with a payload that is not base64
- **THEN** the listener gets no write
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WithInvalidBase64WritesNothing`)

#### Scenario: Invalid UTF-8
- **WHEN** a program sends an OSC 52 or an OSC 5522 write with bytes that are not valid UTF-8
- **THEN** the listener gets no write, and the OSC 5522 write gets `EINVAL`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WithInvalidUtf8WritesNothing`, `kittyWriteOfInvalidUtf8GetsEinval`)

### Requirement: The content: A write with no payload clears the clipboard

An OSC 52 with an empty payload MUST replace the content of the clipboard with an empty text.

#### Scenario: An empty OSC 52
- **WHEN** a program sends `52;c;`
- **THEN** the listener gets a write with no text, and the writer sets an empty text
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`osc52WithNoPayloadClearsTheClipboard`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a write with no text clears the clipboard`)

### Requirement: The answer: The reply of an OSC 5522 write states the answer of the listener

For a plain-text write that reaches the listener, the reply MUST state the answer of the listener. The emulator MUST make the reply during the write to the emulator, before the clipboard gets the text. `DONE` SHALL
mean that the terminal accepted the write. It does not mean that the clipboard has the text.

#### Scenario: Each answer
- **WHEN** the listener answers `ACCEPTED`, `DENIED` or `UNSUPPORTED`
- **THEN** the program gets `DONE`, `EPERM` or `ENOSYS`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteOfPlainTextIsDone`, `deniedKittyWriteGetsEperm`, `unsupportedKittyWriteGetsEnosys`)

### Requirement: The answer: The setting off denies each write

With the setting off, the writer MUST answer `DENIED` for each location. The session SHALL then give the write to
nobody.

#### Scenario: The setting on and off
- **WHEN** the setting is on, and later off
- **THEN** the writer accepts a write to `STANDARD`, and later denies a write to each location
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a write to the standard clipboard is accepted with the setting on`, `each write is denied with the setting off`)

#### Scenario: A denied write in a session
- **WHEN** the writer denies a write of the program
- **THEN** the session does not give the write to the writer
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionClipboardTest.kt (`a denied clipboard write does not go to the writer`)

### Requirement: The answer: A write to a selection is unsupported on an OS with no system selection

On an OS with no system selection, the writer MUST answer `UNSUPPORTED` for `PRIMARY` and `SELECTION`. On another OS,
such a write SHALL replace the system selection.

#### Scenario: No system selection
- **WHEN** a program writes `PRIMARY` or `SELECTION` in a headless JVM
- **THEN** the writer answers `UNSUPPORTED`
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a write to a selection is unsupported in a headless environment, which has no system selection`)

#### Scenario: A system selection
- **WHEN** a program writes `PRIMARY` or `SELECTION` on Linux
- **THEN** the writer accepts the write, and the system selection gets the text

### Requirement: The answer: An emulator with no listener denies each write

Without a listener, the emulator MUST deny each write. A listener that does not handle the writes SHALL deny each
write too.

#### Scenario: No listener
- **WHEN** the emulator has no listener, as the mirror of a persistent session, and a program sends an OSC 52
- **THEN** the emulator takes the next output
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`writeWithNoListenerDoesNothing`)

#### Scenario: A listener that does not handle the writes
- **WHEN** the listener handles only the replies, and a program sends an OSC 5522 write
- **THEN** the program gets `EPERM`
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/ClipboardWriteTest.kt (`kittyWriteWithNoListenerGetsEperm`)

### Requirement: The handoff: An accepted write reaches the writer during the write to the emulator

The session MUST give an accepted write to the writer before it emits its output events. The write SHALL NOT wait for
a projection or a collector. The writes MUST keep their order.

#### Scenario: A write
- **WHEN** a program sends a write to `c`
- **THEN** the writer gets the write
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionClipboardTest.kt (`a clipboard write of the program goes to the writer`)

#### Scenario: Two writes
- **WHEN** a program sends a write to `c` and then a write to `p`
- **THEN** the writer gets both writes in this order
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionClipboardTest.kt (`two clipboard writes go to the writer in their order`)

#### Scenario: A synchronized-output block
- **WHEN** a program sends a write inside an open synchronized-output block (DEC 2026)
- **THEN** the writer gets the write before the frame of the block
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionClipboardTest.kt (`a clipboard write inside an open synchronized-output block goes to the writer at once`)

#### Scenario: No collector of the output flow
- **WHEN** nothing collects the output flow, and a program sends a write, also next to a shell integration command
- **THEN** the writer gets the write
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionClipboardTest.kt (`a clipboard write goes to the writer while the output flow has no collector`, `a clipboard write next to a shell integration command goes to the writer while the output flow has no collector`)

### Requirement: The handoff: A snapshot loses no OSC 52 write

A swap of the holder MUST NOT drop or repeat a write. A snapshot inside an OSC 52 SHALL keep the unfinished sequence.
Then the restored emulator reports the write when the rest arrives.

#### Scenario: A write before and after a swap
- **WHEN** a program sends a write, then the session swaps the holder, and then the program sends another write
- **THEN** the writer gets each write once
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/ghostty/GhosttyTerminalSessionSnapshotTest.kt (`a clipboard write before a snapshot and a clipboard write after it each go to the writer once`)

#### Scenario: A snapshot inside an OSC 52
- **WHEN** the emulator encodes a snapshot inside the payload of an OSC 52, and the restored emulator gets the rest
- **THEN** the restored emulator reports the write, and the encoding emulator reports none
  [@test] community/plugins/terminal/emulator/testSrc/com/intellij/terminal/emulator/TerminalEmulatorSnapshotTest.kt (`keepsUnfinishedClipboardWrite`)

### Requirement: The writer: A write replaces the content of the clipboard, also while a modal dialog is open

The writer SHALL write the clipboard through `CopyPasteManager` on the EDT, in any modality. A write MUST survive the
end of its session. A failed write MUST NOT stop the later writes.

#### Scenario: A write
- **WHEN** the writer takes a write to `STANDARD`
- **THEN** the clipboard gets the text
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a write replaces the content of the clipboard`)

#### Scenario: A clipboard listener with a read action
- **WHEN** a clipboard listener of the IDE takes a read action during a write
- **THEN** the write logs no error
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a write logs no error when a clipboard listener takes a read action`)

#### Scenario: A shell that copies and exits
- **WHEN** a program sends a write, and its session ends before the EDT is free
- **THEN** the clipboard gets the text

#### Scenario: A failed write
- **WHEN** a write of the clipboard fails or is cancelled by the platform code
- **THEN** the writer logs a warning, and a later write reaches the clipboard

### Requirement: The writer: A newer write replaces a pending write to the same clipboard of the OS

The writer MUST keep at most one pending write for each clipboard of the OS. `PRIMARY` and `SELECTION` SHALL share one
pending write, as one system selection.

#### Scenario: A burst of writes while the EDT is busy
- **WHEN** a program sends 10 writes to `STANDARD` while the EDT is busy
- **THEN** the clipboard gets the last text, and at most 2 texts of the burst reach the clipboard
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/session/TerminalClipboardWriterTest.kt (`a newer write replaces a write that waits for the EDT`)

#### Scenario: A write to each selection
- **WHEN** a program writes `PRIMARY` and then `SELECTION` while the EDT is busy
- **THEN** the system selection gets the text of the write to `SELECTION`

### Requirement: The writer: No log line holds the text of a write

A log line of the clipboard writes MUST NOT hold the text of a write. A warning of the writer SHALL name the location
and the text length.

#### Scenario: A warning of the writer
- **WHEN** a write of the clipboard fails
- **THEN** the warning names the location and the length of the text, and not the text

## Open Questions / Risks

- An OSC 1337 `Copy` above 2048 bytes writes nothing. The buffer holds `Copy=:` and the base64, so the text limit is
  about 1.5 KiB. OSC 52 has no such limit.
- An OSC 52 with more than one location, such as `52;pc;`, writes nothing. xterm permits it. The parser of the library
  takes one location character only.
- On macOS and Windows, an OSC 52 to `p` or `s` writes nothing, and the program gets no status. It affects Neovim with
  the OSC 52 provider and the register `*`. The register `+` uses `c` and works.
- An OSC 52 to another xterm location writes the system clipboard. In xterm, `q` is the secondary selection and a digit
  is a cut buffer. The callback of the library does not pass the letter, so a fix needs a change of the library.
- An OSC 5522 write can get `DONE` and not reach the clipboard. The reply goes out before the EDT writes the
  clipboard. A newer write to the same clipboard replaces a pending write, and a failure of the OS is only logged.
- The reply to an OSC 5522 write can be late. `GhosttyTerminalSession` writes the replies of the emulator to the
  process after `emitBatches`. That call waits while the output flow has no collector or a slow one. It needs a shell
  integration command in the same chunk. The writer gets the text at once. Each reply of the emulator has this delay.
- A snapshot between two packets of one OSC 5522 write loses the write. The snapshot of the library does not keep the
  packets that arrived. So the emulator of the client reports no write, and the program gets no reply. It needs a
  client that attaches in Remote Development inside the write. A fix needs a change of the library.
- An OSC 5522 read gets `EPERM`.
- In Remote Development, a write that the program sends while no client is attached is lost. Only the emulator of the
  client has a listener, see the [persistent-sessions spec](../persistent-sessions/spec.md).
- With trace logging on, `GhosttyTerminalSession.onText` logs the raw output of the process, also the base64 of an
  OSC 52.
- No test checks a write to the system selection, because a headless JVM has none. No test checks the 8 MiB caps, a
  write that survives its session, or a failed write.

## References

- [The frontend writes the clipboard for a program](../../changes/archive/2026-12-07-ijpl-255616-the-frontend-writes-the-clipboard-for-a-program/design.md),
  why the write goes outside the output flow, and the rejected alternatives.
- https://youtrack.jetbrains.com/issue/IJPL-255616

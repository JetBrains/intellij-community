---
name: Startup metrics
description: The times from the user action that opens a Reworked terminal tab to the startup events of the tab, in FUS and in two OpenTelemetry spans.
style: openspec-1
targets:
  - community/plugins/terminal/src/org/jetbrains/plugins/terminal/fus/TerminalStartupFusInfo.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/fus/TerminalStartupTracker.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/fus/TerminalStartupLatencyRecorder.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/action/TerminalNewTabAction.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/toolwindow/impl/TerminalToolWindowTabsManagerImpl.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/impl/TerminalViewImpl.kt
---

# Startup metrics

Status: Active
Date: 2026-12-14

## Purpose

The startup metrics give the time from the user action that opens a Reworked terminal tab to the startup events of the
tab. FUS gets the latencies of three events. The performance tests get the times of all four events from two
OpenTelemetry spans. The issue is https://youtrack.jetbrains.com/issue/IJPL-263970.

## Non-goals

- The startup of a tab in the Classic terminal or in the New Terminal.
- A FUS latency of the ready prompt.

## Concepts

- **The startup info** is `TerminalStartupFusInfo`. The code that opens a tab creates it with the opening way,
  `TerminalTabOpeningWay`, and the start.
- **The start** is `startTimeMillis` of the startup info, in epoch milliseconds.
- **The startup events** of a tab are these four:
  - **The process start**, `process_started`: the input channel of the shell is ready. The callback
    `onInputChannelReady` of `TerminalInput` reports it.
  - **The cursor paint**, `cursor_painted`: the first paint of the cursor in an editor of the view.
  - **The first output**, `first_output`: the first text in an output model that is not blank.
  - **The ready prompt**, `prompt_ready`: the first `TypingCommand` status of the shell integration.
- **The tracker** is `TerminalStartupTracker`. `TerminalViewImpl` creates one for each view with startup info. The
  cursor painters and the output models of both editors share it.
- **The recorder** is `TerminalStartupLatencyRecorder`, an application service of the frontend. It emits the spans in
  the telemetry scope `terminal`.

## Requirements

### Requirement: The start: The times of a tab start at the input event that opens it

The stripe button and "New Tab" MUST start the times at the `when` of their input event. Each other way MUST start
them at the creation of the startup info.

#### Scenario: The stripe button
- **WHEN** a click on the stripe button shows the Terminal tool window with no tab
- **THEN** the first tab gets the way `OPEN_TOOLWINDOW` and the `when` of the click as its start

#### Scenario: A show with no input event
- **WHEN** a call such as `StripeButtonUi.open()` shows the tool window with no input event
- **THEN** the start of the first tab is the creation of its startup info

#### Scenario: New Tab
- **WHEN** the user runs "New Tab" with the mouse or with a shortcut
- **THEN** the tab gets the way `OPEN_NEW_TAB` and the `when` of the input event as its start

#### Scenario: Another way
- **WHEN** a tab opens in another way, such as `SELECT_IN_TERMINAL` or `TABS_RESTORE`
- **THEN** its start is the creation of its startup info

### Requirement: The start: FUS and the spans share one start and one time for each event

The tracker MUST take one timestamp for each startup event. FUS and the spans MUST get the same values.

#### Scenario: The first output
- **WHEN** the first output of a tab comes
- **THEN** the FUS latency and the end of `terminal_startup` are the same milliseconds from the start

### Requirement: The events: Each view reports each startup event once

The tracker MUST report each startup event of its view once. This MUST hold also when both editors paint a cursor or
get output.

#### Scenario: Two editors
- **WHEN** the output editor and the alternate buffer editor both paint the cursor
- **THEN** the tracker reports one cursor paint

### Requirement: The events: The first output ignores the percent sign of zsh

The first output MUST be the first text with a character that is not whitespace and not `%`.

#### Scenario: The PROMPT_SP mark of zsh
- **WHEN** zsh prints `%` and removes it on startup, as its option `PROMPT_SP` does
- **THEN** the tracker reports no first output until other text shows

### Requirement: FUS: The tracker logs three latencies, and none for a restored tab

The tracker MUST log the latencies of the process start, the cursor paint and the first output to FUS. It MUST log
none for the way `TABS_RESTORE`.

#### Scenario: A new tab
- **WHEN** "New Tab" opens a tab, and the shell prints its prompt
- **THEN** `ReworkedTerminalUsageCollector` gets the three latencies with the way `OPEN_NEW_TAB`

#### Scenario: A restored tab
- **WHEN** the IDE restores a tab at its start
- **THEN** FUS gets no startup latency of the tab, and the tab still gets the spans

### Requirement: The spans: terminal_startup ends at the first output

The recorder MUST emit `terminal_startup` from the start to the first output. Its attributes `process_started` and
`cursor_painted` MUST be the milliseconds to these events. Its string attribute `way` MUST name the opening way.

#### Scenario: A tab that prints a prompt
- **WHEN** a tab opens and the shell prints its prompt
- **THEN** `terminal_startup` has `way`, `process_started` and `cursor_painted`, and ends at the first output

#### Scenario: A cursor paint after the first output
- **WHEN** the cursor paint comes after the first output
- **THEN** `terminal_startup` has no attribute `cursor_painted`

### Requirement: The spans: terminal_prompt_ready ends at the ready prompt

The recorder MUST emit `terminal_prompt_ready` from the start to the ready prompt, with the attribute `way`. A shell
without the shell integration SHALL get no such span.

#### Scenario: A shell with the shell integration
- **WHEN** the shell integration reports the first `TypingCommand` status
- **THEN** the recorder emits `terminal_prompt_ready`, which ends at that time

#### Scenario: A shell without the shell integration
- **WHEN** the shell of the tab has no shell integration
- **THEN** the tab gets `terminal_startup` and no `terminal_prompt_ready`

### Requirement: The spans: The spans are always on

The recorder MUST emit the spans for each view with startup info, also when no test records.

#### Scenario: A restored tab
- **WHEN** the IDE restores a tab during its startup, before a test can start a recorder
- **THEN** the tab gets `terminal_startup` with the way `TABS_RESTORE`

### Requirement: The spans: The recorder counts each kind of span

The recorder MUST count the spans of each name. A test SHALL read the counts to wait for a tab.

#### Scenario: A test waits for a tab
- **WHEN** a test opens a tab in a shell with the shell integration
- **THEN** `getStartupCount` grows by one at the first output, and `getPromptReadyCount` grows by one at the ready
  prompt

## Testing / Local Run

- No unit test checks the startup metrics. The performance UI tests of the startup read the spans from
  `opentelemetry.json`.

## Open Questions / Risks

- On local Windows, the shell integration needs the bundled ConPTY. pty4j loads it only on Windows build 19041 or
  later. Windows Server 2019 is build 17763, so its tabs get no `terminal_prompt_ready`.
- The first output can be a banner of a startup file. Then `terminal_startup` ends before the shell integration script
  runs.
- A change of the system clock during a startup can move one time.

## References

- [The startup times of a terminal tab start at the input event](../../changes/archive/2026-12-04-ijpl-263970-the-startup-times-start-at-the-input-event/design.md),
  why the spans end where they do, and the rejected alternatives.
- https://youtrack.jetbrains.com/issue/IJPL-263970

# Startup metrics

The startup metrics give the time from the user action that opens a Reworked terminal tab to the startup events of the tab: the start of
the shell, the first paint of the cursor, the first output and the ready prompt. FUS gets the first three as latencies. The performance
tests get all four from two OpenTelemetry spans. The issue is https://youtrack.jetbrains.com/issue/IJPL-263970.

Covers: `src/**/fus/TerminalStartupFusInfo.kt`, `frontend/**/fus/TerminalStartup{Tracker,LatencyRecorder}.kt`,
`frontend/**/action/TerminalNewTabAction.kt`, `frontend/**/toolwindow/impl/TerminalToolWindowTabsManagerImpl.kt`,
`frontend/**/view/impl/TerminalViewImpl.kt`

## How it works

- **The start.** The code that opens a tab creates `TerminalStartupFusInfo` with the opening way and `startTimeMillis`, in epoch
  milliseconds. The stripe button of the tool window and "New Tab" pass the `when` of their input event. The tool window listener reads
  the event from `IdeEventQueue.trueCurrentEvent` in `toolWindowShown`. The other ways use the creation time of the info.
- **The tracker.** `TerminalViewImpl` creates one `TerminalStartupTracker` for each view with startup info. The cursor painters and the
  output models of both editors share it, so each event counts once. The input channel callback of `TerminalInput` calls `shellStarted`.
  A coroutine of the view waits for the first `TypingCommand` state of the shell integration and calls `promptReady`.
- **The first output** is the first text in the output model that is not blank. The tracker ignores `%`, see [Traps](#traps).
- **One time per event.** The tracker takes one timestamp for each event. FUS and the span get the same value. A lock guards the times,
  because the events come from the EDT and from coroutines.
- **FUS.** The tracker logs the latencies of the shell start, the cursor paint and the first output to `ReworkedTerminalUsageCollector`.
  It logs nothing for the way `TABS_RESTORE`.
- **The spans.** `TerminalStartupLatencyRecorder` is an application service. It emits two spans in the scope `terminal`. Both start at
  `startTimeMillis`, and the string attribute `way` names the opening way:
  - `terminal_startup` ends at the first output. Its attributes are the milliseconds to the shell start (`process_started`) and to the
    cursor paint (`cursor_painted`).
  - `terminal_prompt_ready` ends at the ready prompt. Only a shell with the shell integration gets it.
- **The counts.** The recorder counts each kind of span. A test reads the counts to wait for a tab without a poll of the UI.

## Invariants

- Each view reports each event once, also when both editors paint a cursor or get output.
- A restored tab reports no FUS latency. It still gets the spans.
- The spans are emitted for every view with startup info, not only while a test records.
- No unit test checks them. `TerminalStartupPerformanceTest` of the Ultimate part reads the spans.

## Decisions

### SM-D1. The startup span ends at the first output, and the ready prompt has a span of its own

2026-12-04, https://youtrack.jetbrains.com/issue/IJPL-263970.
Why: Only the shell integration reports the ready prompt, and some environments have none, see [Known limitations](#known-limitations).
The first output exists in every shell. The frontend cannot know in advance that the shell integration will not come, because it learns
about the integration only from the shell. So one span that waits for the prompt cannot end in time without the integration.
Rejected: One span that ends at the ready prompt. Without the shell integration, it never ends.
Rejected: The time when the output settles, the last output before a quiet period. It needs a timer for each tab, and an async prompt or
a late redraw moves the end.
Rejected: Find the prompt line in the output. It needs a prompt pattern for each shell.
Revisit when: The frontend knows at the start of a tab whether the shell integration will come.

### SM-D2. FUS and the spans share one start time in epoch milliseconds

2026-12-04, https://youtrack.jetbrains.com/issue/IJPL-263970.
Why: One start and one time for each event give FUS and the spans the same values. The `when` of an input event is in epoch milliseconds.
Rejected: A separate monotonic trigger time for FUS, with `null` to report nothing. Two start times gave two meanings for one latency.
The way `TABS_RESTORE` now tells that FUS gets nothing.
Rejected: The monotonic clock. It cannot use the time of the input event. A change of the system clock during a startup can move one
latency, which is rare.
Revisit when: The platform gives the input event time in the monotonic clock.

### SM-D3. The start is the input event that opens the tab

2026-12-04, https://youtrack.jetbrains.com/issue/IJPL-263970.
Why: The user waits from the click. For the tool window, the startup info is created after `awaitEditorClassesForTerminal`, so the
creation time misses the class loading of a cold terminal. On Linux, the cursor latency of the first tab was 121 ms from the creation
time and 198 ms from the input event. For "New Tab", the difference was 2 ms.
Rejected: The creation time of the startup info for all ways. It misses the class loading.
Revisit when: The tool window creates the startup info before the class loading.

### SM-D4. The spans are emitted always, not only in a test

2026-12-04, https://youtrack.jetbrains.com/issue/IJPL-263970.
Why: A restored tab starts during the IDE startup, before a test can start a recorder. Two spans for each tab are cheap.
Rejected: A recorder that a test starts and stops, as for the typing latency. It misses the restored tab.
Revisit when: The number of tabs that open at once makes the spans a measurable cost.

## Known limitations

- A shell without the shell integration gets no `terminal_prompt_ready` span. On local Windows, the shell integration needs the bundled
  ConPTY, and pty4j loads it only on Windows build 19041 or later. Windows Server 2019 is build 17763.
- The first output can be a banner of a startup file. Then `terminal_startup` ends before the shell integration script runs.

## Traps

- `toolWindowShown` runs synchronously on the EDT inside the event that shows the tool window, through `activateToolWindow` and
  `doShowWindow`. So `trueCurrentEvent` is the click. `StripeButtonUi.open()` and other calls without an input event leave the creation
  time as the start.
- zsh can print and remove `%` several times on startup (the `PROMPT_SP` option). The first output check ignores it.

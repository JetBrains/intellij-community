# Terminal progress

Programs report progress with OSC 9;4. Classic and Reworked terminals show the report in a progress stripe.

Covers: `src/**/progress/**`, `frontend/**/session/jediterm/**`, `frontend/**/session/ghostty/TerminalEmulatorOutputProjector.kt`,
`frontend/**/view/impl/TerminalViewImpl.kt`, `src/**/session/impl/dto/TerminalProgressStateDto.kt`.

## How it works

Classic uses `TerminalProgressTtyConnector` to read reports and `TerminalProgressManager` to find the stripe.
The JediTerm session installs `TerminalProgressParser` on its observable connector. Its display listener updates the session state.
Ghostty parses reports in libghostty-vt. `TerminalEmulatorOutputProjector.buildState` reads the last report and includes it in the session state.
The existing projection loop publishes state changes even when the report changes no visible text.

`TerminalViewImpl` collects the state on the UI thread and updates the stripe. Process termination hides the stripe.
If the report omits the percentage, a normal report starts at 0%. An error or warning report shows indeterminate progress.
Ghostty's paused state maps to warning. A remove report hides the stripe.

## Invariants

- The Ghostty parser remains the owner of Ghostty report parsing.
- The shared progress model has no dependency on either emulator.
- The session publishes progress through the existing state flow.

## Reconnects

Ghostty binary snapshots omit progress. The backend captures the last report alongside the binary snapshot under the session lock.
The persistent connector carries both values to the frontend. The frontend restores the report before the first projection.
A snapshot without progress clears the previous report. A failed restore keeps the previous holder and its report.
Later OSC reports replace the restored value, including a remove report.

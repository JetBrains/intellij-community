# The startup times of a terminal tab start at the input event, and two spans end at the first output and at the ready prompt

## Context

The Reworked terminal reports the startup of a tab to FUS, and the performance tests need the same times. The
[startup-metrics spec](../../../specs/startup-metrics/spec.md) states the behavior. Its Concepts section defines the
terms. The issue is https://youtrack.jetbrains.com/issue/IJPL-263970.

## Decisions

### D1. The startup span ends at the first output, and the ready prompt has a span of its own.

Only the shell integration reports the ready prompt, and some environments have none. The first output exists in
every shell. The frontend learns about the shell integration only from the shell. So it cannot know in advance that
the integration will not come, and one span that waits for the prompt cannot end in time. Revisit it when the frontend
knows at the start of a tab whether the shell integration will come. See
[the spans](../../../specs/startup-metrics/spec.md#the-spans).

### D2. FUS and the spans share one start time in epoch milliseconds.

One start and one time for each event give FUS and the spans the same values. The `when` of an input event is in epoch
milliseconds. Revisit it when the platform gives the time of an input event in the monotonic clock. See
[one time](../../../specs/startup-metrics/spec.md#requirement-the-start-fus-and-the-spans-share-one-start-and-one-time-for-each-event).

### D3. The start is the input event that opens the tab.

The user waits from the click. The tool window creates the startup info after `awaitEditorClassesForTerminal`, so the
creation time misses the class loading of a cold terminal. On Linux, the cursor latency of the first tab was 121 ms
from the creation time and 198 ms from the input event. For "New Tab", the difference was 2 ms. Revisit it when the
tool window creates the startup info before the class loading. See
[the start](../../../specs/startup-metrics/spec.md#the-start).

### D4. The spans are always on, not only in a test.

A restored tab starts during the IDE startup, before a test can start a recorder. Two spans for each tab are cheap.
Revisit it when the number of tabs that open at once makes the spans a measurable cost. See
[always on](../../../specs/startup-metrics/spec.md#requirement-the-spans-the-spans-are-always-on).

## Alternatives rejected

- **D1:**
  - **One span that ends at the ready prompt.** Without the shell integration, it never ends.
  - **The time when the output settles, the last output before a quiet period.** It needs a timer for each tab, and an
    async prompt or a late redraw moves the end.
  - **Find the prompt line in the output.** It needs a prompt pattern for each shell.
- **D2:**
  - **A separate monotonic trigger time for FUS, with `null` to report nothing.** Two start times gave two meanings for
    one latency. The way `TABS_RESTORE` now tells that FUS gets nothing.
  - **The monotonic clock.** It cannot use the time of the input event. A change of the system clock during a startup
    can move one latency, which is rare.
- **D3:**
  - **The creation time of the startup info for all ways.** It misses the class loading.
- **D4:**
  - **A recorder that a test starts and stops, as for the typing latency.** It misses the restored tab.

## Consequences

- The FUS latencies of `OPEN_TOOLWINDOW` include the class loading of a cold terminal. On Linux, it added about 77 ms
  to the cursor latency of the first tab.
- A shell without the shell integration gives no time of the ready prompt. The section "Open Questions / Risks" of the
  spec names the environments.

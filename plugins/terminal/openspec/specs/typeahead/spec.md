---
name: Typeahead
description: Activation, isolation, and primary trailing-space handling for typeahead V3.
style: openspec-1
targets:
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/impl/TerminalViewImpl.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/impl/TerminalSessionController.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadOutputModelControllerV3.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/PrimaryBufferTypeAheadHandler.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadUtils.kt
---

# Typeahead

Status: Active
Date: 2026-12-18

## Purpose

Typeahead displays predicted input while the terminal waits for real output.
This contract covers V3 activation and the isolation of predictions across buffers and geometry changes.
It also defines how primary predictions handle trailing spaces after the cursor.

## Goals

- Connect supported input and real output to V3 in both buffers.
- Clear predictions when their buffer or geometry changes.
- Confirm primary edits when erased cells remain as trailing spaces.

## Non-goals

- Changes to the V3 eligibility policy, alternate editing, or timeout policy.
- Alternate Enter prediction or prediction across alternate rows.

## Concepts

- **Prediction:** a candidate state of the tracked region, with text and a cursor.
- **Epoch:** a group of predictions that share trust. Its number does not count confirmed inputs.
- **Tentative epoch:** no candidate has matched real output; its predictions remain hidden.
- **Trusted epoch:** a candidate has matched real output; later candidates can be displayed but remain unconfirmed.
- **Confirmation:** a match removes the queue prefix through that candidate.
- **Suspension:** prediction pauses while real input and output continue.
- **Tracked region:** one logical line in primary, or one row bounded by screen width in alternate.
  A primary visual wrap does not start another logical line.
- **Editable end:** an estimate of accepted primary input, distinct from the tracked region's rendering range.
- **Real state:** the saved authoritative region, including its cursor, styles, hyperlinks, and line boundaries.
- **V3 selection:** the `terminal.type.ahead.v3` registry key selects the implementation when a terminal view is created.
- **Eligibility:** the existing V3 runtime policy permits prediction in the current application mode.
- **Flush:** restore real content, clear pending predictions, and remove epoch trust.
- **The relevant cursor:** the cursor on the tracked line used for a calculation or comparison.
  For Enter confirmation, this is the prediction cursor before the line transition.

## Requirements

### Requirement: Activation: V3 serves both buffers when selected

When V3 is selected and eligible, the terminal SHALL route supported input and output through typeahead in both buffers.

#### Scenario: An alternate application receives input
- **WHEN** an eligible V3 terminal enters the alternate buffer and receives supported input
- **THEN** the alternate buffer can display predictions and reconcile them with its real output

#### Scenario: V3 is disabled
- **WHEN** the terminal starts with V3 disabled
- **THEN** the alternate buffer uses its existing controller without predictions

### Requirement: Isolation: Buffers keep independent prediction state

The terminal MUST keep prediction state separate for each buffer and flush predictions before changing the active buffer.

#### Scenario: A buffer switch follows speculative input
- **WHEN** the terminal switches buffers while a prediction is shown
- **THEN** the previous buffer restores its real state and pending predictions are cleared
- **AND** input in the selected buffer starts without inherited trust

### Requirement: Geometry: A resize clears pending predictions

The terminal MUST flush predictions before sending changed terminal geometry.

#### Scenario: The alternate screen becomes narrower
- **WHEN** the view sends a resize while alternate predictions are pending
- **THEN** the terminal restores real content and clears those predictions before sending the resize
- **AND** later input uses the current screen width

### Requirement: Primary: Trailing spaces after the cursor do not reject predictions

Primary prediction, matching, and editable-end tracking MUST ignore trailing ASCII spaces after the relevant cursor.
They MUST retain spaces before the cursor and non-space suffixes.

#### Scenario: Backspace leaves an erased cell
- **WHEN** a Backspace prediction contains `ab` at column 2 and real output contains `ab ` at column 2
- **THEN** the prediction matches and the editable end becomes column 2
- **AND** the next typed character replaces the erased tail without an extra space
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadOutputModelControllerV3Test.kt (`primary backspace confirmation ignores erased trailing cells`)

#### Scenario: The user types a space
- **WHEN** the user types a space and the cursor advances past it
- **THEN** that space remains part of the predicted text and the editable end
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadOutputModelControllerV3Test.kt (`primary confirmation retains spaces before the cursor`)

#### Scenario: A suffix contains text
- **WHEN** text after the cursor contains spaces followed by a non-space character
- **THEN** prediction retains those spaces and that character
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadUtilsTest.kt (`trimTrailingSpacesAfterCursor retains significant characters`)

#### Scenario: Enter completes a line with an erased tail
- **WHEN** real output confirms an Enter prediction with trailing spaces beyond the cursor before Enter
- **THEN** matching ignores only those trailing spaces on the completed line
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadOutputModelControllerV3Test.kt (`Enter confirmation accepts erased spaces on the completed line`)

### Requirement: Primary: Rollback retains real trailing spaces

Rollback MUST restore the original real text, cursor, styles, and hyperlinks, including trailing spaces ignored by primary calculations.

#### Scenario: A shown prediction is flushed
- **WHEN** a shown prediction is flushed after real output contains a styled trailing space beyond the cursor
- **THEN** rollback restores that space with its original style and hyperlink
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadUtilsTest.kt (`prepareRealLineRestore retains real trailing spaces and their metadata`)
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/frontend/typeAhead/TerminalTypeAheadOutputModelControllerV3Test.kt (`flush restores trailing spaces with their styles and hyperlinks`)

## User Experience

Supported input can appear before its real echo in either buffer.
The registry key remains experimental and defaults to false.

## Error Handling

An unmatched change of the tracked text or cursor resets predictions and restores real content.
An unchanged tracked state can keep predictions pending while unrelated output proceeds.
The rollback timer waits 500 milliseconds from its latest scheduling point.
New predictions and processed updates reschedule it; it does not measure the oldest prediction's age.

## Testing / Local Run

The dedicated helper suite covers trailing spaces, region extraction, cursor padding, restoration, and style and hyperlink offsets.
It calls the V3 helpers directly.
The controller suite covers tentative predictions, confirmation, mismatch recovery, explicit flushes, and timeout rollback.
It also covers primary Enter, trailing spaces, alternate boundaries, and state isolation between controller instances.
View and session integration for buffer switches and resize events remains separate work.

For a manual check, enable `terminal.type.ahead.v3` in the frontend and create a new terminal tab.
The production V3 check permits prediction in split mode; selecting V3 alone does not enable prediction in monolith.
Local tests can use the constructor override `enableInMonolith = true`.
V3 does not use V2's advanced setting or shell-integration restrictions.

For latency checks in `IDEA Split`, start with 150–200 milliseconds of Direct Delay and zero UI Delay.
Direct Delay delays transport traffic; UI Delay periodically blocks the UI thread.
Use delays above the rollback interval to check recovery separately.

### Behavior scenarios

This catalog adapts the V3 column of `TYPEAHEAD_COMPARISON_MATRIX_RU.md` and keeps its 33 scenario identifiers.
The source combines target behavior and proposed compromises. Its targets are not additional requirements of the current implementation.
Comparisons with other products are omitted because their versions and verification evidence are not recorded here.

`▏` marks the cursor; `↵` marks an explicit newline. A displayed wrap does not necessarily create a logical newline.
For immediate-display cases, first establish trust with a real echo. Repeat them in a new tentative epoch to check the hidden phase.
An action that waits for confirmation still reaches the terminal.

| Status | Meaning |
| --- | --- |
| Implemented | The reviewed code has the path. This label does not claim that a manual or automated test passed. |
| Simplified | An existing design decision deliberately uses narrower or different behavior. The row links its rationale. |
| Partial | Part of the scenario exists, but an integration, guard, or validation is missing. |
| Gap | The target behavior or a required guard is absent. This is not an accepted design exemption. |

For regression checks, compare with Current V3. For target acceptance, a Partial or Gap row remains incomplete.
Record the buffer, emulator, latency, trust state, observed result, and log evidence for each manual check.
Use synthetic input for the hidden-input scenario.

#### Availability and buffer scope

| Topic | Source target | Current V3 |
| --- | --- | --- |
| Availability | Learn from real echo without requiring shell integration. Configure product eligibility and latency policy separately. | An experimental registry key selects V3. Prediction is enabled in split mode, with no latency threshold. Monolith needs the test override. [D20](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d20-enable-the-prototype-through-the-existing-registry-mechanism). |
| Buffer scope | Use logical lines in primary and explicit field boundaries in alternate. Recheck trust when screens change. | Primary tracks a logical line from column zero. Alternate tracks a screen row to the terminal width, not an application field. [D2](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d2-bound-an-epoch-to-one-logical-line), [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end). |

#### Editing and line transitions

| ID | Input and example | Source target | Current V3 |
| --- | --- | --- | --- |
| 1 | End-of-line typing: `git sta▏` + `t` → `git stat▏`. | Show input after the region earns trust. Calculate subsequent edits from the latest prediction. | **Implemented.** New epochs remain tentative until a real state matches. The 500 ms timer restores real content; it never grants trust. [D1](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d1-keep-one-flat-queue-and-represent-epochs-with-numbers), [D14](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d14-confirm-complete-states-and-trust-the-matching-epoch). |
| 2 | Middle insertion: `git ▏status` + `X` → `git X▏status`. | Shift editable text right. Train insertion separately from end-of-line typing; reject an application that overwrites. | **Simplified.** Primary inserts inside its estimated editable end and overwrites at or beyond it. Trust covers the epoch, without separate training per operation. [D4](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d4-keep-separate-real-and-predicted-editable-ends-in-the-primary-buffer), [D5](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d5-use-local-editing-evidence-instead-of-assuming-an-application-mode). |
| 3 | Alternate right edge: width 4, `abcd▏` + `e` → rows `abcd`, `e▏`. | Calculate the next row but keep it hidden until that row is confirmed. Do not guess an unknown boundary. | **Simplified.** Cursor overflow keeps only the current-row edit and suspends prediction. There is no candidate queue for the next row. [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end), [D10](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d10-use-a-trailing-newline-as-a-transition-marker), [D11](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d11-end-the-epoch-at-a-transition-and-wait-before-predicting-another-line). |
| 4 | Alternate suffix overflow: width 4, `ab▏cd` + `X` → rows `abX▏c`, `d`. | Retain the displaced suffix for a hidden continuation. Wait before further redistribution across rows. | **Simplified.** The candidate truncates the suffix at the screen boundary. Suffix overflow alone does not suspend prediction. Real output remains authoritative. [D10](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d10-use-a-trailing-newline-as-a-transition-marker). |
| 5 | Submit: `echo hi▏` + Enter. | Show the transition at once. Track later input invisibly until confirmation; do not invent command output or the next prompt. | **Simplified.** A trusted primary epoch can display the newline. Further input is sent but creates no predictions during suspension. Alternate Enter is unsupported. [D11](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d11-end-the-epoch-at-a-transition-and-wait-before-predicting-another-line). |
| 6 | Insert a newline: `hello▏` + Shift+Enter in an editor. | Distinguish newline insertion from submission when input reports that intent. Wait when indentation or continuation rules are unknown. | **Gap.** The keyboard adapter notifies V3 as ordinary Enter, including modified Enter. It does not preserve this distinction. |
| 7 | Backspace at the end: `git statx▏` → `git stat▏`. | Delete from the latest predicted text. Protect the prompt; wait if the left boundary is unknown. | **Partial.** Local deletion is predicted, including erased trailing spaces. The primary left boundary is column zero, not the prompt end. [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end), [D8](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d8-make-primitive-edits-explicit-and-bounded), [D15](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d15-interpret-confirmation-according-to-the-buffer-and-transition). |
| 8 | Backspace in the middle: `git X▏status` → `git ▏status`. | Shift editable text left without moving a neighboring panel. Wait before crossing an unknown boundary. | **Partial.** Deletion shifts the tracked suffix left. The alternate region spans the screen row, so panel isolation is missing. [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end), [D8](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d8-make-primitive-edits-explicit-and-bounded). |
| 9a | Backspace across a visual wrap: rows `abcd`, `▏e` → `abc▏e`. | Initially wait before deleting across screen rows. Later support known automatic wraps within one field. | **Simplified.** Primary visual wraps remain one logical line and allow local deletion. Alternate prediction cannot cross a row boundary. [D2](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d2-bound-an-epoch-to-one-logical-line), [D8](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d8-make-primitive-edits-explicit-and-bounded). |
| 9b | Backspace across an explicit newline: `hello↵▏world` → `hello▏world`. | Wait rather than guess line joining, indentation, or continuation prompts. | **Implemented.** Backspace at the tracked start returns no candidate and suspends new predictions. Line joining is outside the chosen scope. [D2](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d2-bound-an-epoch-to-one-logical-line), [D8](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d8-make-primitive-edits-explicit-and-bounded), [D12](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d12-preserve-displayed-predictions-when-an-operation-is-unsupported). |
| 10 | Right-hand panel: insert `X` into `ab▏cd` beside a Files panel. | Change only the field. Preserve its suffix and the panel; wait when field boundaries are unknown. | **Gap.** Alternate uses the terminal width, not an application field boundary. V3 cannot promise that a neighboring panel stays unchanged. [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end). |

#### Paste, navigation, and text input

| ID | Input and example | Source target | Current V3 |
| --- | --- | --- | --- |
| 11a | Short paste: `git ▏` + paste `status` → `git status▏`. | Treat a small single-line paste as one known insertion. Exclude bracketed-paste markers and wait when its context is unknown. | **Gap.** Clipboard paste bypasses V3. Multi-character calculation support does not connect the paste action to prediction. |
| 11b | Large or multiline paste: paste 20 lines. | Send the text without predicting it. Suspend dependent predictions while retaining the existing overlay until reconciliation. | **Gap.** Paste is sent without prediction, but it does not notify V3 to suspend. Existing prediction state can remain active. |
| 12a | Horizontal movement: `git sta▏tus` + Left → `git st▏atus`. | Wait for the new cursor before predicting more text. Keep already shown text until reconciliation. | **Gap.** Arrow encoding bypasses V3. There is no immediate suspension, so later input can use the old predicted cursor. |
| 12b | Vertical movement: Up selects history or moves within an editor. | Suspend predictions, reconcile the returned text and cursor, then validate the new region. | **Gap.** Vertical arrows bypass V3. Changed real output can reset the epoch, but the key itself supplies no invalidation. |
| 12c | Program cursor click: click before `status` in `git status▏`. | Distinguish local selection from movement sent to the program. Suspend only the latter until its cursor is confirmed. | **Gap.** Prompt cursor clicks and mouse reports bypass V3. Local selection has no prediction notification either. |
| 12d | Shell completion: `git che▏` + Tab. | Do not guess a completion or menu. Suspend new predictions until the shell responds. | **Gap.** Tab bypasses V3. Reconciliation handles returned output, but it does not prevent dependent predictions before the response. |
| 12e | IDE completion: accept known text `status`. | Predict a known replacement only when its range and cursor are established. Otherwise wait for reconciliation. | **Partial.** Inline completion calls V3 as typing. Popup completion bypasses it. There is no general prediction event carrying a replacement range. |
| 13 | Shell suggestion: `git sta▏` with grey `tus`; type `t`. | Update accepted input only when the suggestion is identified. Get the new suggestion from the shell; wait when the suffix is ambiguous. | **Simplified.** The editable-end heuristic chooses insertion or overwrite without identifying suggestions or waiting on ambiguity. Reused styles can stay grey until real output. [D4](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d4-keep-separate-real-and-predicted-editable-ends-in-the-primary-buffer), [D5](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d5-use-local-editing-evidence-instead-of-assuming-an-application-mode), [D18](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d18-reuse-existing-styles-without-predicting-application-highlighting). |
| 14 | Bottom of screen: press Enter or type through the right edge. | Show primary Enter and the needed viewport movement. Wait for unknown screen changes caused by longer input. | **Partial.** Primary Enter uses the same prediction at the bottom. Existing scrolling follows document changes; viewport behavior needs a manual check. Alternate scrolling is not predicted. [D2](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d2-bound-an-epoch-to-one-logical-line), [D11](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d11-end-the-epoch-at-a-transition-and-wait-before-predicting-another-line). |
| 15a | Cyrillic: `приве▏` + `т` → `привет▏`. | Predict supported single-cell letters with the same trust rules as Latin text. Preserve the suffix and input styling. | **Partial.** The calculator supports ordinary single-cell Cyrillic without an ASCII-only filter. Suffix handling follows the insertion/overwrite heuristic; styling remains approximate. [D9](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d9-protect-surrogate-pairs-without-claiming-complete-character-width-support), [D18](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d18-reuse-existing-styles-without-predicting-application-highlighting). |
| 15b | Emoji or a composed character: `hi🙂▏` + Backspace → `hi▏`. | Wait when prediction might split a grapheme or use an unknown cell width. | **Partial.** Surrogate checks and code-point deletion exist. V3 does not reject every unsupported width or grapheme edit, and can predict an incorrect result. [D9](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d9-protect-surrogate-pairs-without-claiming-complete-character-width-support). |
| 15c | IME: compose a candidate, then commit it. | Predict only committed text through the common input path, subject to character and region limits. | **Gap.** Committed IME text bypasses V3. Composition text is not predicted, but the required notification after commit is also absent. |

#### Context changes and recovery

| ID | Input and example | Source target | Current V3 |
| --- | --- | --- | --- |
| 16 | Hidden or masked input: `Password:` + synthetic text. | Never display raw input when hidden or masked echo is known. Recheck trust after a context change. | **Gap.** V3 has no echo or password signal. Tentative trust is insufficient when echo changes inside a trusted region; raw predictions can appear temporarily. |
| 17 | Vim mode change: `x` deletes in Normal mode and inserts in Insert mode. | Suspend after Escape, commands, or a mode change. Revalidate ordinary insertion without guessing editor commands. | **Gap.** Escape bypasses V3, and application modes are not tracked. Printable commands can be mistaken for text in a trusted region. |
| 18 | Resize while typing: narrow the terminal window. | Discard predictions based on old geometry and validate a region with the new width. | **Implemented.** Both controllers flush before changed geometry is sent. The next alternate initialization reads the width provider again. [D3](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d3-separate-the-tracked-origin-hard-boundary-and-editable-end), [D19](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d19-recover-through-mismatch-explicit-flush-and-a-bounded-wait). |
| 19 | Unrelated output: update a spinner or print a notification during typing. | Apply output outside the region immediately. Suspend new predictions when a redraw changes the field or cursor; preserve only overlays whose conditions still hold. | **Simplified.** Unmatched tracked changes reset predictions and permit new tentative input, instead of keeping prediction suspended. Unrelated output can retain the overlay. [D19](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d19-recover-through-mismatch-explicit-flush-and-a-bounded-wait). |
| 20 | Mixed edits: `a▏` + `b`, Backspace, `c` → `ac▏`. | Accept a coalesced final state. Resolve repeated-state ambiguity using cursor or further evidence. | **Simplified.** Later candidates can confirm a queue prefix. The first matching text and cursor wins even when a later candidate is identical. [D14](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d14-confirm-complete-states-and-trust-the-matching-epoch). |
| 21a | Switch buffers: start Vim from the shell, then return. | Keep buffer state separate and revalidate after each switch. | **Implemented.** Both controllers flush before the buffer identity changes. The returning buffer starts without inherited trust. [D19](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d19-recover-through-mismatch-explicit-flush-and-a-bounded-wait), [D20](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d20-enable-the-prototype-through-the-existing-registry-mechanism). |
| 21b | Reconnect with pending predictions and restore the screen. | Discard expectations from the old connection. Restore authoritative state and revalidate; delivery alone does not confirm processing. | **Partial.** An initial-state snapshot flushes both controllers before restoration. Transport loss or retry alone has no dedicated V3 invalidation. [D19](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d19-recover-through-mismatch-explicit-flush-and-a-bounded-wait). |
| 22 | Control commands: Ctrl+C, Ctrl+U/W, Delete, or history search. | Do not guess their effects. Suspend new predictions until the program returns current text and cursor. | **Gap.** These input paths do not consistently notify V3. The Delete primitive exists without keyboard integration. |
| 23 | Programmatic input: an IDE feature or plugin sends `git status`. | Notify the predictor for every send. Predict known edits and suspend on unknown actions. | **Gap.** Generic text and byte sends bypass V3. Prediction notifications are attached to selected callers, not the shared send path. |
| 24 | Nested SSH or tmux panes. | Validate the inner application independently. Predict only inside known pane boundaries, and invalidate trust when the pane changes. | **Partial.** Echo-based prediction needs no shell integration. There is no dedicated nested-application or pane identity; alternate bounds still use the full screen width. |

### Diagnostic logging

In the frontend, open **Help | Diagnostic Tools | Debug Log Settings** and add these categories:

```text
#com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOutputModelControllerV3
#com.intellij.terminal.frontend.view.typeahead.v3.PrimaryBufferTypeAheadHandler
#com.intellij.terminal.frontend.view.typeahead.v3.AlternateBufferTypeAheadHandler
```

Read the frontend's `idea.log`.
For console output from a development run, add these frontend VM options instead:

```text
-Didea.log.debug.categories=#com.intellij.terminal.frontend.view.typeahead.v3
-Dintellij.console.log.level=DEBUG
```

The controller identifier separates instances within a process and changes across restarts.
Records show epochs, queue size, the displayed prediction, suspension, operation selection, boundaries, and mismatch reasons.
They omit input text, output text, and hyperlink destinations.
Follow queue insertion, confirmation, display, and reset events.
Scheduling a rollback starts a timer; it does not mean that a rollback occurred.

## Open Questions / Risks

- Unsupported keys do not consistently suspend V3. Modified Enter still reaches the Enter prediction path.
- Delete exists in the operation calculator but has no input integration.
- The primary region starts at column zero, without a prompt boundary. Input during prompt rendering can lose tentative state.
- The editable end is a heuristic. Separate text and cursor events can reject a prediction before the complete state arrives.
- An ordinary confirmation does not release suspension caused by unsupported input, even if the queue becomes empty.
- Surrogate protection does not provide complete grapheme or terminal-cell width support.
- Reused styles can temporarily show grey text. Speculative hyperlinks and semantic movement of styles are not implemented.
- The queue has no explicit size limit. Repeated activity can postpone rollback.
- Broader application eligibility and complete coverage of scrollback trimming, reconnect, and snapshot restoration remain open.

## References

- [Architecture and decisions](../../changes/archive/2026-12-18-typeahead-v3-design/design.md).
- [Controller ownership and activation](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d20-enable-the-prototype-through-the-existing-registry-mechanism).
- [Recovery and geometry changes](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d19-recover-through-mismatch-explicit-flush-and-a-bounded-wait).
- [Primary normalization](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d15-interpret-confirmation-according-to-the-buffer-and-transition)
  and [exact restoration](../../changes/archive/2026-12-18-typeahead-v3-design/design.md#d13-save-the-real-tracked-region-instead-of-duplicating-the-complete-model).

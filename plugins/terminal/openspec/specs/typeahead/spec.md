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
Date: 2026-12-17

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

#### Scenario: The user types a space
- **WHEN** the user types a space and the cursor advances past it
- **THEN** that space remains part of the predicted text and the editable end

#### Scenario: A suffix contains text
- **WHEN** text after the cursor contains spaces followed by a non-space character
- **THEN** prediction retains those spaces and that character

#### Scenario: Enter completes a line with an erased tail
- **WHEN** real output confirms an Enter prediction with trailing spaces beyond the cursor before Enter
- **THEN** matching ignores only those trailing spaces on the completed line

### Requirement: Primary: Rollback retains real trailing spaces

Rollback MUST restore the original real text, cursor, styles, and hyperlinks, including trailing spaces ignored by primary calculations.

#### Scenario: A shown prediction is flushed
- **WHEN** a shown prediction is flushed after real output contains a styled trailing space beyond the cursor
- **THEN** rollback restores that space with its original style and hyperlink

## User Experience

Supported input can appear before its real echo in either buffer.
The registry key remains experimental and defaults to false.

## Error Handling

The existing V3 mismatch and timeout behavior handles predictions that real output does not confirm.

## Testing / Local Run

The existing buffer-switch and resize suites cover the view lifecycle.
There is no permanent test suite for V3 activation and reconciliation.

## Open Questions / Risks

Modified Enter and unsupported key handling remain outside this activation contract.

## References

- [Use one V3 controller for each buffer](../../changes/archive/2026-12-17-typeahead-v3-alternate-buffer/design.md#d1-create-a-fixed-controller-for-each-output-model).
- [Flush before buffer or geometry changes](../../changes/archive/2026-12-17-typeahead-v3-alternate-buffer/design.md#d2-flush-predictions-when-buffer-identity-or-geometry-changes).
- [Ignore primary trailing spaces without changing real snapshots](../../changes/archive/2026-12-17-typeahead-v3-trailing-spaces/design.md).

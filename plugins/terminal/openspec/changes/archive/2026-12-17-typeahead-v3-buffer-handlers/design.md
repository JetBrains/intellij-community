# Buffer handlers own V3 editing rules and prepare model updates

## Context

The V3 controller combines editing rules, speculative state, and document changes.
The handler interface already defines the agreed boundary between these responsibilities.
The refactoring implements that boundary while retaining the existing operation calculator.
The typeahead capability defines activation and isolation across buffers.

## Decisions

### D1. Keep queue management and real state in the controller.

The queue, epoch counters, and real state describe one prediction session.
Keeping them together avoids duplicated confirmation and rollback workflows.
An immutable region describes the tracked text independently of speculative boundaries.
One saved real state retains text, styles, hyperlinks, and cursor information for restoration.
The shown prediction identifier remains in the controller.

### D2. Give each buffer handler its own editing boundaries.

The primary handler chooses Insert or Overwrite using its editable end.
Separate real and predicted ends prevent a confirmed character from moving the predicted end twice.
Real observations update the real end while queued predictions retain their own end.
The real end ignores trailing ASCII spaces after the cursor, so erased cells do not extend the editable input.
Initialization from real content resets the predicted end before a new sequence of calculations.
It reuses the real end only when the line, text, and cursor match the last real observation.
Otherwise, the cursor supplies the initial estimate.
The controller retains same-line real observations after rollback, including unchanged events before the next input.
Their original text, styles, and hyperlinks remain available for exact rollback.
The alternate handler reads the current screen width from its provider when it initializes the hard boundary.
Region tracking starts with input, so prompt output alone does not initialize prediction boundaries.
The initial cursor is a conservative estimate when no earlier real observation is available.

### D3. Prepare one model update without changing the model in a handler.

The result contains a replacement range, text, styles, and final logical cursor.
A shared helper avoids copying coordinate and style calculations between handlers.
The controller retains guarded document writes and the typeahead notification scope on the EDT.
Keeping preparation next to application avoids a stale replacement range.

### D4. Inject a fixed handler for each output model.

Each controller handles one existing output model.
The view supplies the alternate handler with a provider for the current grid width.
The primary handler needs no width provider.
Each handler keeps its boundaries independent of the other buffer.
The alternate editor receives its controller when the editor is first created.

## Alternatives rejected

- **D1:**
  - A second complete output model duplicates storage and output processing for one predicted region.
  - Handler-owned queues duplicate trust and rollback logic across buffers.
- **D2:**
  - One editable end mixes real observations with unconfirmed operations and can retain an incorrect end after rollback.
  - Initializing on every output event couples prediction startup to prompt rendering before the first input.
- **D3:**
  - Handler-owned document writes mix buffer calculations with EDT and completion lookup coordination.
  - Separate copies of range calculations would diverge when style or cursor handling changes.
- **D4:**
  - Changing the handler on each input could mix the boundaries of two independent output models.

## Consequences

The controller retains real state, confirmation, and document writes.
Shared helpers extract the real region and prepare events that preserve predictions or restore real content.
These calculations use the region descriptor instead of buffer flags.
Predicted line transitions continue to suspend further prediction until real output resolves the transition.
The initial soft boundary remains a heuristic when input begins within existing text.
Focused scenarios cover partial confirmation, grey text, surrogate deletion, timeout rollback, and alternate region preservation.

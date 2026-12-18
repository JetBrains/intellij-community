# TypeAhead V3 predicts one logical line and uses real output to establish trust

## Context

A terminal receives keys, but the foreground application decides whether they insert text, replace text, or invoke a command.
Real output can combine several inputs or redraw unrelated content.
V3 therefore predicts one region and keeps enough real state to restore it.

The [Typeahead spec](../../../specs/typeahead/spec.md) owns the activation, isolation, geometry, and trailing-space requirements.
Its Concepts, Testing / Local Run, and Open Questions / Risks sections define terms, diagnostics, and current limits.
The [scenario catalog](../../../specs/typeahead/spec.md#behavior-scenarios) separates source targets, deliberate simplifications, and missing integrations.

| Owner | Responsibility |
| --- | --- |
| Controller | Queue, epochs, confirmation, saved real state, and model writes. |
| Buffer handler | Editing boundaries, operation selection, and preparation of model updates. |
| Operation calculator | Bounded edits without queue or display state. |
| Shared helpers | Region extraction, text replacement, and adjustment of styles and hyperlinks. |
| View and session controller | Controller selection, editor attachment, and invalidation when the terminal context changes. |

The [handler contract](../../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadBufferHandler.kt)
separates calculations from writes to the model.

## Decisions

### D1. Keep one flat queue and represent epochs with numbers.

A flat queue follows input order without another collection for each epoch.
The active epoch, trusted epoch, and displayed prediction identifier answer different questions.
The active epoch also supplies the latest allocated epoch number, so another counter would duplicate state.
One match trusts an epoch, not each operation kind separately.
Separate training for insertion and deletion would add trust states to this model.

### D2. Bound an epoch to one logical line.

Application prompts, scrolling, and multiline reflow cannot be inferred from local input.
One region limits the state that confirmation and rollback must reconcile.
A visual wrap in the primary buffer does not change the logical line.

### D3. Separate the tracked origin, hard boundary, and editable end.

The origin defines coordinates, the alternate hard boundary limits ownership, and the primary editable end estimates accepted input.
These values have different lifetimes and do not determine the same rendering range.
Only the alternate handler receives a width provider.
It reads the current grid width at region initialization because stored text can omit empty cells.
The integration knows terminal width but has no reliable geometry for an application field or pane.
A missing width prevents alternate prediction until a later initialization has valid geometry.

### D4. Keep separate real and predicted editable ends in the primary buffer.

Completion text can extend beyond accepted input, so line length alone is insufficient evidence.
Real observations update the real estimate; queued edits update the predicted estimate.
Separating them prevents confirmation from counting a predicted edit twice.

Initialization starts with eligible input and uses the cursor when no matching observation exists.
It reuses the real estimate only when the line, text, and cursor match the previous observation.
Same-line observations survive rollback so that the next input can reuse this evidence.
Real growth uses both text growth and cursor movement; deletion uses the changed text region and backward cursor movement.

### D5. Use local editing evidence instead of assuming an application mode.

A shell can implement editing through cursor movement and redraws without changing the terminal insertion mode.
The primary estimate therefore selects insertion inside accepted input and replacement at its end.
The alternate handler uses insertion without applying the shell-specific estimate.
Both choices remain hypotheses that real output can reject.

### D6. Calculate one operation through one shared entry point.

A sealed operation type and one calculation context keep eligibility checks and boundaries consistent.
The calculator returns a candidate or an unsupported result.
Queue identifiers, epochs, and trust remain controller responsibilities.

### D7. Reuse the prediction shape as a logical input state.

The first edit needs a starting state even when no prediction is queued.
Using the same shape avoids a baseline queue entry with no corresponding input.
Complete snapshots simplify comparison, at the cost of copying and retaining text.

### D8. Make primitive edits explicit and bounded.

Insert, Overwrite, Backspace, and Delete describe local edits without guessing how another line changes.
Padding can represent omitted spaces before the cursor.
Boundary checks reject unsupported edits rather than joining lines or inventing application reflow.
The input path currently exposes fewer operations than the calculator supports.

### D9. Protect surrogate pairs without claiming complete character-width support.

Isolated UTF-16 surrogates are unsuitable prediction text.
Deletion removes a complete code point; overwrite and truncation replace a retained half with a space.
This keeps the chosen extent without shifting the suffix.
Terminal cell width and grapheme editing still need a separate coordinate model.

### D10. Use a trailing newline as a transition marker.

A final newline represents a transition without constructing the next line.
The stored cursor stays on the source line, which lets the controller suppress the transition without reversing cursor movement.
An alternate suffix that overflows the boundary is discarded.
Only cursor overflow marks a transition.

### D11. End the epoch at a transition and wait before predicting another line.

A transition belongs to the epoch whose line it ends.
Advancing the active epoch and suspending prediction avoids carrying trust into an unknown prompt or row.
Primary Enter keeps the newline.
Alternate overflow keeps the current-row edit but removes the newline, avoiding speculative scrolling and cursor movement.
Input continues to reach the terminal during suspension.
It creates no hidden predictions for the next line while the current transition is pending.

### D12. Preserve displayed predictions when an operation is unsupported.

An unsupported operation does not prove that earlier predictions were wrong.
Suspension preserves their display until real evidence or recovery resolves them.
This reduces flicker while accepting a temporary stale display.
This applies only when an input path notifies the controller and calculation returns no candidate.
Missing input notifications remain integration gaps.

### D13. Save the real tracked region instead of duplicating the complete model.

Only one region can differ from real output, so a second document would duplicate storage and update work.
The saved region includes text, cursor, styles, hyperlinks, and line-boundary information needed for restoration.
The displayed prediction identifier already records whether an overlay exists.

Normalization affects calculation inputs, leaving the snapshot intact.
This preserves style and hyperlink offsets for
[exact rollback](../../../specs/typeahead/spec.md#requirement-primary-rollback-retains-real-trailing-spaces).

### D14. Confirm complete states and trust the matching epoch.

Real output can combine several inputs, so confirmation can match any queued state and remove its prefix.
Comparing the complete tracked text and cursor detects an incorrect suffix that an inserted-character check would miss.
The first matching state keeps repeated-state ambiguity conservative.
Remaining predictions in that epoch can be shown, but they are still unconfirmed.

### D15. Interpret confirmation according to the buffer and transition.

An erased primary cell can remain as a trailing space.
The same normalization for initial predictions, matching, and editable-end calculations prevents those cells from extending accepted input.
The cursor protects typed spaces, and a non-space suffix remains significant.
See [primary trailing spaces](../../../specs/typeahead/spec.md#requirement-primary-trailing-spaces-after-the-cursor-do-not-reject-predictions).

Primary Enter uses the cursor before the transition when normalizing the completed line.
Matching also needs newline evidence and a real cursor on a later line, because command output can already have advanced it.
An event that starts below the region leaves the saved old-line text authoritative.

Alternate comparison pads omitted cells to the hard boundary.
A cursor outside the tracked alternate line invalidates the region rather than extending ownership across a redraw.

### D16. Separate real-state updates from visible event composition.

Confirmation reads the saved real region before a prediction is placed into the visible event.
Otherwise, the controller could confirm its own overlay.
The remaining event content stays real, allowing unrelated output to update while a prediction remains visible.
Shared helpers adjust style and hyperlink ranges after text replacement changes offsets.

### D17. Keep rendering independent of buffer policy.

Handlers determine replacement extents and prepare updates without changing the model or prediction boundaries.
The controller prepares and applies each update on the EDT without an intervening model change.
This keeps document guards and typeahead notifications with the write, and avoids stale replacement ranges.
Shared range helpers prevent primary and alternate calculations from diverging.
A single replacement includes an existing separator when needed, avoiding a duplicate newline or a second document edit.

### D18. Reuse existing styles without predicting application highlighting.

Input text does not determine the application's highlighting.
Reusing clipped styles provides continuity without another prediction system.
Styles and hyperlinks therefore do not establish trust.
A prediction can briefly inherit a grey style before real output supplies another style.
The speculative region does not reconstruct hyperlinks; the saved real region retains them for restoration.

### D19. Recover through mismatch, explicit flush, and a bounded wait.

One recovery path restores real content and resets prediction state.
An unchanged tracked state can leave predictions pending while unrelated output proceeds.
An inactivity timer handles an application that stops providing useful confirmation.
The supplied controller scope owns the timer; reset cancels it, and restoration runs on the EDT.

Buffer switches and changed geometry invalidate predictions before later work uses the new context.
The session controller flushes both controllers in event order, and the view flushes them before sending a resize.
The next input initializes the alternate boundary from the current width.
An initial-state snapshot also flushes both controllers before replacing their models, because old predictions describe the previous model state.
See [buffer isolation](../../../specs/typeahead/spec.md#requirement-isolation-buffers-keep-independent-prediction-state)
and [geometry](../../../specs/typeahead/spec.md#requirement-geometry-a-resize-clears-pending-predictions).

### D20. Enable the prototype through the existing registry mechanism.

The existing selection point connects input, output, and controller lifetime.
Each output model gets a fixed controller and handler.
The alternate controller exists before its lazy editor.
The lazy alternate editor receives that same controller, so early output and later input share one prediction state.
See [activation](../../../specs/typeahead/spec.md#requirement-activation-v3-serves-both-buffers-when-selected).

The registry selects V3 without bypassing its runtime eligibility check.
Keeping the V2 and V3 checks separate allows their operating conditions to evolve independently.

## Alternatives rejected

- **D1:**
  - Epoch objects with separate queues duplicate ownership and complicate confirmation across collections.
- **D2:**
  - Predicting later lines requires application layout and scroll information that the input does not provide.
- **D3:**
  - A permanent map of typing areas needs a coordinate lifetime across scrolling and redraws.
  - A fixed constructor width becomes stale after resize; text length cannot recover omitted screen cells.
  - A nullable controller width duplicates the boundary that the handler already returns.
- **D4:**
  - One editable end mixes confirmed observations and queued edits.
  - Text growth alone accepts unrelated output; cursor movement alone misses edits.
  - Initialization on every output event couples prediction startup to prompt rendering.
- **D5:**
  - Always inserting retains unwanted completion text; always overwriting can destroy accepted input.
  - Terminal mode flags do not describe every foreground application's editor.
- **D6:**
  - Separate eligibility checks for each operation can disagree about the same boundary.
- **D7:**
  - Edit deltas need replay to reconstruct candidate states for comparison.
- **D8:**
  - Rejecting every cursor beyond stored text loses valid states with omitted trailing spaces.
- **D9:**
  - Removing an entire overwritten pair shifts the suffix and changes the extent of the edit.
- **D10:**
  - Multiple line results introduce ownership for content that this predictor cannot infer.
- **D11:**
  - Discarding an entire overflow loses its predictable current-row edit.
  - Trusting the next epoch reuses evidence from a different line.
- **D12:**
  - Immediate rollback on an unknown operation removes plausible text without evidence.
- **D13:**
  - A plain prediction cannot restore styles, hyperlinks, or whether the real line existed.
  - Trimming the saved snapshot loses original text and can invalidate metadata offsets.
- **D14:**
  - Matching only the queue head rejects coalesced output.
  - Choosing the latest repeated state needs a stronger ambiguity policy.
- **D15:**
  - Trimming all whitespace changes more than ASCII spaces; trimming before the cursor removes accepted input.
  - Exact next-line cursor equality rejects valid command progress.
- **D16:**
  - Dropping a real event freezes unrelated output; applying it unchanged repeatedly removes the overlay.
- **D17:**
  - Handler-owned model writes split document guards and notification ownership.
  - A replacement-end field on every prediction duplicates the handler's boundary.
- **D18:**
  - Treating style changes as mismatches confuses highlighting with text correctness.
- **D19:**
  - A flush in an editor switch listener can run after output for the new buffer.
  - A separate resize callback duplicates invalidation already handled by the view.
  - A timer for every prediction adds lifetime state without improving the current inactivity policy.
- **D20:**
  - Creating the controller with the lazy editor misses earlier output.
  - Sharing a controller or changing its handler mixes the two models' queues and trust.
  - Enabling V3 by default exposes unresolved input and lifecycle behavior to normal use.

## Consequences

The controller owns confirmation and restoration once; handlers specialize editing boundaries and prepare display updates.
A matching state grants permission to display later predictions, not proof that those predictions are correct.
A new line starts without inherited trust.

For N queued predictions of length L, retained text and a confirmation scan can reach O(N × L).
Large output events also require text and metadata transformations.
The queue has no explicit size limit, and repeated activity can postpone the inactivity timer.
The spec lists the remaining integration limits and the validation needed before wider use.

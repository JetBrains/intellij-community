# TypeAhead V3 predicts one logical line and uses real output to establish trust

## Context

### Purpose and document status

TypeAhead V3 reduces the visible delay between a key press and the terminal response.
It predicts local edits while the terminal continues to process the real input.
Real terminal output remains authoritative.

This document records the accepted architecture, its reasons, its alternatives, and the limits of the current prototype.
It separates implemented behavior from intended behavior that still needs integration.
It introduces no new runtime behavior.

This document describes the prototype without introducing a formal typeahead capability spec.
The Terminal OpenSpec root and documentation gate validate its change metadata.

### Problem

A terminal receives keys, but the foreground application decides what those keys mean.
The same printable input can insert text, replace text, invoke a command, or trigger a screen redraw.
Enter can submit a command, split an input, accept a completion, or invoke an application action.

Terminal mode information does not fully describe the editing behavior of shells and applications.
Screen updates can combine several input events or change unrelated content.
The predictor therefore needs bounded speculation and a reliable path back to real output.

The design favors predictable ownership and recovery over broad emulation of application behavior.

### Scope

The current integration selects V3 for both buffers through an experimental registry key.
Each buffer has its own controller, handler, and prediction state.

The current input path connects printable input, Backspace, and Enter.
The operation layer also supports Delete, but the input path does not yet invoke it.
Navigation, application shortcuts, and general escape sequences remain outside the implemented prediction vocabulary.

### Terms

| Term | Meaning |
| --- | --- |
| Prediction | A complete candidate state for one tracked line or line region, including a cursor position. |
| Epoch | A monotonically increasing number that groups predictions under one trust decision. |
| Tentative epoch | An epoch with no matching real state yet. Its predictions remain hidden. |
| Trusted epoch | An epoch with at least one prediction that matched real output. Remaining predictions can be shown. |
| Confirmation | A real state matches a queued prediction. The matched queue prefix can be removed. |
| Mismatch | The tracked real state changes without matching a queued prediction. |
| Suspension | Prediction stops while input still reaches the terminal and real updates still arrive. |
| Start position | The origin of the tracked text and the lower bound for supported local edits. |
| Hard right border | The exclusive limit of the tracked region in the alternate buffer. |
| Editable end offset | An estimate of significant editable text, relative to the start position, in the primary buffer. |
| Real line state | The latest authoritative state of the tracked region, retained independently of the visible prediction. |

An epoch number expresses trust, not a count of confirmed key events.
A trusted epoch can still contain predictions that later fail.

A logical line can occupy several screen rows in the primary buffer.
A visual wrap does not by itself create a new logical line or a new epoch.

### Architecture and existing owners

| Owner | Responsibility | Activation |
| --- | --- | --- |
| `TerminalKeyEventsHandlerImpl` | Classify supported input and notify typeahead while forwarding real input. | Installed for both editors. |
| `TerminalTypeAheadOperations` | Calculate one candidate state from one operation. | Called by the buffer handlers. |
| `TerminalTypeAheadPrediction` | Carry text, positions, an identifier, and an epoch number. | Used by the operation layer and queue. |
| `TerminalTypeAheadOutputModelControllerV3` | Own the queue, trust, real state, document writes, confirmation, and rollback. | Selected by `terminal.type.ahead.v3`. |
| `PrimaryBufferTypeAheadHandler` | Own real and predicted editable ends, select operations, and prepare model updates. | Supplied by the primary view. |
| `AlternateBufferTypeAheadHandler` | Own the hard border, calculate bounded operations, and prepare model updates. | Supplied by the alternate controller when V3 is selected. |
| `TerminalTypeAheadUtils` | Prepare replacements and transform event text, styles, and hyperlinks. | Called by the controller and handlers. |
| `MutableTerminalOutputModel` | Store the document, cursor, styles, and hyperlinks shown by the editor. | Existing terminal model. |
| `TerminalViewImpl` | Select the controller and connect it to the editor. | At creation of a terminal view. |

```mermaid
flowchart LR
  K[Input] --> I[Existing terminal input path]
  I --> T[Terminal and foreground application]
  K --> C[V3 controller]
  C --> H[Buffer handler]
  H --> O[Operation calculation]
  O --> H
  H --> C
  C --> Q[Flat prediction queue]
  Q --> C
  T --> R[Real output events]
  R --> C
  C --> S[Saved real line state]
  S --> C
  C --> M[Visible output model]
```

The diagram shows responsibilities, not a promise about the order of every keyboard callback.
Prediction never consumes input in place of sending it to the terminal.

### Implementation references

- [Controller](../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadOutputModelControllerV3.kt)
- [Operations](../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadOperations.kt)
- [Prediction](../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadPrediction.kt)
- [Event and range utilities](../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/v3/TerminalTypeAheadUtils.kt)
- [Input integration](../../../frontend/src/com/intellij/terminal/frontend/view/impl/TerminalKeyEventsHandlerImpl.kt)
- [View integration](../../../frontend/src/com/intellij/terminal/frontend/view/impl/TerminalViewImpl.kt)
- [V2 reference](../../../frontend/src/com/intellij/terminal/frontend/view/typeahead/TerminalTypeAheadOutputModelControllerV2.kt)
- [Registry declaration](../../../resources/META-INF/terminal.xml)

## Decisions

### D1: Keep one flat queue and represent epochs with numbers

**Choice.** The controller owns one ordered queue of predictions.
Each queued prediction has a unique increasing identifier and an epoch number.
Only the active epoch accepts new predictions.
The active epoch number never moves backward.

The controller keeps separate values for the active epoch, the last trusted epoch, and the last displayed prediction.
These values answer different questions: where to append, what can be shown, and what is already shown.

**Reason.** A flat queue follows the order of input without a second hierarchy of epoch containers.
The active epoch number also acts as the latest allocated epoch number.
There is no need for another counter with the same meaning.

**Tradeoff.** The controller now owns the invariants that an epoch object could otherwise encapsulate.
Removing epoch objects reduces structural overhead, but each prediction still owns a text snapshot.
No measured allocation improvement is claimed.

**Alternatives rejected.** Separate epoch objects duplicate queue ownership and make confirmation span two collections.
Separate active and latest epoch counters duplicate state because predictions never return to an older epoch.
One confirmed epoch counter alone cannot identify the confirmed prefix within a still-active epoch.

### D2: Bound an epoch to one logical line

**Choice.** An epoch describes edits within one logical line.
A line can have several successive epochs after a reset or another loss of trust.
The design permits only one visible predicted region at a time.
An optional trailing newline is the one exception that also changes the following document boundary.

**Reason.** Editing across lines depends on application layout, continuation prompts, scroll operations, and content below the cursor.
Those effects cannot be inferred reliably from printable input alone.

**Tradeoff.** The predictor cannot hide all latency during multiline input.
It does not retain editing knowledge for every line that the user revisits.

**Alternatives rejected.** Multiline epochs make rollback and confirmation depend on several changing lines.
Predicting application reflow in Vim or another full-screen editor requires a substantially richer model.
Retaining a permanent map of line regions needs rules for scrolling, redraws, buffer changes, and stale coordinates.

### D3: Separate the tracked origin, hard boundary, and editable end

**Choice.** The start position anchors the tracked text.
The alternate buffer uses a known hard right border.
The primary buffer uses an editable end offset to choose insertion or replacement.
The editable end does not define the replacement range used for rendering.

**Reason.** These values solve different problems.
The origin defines coordinates, the hard border limits ownership, and the editable end estimates which text belongs to user editing.

**Tradeoff.** The current primary implementation starts at column zero and includes the whole logical line.
It does not establish a prompt boundary from the first confirmed character.
Thus, the origin is not yet a reliable boundary between the prompt and editable input.

**Alternatives rejected.** Treating the first confirmed character as a permanent left border fails when input precedes the prompt or editing revisits existing text.
A single soft flag cannot represent both the start and the extent of an editable region.
Storing a separate typing-area object for each epoch retains information beyond the period in which it is trusted.

### D4: Keep one editable end offset in the primary buffer

**Choice.** The primary handler keeps separate editable end offsets for real and predicted state.
Real observations update the real estimate without advancing the speculative estimate twice.
The estimate starts at the cursor when no earlier estimate exists.
Region initialization starts with the first eligible input.
Reinitialization reuses the real estimate when the line, real text, and cursor match the last observation.
The controller retains same-line observations after rollback until the region disappears or the cursor leaves it.

For real growth, the estimate uses the smaller of text growth and forward cursor movement.
The cursor provides a lower bound for the estimate.
For real deletion, the estimate uses the changed text region and any backward cursor movement.
These calculations ignore trailing ASCII spaces after each observation's cursor.
The saved real text stays intact for rollback.
Predicted insertions and deletions adjust the estimate by the actual edit size.

**Reason.** Shell completion text can extend beyond the cursor without belonging to the accepted input.
Counting every visible character as editable would insert before that suffix when replacement is more plausible.

**Tradeoff.** The estimate is a heuristic.
It does not prove that a suffix is a completion or that the shell uses a particular editing mode.
Separate text and cursor events can provide less evidence than one combined event.
The implementation recalculates the estimate for each observed update.

**Alternatives rejected.** Using the complete line length treats all completion text as accepted input.
Using only cursor movement misses edits that change text without the same cursor displacement.
Using only text growth accepts unrelated output as editable input.
Applying the same heuristic to the alternate buffer adds an assumption that is not established for its applications.

### D5: Use local editing evidence instead of assuming an application mode

**Choice.** In the primary buffer, typing inside the editable region selects Insert.
Typing at or beyond the editable end selects Overwrite.
Typing at or beyond the stored text also selects Overwrite.
The alternate operation path currently selects Insert without the primary heuristic.

**Reason.** The terminal insertion mode does not describe every shell or application editor.
The sequences `CSI 4 h` and `CSI 4 l` select terminal insert and replace modes, respectively.
An application can implement editing by moving the cursor and redrawing text.
The current design does not establish a shell integration signal as an authoritative editing-mode source.

**Tradeoff.** The chosen operation can disagree with the application.
Confirmation and rollback contain that disagreement.
Alternate-buffer Insert is a limited assumption, not universal knowledge about full-screen applications.

**Alternatives rejected.** Always inserting can preserve an unwanted completion suffix.
Always overwriting destroys plausible input when the user edits inside accepted text.
Treating a terminal mode flag as a universal application contract gives false confidence.

### D6: Calculate one operation through one shared entry point

**Choice.** A sealed operation type represents Insert, Overwrite, Backspace, or Delete.
One operation object represents one supported edit.
The operation class holds the input state and boundaries, then applies common eligibility checks once.
It returns a candidate state or `null` for an unsupported edit.

The operation layer does not own queue identifiers, epoch changes, trust, or rendering.
The controller assigns queue metadata after calculation.

**Reason.** Common checks belong at a shared entry point.
Capturing the state in the operation class avoids passing the same arguments through several helpers.
The sealed type makes operation dispatch explicit.

**Tradeoff.** The current representation creates an operation context and candidate snapshots.
The sealed type improves dispatch clarity but does not itself enforce every event-classification rule.

**Alternatives rejected.** Repeating eligibility checks in each operation invites inconsistent boundaries.
A general helper with many parameters obscures which values form one calculation context.
A pipeline of several operations per event adds composition semantics that the current input vocabulary does not need.

### D7: Reuse the prediction shape as a logical input state

**Choice.** A prediction carries the tracked text, its origin, a cursor position, an identifier, and an epoch number.
The latest queued state is the input for the next operation when it belongs to the active line and epoch.
Otherwise, the controller reads a state from the real output model.

**Reason.** The first operation also needs a starting state when the queue is empty.
Reading that state does not create a confirmed input event.
The initial identifier therefore remains distinct from positive identifiers assigned to queued predictions.

**Tradeoff.** One data shape serves both a calculation input and a queued candidate.
Its metadata has meaning only after the controller queues it.
Complete snapshots simplify direct comparison but copy more text than edit deltas.
Edit deltas could reduce retained text, but they would require replay to reconstruct candidate states.

**Alternatives rejected.** Creating a baseline queue entry would introduce a prediction without a corresponding input.
Storing an initialization object inside an epoch would restore an object hierarchy that the flat queue removes.

### D8: Make primitive edits explicit and bounded

**Choice.** Insert preserves the suffix and inserts the input at the cursor.
Overwrite replaces existing text and appends any excess input.
Both accept multiple printable characters and reject ISO control characters.

Backspace removes the previous code point and moves the cursor backward.
At the tracked start, Backspace returns `null`.
Delete removes the next code point and leaves the cursor in place.
At or beyond the stored text end, Delete returns `null`.

Missing spaces before a cursor can be reconstructed by padding the stored text.
This supports a document whose trailing spaces were trimmed.
Growth calculations use a wider integer before converting to the cursor column type.

**Reason.** Each primitive models one local edit without inventing behavior on another line.
A shared result builder centralizes truncation and the transition marker.

**Tradeoff.** Primitive validity does not prove that the foreground application interprets the key in the same way.
Deletion before the tracked start and deletion into the next line remain unsupported.

**Alternatives rejected.** Joining lines during Backspace or Delete crosses the known region.
Rejecting every cursor beyond the stored text would reject valid trimmed-space states.
Many tiny wrappers around copies and arithmetic obscure the sequence without adding a useful boundary.

### D9: Protect surrogate pairs without claiming complete character-width support

**Choice.** An operation rejects a cursor positioned inside a UTF-16 surrogate pair.
Backspace and Delete remove a complete code point.
If overwrite leaves half a surrogate pair, the remaining half becomes a space.
If truncation splits a surrogate pair, the retained half becomes a space.

**Reason.** A string fragment with an isolated surrogate is an unsuitable prediction.
A space retains the chosen extent when an edit cuts a pair at its boundary.

**Tradeoff.** UTF-16 length, terminal cell width, and grapheme length are different quantities.
The current arithmetic does not fully model combining marks, emoji sequences, or wide CJK characters.
The replacement-space policy can still produce a mismatch with the real terminal.

**Alternatives rejected.** Keeping an isolated surrogate produces invalid text fragments.
Removing the complete overwritten pair and shifting the suffix changes the extent of an overwrite operation.
Returning `null` for every split at the replacement end is more conservative but rejects the accepted replacement-space heuristic.
A complete terminal width model is deferred until the coordinate contract is defined.

### D10: Use a trailing newline as a transition marker

**Choice.** A candidate contains at most one newline, at its end.
The retained text describes the old line.
The stored cursor remains on that line before the transition.
The controller decides whether the newline reaches the queue and visible model.

For primary Enter, the primary handler appends a newline to the line state.
Primary visual wrapping remains the document renderer's responsibility.
For alternate overflow, the operation truncates the result at the hard border.
It marks a transition only when the predicted cursor reaches that border.

Overflowing suffix text is discarded even when the cursor remains on the current line.
That suffix alone does not end the epoch.

**Reason.** The newline expresses a transition without constructing a second line state.
Keeping the stored cursor on the source line preserves a simple operation result.

**Tradeoff.** The stored cursor is not the final displayed cursor when the text ends with a newline.
Every consumer of that marker needs the same interpretation.

**Alternatives rejected.** Arbitrary multiline results need parsing, state ownership for following lines, and more complex confirmation.
Returning an array of line predictions adds structure for content that the current design intentionally discards.
Moving the operation cursor to the next line would require reversing that move when the controller suppresses the transition.

### D11: End the epoch at a transition and wait before predicting another line

**Choice.** A transition candidate belongs to the epoch of the line it ends.
The controller then advances the active epoch. The primary handler clears its predicted editable end for Enter.
It suspends further prediction while waiting for real output.

In the primary buffer, the queued candidate retains the newline.
In the alternate buffer, the controller removes the newline and keeps the predicted current-line text.
The alternate display therefore does not predict cursor movement, screen scrolling, or application reflow.

**Reason.** A trusted line can display its final edit without granting trust to an unknown next line.
Retaining the current-line result avoids throwing away a useful edit merely because the cursor reaches a boundary.

**Tradeoff.** Fast input after Enter still reaches the terminal, but V3 does not predict it during the suspension.
There is no queue of tentative predictions for the following line in the current implementation.

**Alternatives rejected.** Returning `null` for the whole overflow loses the predictable part of the edit.
Immediately predicting the next line guesses its prompt, origin, content, and scroll effects.
Automatically trusting the next epoch carries evidence beyond the line that supplied it.

### D12: Preserve displayed predictions when an operation is unsupported

**Choice.** A `null` operation result suspends further prediction.
Already displayed predictions remain while the controller waits for real evidence or timeout.
Real input and output processing continue.

**Reason.** An unsupported key does not prove that earlier predictions were wrong.
Immediate removal would cause visible flicker without new evidence.

**Tradeoff.** A stale prediction can remain visible temporarily.
The input adapter still needs a complete policy for notifying V3 about unsupported keys.
Not every unsupported keyboard action currently reaches this suspension path.

**Alternatives rejected.** Immediate rollback on every unknown operation discards plausible visible text.
Continuing prediction after an unknown operation assumes an application state that the predictor no longer knows.
Stopping terminal input would change application behavior and is outside typeahead's responsibility.

### D13: Save the real tracked region instead of duplicating the complete model

**Choice.** The controller retains one real line state beside the visible model.
It contains region boundaries, text, cursor, styles, hyperlinks, line-presence information, and newline information.
The primary handler keeps the real editable end estimate.
The controller uses the shown prediction identifier instead of a second display flag in the saved state.

**Reason.** Only one region can differ speculatively from real output.
Unrelated content can flow directly into the visible model.
The saved region contains enough information to restore that divergence, including a speculative newline.

**Tradeoff.** Event composition and restoration need careful range handling.
A line removal or coordinate invalidation can make the saved origin unusable.
The representation is more compact than a second document but has more local reconciliation logic.

**Alternatives rejected.** A complete `realOutputModel` simplifies replay but duplicates the document and update work.
Using `Prediction` as the complete real-state object omits styles, hyperlinks, line presence, and restoration metadata.
A queue of two real line states anticipates prediction across a boundary that the current design does not perform.

### D14: Confirm complete states and trust the matching epoch

**Choice.** Confirmation searches the queue in order and stops at the first matching state.
An ordinary match compares the tracked origin, complete tracked text, and exact cursor position.
Styles and hyperlinks do not participate in confirmation.

The controller removes all predictions through the matching identifier.
It advances the trusted epoch number to the matching epoch.
Later predictions from that epoch become eligible for display.

**Reason.** Real output can combine several key presses into one update.
Matching a later state confirms the queue prefix without requiring an update for each input event.
Comparing the complete region detects both missing and unexpected text.

**Tradeoff.** Matching state does not prove the causal history of every key.
Repeated states can match an earlier candidate, leaving more entries pending.
The first-match rule deliberately favors a simple confirmation contract.

**Alternatives rejected.** Substring or inserted-character checks can accept a state with an incorrect suffix.
Confirming only the queue head fails when the terminal coalesces updates.
Using the latest match can consume more repeated states but requires a stronger ambiguity policy.
Including styles would reject valid text predictions when the application changes highlighting.

### D15: Interpret confirmation according to the buffer and transition

**Choice.** Primary text comparison uses the complete tracked logical-line text.
It ignores trailing ASCII spaces after the relevant cursor and retains spaces before that cursor.
Initial primary predictions use the same normalized text.
Alternate comparison pads both values to the hard boundary before comparison.
The padding normalizes omitted trailing spaces.

For a primary candidate ending in a newline, confirmation compares the old line without that newline.
The candidate cursor before the transition limits trailing-space normalization on that line.
It also checks real newline evidence and a real cursor on a later line.
It does not require the cursor at the first column of the immediately following line.

For the alternate path, a cursor outside the tracked line invalidates the prediction region.
The controller then accepts real output through rollback and reset.

**Reason.** A submitted command can already have printed output before the frontend receives its update.
Exact next-line cursor equality would reject that valid progress.
Alternate screen navigation does not imply that the old region remains a stable editing context.

**Tradeoff.** Primary transition matching is weaker than ordinary cursor matching.
An update that starts below the tracked line can only reuse the saved old-line text.
This depends on the event contract that content before the event start remains unchanged.

**Alternatives rejected.** Automatically confirming every previous line grants trust without a matching state.
Following every line in a screen redraw expands the ownership scope beyond the active region.
Requiring exact next-line coordinates confuses command progress with prediction failure.

### D16: Separate real-state updates from visible event composition

**Choice.** An output event first updates the saved real region and drives confirmation.
If a trusted prediction remains, the controller replaces the overlapping event region with that prediction for display.
The rest of the real event stays authoritative.

Utilities replace text and relocate style and hyperlink ranges when lengths change.
The controller retains navigation decisions, tracked-region selection, and application to the model.
An event starting below the region can still update unrelated content while preserving the displayed cursor.

**Reason.** Alternate updates can redraw the full screen while the user edits one region.
Trimmed spaces mean a fixed screen width does not imply a fixed document offset.
Replacing event text therefore needs offset adjustment for data after the replacement.

**Tradeoff.** The composed event represents the display, not the authoritative terminal state.
Confirmation always uses the saved real state to avoid confirming a prediction against itself.
Range conversion remains a substantial source of edge cases.

**Alternatives rejected.** Dropping the whole real event would freeze unrelated output.
Blindly applying the whole event would repeatedly erase a valid prediction.
Splicing text without relocating ranges corrupts styling and hyperlinks after a changed-length region.
Moving rendering policy into generic utilities would hide controller state decisions inside low-level transformations.

### D17: Keep rendering independent of buffer policy

**Choice.** The buffer handler prepares a model update before the controller applies a prediction.
Primary replacement extends to the logical line end.
Alternate replacement extends to the hard right border, clamped to existing content.
The prediction contains no separate replacement-end column.

The renderer applies the supplied text, including a trailing newline when present.
If an existing separator belongs to the replacement, the range includes it to avoid adding another separator.
After a newline, the displayed cursor moves to the start of the next line.
Otherwise, it uses the stored prediction cursor.

**Reason.** Buffer policy determines the replacement extent.
The model operation only needs a replacement range, text, and the agreed cursor convention.
Keeping the newline in the replacement makes the document edit coherent.

**Tradeoff.** Correct replacement extents depend on valid line coordinates and the handler's boundary policy.
The renderer cannot reconstruct lost application semantics.

**Alternatives rejected.** A replacement-end field on every prediction duplicates a range derived from buffer policy.
Stripping a newline and separately appending one creates two edits for one logical transition.
Leaving the displayed cursor before an applied newline disagrees with the visible transition.

### D18: Reuse existing styles without predicting application highlighting

**Choice.** Displayed predictions reuse existing styles clipped to the replacement extent.
Real events update the saved styles and hyperlinks for restoration.
Text and cursor alone establish trust.

**Reason.** A text edit does not determine the application's highlighting decision.
Retaining available styles provides continuity without a second prediction system for formatting.

**Tradeoff.** Retained style offsets do not semantically follow every inserted or deleted character.
New text can lack an inherited style, and shown text can temporarily retain an older style.
The current prediction overlay does not reconstruct hyperlinks inside the speculative region.
Ranges outside that region remain adjusted with the real event.

**Alternatives rejected.** Predicting semantic styles couples typeahead to shell and application highlighting rules.
Treating style changes as mismatches conflates presentation with editing correctness.
Discarding all real style and hyperlink data would prevent faithful rollback.

### D19: Recover through mismatch, explicit flush, and a bounded wait

**Choice.** A changed real state without a matching prediction triggers rollback and queue reset.
An unchanged tracked text and cursor can leave predictions pending while unrelated updates continue.
Removal of the tracked line invalidates the saved region.

An explicit pending-update flush restores the saved real region and resets prediction state.
A timer uses the same restoration path when predictions remain queued.
The current delay is 500 milliseconds.
New predictions and processed updates reschedule that timer.
The timer runs in the controller's supplied coroutine scope and restores the model on the EDT.
Reset cancels the pending timer, and cancellation of the owning scope stops its coroutine.

**Reason.** The controller needs one recovery path for failed speculation and abandoned confirmation.
The timer bounds waiting when the application provides no useful response after the latest scheduling point.

**Tradeoff.** The timer measures inactivity since rescheduling, not the age of the oldest prediction.
Continuous updates can postpone rollback.
The delay does not adapt to network latency.
Reset advances the active epoch while leaving the trusted epoch behind it.

**Alternatives rejected.** Waiting indefinitely can leave stale text visible after a lost or unsupported response.
Immediate rollback for unchanged-region updates causes unnecessary flicker.
Separate timers for every prediction add lifecycle state that the first implementation does not need.

### D20: Enable the prototype through the existing registry mechanism

**Choice.** The registry key `terminal.type.ahead.v3` selects V3 when the two buffer controllers are created.
The key defaults to false.
An enabled key selects V3 for both local and remote terminals.
The disabled path keeps the plain primary controller locally and V2 remotely.
The alternate controller stays plain when V3 is disabled.
The alternate editor remains lazy and receives its existing controller when first created.
The alternate handler reads the current grid width through its provider when it initializes a region.
The primary handler needs no width provider.
Buffer switches and changed geometry flush both controllers before further output uses the new context.

V3 checks prediction eligibility in its own private `isTypeAheadEnabled` method before typing and Backspace.
The check uses only the application mode and the existing `enableInMonolith` flag.
Monolith prediction requires the explicit constructor override `enableInMonolith = true`, which defaults to false.
The registry key selects the implementation without bypassing this check.
V3 does not receive shell integration or inspect command blocks for eligibility.
Real output processing, confirmation, and rollback remain independent of eligibility for new predictions.

**Reason.** The existing selection point connects input, output updates, and controller lifetime without adding another integration layer.
The registry permits split-mode experiments, and the constructor override permits controlled local tests.
V2 and V3 retain separate eligibility methods because their operating conditions can evolve independently.

**Tradeoff.** A key change affects newly created terminal views.
The lightweight V3 check does not include V2's advanced setting or shell command restrictions.
Further operating conditions remain a separate V3 decision.

**Alternatives rejected.** Replacing V2 by default exposes unfinished input and lifecycle behavior to normal use.
Adding a separate user setting duplicates the experimental registry switch.
A shared eligibility function would couple policies that the two implementations may change independently.

## Alternatives rejected

Each decision keeps its alternatives beside its rationale.
This index separates exclusions from work that remains open.

| Alternative | Disposition | Decision |
| --- | --- | --- |
| Epoch objects with independent queues | Rejected for the current ownership model. | [D1](#d1-keep-one-flat-queue-and-represent-epochs-with-numbers) |
| Multiline prediction and application reflow | Outside the current prediction scope. | [D2](#d2-bound-an-epoch-to-one-logical-line) |
| A persistent collection of typing areas | Rejected without a coordinate-lifetime contract. | [D3](#d3-separate-the-tracked-origin-hard-boundary-and-editable-end) |
| Universal editing mode from terminal flags | Rejected as insufficient application evidence. | [D5](#d5-use-local-editing-evidence-instead-of-assuming-an-application-mode) |
| General multiline parsing and arrays of results | Rejected for the single-line operation contract. | [D10](#d10-use-a-trailing-newline-as-a-transition-marker) |
| Tentative prediction on the next line | Deferred; the prototype waits at the transition. | [D11](#d11-end-the-epoch-at-a-transition-and-wait-before-predicting-another-line) |
| Immediate rollback on unknown input | Rejected as the default response. | [D12](#d12-preserve-displayed-predictions-when-an-operation-is-unsupported) |
| A complete duplicate output model | Rejected for the current one-region scope. | [D13](#d13-save-the-real-tracked-region-instead-of-duplicating-the-complete-model) |
| Automatic trust for skipped previous lines | Rejected without matching evidence. | [D15](#d15-interpret-confirmation-according-to-the-buffer-and-transition) |
| Semantic prediction of styles | Deferred; existing styles provide a limited approximation. | [D18](#d18-reuse-existing-styles-without-predicting-application-highlighting) |
| Full character-width and grapheme support | Deferred pending a precise coordinate model. | [D9](#d9-protect-surrogate-pairs-without-claiming-complete-character-width-support) |

## Consequences

### State progression

| Situation | Queue and trust | Visible result |
| --- | --- | --- |
| First input in a new epoch | Candidate enters a tentative epoch. | Real output remains visible. |
| Real state matches a candidate | Remove its queue prefix and trust its epoch. | Show the latest eligible remaining candidate. |
| More input in that trusted epoch | Append another candidate. | Show it immediately when supported. |
| Unsupported operation | Suspend prediction and keep the queue. | Preserve any shown candidate while waiting. |
| Real update changes only unrelated content | Keep pending candidates if the tracked state is unchanged. | Apply unrelated real content. |
| Confirmed primary transition | Remove the transition candidate and release suspension. | The new epoch starts without inherited trust. |
| Mismatch or timeout | Restore real content, clear the queue, and advance the epoch. | Real text and cursor become visible. |

### Example: an update confirms several inputs

The cursor marker `|` below is explanatory and is not part of the document.

```text
Tentative epoch 1:
  P1: a|
  P2: ab|
  P3: abc|

Real update: ab|

Result:
  P1 and P2 leave the queue.
  Epoch 1 becomes trusted.
  P3 remains pending and can display abc|.
```

P3 has permission to display, but its text is not yet confirmed.
A later real state can still reject it.

### Example: Enter does not predict the next prompt

```text
Trusted epoch 1:
  P4: echo hello\n

Active epoch becomes 2.
Prediction pauses.
Input continues to reach the terminal.

Real output confirms the old line and a cursor on a later line.
P4 leaves the queue.
Prediction resumes in epoch 2, which remains tentative.
```

The design does not construct an empty prompt or guess where subsequent command input starts.

### Example: real output changes below a prediction

```text
Saved real line: abc
Shown prediction: abcd

Incoming content:
  abc
  10:15

Display while confirmation remains pending:
  abcd
  10:15
```

This example assumes the real tracked text and cursor remain unchanged.
The real line stays `abc` in the saved state.
The displayed event uses `abcd` and adjusts ranges after that replacement.
If real text changes to an unmatched value, the controller displays that real value instead.

### Cost model

For a line of length L and N pending predictions, complete text snapshots can retain roughly O(N × L) text.
An operation can copy O(L) text through padding, insertion, deletion, or truncation.
Confirmation can compare up to N candidate states and therefore reach O(N × L) work.
Cursor checks can reject candidates before their text comparison.

Event composition also processes the event text and its style and hyperlink ranges.
Large redraw events can cost more than the tracked-line calculation.
The single-region design bounds speculative ownership, but it does not bound the size of every incoming event.

The current queue has no explicit count or memory limit.
The inactivity timer is not a strict memory bound during continuous input or updates.
These costs need measurement before optimization or wider deployment.

### Known implementation gaps

These items describe incomplete integration or unresolved behavior.
They are not accepted guarantees of the design.

| Gap | Current state and required clarification |
| --- | --- |
| Unsupported key notification | Arrow keys, Tab, byte results, and other actions do not consistently suspend V3. Define event classification before broad use. |
| Modified Enter | The intended scope is plain Enter. The current handler also notifies typeahead for modified Enter. |
| Delete integration | The primitive exists. The controller interface and keyboard path still need an agreed Delete action. |
| Buffer and session transitions | Review reset behavior for buffer switches, reconnects, and restored snapshots. Existing flush paths alone do not prove complete coverage. |
| Trimmed scrollback | Confirm that saved line coordinates remain valid, or reset before restoration uses removed coordinates. |
| Prompt and left boundary | Column zero is the current primary origin. Prompt-aware restrictions remain a separate decision. |
| Input before prompt completion | Real prompt updates can invalidate tentative state. No prompt initialization protocol is established. |
| Application eligibility | V3 currently checks only application mode and the monolith override. Further operating conditions remain unresolved. |
| Unicode coordinates | Surrogate protection exists. Display-cell widths and grapheme edits remain unresolved. |
| Split content and cursor events | Confirmation runs after each event. A transient unmatched state can reset predictions before a later cursor event arrives. |
| Suspended input after confirmation | Confirming an ordinary candidate does not release a suspension caused by unsupported input. Define recovery if the queue becomes empty. |
| Styles and links | Existing styles provide an approximation. Speculative hyperlinks and semantic style movement remain unimplemented. |
| Queue limits and timeout | Continuous rescheduling can postpone rollback. Decide whether an oldest-entry deadline or another limit is needed. |

### Validation needed before broader enablement

The following scenarios form a validation checklist, not a claim that permanent V3 tests already cover them.
Temporary tests and the V2 suite do not replace dedicated coverage for the V3 contract.

| Area | Scenarios |
| --- | --- |
| Trust | Initial tentative input; a later matching state; repeated identical states; an empty queue in a trusted epoch. |
| Reconciliation | Exact mismatch; unchanged region; a full redraw; updates below the tracked line; tracked-line removal. |
| Recovery | Timeout; explicit flush; repeated updates; pending input during reset; suspension with an empty queue. |
| Editing | Insert inside input; overwrite a completion suffix; trimmed spaces; Backspace at the origin; Delete at the end. |
| Unicode | Supplementary characters; edits at surrogate boundaries; combining marks; emoji sequences; wide CJK text. |
| Transitions | Plain Enter; modified Enter classification; command output after Enter; primary visual wraps; alternate overflow. |
| Metadata | Styles crossing replacement boundaries; hyperlinks before and after the region; restoration of real metadata. |
| Lifecycle | Buffer switches; terminal resize; scrollback trimming; reconnect; controller disposal with a pending timer. |
| Integration | Registry selection; local and split modes; both terminal emulators; the fallback controller path. |

For manual latency checks, `IDEA Split` runs the backend and frontend from sources.
Enable `terminal.type.ahead.v3` in the client and create a new terminal tab.
Start with 150–200 milliseconds of Direct Delay and zero UI Delay.
Direct Delay delays transport traffic; UI Delay periodically blocks the UI thread.
Use delays beyond the rollback interval as a separate recovery experiment.

### Diagnostic logging

V3 records controller and handler events at DEBUG level.
In the client, open **Help | Diagnostic Tools | Debug Log Settings** and add these categories:

```text
#com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOutputModelControllerV3
#com.intellij.terminal.frontend.view.typeahead.v3.PrimaryBufferTypeAheadHandler
#com.intellij.terminal.frontend.view.typeahead.v3.AlternateBufferTypeAheadHandler
```

The records appear in the client's `idea.log`.
Controller records include an identifier to separate terminal views within the process.
The identifier is diagnostic and does not persist across restarts.

The shared controller fields show the active epoch, trusted epoch, queue size, displayed prediction, suspension state, and handler type.
Candidate records add prediction identifiers, positions, lengths, and transition flags.
Handler records show operation selection and boundary updates.
The logs exclude input text, output text, and hyperlink destinations.
Message construction occurs only when DEBUG logging is enabled.

Follow the records from typing through operation selection, queue insertion, confirmation, and display.
Rejection records distinguish different origins, different cursors or transitions, and different text.
Reset records identify content mismatch, cursor mismatch, or an explicit flush.
A timeout record precedes the flush when the rollback timer expires.
Other records show suspension, resumed prediction, boundary updates, and preservation of a prediction during a real update.

### Documentation integration

This design belongs to a decision-only change in the Terminal OpenSpec root.
Its metadata uses `skip_specs: true` and `x-topic: view`.

Formal requirements belong in the capability specification and link back to the decisions that explain them.
Each test reference names an existing test that checks the linked scenario.
The Terminal gate then checks the bundle and its links before archival.
No archive status, test coverage, or gate result is claimed by this document alone.

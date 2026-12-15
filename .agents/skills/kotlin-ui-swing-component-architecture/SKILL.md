---
name: kotlin-ui-swing-component-architecture
description: Design IntelliJ Swing UI components, state flow, and EDT work.
---

# Swing feature component architecture

Do not enforce MVC, MVP, MVVM, or MVI by name.

## Workflow

1. Inspect the whole feature boundary, including callers, services, listeners, asynchronous work, and disposal.
2. Map ownership of rendering, user intent, UI state, application logic, asynchronous work, navigation, and lifecycle.
3. Choose the lowest architecture level that makes those responsibilities clear.
4. Keep Swing in the View, coordinate behavior in the Controller when one is needed, and keep application services independent of Swing.
5. Make data flow one-way where state or workflows are non-trivial:

   ```text
   user -> View --Intent--> Controller --calls--> Services
             ^                  |
             '--- render(State)-'
   ```

6. Verify EDT safety, modality, cancellation, disposal, state transitions, and the minimal public API.
7. Apply the [UI accessibility skill](../ui-accessibility/SKILL.md) when creating, changing, or reviewing the UI itself.

## Choose the architecture level

- **Level 1 — one View or component class:** Start here for a small feature, roughly under 200 LOC, containing only layout and local presentation behavior. Extract a Controller if it invokes services, owns workflows, or becomes hard to test or reason about.
- **Level 2 — View + Controller:** Start here around 200-600 LOC when validation, services, navigation, or non-trivial interactions are present. Add immutable State when several visual modes or concurrent operations make implicit state ambiguous.
- **Level 3 — State + explicit Intent, optionally Reducer and Effects:** Consider this for several asynchronous operations or a complex multi-step workflow, and only when the added types reduce branching and clarify transitions.

Never add an interface, presenter, reducer, effect layer, event bus, global UI store, or framework merely to satisfy a pattern. Require every abstraction to remove concrete duplication, isolate a dependency, make ownership clear, or make important behavior testable.

## Prefer composition and platform components

Prefer existing IntelliJ Platform, JB UI, Kotlin UI DSL, or standard Swing components. Configure and compose them into a feature View instead of subclassing `JComponent`, `JPanel`, or another widget merely to provide layout, defaults, borders, or event wiring. A feature wrapper can own a root `JComponent` without being a Swing component itself. Subclass a Swing component only when the subtype has a genuine reusable widget contract or a platform integration point requires it.

Before implementing a new reusable Swing widget or any custom painting, stop and ask the user for explicit approval. This gate covers reusable `JComponent` subclasses, overrides of `paint`, `paintComponent`, or `paintChildren`, `Painter` implementations, and direct `Graphics2D` rendering. Explain why existing platform or standard components, composition, icons, borders, renderers, or UI DSL are insufficient, propose the closest standard alternative, and wait for approval. Existing custom components may be reviewed or refactored without retrospective approval; ask when the change introduces a new custom widget or new custom painting.

When a reusable custom widget is approved, give it a proper `ComponentUI` delegate. Keep reusable rendering, look-and-feel defaults, scaling and theme behavior, and UI-installed listeners in the delegate with symmetric `installUI` and `uninstallUI` lifecycle. Keep the widget's semantic state and public behavior in the `JComponent` subclass; do not put ad hoc painting into a feature View.

## Define the feature boundary

Keep Swing types out of public or external APIs wherever possible. Exchange immutable state, domain values, stable IDs, and semantic callbacks. When Swing embedding is unavoidable, expose only the root `JComponent` at that integration seam and keep child widgets, models, renderers, painters, and raw Swing events private.

Prefer a concrete feature wrapper over a Swing subclass or an interface that consumers do not need:

```kotlin
internal class SearchComponent {
  private val searchField = JBTextField()

  val component: JComponent = JPanel(BorderLayout()).apply {
    add(searchField)
  }

  fun focusSearch() = searchField.requestFocusInWindow()

  fun clear() {
    searchField.text = ""
  }
}
```

If an API must be public, keep UI construction behind an internal integration point and expose domain-oriented operations.

Use the component or a nearby composition root to construct the View, Controller, services, and navigator. Prefer constructor injection. Restrict `ApplicationManager.getApplication().getService(...)` and similar lookups to composition roots or established platform integration points, never arbitrary View code.

## Assign responsibilities

### View

Make the View own Swing:

- Construct widgets and layouts.
- Render labels, icons, selection, visibility, enabled state, validation presentation, and animations.
- Emit semantic user intents such as `onSaveRequested`, `onRetryRequested`, `onSearchRequested(query)`, or `onItemActivated(id)`.
- Keep widgets private and provide `render(state)` when the feature has meaningful state.
- Keep purely presentational transient details, such as focus, hover, caret position, or an uncommitted editor interaction, local when no application decision depends on them.

Do not let the View call repositories or services, start network or filesystem work, decide navigation, mutate domain objects, contain business rules, or block the EDT. Do not attach listeners to View widgets from outside the View.

### Controller

Introduce a Controller when behavior no longer remains simple and local. Make it:

- Subscribe to semantic View intents.
- Validate and normalize user input.
- Invoke services and navigation.
- Own explicit UI state and state transitions.
- Coordinate asynchronous work, stale-result protection, cancellation, errors, and retries.
- Render the resulting state.
- Own and release subscriptions and tasks.

Do not construct Swing layouts or reach into View widgets from the Controller.

### Services

Keep application services independent of Swing, `JComponent`, widget models, and EDT assumptions. Pass domain values or dedicated data objects across the boundary. Inject navigation separately when it is a UI concern.

## Model and render state

Introduce immutable state when the feature has multiple visual modes, asynchronous work, or decisions that would otherwise be inferred from widgets:

```kotlin
data class SearchState(
  val query: String,
  val loading: Boolean,
  val results: List<SearchResult>,
  val error: String?,
)
```

Use a sealed state hierarchy instead of combinations of booleans when modes are mutually exclusive. Do not mirror every widget property into state; model values that drive behavior or rendering.

Make `render(state)` deterministic, idempotent, and complete for the modeled state. Keep listener installation, service calls, navigation, and other effects out of rendering. Prefer one render operation over a sequence such as `showSpinner()`, `hideRetry()`, `setItems()`, and `enableButton()` that can leave the UI partially updated.

Never use widget properties as application state, for example `if (progressBar.isVisible) return`.

Keep a single source of truth. Update it through one controller path, then render it:

```kotlin
private fun updateState(transform: (SearchState) -> SearchState) {
  state = transform(state)
  view.render(state)
}
```

## Treat intents as semantic events

Translate raw Swing events inside the View. Emit domain-relevant values or stable IDs rather than widgets, indices whose meaning can change, or `ActionEvent` unless the Swing event itself is genuinely required.

Prefer:

```kotlin
view.onSearchRequested { query -> controller.search(query) }
```

over exposing `searchButton`, `searchField`, or `resultList`. Avoid a new event abstraction when a callback is enough.

## Enforce EDT ownership

Treat the View and its widgets as EDT-confined unless a Swing API explicitly documents otherwise. Construct, read, and mutate Swing state on the EDT.

Inspect every listener and callback for blocking operations, including:

- `Future.get()` or equivalent waits
- `Thread.sleep()` and `runBlocking`
- Network requests and process execution
- Filesystem scans
- Database queries
- Expensive parsing or computation

Capture required input on the EDT, run expensive work away from it, then return to the EDT before updating state or rendering. Follow the surrounding module's platform coroutine, modality, read/write-action, and dispatcher conventions. In coroutines, update Swing state under `Dispatchers.UI`, or under `Dispatchers.EDT` when the block or a callee can need read access or the write-intent lock. Outside coroutines, return with `Application.invokeLater(runnable, modality)` instead of `SwingUtilities.invokeLater`. Read the modality on the EDT before the work leaves it: `ModalityState.stateForComponent(component)` or `ModalityState.current()`. A component that is not in a window gives `nonModal()`, so read the modality in the event handler, not at construction. To skip the update after the owner closes, use `Application.invokeLater(runnable, modality, expired)`. The platform checks `expired` on the calling thread and again on the EDT, so keep the check thread-safe. The overloads without `expired` use `getDisposed()` of the application. Choose as the owner the object with the shortest lifetime that the update touches, such as a tab or a dialog, not the project. Apply the same rules when EDT code queues a later update, not only after background work.

The EDT dispatchers take the modality from the coroutine context. Child coroutines and `withContext` blocks inherit it. Where non-coroutine code hands work for a dialog to a coroutine, set the modality of the dialog once for that operation. Skip this step when the context already has that modality, as in a `launchOnShow` block. If a queue breaks the context, such as `trySend` into a channel, pass the modality with the request. In the coroutine launched for that request, apply it once around the step that needs it. Pass a saved modality directly, with no fallback such as `?: ModalityState.nonModal()`. The [Modality section of the platform-coroutines-structured-concurrency skill](../platform-coroutines-structured-concurrency/SKILL.md#modality) lists the options.

Work that can wait for dialogs to close needs no modality, because `Dispatchers.UI` and `Dispatchers.EDT` then use `nonModal()`. Work with a modality lower than that of the open modal dialog waits until that dialog closes, which reads as a hang. If the dialog waits for that work, the UI freezes. `ModalityState.any()` is the opposite trap. Work under it never waits, so a callback can run inside an unrelated modal dialog while your model is mid-transition. Reserve `any()` for pure UI operations that are safe during any dialog. Such code must not access PSI, VFS, the project model or indexes, and must not show a modal dialog.

For concurrent requests, cancel obsolete work or tag requests and ignore stale completion. Re-check lifecycle before applying results.

## Own lifecycle

Prefer a `CoroutineScope` tied to the feature lifetime as the primary lifecycle mechanism. Launch asynchronous work, flow subscriptions, and retries in that scope so cancelling it tears everything down in one place. For work that follows the visibility of a component, call the experimental `launchOnShow` on the EDT. It runs the block under `Dispatchers.UI` with the modality of the component. It cancels the block when the component becomes hidden, and can start it again when the component becomes visible. Keep state that must survive these restarts outside the block. Cancelling the feature scope does not cancel this work. When the feature closes, cancel the job that `launchOnShow` returns. Apply the [platform-coroutines-structured-concurrency skill](../platform-coroutines-structured-concurrency/SKILL.md) for the rules of coroutine scope ownership, cancellation, EDT dispatchers and modality.

For event, message-bus, RPC, or `Flow` subscriptions, use the shortest lifecycle that consumes the updates. Prefer a caller/client scope owned by the UI content, dialog, popup, tool-window panel, or explicit operation over an application- or project-level service scope. Use an app/project service scope only when the collected state is intentionally app/project-owned for that full lifecycle and retaining everything reachable from the stream for that lifetime is acceptable.

Avoid API methods that both start a subscription and expose a synchronous snapshot without an explicit owner. Split them into an owner-taking subscription method, for example one accepting `CoroutineScope`, and a snapshot accessor that only reads already-collected state. Action `update` paths and menu builders should read snapshots and must not implicitly start long-lived subscriptions. If a service caches per-project mirrors keyed by `ProjectId`, remove entries when the owning client scope completes.

Implement `Disposable`, `AutoCloseable`, or the lifecycle type already used by the module when a platform integration point requires it. Cancel only a scope that the feature owns. If the scope serves other features, create a named child scope with `scope.childScope("SearchPanel")` and use that. For a `Disposable`, bridge it to the scope with `scope.coroutineContext.job.cancelOnDispose(disposable)` before you start work in the scope. For an `AutoCloseable` or another lifecycle type, cancel the scope when the owner closes. Ensure teardown:

- Removes listeners and subscriptions.
- Stops timers and animations.
- Cancels background work and pending retries.
- Clears callbacks that could retain the View or Controller.
- Prevents late results from rendering into a disposed UI.

Register child lifetimes with the IntelliJ `Disposer` where appropriate. Make repeated disposal safe.

## Use IntelliJ Platform facilities deliberately

- Prefer Kotlin UI DSL and JB UI components for new IntelliJ UI when they improve consistency or maintenance.
- Prefer Kotlin UI DSL's `listCellRenderer` or `textListCellRenderer` over renderers based on `SimpleColoredComponent` when the DSL supports the required presentation.
- Do not rewrite working Swing into Kotlin UI DSL unless requested or the migration materially improves the change.
- Use the Action System for IDE actions and MessageBus for appropriate platform-wide communication, not for private button-to-controller events.

## Refactor incrementally

1. Identify one feature boundary and preserve its current external behavior.
2. Encapsulate widgets behind the View or component API.
3. Translate raw listeners into semantic intents.
4. Move validation, service calls, navigation, and workflows into the Controller.
5. Introduce immutable state only when it replaces ambiguous or duplicated widget-derived state.
6. Consolidate rendering into `render(state)` when several methods can diverge.
7. Move expensive work off the EDT and guard against stale or late results.
8. Add lifecycle cleanup.
9. Split further only when a remaining class still owns unrelated responsibilities.

Do not perform a large architectural rewrite when a small extraction resolves the ownership problem.

## Test at the right boundary

- Test controller state transitions, validation, service interactions, errors, cancellation, and stale-result handling without requiring real network or filesystem work.
- Test View rendering and semantic event translation on the EDT.
- Test disposal when listeners, timers, queued EDT work, or background tasks exist.
- Prefer observable behavior over tests that reach into private widgets.
- Do not introduce a View interface solely to satisfy a mocking framework; add a narrow test seam only when it has a concrete design benefit.

## Produce architecture reviews

When reviewing code, classify the findings and use the exact headings of [references/review.md](references/review.md).

---
name: platform-coroutines-structured-concurrency
description: Coroutine scopes, cancellation, failures, promises, EDT, modality, Disposer.
---

# Structured concurrency in IntelliJ

This skill covers the ownership, cancellation, failure handling, EDT dispatchers and modality of IntelliJ coroutines.
It also covers a `Disposer` lifetime that cancels a coroutine job, and a job whose completion disposes an object.
[Cancellation and cleanup](references/cancellation-and-cleanup.md) holds the mechanics behind the rules.

## Review checklist

1. Identify the owner of each operation and when its job is cancelled. Check the order of startup and disposal.
2. Trace cancellation and failure through loops, blocking calls, child scopes, and error handlers.
3. Check how each external result completes on success, failure, and cancellation. Include cancellation before the coroutine starts.
4. Check which EDT dispatcher each UI block uses and where its modality comes from. Check whether cleanup can run while its dialog waits.
5. Check the threads that can run callbacks and disposal. Give the failing sequence and the smallest fix.

## Scope ownership

- **Use a scope with the lifetime of the work.** Prefer an injected scope or a scope from the caller.
  Use `coroutineScope` for work that ends with the call. Keep feature work out of `GlobalScope`.
  `CoroutineScope(context)` creates a root job if the context has no job. A root job needs an explicit owner and shutdown.
- **Name each child scope.** The unnamed `childScope` overload is deprecated. A child scope
  stays in its parent's job tree until cancellation. If the owner has a shorter lifetime, cancel the
  child scope when that owner closes. For a panel that belongs to a service, use the injected
  `serviceScope` as the parent. Import `childScope` from `com.intellij.platform.util.coroutines`
  and `job` from `kotlinx.coroutines`.

  ```kotlin
  val panelScope = serviceScope.childScope("ResultsPanel")
  panelScope.coroutineContext.job.cancelOnDispose(panelDisposable)
  ```

- **Give an object its lifetime from outside.** The creator makes a lifetime for this one object,
  such as `Disposer.newDisposable(parent, "ResultsPanel")` or a named `childScope`, and passes it to
  the constructor. The object registers each resource under that lifetime when it allocates the
  resource. If the constructor throws, the creator disposes the `Disposable` or cancels the scope
  that it made. It never disposes a lifetime that other objects share.
- **Keep `this` out of the `Disposer` tree during construction.** If a constructor registers `this`
  under a parent, `dispose()` can run on a half-built object. A child that it registers under
  `this` can leak. [Disposer registration](references/cancellation-and-cleanup.md#disposer-registration)
- **Start disposable-owned workers after construction and registration.** Order startup with
  disposal so that work cannot start after closure. A flag such as `hasStarted` that lets a cleanup
  skip a half-built object means that the startup order is wrong. Fix the order and remove the
  flag. The platform cancels an injected service scope when its container closes or its plugin
  unloads. A worker launched in a service constructor must be safe to run before construction returns.
- **Check flow lifetimes.** The scope passed to `stateIn` or `shareIn` owns the sharing coroutine.
- **Tie Swing work to visibility.** Call `launchOnShow` on the EDT for work that follows component
  visibility. It starts on show and cancels on hide, using `Dispatchers.UI` and the component's modality.
  [Swing lifecycle API](../../../platform/ide-core/src/com/intellij/util/ui/uiScope.kt)

## Disposer and jobs

- **Bind disposal to the job that owns the work.** Use the experimental `Job.cancelOnDispose`
  from `com.intellij.util` before starting work. It cancels the job immediately if the disposable
  is already disposed. Prefer an injected scope with this bridge to the deprecated
  `DisposingMainScope` and `disposingMainScope()`.
- **Let a close of the owner end a wait without a guard.** Do not guard the wait with
  `CheckedDisposable` objects and an `isDisposed` check after it. If the owner cancels the job of
  the caller, for example through `cancelOnDispose`, the wait needs nothing more. Otherwise, do not
  throw `CancellationException` into an active caller, because the caller treats it as a failure.
  Wait for the result or a close signal of the owner, and return a result that says "cancelled".
  [Waits bound to an owner](references/cancellation-and-cleanup.md#waits-bound-to-an-owner)
- **Dispose on job completion only with a thread-safe tree.** `Disposable.disposeOnCompletion(scope)`
  and `scope.asDisposable()` dispose on the thread that completes the job, or on the registering thread
  if the job is already complete.
  [Disposer registration](references/cancellation-and-cleanup.md#disposer-registration)

## Cooperative cancellation

- **Add a checkpoint to long loops that can run without suspension.** In a plain `suspend fun`,
  use `currentCoroutineContext().ensureActive()`. Use `yield()` when other work also needs the
  thread. The suspending `com.intellij.openapi.progress.checkCanceled()` also suspends while
  the progress is paused.
- **Cancel the intended job.** `cancel()` signals the targeted job and its children. The work
  can keep running until a cancellation checkpoint, and `join()` waits for it to finish. Use
  `return` or `return@launch` for normal early completion. Give a cancellable sub-operation a job
  of its own to preserve the caller's job.
- **Bridge a one-shot callback with `suspendCancellableCoroutine`.** Register the callback first,
  then call `invokeOnCancellation` to unregister it on a cancel. For a callback that delivers more
  than one value, use `callbackFlow` and unregister it in `awaitClose`.
  [Callbacks](references/cancellation-and-cleanup.md#callbacks)
- **Run blocking APIs on a dispatcher such as `Dispatchers.IO`.** Use `coroutineToIndicator` for
  APIs that need a progress indicator. For a blocking call that cannot poll, arrange interruption
  or resource closure according to the API contract. The platform has installed blocking context
  implicitly since 2024.2, so `ProgressManager.checkCanceled()` works there. Remove deprecated
  `blockingContext` wrappers.
- **Use `runBlockingCancellable` at a blocking entry point.** Call it on a background thread
  with a job or progress indicator. `runBlockingMaybeCancellable` serves compatibility when
  callers can lack both. In that case, no job or indicator can cancel the call, but a thread
  interrupt still can. Check the reason for suppressing `RAW_RUN_BLOCKING` or `RAW_SCOPE_CREATION`.
  [Blocking and suspending APIs](../../../platform/core-api/src/com/intellij/openapi/progress/coroutines.kt)

## Failure propagation

- **Handle failures at the point that observes them.** A `try` or `runCatching` around the
  call to `launch` or `async` cannot catch failure of the body. Handle expected failures in a
  `launch` body or around `await()`. A failure under a regular parent can cancel that parent
  before `await()`.
- **Choose the scope that needs supervision.** Injected service scopes and `childScope` supervise
  their direct children by default. An unhandled `launch` failure under a supervisor goes to
  coroutine exception handling. A `launch` still has ordinary failure propagation for its own
  children. Use `supervisorScope` where siblings should continue independently. Use
  `coroutineScope` when a failure should cancel the group. For a named `childScope`, pass
  `supervisor = false` when a child failure should cancel the group.
- **Preserve control flow in broad catches.** Call `com.intellij.diagnostic.rethrowControlFlowException(e)`
  first. It covers `CancellationException`, including `ProcessCanceledException`, and other
  control-flow exceptions. Log or report ordinary failures only. [Code Style](../code-style/SKILL.md)

## External results and completion

- **Complete an external result and run each cleanup on every path.** A default or lazy `launch`
  can be cancelled before the body starts, and then its `finally` does not run. A completion
  handler on the returned job covers that path. Repeat there only the steps that a skipped body
  leaves undone, and make each step safe to repeat without a flag. Keep the handler short,
  thread-safe and non-throwing. A `join` does not wait for a completion handler. The `Deferred`
  returned by `async` tracks the producer's result directly. A separate `CompletableDeferred()`
  needs its own completion path.
  [Editor request example](../../../platform/analysis-api/src/com/intellij/openapi/fileEditor/EditorRequests.kt),
  [cleanup example](../../../platform/backend/observation/src/com/intellij/platform/backend/observation/util.kt)
  and [completion handlers](references/cancellation-and-cleanup.md#completion-handlers)
- **Preserve callback thread and ordering requirements.** Completing an `AsyncPromise` can run
  its callbacks inline. Complete it directly when the callback contract allows it. If a callback
  requires the EDT, separate the result from the UI notification where the API permits it. Make
  sure the notification can still run under the required modality. A cancel of
  `blockingContextScope` can drop an `invokeLater` callback, also when a non-cancellable section schedules it.
  [Dropped EDT callbacks](references/cancellation-and-cleanup.md#dropped-edt-callbacks)

## EDT dispatchers

- **Use `Dispatchers.UI` in new code.** It runs on the EDT without the write-intent lock. Use it
  for Swing state, layout, and component updates. A blocking read or write action taken in its EDT
  event, such as `runReadAction`, is reported as an error (`LockAccessDisallowed`). `launchOnShow`
  already uses it.
- **Use `Dispatchers.EDT` when the block can need read access or the write-intent lock.** It holds
  the write-intent lock, which includes read access. Use it for code that reads or changes PSI,
  VFS, documents or the project model on the EDT, and for a call into code whose lock use is
  unknown. A suspicion that the block needs read access is enough. A model change still needs its
  write action or command. Such a coroutine waits for a running background write action.
- **Move model work off the EDT where the code allows it.** The suspending `readAction` works
  under every dispatcher, because it runs its body on a background thread. Compute there, and
  apply the result under `Dispatchers.UI`.

  ```kotlin
  val text = readAction { computePresentation(file) }
  withContext(Dispatchers.UI) { label.text = text }
  ```

- **Do not treat an existing `Dispatchers.EDT` as a defect.** Replace it with `Dispatchers.UI`
  only after two checks. The whole block, including its callees and listeners, takes no lock. No
  code relies on its order relative to other `Dispatchers.EDT` coroutines, because the platform
  gives no order between the two dispatchers. The DevKit quick-fix replaces the dispatcher only.
- **Keep the other EDT dispatchers out of feature code.** `Dispatchers.Main` is for libraries
  that do not know IntelliJ modality. Its default modality is `ModalityState.any()`.
  `Dispatchers.UiWithModelAccess` and `Dispatchers.ui(kind)` are internal.
  [EDT dispatchers](../../../platform/core-api/src/com/intellij/openapi/application/coroutines.kt)

## Modality

- **Rely on the modality of the context.** The EDT dispatchers take the modality from the
  coroutine context. Child coroutines and `withContext` blocks inherit it. The body of
  `withModalProgress` or `runWithModalProgressBlocking` has the modality of that progress.
  `launchOnShow` gives its coroutine the modality of the component.
- **Set modality where non-coroutine code hands work to a coroutine.** The scope of a service
  has no modality. EDT work launched there for a dialog waits for the dialog to close. If the
  dialog waits for that work, the UI freezes. Use one of these, in order of preference:
  1. `launchOnShow` on a component of the dialog.
  2. A scope that belongs to one dialog or component, created with
     `ModalityState.stateForComponent(component).asContextElement()`.
  3. `ModalityState.defaultModalityState().asContextElement()` at the `launch` call. On the EDT,
     it is the current modality. A blocking API for background callers, such as
     `submitEditorRequest`, uses it too. Under a modal progress, it is the modality of the
     progress: keep that work inside the progress, as the bullet on modal progress says.

  ```kotlin
  // On the EDT, in a handler that can run under a dialog.
  scope.launch(ModalityState.defaultModalityState().asContextElement()) {
    val data = withContext(Dispatchers.IO) { load() }
    withContext(Dispatchers.UI) { show(data) }
  }
  ```

- **Add no modality to work that can wait for dialogs to close.** Under `Dispatchers.UI` and
  `Dispatchers.EDT`, a context without modality already means `nonModal()`. Do not add
  `ModalityState.nonModal().asContextElement()`.
- **Set modality once for each operation.** Do not switch it later with
  `withContext(modality.asContextElement())`. The exception is a coroutine launched for one
  request that applies the saved modality of that request once, around the step that needs it.
  `DocumentCommitThread` does this around the write of a modal commit. Where a queue breaks the
  context, such as `trySend` into a channel, pass the modality explicitly with the request.
  Do not put the modality of one operation into a scope that outlives the operation, such as
  `CoroutineScope(ModalityState.defaultModalityState().asContextElement())`.
- **Keep the modality of a modal progress inside that progress.** Blocking code under a modal
  progress indicator enters coroutines with `runBlockingCancellable`, which inherits the modality
  of the indicator. Do not launch from there into another scope and wait for the result, with or
  without the modality of the progress. Without it, the EDT work waits for the progress to end
  while the progress waits for it. With it, the coroutine has no lock element that matches the
  modality. An `edtWriteAction` in it can log a leaked modality, and it cannot start until the
  progress ends.
- **Reserve `ModalityState.any()` for pure UI operations that are safe during any dialog.** Such
  code must not access PSI, VFS, the project model or indexes, and it must not show a modal
  dialog. `withModalProgress` fails under `any()`.
  [Modality context](../../../platform/core-api/src/com/intellij/openapi/application/modality.kt)
  and [Swing and EDT guidance](../swing-ui/kotlin-ui-swing-component-architecture/GUIDE.md)

## Cleanup

- **Release resources acquired in the coroutine in `finally`.** Cancellation-aware calls can
  still throw in `finally`. Use `NonCancellable` for short, bounded cleanup that must finish.
  Use it only with `withContext`. In `launch(NonCancellable)` or `async(NonCancellable)`, it replaces
  the parent job, so the parent does not wait for the new coroutine or cancel it. kotlinx.coroutines
  deprecates these overloads.

- **Keep EDT cleanup in the required context.** Choose the dispatcher by the rules of
  [EDT dispatchers](#edt-dispatchers). If cancellation-safe cleanup needs a dispatcher switch, make
  the switch inside the `NonCancellable` block. A cancel can resume EDT cleanup under
  `ModalityState.any()` and without the write-intent lock. If the cleanup needs the lock or a
  write-safe modality, call `yield()` in `Dispatchers.EDT` first. If the context modality is
  `any()`, the new event has the lock, but it is still not write-safe. Check the component's
  lifetime before accessing it. If cleanup must
  wait for a dialog to close, let the dialog close first.
  [Cancelled EDT cleanup](references/cancellation-and-cleanup.md#cancelled-edt-cleanup) and
  [cancelled EDT dispatch](../../../platform/core-impl/src/com/intellij/openapi/application/impl/DispatchedRunnable.kt)
- **Check the whole disposal tree.** `Disposer.dispose` runs the disposal callbacks on the
  calling thread. Use the thread, lock access, and write-safe modality that the disposal tree requires.
  Move only thread-independent teardown off the EDT.

## Severity defaults

Adjust the severity to the actual effect.

| Effect | Default | Smallest fix |
|---|---|---|
| A dialog or teardown cannot finish | Critical | Break the wait cycle or add a cancellation checkpoint |
| Work outlives its owner or accesses a half-built object | Major | Bind the job to its owner and start after construction |
| `launch(NonCancellable)` or `async(NonCancellable)` | Major | Use `withContext(NonCancellable)` in the body |
| Disposal or a child failure cancels unrelated work | Major | Use a local job or supervise the independent children |
| A caller can wait indefinitely for an external result | Major | Complete the result on all paths, including cancellation before start |
| Cleanup runs on the wrong thread or with unsafe modality | Major | Use the context required by the cleanup |
| Model access under `Dispatchers.UI` | Major | Move it to `readAction`, or use `Dispatchers.EDT` |
| Modality is switched within one operation | Minor | Set it once at `launch`, or rely on the context |
| `Dispatchers.EDT` for a block that is verified to be pure UI and independent of event order | Minor | Use `Dispatchers.UI` |
| A deprecated wrapper or redundant handler has no effect | Minor | Remove it |

## References

- [IntelliJ Platform coroutine guide](https://plugins.jetbrains.com/docs/intellij/kotlin-coroutines.html)
- Coroutines notebooks. [Context propagation](../../../docs/notebooks/1-ContextPropagation.ipynb),
  [Cancellation](../../../docs/notebooks/2-CancellationModel.ipynb), and
  [Read-write lock](../../../docs/notebooks/3-ReadWriteLock.ipynb)
- In the Ultimate checkout, follow `docs/IntelliJ-Platform/4_man/Kotlin-Coroutines/` from the
  repository root. The dispatcher guide is `8_UI-EDT-Dispatchers.md`.
- For freezes and indexing, see `docs/IntelliJ-Platform/4_man/Performance/` and
  `docs/IntelliJ-Platform/4_man/Indexes/` from the Ultimate repository root.
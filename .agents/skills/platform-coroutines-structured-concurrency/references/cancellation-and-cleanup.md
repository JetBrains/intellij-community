# Cancellation and cleanup

This file holds the mechanics behind the rules of the [coroutines skill](../SKILL.md). Read the section that a rule links to.
Paths start at the community root. In the Ultimate checkout, they are under `community/`.

## Disposer registration

- If the constructor of a `Disposable` registers `this` under a parent, `dispose()` can run on a half-built object.
  The parent can close before the constructor returns, or the constructor can throw after the registration.
- A child that the constructor registers under `this` makes `this` a root of the `Disposer` tree. Nothing disposes
  that subtree until the creator registers `this` under a parent or disposes it directly.
- `Disposer.register` throws for a parent that is already disposed, and leaves a fresh child undisposed. If the
  lifetime can close on another thread, use `Disposer.tryRegister(lifetime, resource)`, and dispose the resource
  when it returns `false`. `platform/service-container/src/com/intellij/serviceContainer/containerUtil.kt` does this.
- `Disposable.disposeOnCompletion(scope)` and `scope.asDisposable()` leave the scope's job untouched on a manual
  disposal. Source: `platform/util/src/com/intellij/util/coroutineScope.kt`.

## Waits bound to an owner

- When the owner does not cancel the job of the caller, the wait returns a result for a close of the owner. The
  caller's own cancel still reaches it as a `CancellationException` from `select`.
- `Job.cancelOnDispose` cancels the job when the owner closes, or at once if the owner is already closed. When the
  job completes, it removes its registration from the owner.

```kotlin
sealed interface WaitResult<out T> {
  class Done<T>(val value: T) : WaitResult<T>
  object Cancelled : WaitResult<Nothing>
}

suspend fun <T> awaitResult(owner: Disposable, result: Deferred<T>): WaitResult<T> {
  val ownerClosed = Job()
  ownerClosed.cancelOnDispose(owner)
  try {
    return select {
      result.onAwait { WaitResult.Done(it) }
      ownerClosed.onJoin { WaitResult.Cancelled }
    }
  }
  finally {
    ownerClosed.cancel()
  }
}
```

## Callbacks

- In `suspendCancellableCoroutine`, register the callback first, and call `invokeOnCancellation` after it. If the
  continuation is already cancelled, the handler runs at once and removes the callback.
- The handler can run concurrently with a delivery. Make the removal thread-safe and safe to repeat.
- If the API keeps the callback registered after delivery, also unregister it on completion.
- If the callback returns a resource, handle cancellation between resumption and delivery with
  `resume(value, onCancellation = ...)`.

## Completion handlers

- An `invokeOnCompletion` handler runs synchronously when the job completes. The API does not specify its thread.
  If the job has completed, the registration runs the handler at once on the registering thread.
- Keep the handler short, thread-safe, and non-throwing. Synchronize access to shared state. Use
  `DisposableHandle.dispose()` if the registration ends before the job completes.
- A default coroutine that is cancelled before its dispatch, or a lazy one that is cancelled before its start,
  never runs its body. Its `finally` does not run either. A completion handler covers that path.
- A `join` returns as soon as the job reaches its final state. The handlers run after that state, so a `join` can
  return while a handler still runs. If a caller must wait for the handler steps, complete a separate `Job` at
  their end. `launchTracked` in `platform/backend/observation/src/com/intellij/platform/backend/observation/util.kt`
  does this.
- `CoroutineStart.ATOMIC`, a delicate API, starts the body also after a cancel. The kotlinx.coroutines guidance
  shows it with `withContext(NonCancellable)` as the replacement for `launch(NonCancellable)`. The body can then
  start after its owner closed. Enter `try` first, and call `ensureActive()` before any work or access to the
  owner's state.

## Dropped EDT callbacks

- `blockingContextScope` adds a `BlockingJob` to the thread context. A task that it starts with
  `executeOnPooledThread` carries the `BlockingJob` too. The implicit blocking context of a coroutine adds none.
- On the desktop, `Application.invokeLater` can attach the callback as a child job to the job in the `BlockingJob`.
  `blockingContextScope` waits for that child job. By design, the queue can drop the callback when a cancel reaches
  the child job before the callback starts.
- `Cancellation.computeInNonCancelableSection` keeps the `BlockingJob` in the thread context.
  `withContext(NonCancellable)` keeps it in the coroutine context. So the queue can still drop the callback.
  `withContext(NonCancellable)` protects the callback only when it encloses the whole `blockingContextScope`.
- A promise that only the callback completes can stay incomplete. Complete the promise directly when its callbacks
  allow it.
- For an EDT callback that must outlive the caller, prefer a coroutine in the scope of its owner. If the code must
  use `invokeLater`, put only that call in `resetThreadContext { }`. It hides the whole thread context, so read the
  modality before the reset and pass it. Add an `expired` condition of the owner only when the code can drop the
  callback safely.

  ```kotlin
  val modality = ModalityState.defaultModalityState()
  resetThreadContext { ApplicationManager.getApplication().invokeLater(runnable, modality) }
  ```

Sources: `platform/core-api/src/com/intellij/openapi/progress/coroutines.kt`,
`platform/util/src/com/intellij/util/concurrency/propagation.kt`,
`platform/util/src/com/intellij/concurrency/threadContext.kt` and
`platform/platform-impl/src/com/intellij/openapi/application/impl/ApplicationImpl.java`.

## Cancelled EDT cleanup

- A switch in the same call, such as `withContext(NonCancellable + Dispatchers.Default)` on the EDT, throws
  `CancellationException` on the return to a cancelled caller. Make the switch inside the `NonCancellable` block.
- A cancel resumes a suspended coroutine of `Dispatchers.UI` or `Dispatchers.EDT` under `ModalityState.any()` and
  without the write-intent lock, unless its context modality is already `any()`. `withContext(NonCancellable)` and
  a switch to the same dispatcher continue in that event. Sources:
  `platform/core-impl/src/com/intellij/openapi/application/impl/DispatchedRunnable.kt` and `EdtCoroutineDispatcher.kt`.
- If the cleanup needs the lock or a write-safe modality, call `yield()` in `Dispatchers.EDT`. It dispatches a new
  event with the modality of the context and the lock. If the context modality is `any()`, the new event is not
  write-safe either.
- A cancel that code sees inside a running event, such as a failed `ensureActive()`, keeps the lock of that event.

```kotlin
finally {
  withContext(NonCancellable) {
    withContext(Dispatchers.EDT) {
      yield()
      cleanupThatNeedsTheLock()
    }
  }
}
```

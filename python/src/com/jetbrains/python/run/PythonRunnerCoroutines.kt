// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import java.util.function.Supplier

/**
 * Runs [block] in a project-scoped coroutine and returns a [Promise].
 *
 * The coroutine establishes a [kotlinx.coroutines.Job] in the context, which is required by
 * [com.intellij.openapi.progress.runBlockingCancellable] (used, e.g., in
 * [com.intellij.execution.wsl.target.WslTargetEnvironment.createProcess]).
 *
 * A failure of [block] rejects the promise. The rejection is logged as an error only when no error handler
 * is attached to the promise. [com.intellij.execution.ExecutionManager] attaches one to the promise of a program runner
 * and shows the run error notification, so a failed start is not also reported as an IDE error.
 */
@ApiStatus.Internal
fun <T> asyncPromise(project: Project, block: suspend CoroutineScope.() -> T): Promise<T> {
  return project.service<PythonRunnerCoroutineScope>().cs.async(block = block).toPromiseLoggingUnhandledErrors()
}

/**
 * Java-friendly variant of [asyncPromise]: runs [supplier] in a project-scoped coroutine.
 */
@ApiStatus.Internal
fun <T> runAsync(project: Project, supplier: Supplier<T>): Promise<T> {
  return asyncPromise(project) { supplier.get() }
}

/**
 * Unlike [org.jetbrains.concurrency.toPromise], which logs every rejection, a plain [AsyncPromise] logs a rejection
 * only when the promise has no error handler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> Deferred<T>.toPromiseLoggingUnhandledErrors(): Promise<T> {
  val promise = AsyncPromise<T>()
  invokeOnCompletion { throwable ->
    if (throwable != null) {
      promise.setError(throwable)
    }
    else {
      promise.setResult(getCompleted())
    }
  }
  return promise
}

@Service(Service.Level.PROJECT)
private class PythonRunnerCoroutineScope(val cs: CoroutineScope)

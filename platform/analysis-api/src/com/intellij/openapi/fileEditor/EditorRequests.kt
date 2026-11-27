// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture

/**
 * Starts [action] on the EDT and returns at once. It serves the editor requests of a caller that cannot suspend.
 *
 * The future completes with the result of [action] on the EDT, or exceptionally when [action] fails.
 * The future is canceled when the project closes. Canceling the future cancels [action].
 */
@ApiStatus.Internal
fun <T> submitEditorRequest(project: Project, action: suspend () -> T): CompletableFuture<T> {
  val future = EditorOpenFuture<T>()
  if (project.isDisposed) {
    future.cancel(false)
    return future
  }
  val context = ModalityState.defaultModalityState().asContextElement() + ClientId.coroutineContext()
  val job = project.service<EditorOpenRequestScope>().coroutineScope.launch(context + Dispatchers.EDT) {
    future.complete(action())
  }
  job.invokeOnCompletion { cause ->
    if (cause != null) future.completeExceptionally(cause)
  }
  future.whenComplete { _, _ ->
    if (future.isCancelled) job.cancel()
  }
  return future
}

@Service(Service.Level.PROJECT)
private class EditorOpenRequestScope(val coroutineScope: CoroutineScope)

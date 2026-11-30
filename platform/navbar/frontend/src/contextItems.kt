// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.platform.navbar.NavBarVmItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import org.jetbrains.annotations.VisibleForTesting

/**
 * The models of a static navigation bar for each request: an update, or a reset.
 * A reset follows the unload of a plugin or the close of a project.
 * The bar keeps its last model while focus is away, so a reset must replace a model that may show objects of the plugin or of the project.
 *
 * Each request cancels the computation of the previous one, so an update that took its context before a reset emits nothing after it.
 * [contextModel] gives `null` when there is no context. It gives a model with no items when the context gives no items.
 * An update emits each model that is not `null`, also a model with no items.
 * A reset gives the model of the live context when that model has items, see [hasItems]. Else a reset gives [defaultModel].
 * A later request can cancel a reset before it emits, so the reset stays pending until the bar gets a model.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@VisibleForTesting
internal fun <M : Any> navBarContextItems(
  updates: Flow<Unit>,
  resets: Flow<Unit>,
  contextModel: suspend () -> M?,
  defaultModel: suspend () -> M,
  hasItems: (M) -> Boolean,
): Flow<M> = flow {
  var resetPending = false
  val requests = merge(updates.map { false }, resets.map { true })
  emitAll(requests.transformLatest { isReset ->
    if (isReset) {
      resetPending = true
    }
    val model = contextModel()
    if (resetPending && (model == null || !hasItems(model))) {
      emit(defaultModel())
    }
    else if (model != null) {
      emit(model)
    }
    resetPending = false
  })
}

suspend fun contextModel(ctx: DataContext, project: Project): List<NavBarVmItem> {
  if (CommonDataKeys.PROJECT.getData(ctx) != project) {
    return emptyList()
  }
  return try {
    project
      .service<NavBarServiceDelegate>()
      .contextModel(ctx)
  }
  catch (ce: CancellationException) {
    throw ce
  }
  catch (pce: ProcessCanceledException) {
    throw pce
  }
  catch (t: Throwable) {
    fileLogger().error(t)
    emptyList()
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.impl.awaitEditorClassesPreparation
import com.intellij.openapi.editor.impl.warmup.warmUpClassList
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

private const val BUILD_START_CLASSES_PATH = "com/intellij/build/build-start-classes.txt"

private val LOG = logger<BuildStartClassesPreparation>()

/**
 * Starts the BG load of the build view classes and returns at once.
 */
internal fun startBuildStartClassesPreparation() {
  if (ApplicationManager.getApplication().isHeadlessEnvironment) {
    return
  }
  service<BuildStartClassesPreparation>().start()
}

/**
 * Waits on the calling thread for the BG load of the build view classes and for the BG preparation of the editor classes.
 * Otherwise the EDT loads them, so call it before that step.
 */
internal fun prepareClassesBeforeBuildStart() {
  val application = ApplicationManager.getApplication()
  if (application.isHeadlessEnvironment || application.isDispatchThread || application.isReadAccessAllowed) {
    return
  }
  runBlockingMaybeCancellable {
    launch {
      service<BuildStartClassesPreparation>().await()
    }
    awaitEditorClassesPreparation()
  }
}

@Service(Service.Level.APP)
private class BuildStartClassesPreparation(coroutineScope: CoroutineScope) {
  private val preparation = coroutineScope.async(
    context = Dispatchers.IO + CoroutineName("build start classes preparation"),
    start = CoroutineStart.LAZY,
  ) {
    try {
      warmUpClassList(BuildView::class.java.classLoader, BUILD_START_CLASSES_PATH)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Cannot load the build view classes", e)
    }
  }

  fun start() {
    preparation.start()
  }

  suspend fun await() {
    preparation.await()
  }
}

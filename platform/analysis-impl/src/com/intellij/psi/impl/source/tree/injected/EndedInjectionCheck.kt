// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.injected.editor.DocumentWindow
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.withLoggingForbiddingInternalCE
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration.Companion.milliseconds

/**
 * Replaces the cached injected windows of [project] that no injector makes any more.
 * A commit reparses a window and does not ask the injectors, so the window can outlive its injection.
 * After the commit, this service asks the injectors in a background read action in smart mode.
 * It does not run on the EDT, because some injectors return no injection there for a live window.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class EndedInjectionCheck(private val project: Project, scope: CoroutineScope) {
  private val pending: MutableSet<DocumentWindow> = InjectedLanguageUtilBase.createWeakIdentitySet()
  private val requests = Channel<Unit>(Channel.CONFLATED)

  init {
    scope.launch {
      for (request in requests) {
        LOG.withLoggingForbiddingInternalCE {
          // an EDT event that commits often looks up the injection too. Wait for its end, so that the check can use the cached result
          // and does not run the injectors at the same time
          withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {}
          constrainedReadAction(ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project)) {
            checkPending()
          }
        }.onFailure {
          // the same window can fail again and block the windows after it
          pending.clear()
        }
      }
    }
  }

  /**
   * Remembers [window], which a commit reparsed, weakly and schedules its check.
   */
  fun schedule(window: DocumentWindow) {
    pending.add(window)
    requests.trySend(Unit)
  }

  /**
   * A write action cancels this method, and the read action then starts it again. So a window stays pending until its check ends or fails.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  @RequiresReadLock
  private fun checkPending() {
    // the EDT event of a newer commit can still run, so let the loop wait for its end
    if (!requests.isEmpty) return
    for (window in pendingWindows()) {
      InjectedLanguageUtilBase.replaceIfInjectionEnded(project, window)
      pending.remove(window)
    }
  }

  // not toList(): for a size of 1 it calls next() without hasNext(), and the size counts a key that the GC collected
  private fun pendingWindows(): List<DocumentWindow> = ArrayList(pending)

  /**
   * Waits until the check of each scheduled window ends.
   */
  @TestOnly
  suspend fun awaitChecks() {
    while (pendingWindows().isNotEmpty()) delay(5.milliseconds)
  }

  companion object {
    private val LOG = logger<EndedInjectionCheck>()
  }
}

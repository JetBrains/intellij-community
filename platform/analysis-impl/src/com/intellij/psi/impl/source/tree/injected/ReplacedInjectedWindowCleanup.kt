// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.injected.editor.DocumentWindow
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration.Companion.seconds

/**
 * Clears the replaced injected windows of [project] in a write action some time after a new overlapping injection replaced them.
 * A write action starts only after each read action ends, so no reader sees a replaced window become invalid.
 * So a host with no commit does not keep a replaced window and its editor window.
 * A commit under write access clears the same windows earlier, with [InjectedLanguageManagerImpl.clearInjectionsAtCommit].
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class ReplacedInjectedWindowCleanup(private val project: Project, scope: CoroutineScope) {
  private val pending: MutableSet<DocumentWindow> = InjectedLanguageUtilBase.createWeakIdentitySet()
  private val requests = Channel<Unit>(Channel.CONFLATED)
  private val wakeUps = Channel<Unit>(Channel.CONFLATED)

  init {
    scope.launch {
      while (true) {
        requests.receive()
        // a write action stops the daemon, so wait for the passes that replace windows to finish
        withTimeoutOrNull(DELAY) { wakeUps.receive() }
        if (pending.isNotEmpty()) {
          try {
            edtWriteAction { clearPending() }
          }
          catch (e: Throwable) {
            // a cancellation of the scope ends the loop, and each other failure, an internal cancellation too, is logged
            currentCoroutineContext().ensureActive()
            LOG.error(e)
          }
        }
      }
    }
  }

  /**
   * Remembers [window] weakly and schedules its clear. Call under [InjectedLanguageManagerImpl.ourInjectionPsiLock].
   */
  fun schedule(window: DocumentWindow) {
    pending.add(window)
    requests.trySend(Unit)
  }

  /**
   * Forgets [windows], which a commit of their host already cleared.
   */
  fun forget(windows: Collection<DocumentWindow>) {
    synchronized(InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      pending.removeAll(windows)
    }
  }

  @RequiresWriteLock
  fun clearPending() {
    val windows = synchronized(InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      // not toList(): for a size of 1 it calls next() without hasNext(), and the size counts a key that the GC collected
      val result = ArrayList(pending)
      pending.clear()
      result
    }
    if (windows.isEmpty()) return
    for (window in windows) {
      InjectedLanguageUtilBase.clearCaches(project, window)
    }
    InjectedLanguageManagerImpl.disposeInvalidEditors()
  }

  /**
   * Ends the wait of the scheduled cleanup, so the cleanup runs at once.
   */
  @TestOnly
  fun wakeUp() {
    wakeUps.trySend(Unit)
  }

  companion object {
    private val LOG = logger<ReplacedInjectedWindowCleanup>()
    private val DELAY = 10.seconds
  }
}

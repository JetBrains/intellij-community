// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.text.BlockSupport
import com.intellij.util.TimeoutUtil
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

/**
 * Clears [BlockSupport.TREE_DEPTH_LIMIT_EXCEEDED] of a file that has no deep part.
 *
 * A parse of the file root keeps the mark while the root has a collapsed chameleon.
 * So the mark can stay after the deep part is gone.
 * While the file has the mark, each commit replaces the whole file.
 * After a commit, [DocumentCommitThread] registers each file with the mark.
 * One worker of the project checks the registered files 3 s after the last registration.
 * A registration during a check does not stop the check. The worker starts again 3 s after the check.
 * The check is [BlockSupportImpl.isWithinDepthLimit] in a read action, which a write action cancels.
 *
 * The registration holds a file weakly, and the worker holds no file between its runs.
 */
@ApiStatus.Internal
class TreeDepthMarkCheck(private val scope: CoroutineScope) {
  /** The registered files. The value is the number of the last registration of the file. */
  private val registrations: ConcurrentMap<PsiFile, Long> = ConcurrentCollectionFactory.createConcurrentWeakMap()
  private val registrationCount = AtomicLong()
  private val lock = Any()
  private var job: Job? = null
  private var isChecking = false

  fun register(file: PsiFile) {
    registrations[file] = registrationCount.incrementAndGet()
    schedule()
  }

  private fun schedule() {
    synchronized(lock) {
      if (isChecking) {
        return
      }
      job?.cancel()
      job = scope.launch {
        delay(DELAY)
        synchronized(lock) { isChecking = true }
        try {
          checkRegisteredFiles()
        }
        finally {
          synchronized(lock) { isChecking = false }
        }
        if (registrations.entries.isNotEmpty()) {
          schedule()
        }
      }
    }
  }

  private suspend fun checkRegisteredFiles() {
    for ((file, registration) in registrations.entries.toList()) {
      try {
        readAction {
          check(file)
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(e)
      }
      // A file that gets a new registration during the check stays for the next run.
      registrations.remove(file, registration)
    }
  }

  private fun check(file: PsiFile) {
    if (file !is PsiFileImpl || !file.isValid || !BlockSupport.isTooDeep(file)) {
      return
    }
    val documentManager = PsiDocumentManager.getInstance(file.project)
    val document = documentManager.getCachedDocument(file)
    if (document != null && !documentManager.isCommitted(document)) {
      return
    }
    val fileElement = file.treeElement ?: return
    // A collapsed root gives no answer, so the check remembers no hash for it.
    if (TreeUtil.isCollapsedChameleon(fileElement)) {
      return
    }
    val textHash = StringUtil.stringHashCode(file.viewProvider.contents)
    if (file.getUserData(DEEP_TEXT_HASH) == textHash) {
      return
    }
    if (BlockSupportImpl.isWithinDepthLimit(fileElement)) {
      file.putUserData(BlockSupport.TREE_DEPTH_LIMIT_EXCEEDED, null)
      file.putUserData(DEEP_TEXT_HASH, null)
    }
    else {
      file.putUserData(DEEP_TEXT_HASH, textHash)
    }
  }

  /** Waits until the worker has checked each registered file. */
  @TestOnly
  fun waitForScheduledChecks(timeout: Long, timeUnit: TimeUnit) {
    assert(ApplicationManager.getApplication().isUnitTestMode)
    val deadline = System.nanoTime() + timeUnit.toNanos(timeout)
    while (synchronized(lock) { job?.isCompleted == false }) {
      if (System.nanoTime() > deadline) {
        throw TimeoutException("The depth mark check of ${registrations.size} files did not end")
      }
      TimeoutUtil.sleep(10)
      if (EDT.isCurrentThreadEdt()) {
        EDT.dispatchAllInvocationEvents()
      }
    }
  }

  /** The number of the live registered files that the worker did not check yet. */
  @TestOnly
  fun registeredFileCount(): Int = registrations.entries.size

  private companion object {
    val LOG = logger<TreeDepthMarkCheck>()
    val DELAY = 3.seconds

    /** The hash of the text of a file that stays deep. The check skips the file while its text has this hash. */
    val DEEP_TEXT_HASH: Key<Int> = Key.create("TreeDepthMarkCheck.DEEP_TEXT_HASH")
  }
}

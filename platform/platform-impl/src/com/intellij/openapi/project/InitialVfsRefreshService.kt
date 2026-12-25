// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.StartupUiGate
import com.intellij.util.application
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Initiates syncing of VFS in-memory state with on-disk FS state:
 * - marks current project's VFS roots as 'dirty' (which recursively marks all loaded VFS files of current project as 'dirty')
 * - initiate refresh, and:
 *   - [runInitialVfsRefresh]: waits for it to finish
 *   - [scheduleInitialVfsRefresh]: returns control while refresh is running async in the service's scope
 * Mainly, it is called at the end of scanning.
 *
 * Historically, this is needed for a specific case: some files belonging to project B were changed while only project A
 * is opened, and project B is opened afterward. In this case `fsnotifier` doesn't watch for changes in B's files while
 * project B is not opened => VFS events for changes are not generated => on B opening, there is no way to know some
 * VFS files are out of sync with the disk. [InitialVfsRefreshService] fixes that by forcing project files VFS in-memory
 * state to be synced.
 *
 * It turns out to be more generally useful, though: for some reason, we don't have a rule to do `VirtualFile.isDirty() -> refresh()`
 * before any `VirtualFile` access -- which makes code vulnerable in cases some FS changes are not yet synced. This service
 * together with a couple others (like force sync on IDE focus lost-gain) +/- fixes that issue, by closing some of the
 * un-synced windows -- but not all of them.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class InitialVfsRefreshService(private val project: Project, private val coroutineScope: CoroutineScope) {
  private val started: AtomicBoolean = AtomicBoolean(false)
  private val job = CompletableDeferred<Unit>(parent = coroutineScope.coroutineContext.job)

  /**
   * Initiates refresh in the service's scope, and returns control -- i.e. runs refresh asynchronously.
   * Use [awaitInitialVfsRefreshFinished] to wait for initiated refresh to finish
   */
  @Suppress("DuplicatedCode")
  fun scheduleInitialVfsRefresh() {
    if (started.getAndSet(true)) {
      return
    }

    val projectId = project.getLocationHash()
    val logger = logger<InitialVfsRefreshService>()
    if (System.getProperty("ij.indexes.skip.initial.refresh").toBoolean() || application.isUnitTestMode()) {
      logger.debug { "$projectId: initial VFS refresh skipped" }
      job.complete(Unit)
      return
    }

    coroutineScope.launch {
      try {
        logger.info("$projectId: marking roots for initial VFS refresh")
        val roots = markRootsForRefresh()
        logger.info("$projectId: starting initial VFS refresh of ${roots.size} roots")
        val t = System.nanoTime()
        RefreshQueue.getInstance().refresh(recursive = true, roots)
        val duration = NANOSECONDS.toMillis(System.nanoTime() - t)
        logger.info("${projectId}: initial VFS refresh finished in ${duration} ms")
        VfsUsageCollector.logInitialRefresh(project, duration)
      }
      finally {
        job.complete(Unit)
      }
    }
  }

  /** Runs refresh synchronously, blocks until finishes or cancelled */
  @Suppress("DuplicatedCode")
  fun runInitialVfsRefresh() {
    if (started.getAndSet(true)) {
      return
    }

    val projectId = project.getLocationHash()
    val logger = logger<InitialVfsRefreshService>()
    if (System.getProperty("ij.indexes.skip.initial.refresh").toBoolean() || application.isUnitTestMode()) {
      logger.debug { "${projectId}: initial VFS refresh skipped" }
      job.complete(Unit)
      return
    }

    @OptIn(AwaitCancellationAndInvoke::class)
    try {
      logger.info("$projectId: marking roots for initial VFS refresh")
      val roots = markRootsForRefresh()
      logger.info("$projectId: starting initial VFS refresh of ${roots.size} roots")
      val session = RefreshQueue.getInstance().createSession(async = false, recursive = true, null)
      coroutineScope.awaitCancellationAndInvoke { session.cancel() }
      session.addAllFiles(roots)
      val t = System.nanoTime()
      session.launch()
      val duration = NANOSECONDS.toMillis(System.nanoTime() - t)
      logger.info("$projectId: initial VFS refresh finished in $duration ms")
      VfsUsageCollector.logInitialRefresh(project, duration)
    }
    finally {
      job.complete(Unit)
    }
  }

  private fun markRootsForRefresh(): List<VirtualFile> {
    val roots = ProjectRootManagerEx.getInstanceEx(project).markRootsForRefresh()
    if (roots.isNotEmpty()) {
      return roots
    }

    // A project can have no module roots yet (IJPL-265100) => refresh the project directory instead:
    val baseDir = project.basePath?.let(StandardFileSystems.local()::findFileByPath) ?: return roots
    // In this case .markDirtyRecursively() is not enough: it marks only the children already loaded in memory,
    // which ~= all children, _if_ scanning already walked through all project's file tree(s) -- which is the
    // regular case with workspace model, above.
    // But if we're here => scanning likely hasn't happened => we need to mark _all_ the children the persistent
    // VFS knows:
    // TODO: in this branch we can load and refresh normally-excluded folders, like `build/` -- because no workspace
    //       model is available to exclude them
    VfsUtilCore.visitChildrenRecursively(baseDir, object : VirtualFileVisitor<Any>() {
      override fun visitFile(file: VirtualFile): Boolean {
        (file as? NewVirtualFile)?.markDirty()
        return true
      }

      override fun getChildrenIterable(file: VirtualFile): Iterable<VirtualFile> =
        (file as? NewVirtualFile)?.iterInDbChildren() ?: emptyList()
    })
    return listOf(baseDir)
  }

  // A light process never runs the indexing scan that completes this refresh. It counts the refresh as finished
  // once the startup UI gate has opened.
  fun isInitialVfsRefreshFinished(): Boolean =
    if (IdeProductMode.isLight) StartupUiGate.isReady else job.isCompleted

  suspend fun awaitInitialVfsRefreshFinished() {
    if (IdeProductMode.isLight) {
      StartupUiGate.awaitEditorsShown()
      return
    }
    job.await()
  }

  companion object {
    fun getInstance(project: Project): InitialVfsRefreshService = project.service()
  }
}

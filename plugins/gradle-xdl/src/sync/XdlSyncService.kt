// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.XdlBundle
import com.intellij.gradle.xdl.lsp.XdlLspCommands
import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.gradle.xdl.toolkit.XdlToolkit
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.EditorNotifications
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the XDL schema manifest for a build up to date by driving `xdl-gradle-sync`.
 *
 * Why this exists: `xdl-lsp` ships no schemas at all — not even the Gradle bootstrap — so *nothing* in a
 * `.gradle.xdl` script resolves until a sync has written `<build-dir>/.gradle/xdl`. The toolkit expects the
 * user to run that CLI by hand. Wiring it to the IDE's own Gradle sync removes the step, and removes the
 * `--root` class of failures along with it, because the real build root is always passed explicitly.
 *
 * A sync is a *light*, Tooling-API-driven configuration pass that only rewrites the manifest — not a build.
 */
@Service(Service.Level.PROJECT)
class XdlSyncService(private val project: Project, private val scope: CoroutineScope) {

  private val syncLock = Mutex()

  /** build root -> fingerprint of the manifest's snapshotted inputs, as of the last successful sync. */
  private val fingerprints = ConcurrentHashMap<String, String>()

  /** build roots whose manifest we believe is stale; drives the editor notification. */
  private val staleRoots = ConcurrentHashMap.newKeySet<String>()

  /** Overridable in tests so the sync path can be exercised without a real toolkit or Gradle. */
  @Volatile
  private var processRunner: XdlSyncProcessRunner = DefaultProcessRunner

  fun isStale(buildRoot: Path): Boolean {
    if (!XdlBuildLayout.hasManifest(buildRoot)) return true
    if (buildRoot.toString() in staleRoots) return true
    val recorded = fingerprints[buildRoot.toString()] ?: return false
    return recorded != XdlManifestFingerprint.of(buildRoot)
  }

  fun markStale(buildRoot: Path) {
    staleRoots.add(buildRoot.toString())
  }

  /** Schedules a sync on the service scope; safe to call from any thread, including during Gradle import. */
  fun scheduleSync(buildRoot: Path, reason: XdlSyncReason) {
    scope.launch {
      val title = XdlBundle.message("xdl.sync.progress.title", XdlBuildLayout.displayName(buildRoot))
      withBackgroundProgress(project, title) {
        syncLock.withLock { doSync(buildRoot, reason) }
      }
    }
  }

  /** Runs a sync and waits for it. Intended for actions and tests, never for the EDT. */
  @RequiresBackgroundThread
  fun syncAndWait(buildRoot: Path, reason: XdlSyncReason): XdlSyncResult =
    runBlocking { syncLock.withLock { doSync(buildRoot, reason) } }

  private suspend fun doSync(buildRoot: Path, reason: XdlSyncReason): XdlSyncResult {
    if (!XdlBuildLayout.isXdlBuild(buildRoot)) return XdlSyncResult.NotAnXdlBuild

    // A sync runs the build's own configuration code through Gradle. Safe Mode exists to prevent exactly that,
    // so an untrusted project never syncs. The gate sits here to cover every caller, including the automatic
    // missing-manifest sync that fires on a plain file open.
    if (!TrustedProjects.isProjectTrusted(project)) {
      LOG.info("Project is not trusted; skipping XDL schema sync for $buildRoot")
      return XdlSyncResult.ProjectNotTrusted
    }

    val settings = XdlSettings.getInstance(project)
    val executable = XdlToolkit.findExecutable(XdlToolkit.GRADLE_SYNC_EXECUTABLE, settings.toolkitHome)
                     ?: return XdlSyncResult.ToolkitMissing.also {
                       LOG.info("xdl-gradle-sync not found; skipping XDL schema sync for $buildRoot")
                     }

    LOG.info("Syncing XDL schemas for $buildRoot (reason=$reason)")
    val result = processRunner.run(executable, buildRoot)

    when (result) {
      is XdlSyncResult.Success -> {
        fingerprints[buildRoot.toString()] = XdlManifestFingerprint.of(buildRoot)
        staleRoots.remove(buildRoot.toString())
        refreshManifestTree(buildRoot)
        // The server watches `.gradle/xdl/lsp` itself, but an explicit refresh closes the window between a
        // fresh generation landing and the watch firing.
        XdlLspCommands.refreshSchemas(project)
        // The stale and missing-manifest banners do not clear themselves: the manifest tree is not a watched
        // input, so no VFS listener requests an update after a sync.
        EditorNotifications.getInstance(project).updateAllNotifications()
        LOG.info("XDL schema sync finished for $buildRoot: ${result.summary}")
      }
      is XdlSyncResult.Failed -> {
        LOG.warn("XDL schema sync failed for $buildRoot: ${result.messages.joinToString(" | ")}")
        // Fire-and-forget: a caller awaiting the sync must not also wait on the EDT to show a balloon.
        scope.launch { notifySyncFailure(buildRoot, result) }
      }
      else -> Unit
    }
    return result
  }

  /**
   * IDEA never reports an external process's writes under `.gradle`, so the manifest tree has to be refreshed
   * explicitly. Without this, navigating into a materialized bootstrap or derived schema opens nothing.
   */
  private suspend fun refreshManifestTree(buildRoot: Path) {
    val xdlDir = XdlBuildLayout.xdlDir(buildRoot)
    withContext(Dispatchers.IO) {
      val vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(xdlDir) ?: return@withContext
      VfsUtil.markDirtyAndRefresh(false, true, true, vf)
    }
  }

  private suspend fun notifySyncFailure(buildRoot: Path, failure: XdlSyncResult.Failed) {
    withContext(Dispatchers.EDT) {
      NotificationGroupManager.getInstance()
        .getNotificationGroup(NOTIFICATION_GROUP)
        .createNotification(
          XdlBundle.message("xdl.sync.error.title", XdlBuildLayout.displayName(buildRoot)),
          failure.messages.joinToString("\n"),
          NotificationType.WARNING,
        )
        .notify(project)
    }
  }

  @TestOnly
  fun setProcessRunnerForTests(runner: XdlSyncProcessRunner) {
    processRunner = runner
  }

  /**
   * Restores a pristine service. Tests share one light project, so without this a stubbed runner or a recorded
   * fingerprint leaks into the next test class and makes failures depend on execution order.
   */
  @TestOnly
  fun resetForTests() {
    processRunner = DefaultProcessRunner
    fingerprints.clear()
    staleRoots.clear()
  }

  @TestOnly
  fun recordedFingerprint(buildRoot: Path): String? = fingerprints[buildRoot.toString()]

  private object DefaultProcessRunner : XdlSyncProcessRunner {
    override suspend fun run(executable: Path, buildRoot: Path): XdlSyncResult {
      val commandLine = XdlToolkit.createLauncherCommandLine(executable, buildRoot, "sync", buildRoot.toString())
        .withCharset(Charsets.UTF_8)

      val output = try {
        XdlToolkit.runLauncher(commandLine, SYNC_TIMEOUT_MS)
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Exception) {
        return XdlSyncResult.Failed(listOf(e.message ?: e.javaClass.simpleName))
      }

      return when {
        output.isTimeout -> XdlSyncResult.Failed(listOf(XdlBundle.message("xdl.sync.error.timeout")))
        output.exitCode == 0 -> XdlSyncResult.Success(output.stdout.trim().ifEmpty { "ok" })
        else -> XdlSyncResult.Failed(
          XdlSyncOutput.parseFailureMessages(output.stderr, output.exitCode) {
            XdlBundle.message("xdl.sync.error.exit.code", it)
          }
        )
      }
    }
  }

  companion object {
    private val LOG = Logger.getInstance(XdlSyncService::class.java)
    private const val SYNC_TIMEOUT_MS = 5 * 60 * 1000
    const val NOTIFICATION_GROUP: String = "XDL"

    @JvmStatic
    fun getInstance(project: Project): XdlSyncService = project.service()
  }
}

/**
 * The seam between the service and the `xdl-gradle-sync` process.
 *
 * `run` suspends, so the implementation owns its dispatcher and can react to cancellation.
 */
interface XdlSyncProcessRunner {
  suspend fun run(executable: Path, buildRoot: Path): XdlSyncResult
}

enum class XdlSyncReason {
  GRADLE_IMPORT,
  MANUAL,
  MISSING_MANIFEST,
  STALE_MANIFEST,
}

sealed interface XdlSyncResult {
  data class Success(val summary: String) : XdlSyncResult
  data class Failed(val messages: List<String>) : XdlSyncResult
  object ToolkitMissing : XdlSyncResult
  object NotAnXdlBuild : XdlSyncResult
  object ProjectNotTrusted : XdlSyncResult
}

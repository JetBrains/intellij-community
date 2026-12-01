// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.dev.leakDetection

import com.intellij.ide.BrowserUtil
import com.intellij.ide.actions.RevealFileAction
import com.intellij.ide.impl.ProjectUtilCore
import com.intellij.ide.logsUploader.LogUploader
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.ApplicationInfoEx
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.util.MemoryDumpHelper
import com.intellij.util.SystemProperties
import com.intellij.util.system.OS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.awt.datatransfer.StringSelection
import java.lang.management.ManagementFactory
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path

private val LOG = logger<ProjectLeakDetector>()

internal const val NOTIFICATION_GROUP_ID = "Project Leak Detection"
private const val YOUTRACK_NEW_ISSUE_URL = "https://youtrack.jetbrains.com/newIssue"
private const val YOUTRACK_VISIBILITY_GROUP = "jetbrains-team"

// Snapshot upload target (same service used by Report Feedback / Collect Logs via LogUploader).
private const val UPLOADS_URL = "https://uploads.jetbrains.com"

// Action contributed by the performanceTesting plugin; invoked by id so we don't depend on that plugin's module.
private const val CAPTURE_MEMORY_SNAPSHOT_ACTION_ID = "CaptureMemorySnapShot"

// The element type of a primitive array, as `Class.getName()` writes it
private val PRIMITIVE_TYPE_NAMES = mapOf("B" to "byte", "C" to "char", "D" to "double", "F" to "float",
                                         "I" to "int", "J" to "long", "S" to "short", "Z" to "boolean")

// Volatile parts of a field or a class name ignored when deciding whether two paths are the same retention chain
private val ARRAY_INDEX_REGEX = Regex("""\[\d+]""")
private val LAMBDA_ADDRESS_REGEX = Regex("""/0x[0-9a-fA-F]+""")

/**
 * Identifies a retention chain of a leak by the fields and the classes on its reference path.
 * Two leaks with equal signatures differ only in the field values, array indices and lambda addresses.
 */
internal fun leakSignature(leak: LeakInfo): String {
  val path = leak.referencePath.joinToString("\n") { "${stableName(it.field)} ${stableName(it.target.className)}" }
  return "${leak.kind}\n${leak.className}\n$path"
}

private fun stableName(name: String): String = name.replace(ARRAY_INDEX_REGEX, "[]").replace(LAMBDA_ADDRESS_REGEX, "/")

/** A leaked Project or Editor instance found by the "Detect Project Leaks" action. */
internal class InteractiveLeakedInstanceException(message: String) : RuntimeException(message)

/** Surfaces [ProjectLeakDetector] results: a balloon notification (with actions) plus a `LOG.error` so Diogen collects them. */
@ApiStatus.Internal
class LeakReporter(private val coroutineScope: CoroutineScope) {
  /**
   * Logs each exception of [buildInteractiveExceptions] in an internal IDE and shows a notification.
   * The notification actions use the [buildInteractiveReport] of [leaks].
   */
  fun reportInteractive(project: Project?, leaks: List<LeakInfo>) {
    val group = NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP_ID)
    if (leaks.isEmpty()) {
      group.createNotification(DevLeakDetectionBundle.message("notification.title.no.leaks"),
                               DevLeakDetectionBundle.message("notification.content.no.leaks"),
                               NotificationType.INFORMATION)
        .notify(project)
      return
    }

    // Logged at error level on purpose: this is how the results are collected from internal builds (Diogen).
    if (ApplicationManager.getApplication().isInternal) {
      for (exception in buildInteractiveExceptions(leaks)) {
        LOG.error(exception)
      }
    }
    val report = buildInteractiveReport(leaks)

    val type = if (leaks.any { it.kind == LeakKind.PROJECT }) NotificationType.ERROR else NotificationType.WARNING
    val notification = group.createNotification(DevLeakDetectionBundle.message("notification.title.leaks.found"),
                                                DevLeakDetectionBundle.message("notification.content.leaks.found", leaks.size),
                                                type)
    if (ApplicationInfoEx.getInstanceEx().isVendorJetBrains) { // we do not need third-party issues in YouTrack
      notification.addAction(NotificationAction.createSimple(DevLeakDetectionBundle.message("notification.action.create.ticket")) {
        createTicket(project, leaks, report)
      })
    }
    notification.addAction(NotificationAction.createSimple(DevLeakDetectionBundle.message("notification.action.copy.report")) {
        copyToClipboard(report)
      })

    // Offer "Capture memory snapshot" only when the performanceTesting plugin provides that action.
    val captureAction = ActionManager.getInstance().getAction(CAPTURE_MEMORY_SNAPSHOT_ACTION_ID)
    if (captureAction != null) {
      notification.addAction(NotificationAction.create(DevLeakDetectionBundle.message("notification.action.capture.memory.snapshot")) { e, _ ->
        val event = AnActionEvent.createEvent(captureAction, e.dataContext, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, e.inputEvent)
        ActionUtil.performAction(captureAction, event)
      })
    }

    notification.notify(project)
  }

  /**
   * Groups [leaks] by [leakSignature] and builds one [InteractiveLeakedInstanceException] per group.
   * The exception message has the form of [buildIdleReport].
   */
  internal fun buildInteractiveExceptions(leaks: List<LeakInfo>): List<InteractiveLeakedInstanceException> =
    leaks.groupBy(::leakSignature).values.map { InteractiveLeakedInstanceException(buildIdleReport(it)) }

  /**
   * Builds the leak report.
   */
  fun buildInteractiveReport(leaks: List<LeakInfo>): String = buildString {
    append("IDE state: ").append(ideStateInfo()).append('\n')
    append("OS: ").append(osInfo()).append("\n\n")
    append("```\n")
    append(ideInfo()).append("\n\n")
    append(buildLeaksReport(leaks, masked = false).trimEnd('\n')).append("\n```")
  }

  /**
   * Builds the leak report of the idle run: the leak entries of [buildInteractiveReport] without the IDE, OS and JVM header and without the Markdown fence.
   */
  fun buildIdleReport(leaks: List<LeakInfo>): String = buildLeaksReport(leaks, true).trimEnd('\n')

  private fun ideStateInfo(): String {
    val openProjects = ProjectUtilCore.getOpenProjects()
    return when {
      openProjects.isEmpty() && WelcomeFrame.getInstance() != null -> "All projects are closed, welcome screen"
      openProjects.isEmpty() -> "All projects are closed"
      else -> "${openProjects.size} project(s) open: ${openProjects.joinToString { it.name }}"
    }
  }

  private fun osInfo(): String {
    val name = System.getProperty("os.name", "unknown")
    return when {
      OS.isGenericUnix() && System.getenv("WAYLAND_DISPLAY") != null -> "$name, Wayland"
      OS.isGenericUnix() -> "$name, X11"
      else -> name
    }
  }

  private fun ideInfo(): String {
    val appInfo = ApplicationInfoEx.getInstanceEx()
    val nonBundled = PluginManagerCore.loadedPlugins.filter { !it.isBundled }.sortedBy { it.name }
    val uptimeMs = ManagementFactory.getRuntimeMXBean().uptime
    val hours = uptimeMs / 3_600_000
    val minutes = (uptimeMs % 3_600_000) / 60_000
    return buildString {
      append("# IDE: ").append(appInfo.fullApplicationName).append(" Build #").append(appInfo.build.asString()).append('\n')
      append("# JVM: ").append(System.getProperty("java.runtime.version", "unknown")).append(' ')
        .append(System.getProperty("os.arch", "")).append('\n')
      append("# Uptime: ").append(hours).append("h ").append(minutes).append("m\n")
      append("# Non-bundled plugins (").append(nonBundled.size).append("): ")
        .append(nonBundled.joinToString(", ") { "${it.name} (${it.version})" })
    }
  }

  private fun buildLeaksReport(leaks: List<LeakInfo>, masked: Boolean): String {
    // Squash leaks that share the same structural reference path (ignoring identity hashes and array indices), so a
    // report with many near-identical retention chains stays readable: each distinct path is printed only once.
    val groups = LinkedHashMap<String, MutableList<LeakInfo>>()
    for (leak in leaks) {
      val key = leakSignature(leak)
      groups.getOrPut(key) { ArrayList() }.add(leak)
    }

    val sb = StringBuilder()
    sb.append("Project leak detection found ").append(leaks.size).append(" leaked instance(s)")
    if (groups.size < leaks.size) {
      sb.append(" in ").append(groups.size).append(" distinct retention path(s)")
    }
    sb.append(":\n\n")

    groups.values.forEachIndexed { index, group ->
      val representative = group.first()
      sb.append('#').append(index + 1).append(' ').append(representative.kind).append(' ').append(representative.className)
      if (group.size == 1) {
        sb.append('@').append(Integer.toHexString(representative.identityHashCode)).append('\n')
        if (!masked) {
          sb.append("  instance: ").append(representative.description).append('\n')
        }
        representative.staleForMs?.let { sb.append("  retained for: ").append(it).append(" ms after disposal\n") }
        if (!masked) {
          representative.creationTrace?.let { sb.append("  created at: ").append(it).append('\n') }
        }
      }
      else {
        sb.append(" — ").append(group.size).append(" instances sharing this path\n")
        sb.append("  instances:\n")
        for (leak in group) {
          sb.append("    @").append(Integer.toHexString(leak.identityHashCode))
          if (!masked) {
            sb.append(' ').append(leak.description)
          }
          leak.staleForMs?.let { sb.append(" (retained ").append(it).append(" ms after disposal)") }
          sb.append('\n')
        }
      }
      sb.append("  reference path:\n").append(renderReferencePath(representative.referencePath, masked).prependIndent("    ")).append('\n')
      representative.disposerParentChain?.let {
        sb.append("  Disposer parent chain:\n").append(renderDisposerParentChain(it, masked).prependIndent("    ")).append('\n')
      }
      sb.append('\n')
    }
    return sb.toString()
  }

  private fun renderReferencePath(path: List<ReferenceStep>, masked: Boolean): String {
    return path.joinToString("\n") { step ->
      buildString {
        append("via '").append(step.field).append('\'')
        if (!masked) {
          append("; Value: '").append(step.target.text).append('\'')
        }
        else {
          append("; Value: '").append(maskedValue(step.target.className)).append(disposedSuffix(step.target, true)).append('\'')
        }
        append(" of class ").append(step.target.className)
        if (!masked) {
          step.rootDescription?.let { append("\n (from ").append(it).append(')') }
        }
      }
    }
  }

  private fun renderDisposerParentChain(chain: List<ObjectRendering>, masked: Boolean): String {
    val lines = chain.map { if (masked) it.className + disposedSuffix(it, true) else "${it.text} (${it.className})" } + "ROOT"
    return lines.withIndex().joinToString("\n") { (index, line) -> if (index == 0) line else "  <- $line" }
  }

  /**
   * Marks a disposed [Disposable] as `com.intellij.openapi.project.impl.ProjectImpl.toString` does.
   * Only the masked report needs the mark, because it hides [ObjectRendering.text].
   */
  private fun disposedSuffix(rendering: ObjectRendering, masked: Boolean): String =
    if (masked && rendering.isDisposedDisposable) " (disposed)" else ""

  /**
   * The value of a step of the masked report: `Project()` for `com.intellij.openapi.project.impl.ProjectImpl` and
   * `Object[]` for `[Ljava.lang.Object;`. The same line prints the full class name after `of class`.
   */
  private fun maskedValue(className: String): String = arrayTypeName(className) ?: "${shortName(className)}()"

  /**
   * The name of the class without the package and without an `Impl` suffix: `Project` for
   * `com.intellij.openapi.project.impl.ProjectImpl`.
   */
  private fun shortName(className: String): String {
    val name = className.substringAfterLast('.')
    return name.removeSuffix("Impl").ifEmpty { name }
  }

  /**
   * The source form of the name of an array class: `Object[]` for `[Ljava.lang.Object;`, `int[][]` for `[[I`.
   * Null when [className] is not an array, or when its element type has an unknown form.
   */
  private fun arrayTypeName(className: String): String? {
    val dimensions = className.takeWhile { it == '[' }.length
    if (dimensions == 0) return null

    val element = className.substring(dimensions)
    val elementName = when {
      element.startsWith('L') && element.endsWith(';') -> shortName(element.substring(1, element.length - 1))
      else -> PRIMITIVE_TYPE_NAMES[element] ?: return null
    }
    return elementName + "[]".repeat(dimensions)
  }

  private fun copyToClipboard(report: String) {
    CopyPasteManager.getInstance().setContents(StringSelection(report))
  }

  /**
   * Captures a memory snapshot and uploads it to [UPLOADS_URL],
   * then opens a prefilled YouTrack issue whose description links to the uploaded snapshot and copies the report to the clipboard.
   * The opened draft is restricted to [YOUTRACK_VISIBILITY_GROUP] visibility, since the report may contain internal data.
   *
   * If the upload fails or is canceled, falls back to opening [UPLOADS_URL] and revealing the snapshot file so it can be
   * uploaded manually.
   */
  private fun createTicket(project: Project?, leaks: List<LeakInfo>, report: String) {
    copyToClipboard(report)
    coroutineScope.launch {
      val snapshot = captureUnderProgress(project, "progress.title.capturing.snapshot", "modal.progress.title.capturing.snapshot") {
        captureSnapshot()
      }

      // Upload the snapshot so it can be linked from the ticket; null if capture/upload failed or was canceled.
      val browseUrl = if (snapshot != null) uploadSnapshotOrNull(project, snapshot) else null

      withContext(Dispatchers.EDT) {
        BrowserUtil.browse(createTicketUrl(leaks, snapshot, browseUrl))
        if (browseUrl == null && snapshot != null) {
          // Upload unavailable: let the reporter upload the snapshot manually.
          BrowserUtil.browse(UPLOADS_URL)
          RevealFileAction.openFile(snapshot)
        }
      }
    }
  }

  private suspend fun <T> captureUnderProgress(project: Project?, backgroundTitleKey: String, modalTitleKey: String, action: suspend () -> T): T =
    if (project != null) {
      withBackgroundProgress(project, DevLeakDetectionBundle.message(backgroundTitleKey), cancellable = true) {
        action()
      }
    }
    else {
      withModalProgress(ModalTaskOwner.guess(), DevLeakDetectionBundle.message(modalTitleKey), TaskCancellation.cancellable()) {
        action()
      }
    }

  /**
   * Uploads [snapshot] to [UPLOADS_URL] under a cancellable progress and returns its browse URL, or `null` if the upload
   * failed or the user canceled it (in which case the caller falls back to a manual upload).
   */
  private suspend fun uploadSnapshotOrNull(project: Project?, snapshot: Path): String? {
    if (!Registry.`is`("dev.leak.detection.autoupload.snapshot")) {
      LOG.info("Memory snapshot upload is turned off by a registry key (dev.leak.detection.autoupload.snapshot)")
      return null
    }

    return try {
      captureUnderProgress(project, "progress.title.uploading.snapshot", "modal.progress.title.uploading.snapshot") {
        // runInterruptible ties cancellation to thread interruption so the blocking upload aborts immediately;
        // LogUploader.uploadFile is a blocking JDK HttpClient.send call with no cancellation checks of its own.
        runInterruptible(Dispatchers.IO) {
          LogUploader.getBrowseUrl(LogUploader.uploadFile(snapshot))
        }
      }
    }
    catch (e: CancellationException) {
      // If the enclosing scope itself was canceled, rethrow to preserve structured concurrency.
      if (!currentCoroutineContext().isActive) throw e

      // Only the upload progress was canceled by the user: keep going with a manual-upload fallback.
      LOG.info("Memory snapshot upload cancelled; the ticket will point to a manual upload")
      null
    }
    catch (e: Exception) {
      // Rethrow if the enclosing scope was canceled; otherwise fall back to a manual upload.
      currentCoroutineContext().ensureActive()

      // A canceled upload surfaces here as an interrupted blocking call (LogUploader wraps InterruptedException).
      if (e.cause is InterruptedException) {
        LOG.info("Memory snapshot upload interrupted; the ticket will point to a manual upload")
      }
      else {
        LOG.warn("Failed to upload memory snapshot for the leak ticket", e)
      }

      null
    }
  }

  private fun captureSnapshot(): Path? {
    if (!MemoryDumpHelper.memoryDumpAvailable()) {
      LOG.warn("Memory dump is not available; creating the leak ticket without a snapshot")
      return null
    }
    return try {
      val folder = System.getProperty("snapshots.path", SystemProperties.getUserHome())
      val file = Path.of(folder, "projectLeak-${System.currentTimeMillis()}.hprof")
      MemoryDumpHelper.captureMemoryDump(file.toString())
      file
    }
    catch (e: Exception) {
      LOG.warn("Failed to capture memory snapshot for the leak ticket", e)
      null
    }
  }

  private fun createTicketUrl(leaks: List<LeakInfo>, snapshot: Path?, browseUrl: String?): String {
    val summary = "Project or Editor leak detected"
    val description = buildString {
      append("Detected ").append(leaks.size).append(" leaked instance(s) in a running IDE.\n")
      append("The full report (reference paths) has been copied to the clipboard and is also in the IDE log (idea.log).\n\n")
      leaks.take(5).forEach { append("- ").append(it.kind).append(' ').append(it.className).append('\n') }
      append('\n')
      when {
        browseUrl != null -> append("Memory snapshot: ").append(browseUrl).append('\n')
        snapshot != null -> append("Memory snapshot: upload the revealed file to ").append(UPLOADS_URL).append(" and paste the link here.\n")
        else -> append("Memory snapshot: capture was unavailable.\n")
      }
    }

    val visibilityCommand = "visible to $YOUTRACK_VISIBILITY_GROUP"
    return "$YOUTRACK_NEW_ISSUE_URL?project=IJPL&summary=${encode(summary)}" +
           "&description=${encode(description)}&c=${encode(visibilityCommand)}"
  }

  private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
}

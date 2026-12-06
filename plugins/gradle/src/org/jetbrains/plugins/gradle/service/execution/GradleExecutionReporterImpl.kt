// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.execution

import com.intellij.build.FileNavigatable
import com.intellij.build.FilePosition
import com.intellij.build.events.BuildIssueEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.issue.BuildIssue
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.fs.getPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.pom.Navigatable
import org.gradle.tooling.model.build.BuildEnvironment
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.plugins.gradle.issue.GradleIssueChecker
import org.jetbrains.plugins.gradle.issue.GradleIssueData
import org.jetbrains.plugins.gradle.issue.GradleIssueFailure
import org.jetbrains.plugins.gradle.issue.GradleIssueMerger
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionReporter.GradleExecutionFailureReport
import org.jetbrains.plugins.gradle.service.project.BaseProjectImportErrorHandler.getErrorFilePosition
import org.jetbrains.plugins.gradle.statistics.GradleModelBuilderMessageCollector
import org.jetbrains.plugins.gradle.statistics.GradleModelBuilderMessageCollector.FailureGroup
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.io.Closeable
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.isRegularFile

private val LOG = logger<GradleExecutionReporter>()

@Internal
class GradleExecutionReporterImpl(
  private val projectPath: String,
  private val taskId: ExternalSystemTaskId,
  private val listener: ExternalSystemTaskNotificationListener,
  private val delegatedBuild: Boolean,
) : GradleExecutionReporter, Closeable {

  var buildEnvironment: BuildEnvironment? = null

  private val projectRoot: Path
    get() = buildEnvironment.getProjectRootPath() ?: Path.of(projectPath)

  private val hasFailures = AtomicBoolean(false)

  private val processedMessageKeys = HashSet<MessageKey>()
  private val processedIssueKeys = HashSet<IssueKey>()
  private val pendingIssues = ArrayList<Pair<BuildIssue, FilePosition?>>()

  fun hasFailures(): Boolean = hasFailures.get()

  override fun failure(failure: GradleIssueFailure): GradleExecutionFailureReport =
    GradleExecutionFailureReportImpl(this, failure)

  override fun issue(issue: BuildIssue) {
    if (processedIssueKeys.add(IssueKey(issue.title, issue.description, null))) {
      pendingIssues += issue to null
    }
  }

  fun removePendingIssues(issues: Collection<BuildIssue>) {
    pendingIssues.removeIf { (pendingIssue, _) ->
      issues.any { it.title == pendingIssue.title && it.description == pendingIssue.description }
    }
  }

  private fun reportFailure(report: GradleExecutionFailureReportImpl) {
    if (report.severity == GradleExecutionFailureReport.Severity.ERROR) {
      hasFailures.set(true)
    }
    reportFusEvent(report)
    reportLoggerEvent(report)
    reportBuildEvent(report)
  }

  private fun reportFusEvent(report: GradleExecutionFailureReportImpl) {
    val group = report.group ?: return
    val kind = when (report.severity) {
      GradleExecutionFailureReport.Severity.ERROR -> GradleModelBuilderMessageCollector.FailureKind.ERROR
      GradleExecutionFailureReport.Severity.WARNING -> GradleModelBuilderMessageCollector.FailureKind.WARNING
      GradleExecutionFailureReport.Severity.INFO -> GradleModelBuilderMessageCollector.FailureKind.INFO
    }
    GradleModelBuilderMessageCollector.logFailure(taskId.project, taskId.id, kind, group)
  }

  private fun reportLoggerEvent(report: GradleExecutionFailureReportImpl) {
    val text = report.text ?: report.failure.description ?: report.failure.text
    when (report.isInternal) {
      true -> LOG.error(text)
      else -> LOG.debug(text)
    }
  }

  private fun reportBuildEvent(report: GradleExecutionFailureReportImpl) {
    if (delegatedBuild &&
        report.group == FailureGroup.RESOURCE_FILTER_MODEL_GROUP &&
        report.severity == GradleExecutionFailureReport.Severity.WARNING) {
      return
    }

    when (Registry.`is`("gradle.show.suppressed.failure.events")) {
      true -> {
        reportMessageEvent(report)
        reportIssueEvent(report)
      }
      else -> {
        val isIssueEventReported = reportIssueEvent(report)
        if (!report.isSuppressed && !isIssueEventReported) {
          reportMessageEvent(report)
        }
      }
    }
  }

  private fun reportMessageEvent(report: GradleExecutionFailureReportImpl) {
    val title = report.title ?: report.failure.message ?: return
    val description = report.text ?: report.failure.description ?: report.failure.message ?: return
    val filePosition = getErrorFilePosition(report.failure, projectRoot)
    val messageEventKind = report.severity.getEventKind()
    if (processedMessageKeys.add(MessageKey(messageEventKind, title, description, filePosition))) {
      val messageEvent = MessageEvent.builder(title, messageEventKind)
        .withDescription(description)
        .withParentId(taskId)
        .withFilePosition(filePosition)
        .withNavigatable(createFileNavigatable(report) ?: createTargetNavigatable(report))
        .build()
      listener.onStatusChange(ExternalSystemBuildEvent(taskId, messageEvent))
    }
  }

  private fun GradleExecutionFailureReport.Severity.getEventKind(): MessageEvent.Kind {
    return when (this) {
      GradleExecutionFailureReport.Severity.ERROR -> MessageEvent.Kind.ERROR
      GradleExecutionFailureReport.Severity.WARNING -> MessageEvent.Kind.WARNING
      GradleExecutionFailureReport.Severity.INFO -> MessageEvent.Kind.INFO
    }
  }

  private fun reportIssueEvent(report: GradleExecutionFailureReportImpl): Boolean {
    val filePosition = getErrorFilePosition(report.failure, projectRoot)
    val issueData = GradleIssueData.createIssueData(projectRoot, report.failure, buildEnvironment, filePosition)
    val issues = GradleIssueChecker.getKnownIssuesCheckList().mapNotNull { it.check(issueData) }
    for (issue in issues) {
      if (processedIssueKeys.add(IssueKey(issue.title, issue.description, filePosition))) {
        pendingIssues += issue to filePosition
      }
    }
    return issues.isNotEmpty()
  }

  private fun createFileNavigatable(report: GradleExecutionFailureReportImpl): Navigatable? {
    val filePosition = getErrorFilePosition(report.failure, projectRoot) ?: return null
    return FileNavigatable(taskId.project, filePosition)
  }

  private fun createTargetNavigatable(report: GradleExecutionFailureReportImpl): Navigatable? {
    val targetPath = report.targetPath ?: return null
    val buildFile = GradleConstants.KNOWN_GRADLE_FILES.asSequence()
                      .map { targetPath.resolve(it) }
                      .firstOrNull { it.isRegularFile() }
                    ?: return null
    return FileNavigatable(taskId.project, FilePosition(buildFile, 0, 0))
  }

  override fun close() {
    flushPendingIssues()
  }

  private fun flushPendingIssues() {
    pendingIssues.groupBy { it.second }
      .forEach { (position, issuesByPosition) ->
        var nonMergedIssues = issuesByPosition
        GradleIssueMerger.EP_NAME.forEachExtensionSafe { merger ->
          val (applicableIssues, nonApplicableIssues) = nonMergedIssues.partition { merger.isApplicable(it.first) }
          if (applicableIssues.isNotEmpty()) {
            applicableIssues.map { it.first }
              .let { merger.merge(it) }
              .forEach { reportIssue(it, position) }
          }
          nonMergedIssues = nonApplicableIssues
        }
        nonMergedIssues.forEach { reportIssue(it.first, position) }
      }
  }

  private fun reportIssue(issue: BuildIssue, position: FilePosition?) {
    val issueEvent = BuildIssueEvent.builder(issue, MessageEvent.Kind.ERROR)
      .withParentId(taskId)
      .withFilePosition(position)
      .build()
    listener.onStatusChange(ExternalSystemBuildEvent(taskId, issueEvent))
  }

  private fun BuildEnvironment?.getProjectRootPath(): Path? {
    if (this == null) {
      return null
    }
    val projectRootPath = buildIdentifier?.rootDir?.path ?: return null
    return taskId.project
      .getEelDescriptor()
      .getPath(projectRootPath)
      .asNioPath()
  }

  private data class MessageKey(
    val kind: MessageEvent.Kind,
    val title: @NlsSafe String,
    val description: String,
    val filePosition: FilePosition?,
  )

  private data class IssueKey(
    val title: String,
    val description: String,
    val filePosition: FilePosition?,
  )

  private data class GradleExecutionFailureReportImpl(
    private val failureHandler: GradleExecutionReporterImpl,
    val failure: GradleIssueFailure,
    val severity: GradleExecutionFailureReport.Severity = GradleExecutionFailureReport.Severity.ERROR,
    val isInternal: Boolean = false,
    val isSuppressed: Boolean = false,
    val group: FailureGroup? = null,
    val title: @NlsSafe String? = null,
    val text: @NlsSafe String? = null,
    val targetPath: Path? = null,
  ) : GradleExecutionFailureReport {

    override fun withSeverity(severity: GradleExecutionFailureReport.Severity): GradleExecutionFailureReportImpl =
      copy(severity = severity)

    override fun withInternal(isInternal: Boolean): GradleExecutionFailureReportImpl =
      copy(isInternal = isInternal)

    override fun withSuppressed(isSuppressed: Boolean): GradleExecutionFailureReportImpl =
      copy(isSuppressed = isSuppressed)

    override fun withGroup(group: FailureGroup?): GradleExecutionFailureReportImpl =
      copy(group = group)

    override fun withTitle(title: @NlsSafe String?): GradleExecutionFailureReportImpl =
      copy(title = title)

    override fun withText(text: @NlsSafe String?): GradleExecutionFailureReportImpl =
      copy(text = text)

    override fun withTargetPath(targetPath: Path?): GradleExecutionFailureReportImpl =
      copy(targetPath = targetPath)

    override fun report(): Unit =
      failureHandler.reportFailure(this)
  }
}

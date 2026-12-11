package com.intellij.platform.lsp.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.execution.process.AnsiEscapeDecoder
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAndEdtWriteAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.impl.features.LspFeaturesRefreshing
import com.intellij.platform.lsp.impl.features.executeCommandExpectingWorkspaceEdit
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.platform.lsp.impl.serviceView.LspClientConsole
import com.intellij.platform.lsp.impl.serviceView.LspServiceViewSupport
import com.intellij.platform.lsp.impl.serviceView.ShowLspServerLogAction
import com.intellij.platform.lsp.impl.util.LspWorkspaceEditApplier
import com.intellij.platform.lsp.util.getOffsetInDocument
import com.intellij.platform.util.progress.reportRawProgress
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.future
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.LogTraceParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowDocumentResult
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentContentRefreshParams
import org.eclipse.lsp4j.UnregistrationParams
import org.eclipse.lsp4j.WorkDoneProgressBegin
import org.eclipse.lsp4j.WorkDoneProgressCancelParams
import org.eclipse.lsp4j.WorkDoneProgressCreateParams
import org.eclipse.lsp4j.WorkDoneProgressEnd
import org.eclipse.lsp4j.WorkDoneProgressReport
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceFolder
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

internal class LspServerNotificationsHandlerImpl(private val lspClient: LspClientImpl) : LspServerNotificationsHandler {
  val project = lspClient.project

  private data class ProgressTask(
    val text: @NlsSafe String,
    val details: @NlsSafe String? = null,
    val fraction: Double? = null,
  )

  private val progressTasks = ConcurrentHashMap<String, ProgressTask>()
  private val progressJobs = ConcurrentHashMap<String, Job>()

  /**
   * The responses to the `window/showMessageRequest` requests that the user has not answered yet, with their notifications.
   * The Notifications tool window can keep a notification for a long time. Through the response, lsp4j holds the old client.
   * So [releasePendingMessageRequests] clears these references when the client stops.
   */
  private val pendingMessageRequests = ConcurrentHashMap<AtomicReference<CompletableFuture<MessageActionItem>?>, Notification>()

  private val ansiDecoder = AnsiEscapeDecoder()

  /**
   * When set (by [executeCommandExpectingWorkspaceEdit]), incoming `workspace/applyEdit` requests are handled by
   * this handler instead of being applied in the usual way. Written and read on different threads, hence `@Volatile`.
   */
  @Volatile
  internal var nextApplyEditHandler: ((WorkspaceEdit) -> Unit)? = null

  override fun applyEdit(params: ApplyWorkspaceEditParams): CompletableFuture<ApplyWorkspaceEditResponse> {
    nextApplyEditHandler?.let { handler ->
      nextApplyEditHandler = null
      handler(params.edit)
      // a bit of cheating here: at this moment the edit is not yet applied; there are no known issues because of that
      return completedFuture(ApplyWorkspaceEditResponse(true))
    }

    val future = CompletableFuture<ApplyWorkspaceEditResponse>()

    LspClientManagerImpl.getInstanceImpl(project).cs.launch {
      try {
        readAndEdtWriteAction {
          val applier = LspWorkspaceEditApplier.create(lspClient, params.edit)
                        ?: return@readAndEdtWriteAction value(Unit)
          @Suppress("HardCodedStringLiteral")
          val commandName = params.label
                            ?: LspBundle.message("code.change.from.server", lspClient.descriptor.presentableName)
          writeCommandAction(project, commandName) {
            applier.applyWorkspaceEdit()
            future.complete(ApplyWorkspaceEditResponse(true))
            Unit
          }
        }
      }
      finally {
        if (!future.isDone) {
          future.complete(ApplyWorkspaceEditResponse(false))
        }
      }
    }

    return future
  }

  override fun registerCapability(params: RegistrationParams): CompletableFuture<Void> {
    params.registrations.forEach { lspClient.dynamicCapabilities.registerCapability(it) }
    restartHighlightingIfNeeded(params.registrations.map { it.method })
    return completedFuture(null)
  }

  override fun unregisterCapability(params: UnregistrationParams): CompletableFuture<Void> {
    params.unregisterations.forEach { lspClient.dynamicCapabilities.unregisterCapability(it) }
    return completedFuture(null)
  }

  private fun restartHighlightingIfNeeded(registeredCapabilities: List<String>) {
    val needsInlayHintRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.inlayHint.first ||
      it == LspDynamicCapabilities.documentColor.first
    }

    val needsFoldingUpdate = registeredCapabilities.any {
      it == LspDynamicCapabilities.foldingRange.first
    }

    val needsDaemonRestart = registeredCapabilities.any {
      it == LspDynamicCapabilities.documentLink.first ||
      it == LspDynamicCapabilities.diagnostic.first ||
      it == LspDynamicCapabilities.documentHighlight.first
    }

    // A registration that replaces an earlier one — servers re-register after re-reading their configuration — means
    // the diagnostics pulled through the previous one are stale. Restarting the daemon alone doesn't re-request them:
    // the cache is only considered stale when the PSI changed, which it didn't.
    val needsDiagnosticsRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.diagnostic.first
    }

    val needsCodeLensesRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.codeLens.first
    }

    val needsSemanticTokensRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.semanticTokens.first
    }

    val needsCodeActionsRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.codeAction.first
    }

    val needsInheritanceMarkersRefresh = registeredCapabilities.any {
      it == LspDynamicCapabilities.documentSymbol.first ||
      it == LspDynamicCapabilities.prepareTypeHierarchy.first ||
      it == LspDynamicCapabilities.implementation.first
    }

    if (needsInlayHintRefresh) {
      lspClient.refreshInlayHints()
    }

    if (needsDiagnosticsRefresh) {
      lspClient.refreshDiagnostics()
    }

    if (needsCodeLensesRefresh) {
      LspFeaturesRefreshing.refreshCodeLenses(project)
    }

    if (needsSemanticTokensRefresh) {
      lspClient.refreshSemanticTokens()
    }

    if (needsCodeActionsRefresh) {
      lspClient.forEachOpenedFile { LspHighlightingApplier.getInstance(project).scheduleHighlightingRefresh(it) }
    }

    if (needsInheritanceMarkersRefresh) {
      lspClient.forEachOpenedFile {
        lspClient.highlightingCacheRegistry.inheritanceMarkersCache.forceFullRepull(it)
        LspFeaturesRefreshing.restartDaemonForFile(project, it)
      }
    }

    if (needsFoldingUpdate) {
      for (fileEditor in FileEditorManager.getInstance(project).allEditors) {
        if (fileEditor is TextEditor) {
          // Also calls `DaemonCodeAnalyzer.restart` internally
          CodeFoldingManager.getInstance(project).scheduleAsyncFoldingUpdate(fileEditor.editor)
        }
      }
    }

    // Folding update already restarts the daemon internally, so only restart explicitly when it wasn't triggered.
    if (needsDaemonRestart && !needsFoldingUpdate) {
      DaemonCodeAnalyzer.getInstance(project).restart("LspClientManagerImpl.registerCapabilities")
    }
  }

  override fun telemetryEvent(`object`: Any) {}

  override fun publishDiagnostics(params: PublishDiagnosticsParams) {
    if (!project.isDisposed) lspClient.diagnosticsReceived(params)
  }

  override fun showDocument(params: ShowDocumentParams): CompletableFuture<ShowDocumentResult> {
    val uri = params.uri

    @Suppress("HttpUrlsUsage")
    if (uri.startsWith("http://") || uri.startsWith("https://")) {
      BrowserUtil.browse(uri, project)
      return completedFuture(ShowDocumentResult(true))
    }

    // the target can be a dynamic file, whose text needs a server request: never wait for it on the LSP message thread.
    // A server `$/cancelRequest` cancels the returned future, and so the coroutine and the content request.
    return LspClientManagerImpl.getInstanceImpl(project).cs.future {
      val file = lspClient.dynamicFiles.findTargetFile(uri) ?: return@future ShowDocumentResult(false)
      val opened = withContext(Dispatchers.EDT) { openFile(file, focusEditor = params.takeFocus != false, params.selection) }
      ShowDocumentResult(opened)
    }
  }

  /** Opens [file] in an editor and selects [selection]. Returns `false` when no text editor opens. */
  @RequiresEdt
  private fun openFile(file: VirtualFile, focusEditor: Boolean, selection: Range?): Boolean {
    if (!file.isValid) return false

    if (selection != null) {
      val document = FileDocumentManager.getInstance().getDocument(file)
      if (document != null) {
        val startOffset = getOffsetInDocument(document, selection.start)
        val endOffset = getOffsetInDocument(document, selection.end)
        if (startOffset != null && endOffset != null) {
          val editor =
            FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, startOffset), focusEditor)
          editor?.takeIf { startOffset != endOffset }?.selectionModel?.setSelection(startOffset, endOffset)
          return editor != null
        }
      }
    }

    return FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file), focusEditor) != null
  }

  override fun workspaceFolders(): CompletableFuture<List<WorkspaceFolder>> {
    if (project.isDisposed) return completedFuture(emptyList())

    return completedFuture(lspClient.descriptor.roots.map { root ->
      WorkspaceFolder(lspClient.descriptor.getFileUri(root), root.name)
    })
  }

  override fun configuration(params: ConfigurationParams): CompletableFuture<List<Any?>> {
    if (project.isDisposed) return completedFuture(Collections.emptyList())

    return completedFuture(params.items.map { lspClient.descriptor.getWorkspaceConfiguration(it) })
  }

  override fun createProgress(params: WorkDoneProgressCreateParams): CompletableFuture<Void> = completedFuture(null)

  override fun notifyProgress(params: ProgressParams) {
    if (project.isDisposed) return

    // A request that runs with a partialResultToken takes every notification of its own token.
    // See LspClient.sendRequestWithPartialResults; a token of any other origin falls through to the work-done progress below.
    if (lspClient.partialResults.dispatch(params)) return

    val token = params.token
    val tokenId = token.map({ it }, { it.toString() })

    fun Int?.toFraction() = this?.let { (it / 100.0).coerceIn(0.0, 1.0) }

    when (val value = params.value.left) {
      is WorkDoneProgressBegin -> {
        progressJobs[tokenId]?.cancel()

        // A Begin after the server stopped must not start an indicator: End will never arrive,
        // and cancelAllProgress() has already run, so nothing would ever stop the indicator
        if (lspClient.state == LspServerState.ShutdownNormally || lspClient.state == LspServerState.ShutdownUnexpectedly) return

        val job = LspClientManagerImpl.getInstanceImpl(project).cs.launch {

          progressTasks[tokenId] = ProgressTask(
            text = value.title,
            details = value.message,
            fraction = value.percentage.toFraction(),
          )

          withBackgroundProgress(project,
                                 LspBundle.message("progress.title.progress", lspClient.descriptor.presentableName),
                                 cancellable = value.cancellable ?: false) {

            coroutineContext.job.invokeOnCompletion { throwable ->
              // A cancellation while the server is running means the user cancelled the indicator, so tell the server.
              // A cancellation after the server stopped comes from cancelAllProgress(). The client skips the notification then.
              if (throwable is CancellationException && value.cancellable == true) {
                lspClient.sendNotification { it.cancelProgress(WorkDoneProgressCancelParams(token)) }
              }
              progressJobs.remove(tokenId)
            }

            reportRawProgress { reporter ->
              while (true) {
                val currentState = progressTasks[tokenId] ?: break
                reporter.fraction(currentState.fraction)
                reporter.text(currentState.text)
                reporter.details(currentState.details)
                delay(100)
              }
            }
          }
        }

        progressJobs[tokenId] = job

        // The server may have stopped between the check above and this registration;
        // cancelAllProgress() could have run in between and missed this job
        if (lspClient.state == LspServerState.ShutdownNormally || lspClient.state == LspServerState.ShutdownUnexpectedly) {
          progressTasks.remove(tokenId)
          progressJobs.remove(tokenId)?.cancel()
        }
      }
      is WorkDoneProgressReport -> {
        progressTasks.computeIfPresent(tokenId) { _, currentState ->
          currentState.copy(
            details = value.message ?: currentState.details,
            fraction = value.percentage.toFraction() ?: currentState.fraction
          )
        }
      }
      is WorkDoneProgressEnd -> {
        progressTasks.remove(tokenId)
        progressJobs.remove(tokenId)?.cancel()
      }
    }
  }

  /**
   * Cancels every in-flight progress indicator started by the server. Called when the server stops so its background
   * progresses don't keep running. The state is already set to shutdown by then, so the completion handler in
   * [notifyProgress] won't send a `window/workDoneProgress/cancel` back to the server that is going away.
   */
  internal fun cancelAllProgress() {
    progressTasks.clear()
    progressJobs.values.forEach { it.cancel() }
    progressJobs.clear()
  }

  /**
   * Drops the responses to the unanswered `window/showMessageRequest` requests, and then expires their notifications.
   * The server is gone and cannot get the responses. The expiry removes each request from [pendingMessageRequests].
   */
  internal fun releasePendingMessageRequests() {
    pendingMessageRequests.forEach { (response, notification) ->
      response.set(null)
      notification.expire()
    }
  }

  override fun refreshSemanticTokens(): CompletableFuture<Void> {
    if (!project.isDisposed) {
      lspClient.refreshSemanticTokens()
    }
    return completedFuture(null)
  }

  override fun refreshCodeLenses(): CompletableFuture<Void> {
    LspFeaturesRefreshing.refreshCodeLenses(project)
    return completedFuture(null)
  }

  override fun refreshInlayHints(): CompletableFuture<Void> {
    if (!project.isDisposed) {
      lspClient.refreshInlayHints()
    }
    return completedFuture(null)
  }

  override fun refreshInlineValues(): CompletableFuture<Void> = completedFuture(null)

  override fun refreshDiagnostics(): CompletableFuture<Void> {
    if (!project.isDisposed) {
      lspClient.refreshDiagnostics()
    }
    return completedFuture(null)
  }

  override fun refreshTextDocumentContent(params: TextDocumentContentRefreshParams): CompletableFuture<Void> {
    if (!project.isDisposed) {
      lspClient.dynamicFiles.refreshContent(params.uri)
    }
    return completedFuture(null)
  }


  override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
    if (project.isDisposed) return completedFuture(null)

    lspClient.logInfo("window/showMessageRequest: ${params.message}: ${params.actions?.joinToString { it.title }}")
    serviceViewConsole()?.printShowMessage(params.type, "${params.message}: ${params.actions?.joinToString { it.title }}")

    val result = CompletableFuture<MessageActionItem>()
    // The notification uses only local values. A reference to this handler would keep the old client.
    val pendingResult = AtomicReference<CompletableFuture<MessageActionItem>?>(result)
    val pendingRequests = pendingMessageRequests
    val actions = params.actions.orEmpty().map { actionItem ->
      @Suppress("HardCodedStringLiteral")
      val actionLabel: @NlsSafe String = actionItem.title
      object : AnAction(actionLabel) {
        override fun actionPerformed(e: AnActionEvent) {
          pendingResult.getAndSet(null)?.complete(actionItem)
        }
      }
    }
    val notification = createNotification(params.message, getNotificationType(params), SHOW_MESSAGE_REQUEST_NOTIFICATION_GROUP, actions)
    notification.whenExpired {
      pendingRequests.remove(pendingResult)
      pendingResult.getAndSet(null)?.complete(null)
    }
    pendingRequests[pendingResult] = notification
    // releasePendingMessageRequests() could have run before the put and missed this request
    if (lspClient.state == LspServerState.ShutdownNormally || lspClient.state == LspServerState.ShutdownUnexpectedly) {
      releasePendingMessageRequests()
      return result
    }
    // The answer of the user and a `$/cancelRequest` from the server both complete the result
    result.whenComplete { _, _ -> notification.expire() }
    notification.notify(project)
    return result
  }

  override fun showMessage(params: MessageParams) {
    if (project.isDisposed) return

    lspClient.logInfo("window/showMessage: ${params.message}")
    serviceViewConsole()?.printShowMessage(params.type, params.message)
    createNotification(params.message, getNotificationType(params), SHOW_MESSAGE_NOTIFICATION_GROUP).notify(project)
  }

  override fun logMessage(params: MessageParams) {
    if (project.isDisposed) return

    lspClient.logInfo("window/logMessage ${params.type}: ${params.message}")
    serviceViewConsole()?.printLogMessage(params.type, params.message)
  }

  override fun logTrace(params: LogTraceParams) {
    if (project.isDisposed) return

    // no need to LOG.info() it additionally; LOG.debug() done in Lsp4jServerConnector.createMessageJsonHandler is enough.
    val message = if (params.verbose != null) "${params.message}\n${params.verbose}" else params.message
    serviceViewConsole()?.printTrace(message)
  }

  private fun serviceViewConsole(): LspClientConsole? = LspServiceViewSupport.getInstance(project).getOrCreateConsole(lspClient)

  private fun getNotificationType(params: MessageParams): NotificationType = when (params.type) {
    MessageType.Error -> NotificationType.ERROR
    MessageType.Warning -> NotificationType.WARNING
    MessageType.Info, MessageType.Log, MessageType.Debug -> NotificationType.INFORMATION
  }

  private fun createNotification(
    @NlsSafe message: String,
    type: NotificationType,
    notificationGroup: String,
    actions: List<AnAction> = emptyList(),
  ): Notification {
    var cleanedMessage = ""
    // STDOUT - is the most appropriate option as we are processing notification messages (which are typically like stdout).
    ansiDecoder.escapeText(message, ProcessOutputTypes.STDOUT) { text, _ ->
      cleanedMessage += text
    }

    val presentableMessage: @NlsSafe String = "${lspClient.descriptor.presentableName}: $cleanedMessage"
    val notification = NotificationGroupManager.getInstance()
      .getNotificationGroup(notificationGroup)
      .createNotification(presentableMessage, type)
      .addActions(actions)
    if (lspClient.descriptor.offerServerLogInNotifications && (type == NotificationType.ERROR || type == NotificationType.WARNING)) {
      notification.addAction(ShowLspServerLogAction(lspClient))
    }
    return notification
  }

  companion object {
    /**
     * Default behavior: show balloon and write to the Notifications tool window.
     * The value of this string must be equal to the `notificationGroup` id in the `intellij.platform.lsp.xml` file.
     */
    const val SHOW_MESSAGE_NOTIFICATION_GROUP = "LSP window/showMessage"

    /**
     * The server waits for the answer, so the balloon of a request is sticky.
     * The value of this string must be equal to the `notificationGroup` id in the `intellij.platform.lsp.impl.xml` file.
     */
    private const val SHOW_MESSAGE_REQUEST_NOTIFICATION_GROUP = "LSP window/showMessageRequest"
  }
}

package com.intellij.markdown.frontend.preview.accessor.impl

import com.intellij.ide.BrowserUtil
import com.intellij.ide.actions.OpenFileAction
import com.intellij.ide.vfs.rpcId
import com.intellij.ide.vfs.virtualFile
import com.intellij.markdown.frontend.preview.accessor.MarkdownLinkOpenerUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbModeBlockedFunctionality
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DoNotAskOption
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.findProject
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.dto.MarkdownHeaderInfo
import org.intellij.plugins.markdown.dto.MarkdownLinkNavigationData
import org.intellij.plugins.markdown.lang.isMarkdownType
import org.intellij.plugins.markdown.service.MarkdownLinkNavigationResolver
import org.intellij.plugins.markdown.service.MarkdownLinkOpenerRemoteApi
import org.intellij.plugins.markdown.settings.DocumentLinksSafeState
import org.intellij.plugins.markdown.ui.MarkdownNotifications
import org.intellij.plugins.markdown.ui.preview.MarkdownPreviewPathResolver
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import org.intellij.plugins.markdown.ui.preview.accessor.openDirectoryInFileManager
import org.intellij.plugins.markdown.ui.preview.accessor.shouldOpenInFileManager
import org.intellij.plugins.markdown.util.MarkdownDisposable
import org.intellij.plugins.markdown.util.MarkdownLinkFragmentUtil
import org.jetbrains.annotations.VisibleForTesting
import java.net.URI

internal class MarkdownLinkOpenerImpl(val coroutineScope: CoroutineScope) : MarkdownLinkOpener {
  @Deprecated("Use openLink(project, link, sourceFile) instead", replaceWith = ReplaceWith("openLink(project, link, sourceFile)"))
  override fun openLink(project: Project?, link: String) {
    openLink(project, link, null)
  }

  override fun openLink(currentProject: Project?, link: String, containingFile: VirtualFile?) {
    coroutineScope.launch {
      val remoteApi = MarkdownLinkOpenerRemoteApi.tryGetInstance()
      val data = when {
        remoteApi != null -> remoteApi.fetchLinkNavigationData(link, containingFile?.rpcId())
        // A light process has no remote API provider and no backend to await, so it resolves the link itself.
        IdeProductMode.getInstance().currentMode.isLightWithoutRemoteApi -> {
          MarkdownLinkNavigationResolver.resolve(link, containingFile, MarkdownLinkNavigationResolver::collectHeadersFromPsi)
        }
        else -> MarkdownLinkNavigationData(link, null, null, null)
      }

      val uri = MarkdownLinkOpenerUtil.createUri(data.uri) ?: return@launch
      if (uri.scheme != "file") {
        // An unresolved local file path must not fall through to the external browser.
        if (isLocalFilePathLink(link, containingFile != null)) {
          return@launch
        }
        withContext(Dispatchers.EDT) {
          openExternalLink(currentProject, uri)
        }
        return@launch
      }
      val project = currentProject ?: data.projectId?.findProject() ?: return@launch
      val fileToOpen = data.virtualFileId?.virtualFile() ?: return@launch
      openResolvedFile(project, fileToOpen, uri.fragment, data.headers)
    }
  }

  /**
   * Opens the file of a resolved link
   */
  @VisibleForTesting
  internal suspend fun openResolvedFile(project: Project, fileToOpen: VirtualFile, anchor: String?, headers: List<MarkdownHeaderInfo>?) {
    if (!fileToOpen.fileType.isMarkdownType()) {
      openNonMarkdownFile(project, fileToOpen, anchor)
      return
    }
    if (anchor == null) {
      OpenFileAction.openFileAsync(fileToOpen, project)
      return
    }
    processHeaders(anchor, project, headers)
  }

  private suspend fun processHeaders(anchor: String, project: Project, headers: List<MarkdownHeaderInfo>?){
    if (headers == null) {
      DumbService.Companion.getInstance(project).showDumbModeNotificationForFunctionality(
        message = MarkdownBundle.message("markdown.dumb.mode.navigation.is.not.available.notification.text"),
        functionality = DumbModeBlockedFunctionality.ActionWithoutId
        )
      return
    }
    if (headers.size == 1) {
      MarkdownLinkOpenerUtil.navigateToHeaderAsync(project, headers.first())
      return
    }
    withContext(Dispatchers.EDT) {
      val point = obtainHeadersPopupPosition(project)
      if (point == null) {
        logger.warn("Failed to obtain screen point for showing popup")
        return@withContext
      }
      when {
        headers.isEmpty() -> showCannotNavigateNotification(project, anchor, point)
        headers.size > 1 ->  coroutineScope.showHeadersPopup(project, headers, point, )
      }
    }
  }

  override fun isSafeLink(project: Project?, link: String): Boolean {
    val uri = MarkdownLinkOpenerUtil.createUri(link) ?: return false
    return isSafeUri(project, uri)
  }

  private fun isSafeUri(project: Project?, uri: URI): Boolean {
    val protocol = uri.scheme ?: return false
    if (project != null) {
      val safeLinksState = DocumentLinksSafeState.Companion.getInstance(project)
      return safeLinksState.isProtocolAllowed(protocol)
    }
    return DocumentLinksSafeState.Companion.isHttpScheme(protocol) && isLocalHost(uri.host)
  }

  @RequiresEdt
  private fun openExternalLink(project: Project?, uri: URI) {
    if (isSafeUri(project, uri)) {
      actuallyBrowseExternalLink(project, uri)
      return
    }
    if (showDialog(project, uri)) {
      actuallyBrowseExternalLink(project, uri)
    }
  }

  @RequiresEdt
  private fun showDialog(project: Project?, uri: URI): Boolean {
    val dialog = MessageDialogBuilder.Companion.yesNo(
      title = MarkdownBundle.message("markdown.browse.external.link.open.confirmation.dialog.title"),
      message = MarkdownBundle.message("markdown.browse.external.link.open.confirmation.dialog.text", uri)
    ).doNotAsk(createDoNotAskOption(project, uri))
    return dialog.ask(project)
  }

  @RequiresEdt
  private fun actuallyBrowseExternalLink(project: Project?, uri: URI) {
    try {
      BrowserUtil.browse(uri)
    } catch (exception: Throwable) {
      logger.warn("Failed to browse external link!", exception)
      MarkdownNotifications.showWarning(
        project,
        id = "markdown.links.external.open.failed",
        title = MarkdownBundle.message("markdown.browse.external.link.failed.notification.title"),
        message = MarkdownBundle.message("markdown.browse.external.link.failed.notification.content", uri),
      )
    }
  }

  private fun createDoNotAskOption(project: Project?, uri: URI): DoNotAskOption? {
    if (project == null) {
      return null
    }
    val protocol = uri.scheme
    if (protocol == null) {
      logger.error("Failed to obtain protocol for link: $uri")
      return null
    }
    return object: DoNotAskOption.Adapter() {
      override fun rememberChoice(isSelected: Boolean, exitCode: Int) {
        if (isSelected) {
          DocumentLinksSafeState.Companion.getInstance(project).allowProtocol(protocol)
        }
      }

      override fun getDoNotShowMessage(): String {
        return MarkdownBundle.message("markdown.browse.external.link.open.confirmation.dialog.do.not.ask.again.text", protocol)
      }
    }
  }

  private suspend fun openNonMarkdownFile(project: Project, fileToOpen: VirtualFile, fragment: String?) {
    if (fileToOpen.isDirectory) {
      // The folder can become invalid before the read action starts.
      val opensFileManager = readAction {
        if (fileToOpen.isValid) shouldOpenInFileManager(project, fileToOpen) else null
      } ?: return
      if (opensFileManager) {
        openDirectoryInFileManager(fileToOpen)
        return
      }
      // a directory opens no editor, no EDT wait
      withContext(Dispatchers.EDT) {
        OpenFileAction.openFile(fileToOpen, project)
      }
      return
    }
    val lineRange = fragment?.let(MarkdownLinkFragmentUtil::parseGitHubLineRange)
    if (lineRange != null) {
      MarkdownLinkOpenerUtil.navigateToLine(project, fileToOpen, lineRange.first)
      return
    }
    OpenFileAction.openFileAsync(fileToOpen, project)
  }

  companion object {
    private val logger = logger<MarkdownLinkOpenerImpl>()

    /**
     * Returns true for a local path that must not open in the browser.
     * When [hasContainingFile] is true, a link without an external scheme or a `//` prefix stays local.
     * Otherwise, only explicit local paths match.
     */
    internal fun isLocalFilePathLink(link: String, hasContainingFile: Boolean): Boolean {
      if (MarkdownPreviewPathResolver.isBrowserOwned(link)) {
        return false
      }
      if (hasContainingFile) {
        return true
      }
      return link.startsWith("/") ||
             link.startsWith("./") ||
             link.startsWith("../") ||
             link.startsWith("~/") ||
             (link.startsWith(".") && link.getOrNull(1)?.isLetter() == true)
    }

    private fun isLocalHost(hostName: String?): Boolean {
      return hostName == null ||
             hostName.startsWith("127.") ||
             hostName.endsWith(":1") ||
             hostName.endsWith(".test") ||
             com.intellij.util.io.isLocalHost(hostName, false, false)
    }

    private fun obtainHeadersPopupPosition(project: Project?): RelativePoint? {
      val frame = WindowManager.getInstance().getFrame(project)
      val mousePosition = frame?.mousePosition ?: return null
      return RelativePoint(frame, mousePosition)
    }

    private fun showCannotNavigateNotification(project: Project, anchor: String, point: RelativePoint) {
      showWarningBalloon(project, MarkdownBundle.message("markdown.navigate.to.header.no.headers", anchor), point)
    }

    private fun showWarningBalloon(project: Project, message: String, point: RelativePoint) {
      val balloonBuilder = JBPopupFactory.getInstance().createHtmlTextBalloonBuilder(message, MessageType.WARNING, null)
      val balloon = balloonBuilder.createBalloon()
      Disposer.register(MarkdownDisposable.Companion.getInstance(project), balloon)
      balloon.show(point, Balloon.Position.below)
    }

    private fun CoroutineScope.showHeadersPopup(project: Project, headers: Collection<MarkdownHeaderInfo>, point: RelativePoint) {
      JBPopupFactory.getInstance().createListPopup(HeadersPopup(project, headers.toList(), this)).show(point)
    }

    private class HeadersPopup(
      private val project: Project,
      headers: List<MarkdownHeaderInfo>,
      private val coroutineScope: CoroutineScope,
    ): BaseListPopupStep<MarkdownHeaderInfo>(MarkdownBundle.message("markdown.navigate.to.header"), headers) {
      override fun getTextFor(value: MarkdownHeaderInfo): String {
        return "${value.headerText} (${value.fileName}:${value.lineNumber})"
      }

      override fun onChosen(selectedValue: MarkdownHeaderInfo, finalChoice: Boolean): PopupStep<*> {
        return doFinalStep {
          coroutineScope.launch {
            MarkdownLinkOpenerUtil.navigateToHeaderAsync(project, selectedValue)
          }
        }
      }
    }
  }
}

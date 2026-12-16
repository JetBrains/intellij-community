  // Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.impl

import com.intellij.codeInsight.documentation.DocumentationHintEditorPane
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeWithMe.ClientId
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser.Companion.waitForContent
import com.intellij.lang.documentation.ide.ui.DEFAULT_UI_RESPONSE_TIMEOUT
import com.intellij.lang.documentation.ide.ui.DocumentationPopupFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.DimensionService
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.backend.documentation.impl.DocumentationRequest
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ScreenUtil
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.popup.AbstractPopup
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Dimension
import java.awt.Rectangle

internal suspend fun showDocumentationPopup(
  parentScope: CoroutineScope,
  project: Project,
  requests: List<DocumentationRequest>,
  popupContext: PopupContext,
  popupDependencies: Disposable?,
  documentationUiDependencies: Disposable?,
): AbstractPopup {
  val browser = DocumentationBrowser.createBrowser(project, requests)
  documentationUiDependencies?.let { Disposer.register(browser, it) }
  try {
    // to avoid flickering: show popup after there is anything to show
    // OR show popup after the timeout
    withTimeoutOrNull(DEFAULT_UI_RESPONSE_TIMEOUT) {
      browser.waitForContent()
    }
  }
  catch (ce: CancellationException) {
    Disposer.dispose(browser)
    throw ce
  }
  val hideEmptyDoc = popupContext is LookupPopupContext
                     && RegistryManager.getInstanceAsync().`is`("ide.completion.hide.empty.documentation")
  val popupLifetime = Disposer.newDisposable("documentation popup")
  Disposer.register(popupLifetime, browser)
  val scope = parentScope.childScope("documentation popup")
  Disposer.register(popupLifetime) { scope.cancel() }
  val bounds = PopupBounds(project)
  val popup = try {
    createDocumentationPopup(project, browser, popupContext, popupLifetime, scope, bounds, hideEmptyDoc)
  }
  catch (e: Throwable) {
    Disposer.dispose(popupLifetime)
    throw e
  }
  popupDependencies?.let { Disposer.register(popup, it) }
  try {
    writeIntentReadAction {
      popupContext.setUpPopup(popup, browser, scope)
    }
  }
  catch (ce: CancellationException) {
    Disposer.dispose(popup)
    throw ce
  }
  val boundsHandler = popupContext.boundsHandler()
  bounds.useStoredSize(popup)
  val navigation = PopupNavigation(browser)
  var popupHidden = false
  scope.launch {
    bounds.updates.collectLatest {
      if (!popupHidden) {
        boundsHandler.updatePopup(popup, bounds.manuallyResized, navigation.navigated())
      }
    }
  }
  check(popup.canShow()) // sanity check
  boundsHandler.showPopup(popup)
  if (hideEmptyDoc) {
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      browser.pageFlow.collectLatest { page ->
        page.contentFlow.collect { content ->
          when (content) {
            DocumentationPageContent.Empty -> if (!popupHidden) {
              popupHidden = true
              popup.setUiVisible(false)
            }
            is DocumentationPageContent.Content -> if (popupHidden) {
              popupHidden = false
              popup.setUiVisible(true)
              bounds.requestUpdate()
            }
            null -> {}
          }
        }
      }
    }
  }
  return popup
}

private fun createDocumentationPopup(
  project: Project,
  browser: DocumentationBrowser,
  popupContext: PopupContext,
  popupLifetime: Disposable,
  scope: CoroutineScope,
  bounds: PopupBounds,
  hideEmptyDoc: Boolean,
): AbstractPopup {
  EDT.assertIsEdt()
  lateinit var popup: AbstractPopup
  val content = DocumentationPopupFactory.getInstance().createContent(
    parent = popupLifetime,
    project = project,
    browser = browser,
    skipEmptyContent = hideEmptyDoc,
    onVerticalScroll = { if (it != 0) popupContext.contentScrolled(scope) },
    isManuallyResized = bounds::manuallyResized,
    onRestoreSize = bounds::restoreSize,
    onOpenInToolWindow = { DocumentationToolWindowManager.getInstance(project).showFromPopup(browser, popup) },
  )
  val component = content.component
  val builder = JBPopupFactory.getInstance()
    .createComponentPopupBuilder(component, UIUtil.findComponentOfType(component, DocumentationHintEditorPane::class.java))
    .setProject(project)
    .addUserData(ClientId.current)
    .setResizable(true)
    .setMovable(true)
    .setFocusable(true)
    .setModalContext(false)
  popupContext.preparePopup(builder)
  popup = builder.createPopup() as AbstractPopup
  Disposer.register(popup, popupLifetime)
  popup.setContentFitter(bounds::requestUpdate)
  updatePopupMinimumSize(popup)
  content.attach(popup)
  return popup
}

private class PopupBounds(private val project: Project) {
  @Volatile
  var manuallyResized: Boolean = false
    private set

  val updates: MutableSharedFlow<Unit> = MutableSharedFlow(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  fun requestUpdate() {
    updates.tryEmit(Unit)
  }

  fun useStoredSize(popup: AbstractPopup) {
    EDT.assertIsEdt()
    popup.addResizeListener({
      manuallyResized = true
      DimensionService.getInstance().setSize(DocumentationHtmlUtil.NEW_JAVADOC_LOCATION_AND_SIZE, popup.contentSize, project)
    }, popup)
    val storedSize = DimensionService.getInstance().getSize(DocumentationHtmlUtil.NEW_JAVADOC_LOCATION_AND_SIZE, project)
    if (storedSize != null && storedSize.width > 50 && storedSize.height > 50) {
      manuallyResized = true
      popup.size = storedSize
    }
  }

  fun restoreSize() {
    manuallyResized = false
    DimensionService.getInstance().setSize(DocumentationHtmlUtil.NEW_JAVADOC_LOCATION_AND_SIZE, null, project)
    requestUpdate()
  }
}

internal class PopupNavigation(private val browser: DocumentationBrowser?) {
  private var sizedContent: DocumentationPageContent? = browser?.pageContent()

  fun navigated(): Boolean {
    val content = browser?.pageContent()
    val previous = sizedContent
    sizedContent = content
    return content is DocumentationPageContent.Content && previous is DocumentationPageContent.Content && content !== previous
  }
}

private fun DocumentationBrowser.pageContent(): DocumentationPageContent? = page.contentFlow.replayCache.lastOrNull()

internal fun updatePopupMinimumSize(popup: AbstractPopup) {
  popup.setMinimumSize(popupMinimumSize(popup))
}

internal fun popupMinimumSize(popup: AbstractPopup): Dimension {
  val insets = popup.content.insets
  val minimumSize = popup.component.minimumSize
  return Dimension(minimumSize.width + insets.left + insets.right, minimumSize.height + insets.top + insets.bottom)
}

internal fun resizePopup(popup: AbstractPopup, navigated: Boolean) {
  updatePopupMinimumSize(popup)
  popup.size = popupSize(popup, navigated) ?: return
}

internal fun popupSize(popup: AbstractPopup, navigated: Boolean): Dimension? {
  val location = UIUtil.getLocationOnScreen(popup.component)
  if (location == null) {
    return popup.component.preferredSize.adjustForNavigation(popup, navigated)
  }
  // Ensure that the popup can fit the screen if placed in the top left corner.
  val bounds = Rectangle(ScreenUtil.getScreenRectangle(location).location, popup.component.preferredSize)
  ScreenUtil.cropRectangleToFitTheScreen(bounds)
  // Don't resize to an empty popup
  if (bounds.width <= 50 || bounds.height <= 20) return null
  return bounds.size.adjustForNavigation(popup, navigated)
}

internal fun Dimension.adjustForNavigation(popup: AbstractPopup, navigated: Boolean): Dimension {
  if (navigated) {
    // when navigating, allow only for making the control wider
    val curSize = popup.size
    if (curSize.width > width) {
      return Dimension(curSize.width, WidthBasedLayout.getPreferredHeight(popup.component, curSize.width))
    }
  }
  return this
}

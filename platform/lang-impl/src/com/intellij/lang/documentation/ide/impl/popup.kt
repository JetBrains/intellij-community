  // Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser.Companion.waitForContent
import com.intellij.lang.documentation.ide.ui.DEFAULT_UI_RESPONSE_TIMEOUT
import com.intellij.lang.documentation.ide.ui.DocumentationPopupUI
import com.intellij.lang.documentation.ide.ui.DocumentationUI
import com.intellij.lang.documentation.ide.ui.PopupUpdateEvent
import com.intellij.lang.documentation.ide.ui.PopupUpdateEvent.ContentUpdateKind
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.backend.documentation.impl.DocumentationRequest
import com.intellij.ui.ScreenUtil
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.popup.AbstractPopup
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Dimension
import java.awt.Rectangle

internal suspend fun showDocumentationPopup(
  project: Project,
  requests: List<DocumentationRequest>,
  popupContext: PopupContext,
  popupDependencies: Disposable?,
  documentationUiDependencies: Disposable?,
): AbstractPopup {
  val browser = DocumentationBrowser.createBrowser(project, requests)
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
  val documentationUi = DocumentationUI(project, browser, isPopup = true)
  val popupUI = DocumentationPopupUI(project, documentationUi)
  val popup = createDocumentationPopup(project, popupUI, popupContext)
  popupDependencies?.let { Disposer.register(popup, it) }
  documentationUiDependencies?.let { Disposer.register(documentationUi, it) }
  try {
    writeIntentReadAction {
      popupContext.setUpPopup(popup, popupUI)
    }
  }
  catch (ce: CancellationException) {
    Disposer.dispose(popup)
    throw ce
  }
  val boundsHandler = popupContext.boundsHandler()
  val resized = popupUI.useStoredSize()
  val hideEmptyDoc = popupContext is LookupPopupContext
                     && RegistryManager.getInstanceAsync().`is`("ide.completion.hide.empty.documentation")
  var popupHidden = false
  if (hideEmptyDoc) {
    documentationUi.skipEmptyContent = true
  }
  popupUI.updatePopup { event ->
    if (hideEmptyDoc && event is PopupUpdateEvent.ContentChanged) {
      when (event.updateKind) {
        ContentUpdateKind.NoDocumentation -> {
          if (popupHidden) return@updatePopup
          popupHidden = true
          popup.setUiVisible(false)
          return@updatePopup
        }
        ContentUpdateKind.InfoMessage -> {
          return@updatePopup // don't change visibility or resize while fetching
        }
        ContentUpdateKind.DocumentationPageOpened,
        ContentUpdateKind.DocumentationPageNavigated,
        ContentUpdateKind.DefinitionToggled,
          -> {
          if (popupHidden) {
            popupHidden = false
            popup.setUiVisible(true)
          }
        }
      }
    }
    else if (hideEmptyDoc && popupHidden) {
      return@updatePopup // don't resize/reposition while hidden
    }
    boundsHandler.updatePopup(popup, resized.get(), event)
  }
  check(popup.canShow()) // sanity check
  boundsHandler.showPopup(popup)
  if (hideEmptyDoc) {
    val pageContent = popupUI.browser.page.contentFlow.replayCache.lastOrNull()
    if (pageContent is DocumentationPageContent.Empty) {
      popupHidden = true
      popup.setUiVisible(false)
    }
  }
  return popup
}

private fun createDocumentationPopup(
  project: Project,
  popupUI: DocumentationPopupUI,
  popupContext: PopupContext,
): AbstractPopup {
  EDT.assertIsEdt()
  val builder = JBPopupFactory.getInstance()
    .createComponentPopupBuilder(popupUI.component, popupUI.preferableFocusComponent)
    .setProject(project)
    .addUserData(ClientId.current)
    .setResizable(true)
    .setMovable(true)
    .setFocusable(true)
    .setModalContext(false)
  popupContext.preparePopup(builder)
  val popup = builder.createPopup() as AbstractPopup
  popupUI.setPopup(popup)
  return popup
}

internal fun resizePopup(popup: AbstractPopup, popupUpdateEvent: PopupUpdateEvent) {
  val location = UIUtil.getLocationOnScreen(popup.component)
  if (location == null) {
    popup.size = popup.component.preferredSize.adjustForEvent(popup, popupUpdateEvent)
    return
  }
  // Ensure that the popup can fit the screen if placed in the top left corner.
  val bounds = Rectangle(ScreenUtil.getScreenRectangle(location).location, popup.component.preferredSize)
  ScreenUtil.cropRectangleToFitTheScreen(bounds)
  // Don't resize to an empty popup
  if (bounds.size.width > 50 && bounds.size.height > 20) {
    popup.size = bounds.size.adjustForEvent(popup, popupUpdateEvent)
  }
}

internal fun Dimension.adjustForEvent(popup: AbstractPopup, popupUpdateEvent: PopupUpdateEvent): Dimension {
  if (popupUpdateEvent is PopupUpdateEvent.ContentChanged && popupUpdateEvent.updateKind == ContentUpdateKind.DocumentationPageNavigated) {
    // when navigating, allow only for making the control wider
    val curSize = popup.size
    if (curSize.width > width) {
      return Dimension(curSize.width, WidthBasedLayout.getPreferredHeight(popup.component, curSize.width))
    }
  }
  return this
}

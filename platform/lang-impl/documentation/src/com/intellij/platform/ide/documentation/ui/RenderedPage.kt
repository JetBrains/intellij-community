// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationContentLayout
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.lang.documentation.DocumentationImageResolver
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_CONTENT
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.impl.DocumentationPage
import com.intellij.lang.documentation.ide.impl.DocumentationPageContent
import com.intellij.lang.documentation.ide.ui.DEFAULT_UI_RESPONSE_TIMEOUT
import com.intellij.lang.documentation.ide.ui.UIState
import com.intellij.lang.documentation.ide.ui.linkChunk
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.util.coroutines.flow.collectLatestUndispatched
import kotlinx.coroutines.delay
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.awt.Color
import javax.swing.Icon
import kotlin.time.Duration.Companion.milliseconds

@Immutable
@ApiStatus.Internal
sealed interface CustomStyle {
  data object Plain : CustomStyle

  data class Colored(val fontSize: Float, val backgroundColor: Color) : CustomStyle
}

@ApiStatus.Internal
enum class ContentKind {
  InfoMessage,
  NoDocumentation,
  DocumentationPage,
}

@Immutable
@ApiStatus.Internal
data class RenderedPage(
  val html: @Nls String,
  val contentLayout: DocumentationContentLayout,
  val locationText: @NlsContexts.Label String?,
  val locationIcon: Icon?,
  val customStyle: CustomStyle?,
  val contentKind: ContentKind,
  val imageResolver: DocumentationImageResolver?,
  val uiState: UIState?,
) {
  val hasCustomStyle: Boolean get() = customStyle != null

  val customBackgroundColor: Color?
    get() = when (customStyle) {
      is CustomStyle.Colored -> customStyle.backgroundColor
      CustomStyle.Plain, null -> null
    }

  val customFontSize: Float?
    get() = when (customStyle) {
      is CustomStyle.Colored -> customStyle.fontSize
      CustomStyle.Plain, null -> null
    }

  fun sameContentAs(other: RenderedPage): Boolean =
    html == other.html &&
    locationText.orEmpty() == other.locationText.orEmpty() &&
    locationIcon == other.locationIcon &&
    contentKind == other.contentKind
}

@Stable
@ApiStatus.Internal
data class DocumentationPageState(
  val page: RenderedPage,
  val pageIndex: Int,
  val pageCount: Int,
  val selectPage: (Int) -> Unit,
)

@Composable
@ApiStatus.Internal
fun rememberDocumentationPage(
  browser: DocumentationBrowser,
  isPopup: Boolean,
  skipEmptyContent: () -> Boolean = { false },
): DocumentationPageState {
  val currentSkipEmpty by rememberUpdatedState(skipEmptyContent)
  val documentationPage by browser.pageFlow.collectAsState(browser.page)
  var renderedPage by remember(browser) {
    val initialContent = documentationPage.contentFlow.replayCache.lastOrNull()
    val shownContent = initialContent.takeUnless { it == DocumentationPageContent.Empty && skipEmptyContent() }
    mutableStateOf(renderPage(browser, documentationPage.request.presentation, shownContent, isPopup))
  }
  var pageIndex by remember(documentationPage) { mutableIntStateOf(selectedRequestIndex(documentationPage)) }

  LaunchedEffect(browser, documentationPage, isPopup) {
    val presentation = documentationPage.request.presentation
    documentationPage.contentFlow.collectLatestUndispatched { pageContent ->
      if (pageContent == null) {
        // Avoid flickering: wait before showing the fetching message so fast loads appear directly.
        delay(DEFAULT_UI_RESPONSE_TIMEOUT.milliseconds)
      }
      else if (pageContent == DocumentationPageContent.Empty && currentSkipEmpty()) {
        // Skip UI updates so the hidden popup does not repaint and re-show.
        return@collectLatestUndispatched
      }
      val next = renderPage(browser, presentation, pageContent, isPopup)
      if (!renderedPage.sameContentAs(next)) {
        renderedPage = next
      }
    }
  }

  val requests = documentationPage.requests
  return DocumentationPageState(
    page = renderedPage,
    pageIndex = pageIndex,
    pageCount = requests.size,
    selectPage = { index ->
      if (index in requests.indices) {
        pageIndex = index
        browser.selectRequest(requests[index])
      }
    },
  )
}

private fun selectedRequestIndex(page: DocumentationPage): Int =
  page.requests.indexOf(page.request).coerceIn(0, (page.requests.size - 1).coerceAtLeast(0))

private fun renderPage(
  browser: DocumentationBrowser,
  presentation: TargetPresentation,
  pageContent: DocumentationPageContent?,
  isPopup: Boolean,
): RenderedPage = when (pageContent) {
  null -> messagePage(CodeInsightBundle.message("javadoc.fetching.progress"), ContentKind.InfoMessage)
  DocumentationPageContent.Empty -> messagePage(CodeInsightBundle.message("no.documentation.found"), ContentKind.NoDocumentation)
  is DocumentationPageContent.Content -> documentationPage(
    presentation = presentation,
    pageContent = pageContent,
    isPopup = isPopup,
    showsBackLink = isPopup && browser.history.canBackward(),
  )
}

private fun messagePage(message: @Nls String, contentKind: ContentKind): RenderedPage =
  RenderedPage(
    html = messageHtml(message),
    contentLayout = DocumentationContentLayout.DEFAULT,
    locationText = null,
    locationIcon = null,
    customStyle = null,
    contentKind = contentKind,
    imageResolver = null,
    uiState = UIState.Reset,
  )

private fun documentationPage(
  presentation: TargetPresentation,
  pageContent: DocumentationPageContent.Content,
  isPopup: Boolean,
  showsBackLink: Boolean,
): RenderedPage {
  val (content, links) = pageContent
  val linkChunk = linkChunk(presentation.presentableText, links)
  val decoratedData = extractAdditionalData(content.html, isPopup)
  val decorated = DocumentationHtmlUtil.decorate(decoratedData?.html ?: content.html, null, linkChunk)
  val document = DocumentationHtmlUtil.parseHtml(decorated)
  val layout = contentLayout(document, codeOnlyAllowed = isPopup)
  val html = if (showsBackLink) htmlWithBackLink(document) else decorated
  return RenderedPage(
    html = html,
    contentLayout = layout,
    locationText = presentation.locationText,
    locationIcon = if (presentation.locationText != null) presentation.locationIcon else null,
    customStyle = decoratedData?.customStyle,
    contentKind = ContentKind.DocumentationPage,
    imageResolver = content.imageResolver,
    uiState = pageContent.uiState,
  )
}

private data class DecoratedData(@NlsSafe val html: String, val customStyle: CustomStyle?)

private fun extractAdditionalData(@NlsSafe html: String, isPopup: Boolean): DecoratedData? {
  if (!html.startsWith("<" + DocumentationHtmlUtil.codePreviewFloatingKey)) return null
  val document: Document = Jsoup.parse(html)
  val children = document.getElementsByTag(DocumentationHtmlUtil.codePreviewFloatingKey)
  if (children.size != 1) return null
  val element = children[0]
  val plain = element.attribute("plain")?.value?.toBoolean()
  if (plain == true) {
    return DecoratedData(element.html(), CustomStyle.Plain)
  }
  if (!isPopup) {
    return DecoratedData(
      "<div style=\"min-width: 150px; max-width: 300px; padding: 0; margin: 0;\"> " +
      element.children()[0].html() + "</div></div>",
      null,
    )
  }
  val backgroundColor = element.attribute("background-color")?.value ?: return null
  val fontSize = element.attribute("font-size")?.value?.toFloat() ?: return null
  if (element.children().size != 1) return null
  return DecoratedData(element.children()[0].html(), CustomStyle.Colored(fontSize, Color.decode(backgroundColor)))
}

private fun messageHtml(message: @Nls String): @Nls String =
  HtmlChunk.div()
    .setClass(CLASS_CONTENT)
    .children(HtmlChunk.p().addText(message))
    .wrapWith("body")
    .wrapWith("html")
    .toString()

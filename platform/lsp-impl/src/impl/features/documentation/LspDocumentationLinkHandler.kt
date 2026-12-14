// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.documentation

import com.intellij.model.Pointer
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.backend.documentation.ContentUpdater
import com.intellij.platform.backend.documentation.DocumentationLinkHandler
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.LinkResolveResult
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspHoverSupport
import com.intellij.platform.lsp.util.navigateToLocation
import com.intellij.pom.Navigatable
import kotlinx.coroutines.flow.emptyFlow
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.TextDocumentIdentifier

/** Documentation that the hover of [lspClient] shows. [LspDocumentationLinkHandler] handles the links in it. */
internal sealed interface LspHoverTarget : DocumentationTarget {
  val lspClient: LspClient
}

/**
 * Handles the links in the hover of a server.
 * [LspHoverSupport.resolveLinkLocation] resolves a link to a location, and the link opens the hover at that location.
 * The platform opens a web link in the browser.
 * The handler ignores each other link, because the browser cannot open it.
 */
internal class LspDocumentationLinkHandler : DocumentationLinkHandler {
  override fun resolveLink(target: DocumentationTarget, url: String): LinkResolveResult? {
    if (target !is LspHoverTarget) return null
    val lspClient = target.lspClient
    val hoverSupport = lspClient.descriptor.lspCustomization.hoverCustomizer as? LspHoverSupport ?: return null
    val location = hoverSupport.resolveLinkLocation(url) ?: return null
    return LinkResolveResult.resolvedTarget(LspLocationHoverTarget(lspClient, location, url))
  }

  override fun contentUpdater(target: DocumentationTarget, url: String): ContentUpdater? {
    if (target !is LspHoverTarget || isWebUrl(url)) return null
    // An update without content keeps the page as it is, and the platform does not give the link to the browser.
    return ContentUpdater { emptyFlow() }
  }
}

/** True for a link that the browser opens. */
private fun isWebUrl(url: String): Boolean = url.substringBefore(':', "").lowercase() in WEB_SCHEMES

private val WEB_SCHEMES: Set<String> = setOf("http", "https", "mailto", "ftp")

/**
 * The hover of [lspClient] at the start of [location], the target of the [url] link.
 * The target navigates to [location].
 */
private data class LspLocationHoverTarget(
  override val lspClient: LspClient,
  private val location: Location,
  private val url: String,
) : LspHoverTarget {
  override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)

  override fun computePresentation(): TargetPresentation {
    @NlsSafe val name = location.uri.substringAfterLast('/').takeIf { it.isNotEmpty() } ?: url
    return TargetPresentation.builder(name).presentation()
  }

  override fun computeDocumentation(): DocumentationResult = DocumentationResult.asyncDocumentation {
    val params = HoverParams(TextDocumentIdentifier(location.uri), location.range.start)
    val hover = lspClient.sendRequest { it.textDocumentService.hover(params) } ?: return@asyncDocumentation null
    val markupContent = hoverMarkupContent(hover) ?: return@asyncDocumentation null
    readAction { createLspDocumentationData(markupContent).toQuickDocHtml(lspClient.project) }
  }

  override val navigatable: Navigatable
    get() = LocationNavigatable(lspClient, location)
}

private class LocationNavigatable(private val lspClient: LspClient, private val location: Location) : Navigatable {
  override fun navigate(requestFocus: Boolean) {
    navigateToLocation(lspClient, location)
  }

  override fun canNavigate(): Boolean = !lspClient.project.isDisposed

  override fun canNavigateToSource(): Boolean = canNavigate()
}

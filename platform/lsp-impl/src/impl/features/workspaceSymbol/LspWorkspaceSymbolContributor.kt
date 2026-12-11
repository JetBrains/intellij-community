// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.workspaceSymbol

import com.intellij.navigation.ChooseByNameContributorEx2
import com.intellij.navigation.GotoClassContributor
import com.intellij.navigation.NavigationItem
import com.intellij.navigation.StreamingChooseByNameContributor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.customization.LspWorkspaceSymbolNavigationItem
import com.intellij.platform.lsp.api.customization.LspWorkspaceSymbolSupport
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.platform.lsp.impl.supportsGoToSymbol
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol

internal abstract class LspWorkspaceSymbolContributor : ChooseByNameContributorEx2, StreamingChooseByNameContributor, GotoClassContributor, DumbAware {

  /**
   * The Go to Class and Go to Symbol models build the full name of an item from this answer.
   * A `null` for a foreign item lets the contributor of that item answer.
   */
  override fun getQualifiedName(item: NavigationItem): String? = (item as? LspWorkspaceSymbolNavigationItem)?.qualifiedName

  override fun getQualifiedNameSeparator(): String = "."

  /**
   * True while a client starts or runs, or an integration can still start one, see
   * [LspIntegrationProvider.isWorkspaceSymbolSearchAvailable]. The second check keeps the Go to Class and Go to Symbol
   * tabs available before the first matching editor opens.
   */
  override fun isAvailableNow(project: Project): Boolean =
    LspClientManagerImpl.getInstanceImpl(project).hasInitializingOrRunningClients() ||
    LspIntegrationProvider.getAllExtensions().any { it.isWorkspaceSymbolSearchAvailable(project) }

  override fun processNames(processor: Processor<in String>, parameters: FindSymbolParameters) {
    val project = parameters.project
    val query = parameters.completePattern
    // skipping the processor.process early helps to reduce complexity from the platform side
    if (query.isBlank() || LspClientManagerImpl.getInstanceImpl(project).getRunningClients().isEmpty()) return

    processor.process(query)
  }

  override fun processNames(
    processor: Processor<in String>,
    scope: GlobalSearchScope,
    filter: IdFilter?,
  ) {
    // ignore as it should not be called,
    // because LspWorkspaceSymbolContributor.processNames(Processor<in String>, FindSymbolParameters) is called instead
  }

  /**
   * Streams the symbols of the whole search text. The item provider paints each symbol when the server
   * sends it, before the final response and before the other contributors finish.
   * [processNames] stays as the fallback for an item provider that does not stream.
   */
  override fun processStreamedElements(parameters: FindSymbolParameters, processor: Processor<in NavigationItem>) {
    val query = parameters.completePattern
    if (query.isBlank()) return
    processElementsWithName(query, processor, parameters)
  }

  override fun processElementsWithName(
    name: String,
    processor: Processor<in NavigationItem>,
    parameters: FindSymbolParameters,
  ) {
    val project = parameters.project
    val scope = parameters.searchScope
    val clients = LspClientManagerImpl.getInstanceImpl(project).getRunningClients().filter {
      it.descriptor.lspCustomization.workspaceSymbolCustomizer is LspWorkspaceSymbolSupport && it.supportsGoToSymbol()
    }

    for (client in clients) {
      val keepGoing = client.requestExecutor.processWorkspaceSymbols(name) { symbol ->
        val item = createNavigationItemFromWorkspaceSymbol(client, scope, symbol)
        // A symbol outside the scope or of a foreign kind does not stop the stream
        item == null || processor.process(item)
      }
      if (!keepGoing) return
    }
  }

  protected abstract fun shouldAcceptSymbolKind(symbolKind: SymbolKind): Boolean

  private fun createNavigationItemFromWorkspaceSymbol(
    client: LspClient,
    scope: GlobalSearchScope,
    symbol: WorkspaceSymbol,
  ): NavigationItem? {
    val uri = symbol.location.left?.uri ?: symbol.location.right?.uri ?: return null
    val virtualFile = client.descriptor.findFileByUri(uri) ?: return null
    if (!scope.contains(virtualFile) || !shouldAcceptSymbolKind(symbol.kind)) return null
    val customizer = client.descriptor.lspCustomization.workspaceSymbolCustomizer as LspWorkspaceSymbolSupport
    return customizer.createNavigationItem(client, symbol)
  }
}
package com.intellij.platform.lsp.impl.features.codeLens

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspCachedCodeLens
import com.intellij.platform.lsp.api.customization.LspCodeLensSupport
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.aggregateToPullResult
import com.intellij.platform.lsp.impl.features.LspFeaturesRefreshing
import com.intellij.platform.lsp.impl.features.highlightingCommon.LspHighlightingCache
import com.intellij.platform.lsp.impl.features.highlightingCommon.LspPullResult
import com.intellij.platform.lsp.impl.supportsCodeLens
import com.intellij.platform.lsp.impl.supportsCodeLensResolve
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensParams

internal class LspCodeLensCache(private val lspClient: LspClientImpl) : LspHighlightingCache<CodeLens>(lspClient.project) {
  override fun isSupportedForFile(file: VirtualFile): Boolean {
    val customizer = lspClient.descriptor.lspCustomization.codeLensCustomizer
    return customizer is LspCodeLensSupport &&
           lspClient.supportsCodeLens(file) &&
           customizer.shouldAskServerForCodeLenses(file)
  }

  override suspend fun sendRequest(file: VirtualFile): LspPullResult<CodeLens> {
    val resolveSupported = lspClient.supportsCodeLensResolve(file)
    val perDocument = lspClient.documentMapping.forEachDocumentInFile(file) { lspDocument ->
      val params = CodeLensParams(lspDocument.id)
      val result = lspClient.sendRequest { it.textDocumentService.codeLens(params) } ?: return@forEachDocumentInFile null

      val lenses = if (resolveSupported) {
        result.map { lens ->
          lens.takeIf { it.command != null }
          ?: lspClient.sendRequest { it.textDocumentService.resolveCodeLens(lens) }
          ?: lens
        }
      }
      else {
        result
      }

      lenses.map { lspDocument.toHostRange(it.range) to it }
    }
    return perDocument.aggregateToPullResult()
  }

  override suspend fun onResponseReceived(file: VirtualFile) {
    LspFeaturesRefreshing.refreshCodeLenses(lspClient.project)
    // The allowlisted lenses are gutter line markers, and only a daemon restart makes the next LineMarkersPass read this cache.
    // An integration without an allowlist pays nothing: the default of gutterLensCommands is empty.
    val customizer = lspClient.descriptor.lspCustomization.codeLensCustomizer
    if (customizer is LspCodeLensSupport && customizer.gutterLensCommands.isNotEmpty()) {
      LspFeaturesRefreshing.restartDaemonForFile(lspClient.project, file)
    }
  }
}

/** The cached code lenses of [file] for [com.intellij.platform.lsp.api.LspIntelliJInterop.getCachedCodeLenses]. */
@RequiresReadLock
internal fun LspCodeLensCache.getCachedCodeLenses(file: VirtualFile): List<LspCachedCodeLens> =
  getHighlightings(file).map { LspCachedCodeLens(it.textRange, it.highlightingInfo) }

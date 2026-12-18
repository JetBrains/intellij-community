package com.intellij.platform.lsp.impl.features.usages

import com.intellij.find.usages.api.PsiUsage
import com.intellij.find.usages.api.Usage
import com.intellij.find.usages.api.UsageSearchParameters
import com.intellij.find.usages.api.UsageSearcher
import com.intellij.find.usages.api.UsageWithIcon
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspFindReferencesSupport
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.documentMapping
import com.intellij.platform.lsp.util.getOffsetInDocument
import com.intellij.platform.lsp.util.getRangeInDocument
import com.intellij.psi.PsiManager
import com.intellij.util.AbstractQuery
import com.intellij.util.IconUtil
import com.intellij.util.Processor
import com.intellij.util.Query
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import javax.swing.Icon

/**
 * Helps to implement the 'Find Usages' and 'Show Usages' features backed by an LSP server
 * ([textDocument/references](https://microsoft.github.io/language-server-protocol/specification/#textDocument_references) request).
 * The usages reach [Processor] as the server streams its partial results, so the usage view fills while the search runs.
 *
 * [DumbAware]: the search of the dumb-aware [LspSearchTarget] runs only a dumb-aware searcher in the dumb mode.
 *
 * @see LspSearchTargetsRule
 */
internal class LspUsageSearcher : UsageSearcher, DumbAware {
  override fun collectSearchRequest(parameters: UsageSearchParameters): Query<Usage>? {
    val lspSearchTarget = parameters.target as? LspSearchTarget ?: return null
    return LspReferencesQuery(lspSearchTarget)
  }
}

private class LspReferencesQuery(private val searchTarget: LspSearchTarget) : AbstractQuery<Usage>() {
  override fun processResults(consumer: Processor<in Usage>): Boolean {
    val fileIcons = HashMap<VirtualFile, Icon>()
    for (lspClient in searchTarget.lspClients) {
      val requestExecutor = (lspClient as? LspClientImpl)?.requestExecutor ?: continue
      val docPosition = runReadActionBlocking {
        val document = FileDocumentManager.getInstance().getDocument(searchTarget.file) ?: return@runReadActionBlocking null
        val offset = getOffsetInDocument(document, searchTarget.position) ?: return@runReadActionBlocking null
        lspClient.documentMapping.getDocumentPosition(searchTarget.file, document, offset)
      } ?: continue
      val customizer = lspClient.descriptor.lspCustomization.findReferencesCustomizer as? LspFindReferencesSupport ?: continue
      val referenceContext = ReferenceContext(/* includeDeclaration = */ customizer.shouldIncludeDeclaration(searchTarget.file))
      val params = ReferenceParams(docPosition.document.id, docPosition.position, referenceContext)

      val keepGoing = requestExecutor.processReferences(params) { locations ->
        runReadActionBlocking {
          val psiManager = PsiManager.getInstance(lspClient.project)
          for (location in locations) {
            val resultFile = lspClient.descriptor.findFileByUri(location.uri) ?: continue
            val resultPsiFile = psiManager.findFile(resultFile) ?: continue
            val resultRange = getRangeInDocument(resultPsiFile.fileDocument, location.range) ?: continue
            // The usage element is a flat PSI leaf whose own icon is empty, so the row takes the icon of the file
            val icon = fileIcons.getOrPut(resultFile) { IconUtil.computeFileIcon(resultFile, 0, lspClient.project) }
            if (!consumer.process(LspUsage(PsiUsage.textUsage(resultPsiFile, resultRange), icon))) return@runReadActionBlocking false
          }
          true
        }
      }
      if (!keepGoing) return false
    }

    return true
  }
}

private class LspUsage(delegate: PsiUsage, override val icon: Icon) : PsiUsage by delegate, UsageWithIcon

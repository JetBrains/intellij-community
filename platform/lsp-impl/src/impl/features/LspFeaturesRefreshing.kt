package com.intellij.platform.lsp.impl.features

import com.intellij.codeInsight.codeVision.CodeVisionHost
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.features.codeLens.LSP_CODE_VISION_PROVIDER_ID
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.platform.lsp.impl.features.inlayCommon.LspInlayApplier
import com.intellij.psi.PsiManager
import com.intellij.util.application
import com.intellij.xml.breadcrumbs.BreadcrumbsXmlWrapper

internal object LspFeaturesRefreshing {
  /**
   * Refreshes the features of [file] right after the client sent `didOpen` for it.
   */
  internal fun refreshAfterDidOpen(client: LspClientImpl, file: VirtualFile) {
    // In the pull model the client is responsible for the initial pull of a just-opened file.
    // A pull-only server (no publishDiagnostics) would otherwise stay silent until the first daemon pass.
    LspHighlightingApplier.getInstance(client.project).scheduleHighlightingRefresh(file)
    // The daemon may have run its inlay and line marker passes before the client opened the file. The passes found no client then,
    // and they don't run again until the PSI changes.
    LspInlayApplier.getInstance(client.project).scheduleRefresh(file)
    client.highlightingCacheRegistry.inheritanceMarkersCache.schedulePull(file)
    // Code Vision may be off, and then nothing else asks for the code lenses that the gutter shows.
    client.highlightingCacheRegistry.codeLensCache.schedulePull(file)
    refreshBreadcrumbs()
  }

  internal fun refreshBreadcrumbs() {
    application.messageBus.syncPublisher(BreadcrumbsXmlWrapper.FORCE_RELOAD_BREADCRUMBS).run()
  }

  /**
   * Restarts the daemon for the file, so the next `LineMarkersPass` reads the fresh
   * [LspInheritanceMarkersCache][com.intellij.platform.lsp.impl.features.lineMarkers.LspInheritanceMarkersCache] snapshot.
   */
  internal fun refreshLineMarkers(project: Project, file: VirtualFile) {
    runInEdt {
      if (project.isDisposed) return@runInEdt
      val psiFile = PsiManager.getInstance(project).findFile(file) ?: return@runInEdt
      DaemonCodeAnalyzer.getInstance(project).restart(psiFile)
    }
  }

  internal fun refreshCodeLenses(project: Project) {
    runInEdt {
      project.service<CodeVisionHost>()
        .invalidateProvider(
          CodeVisionHost.LensInvalidateSignal(null, listOf(LSP_CODE_VISION_PROVIDER_ID))
        )
    }
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.gradle.xdl.sync.XdlBuildLayout
import com.intellij.gradle.xdl.toolkit.XdlToolkit
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.customization.LspCodeLensCustomizer
import com.intellij.platform.lsp.api.customization.LspCodeLensSupport
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersCustomizer
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersDisabled
import com.intellij.platform.lsp.api.customization.LspInlayHintCustomizer
import com.intellij.platform.lsp.api.customization.LspInlayHintSupport
import com.intellij.platform.lsp.api.customization.LspOptimizeImportsCustomizer
import com.intellij.platform.lsp.api.customization.LspOptimizeImportsDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensCustomizer
import com.intellij.platform.lsp.api.customization.LspSemanticTokensDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import com.intellij.platform.lsp.api.customization.LspSignatureHelpCustomizer
import com.intellij.platform.lsp.api.customization.LspSignatureHelpDisabled
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Drives one `xdl-lsp` process per XDL build root.
 *
 * Roots are scoped to the build root rather than the whole project on purpose: the schema manifest lives at
 * `<build-root>/.gradle/xdl`, and a composite or monorepo checkout can hold several independent XDL builds.
 * Scoping per root is also what makes the `--root` mis-inference that plagues the CLI impossible here — the
 * server is told which workspace folder it owns at initialization.
 */
@ApiStatus.Internal
class XdlLspClientDescriptor(
  project: Project,
  private val buildRoot: VirtualFile,
  private val serverExecutable: Path,
) : LspClientDescriptor(project, "XDL", buildRoot) {

  private val buildRootPath: Path? = runCatching { buildRoot.toNioPath() }.getOrNull()

  /**
   * Only the owning build's files belong to this client. Without the containment check, the platform routes
   * every XDL document in the project to every running server. Each foreign document then resolves against
   * the wrong manifest. A file of a nested build belongs to the nested build's own client, so a file whose
   * nearest settings script is not this client's root is rejected too.
   */
  override fun isSupportedFile(file: VirtualFile): Boolean {
    if (!XdlFileTypes.isXdlFile(file)) return false
    if (!VfsUtilCore.isAncestor(buildRoot, file, false)) return false
    val owningRoot = XdlBuildLayout.findBuildRoot(file) ?: return true
    return owningRoot == buildRootPath
  }

  /**
   * The server distinguishes the two languages by id, and routes `.gradle.xdl` scripts through the config
   * language like any other `.xdl`.
   */
  override fun getLanguageId(file: VirtualFile): String = XdlFileTypes.languageIdFor(file)

  override fun createCommandLine(): GeneralCommandLine =
    XdlToolkit.createLauncherCommandLine(serverExecutable, buildRoot.toNioPath())

  /**
   * The server shows a popup when it believes the schema universes are stale, and the popup tells the user to
   * run `xdl-gradle-sync` by hand. This plugin runs that CLI itself, so the popup is obsolete here: staleness
   * is covered by the editor notification and the automatic sync. Every other server message still surfaces.
   */
  override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient =
    Lsp4jClient(EndOfDocumentMarkerAdapter(ColdStartSemanticTokensRefresher(ManualSyncNagFilter(handler))))

  /**
   * For `xdl.showEffectiveDefinition`, the server creates a file and then fills it with a text edit in the range
   * `0:0`–`Int.MAX_VALUE:0`. The LSP specification does not define a line past the end of the document, so the
   * platform rejects this edit. A created file is empty, so the end of the range becomes `0:0`.
   */
  private class EndOfDocumentMarkerAdapter(
    private val delegate: LspServerNotificationsHandler,
  ) : LspServerNotificationsHandler by delegate {

    override fun applyEdit(params: ApplyWorkspaceEditParams): CompletableFuture<ApplyWorkspaceEditResponse> {
      for ([previous, current] in params.edit.documentChanges.orEmpty().zipWithNext()) {
        val createFile = previous.get() as? CreateFile ?: continue
        val fill = current.get() as? TextDocumentEdit ?: continue
        if (fill.textDocument.uri != createFile.uri) continue
        for (textEdit in fill.edits) {
          val range = (textEdit.get() as? TextEdit)?.range ?: continue
          if (range.end.line == Int.MAX_VALUE) range.end = Position(0, 0)
        }
      }
      return delegate.applyEdit(params)
    }
  }

  /**
   * On a cold start the server answers the first `textDocument/semanticTokens/full` with an empty result, because it
   * has not analyzed the document yet. It then publishes diagnostics, but it does not send
   * `workspace/semanticTokens/refresh`. The client caches the empty result for the unchanged document, so the editor
   * stays without highlighting until the user types. The first diagnostics for a document tell that the analysis is
   * complete, so the refresh is requested at that point, once per document.
   */
  private class ColdStartSemanticTokensRefresher(
    private val delegate: LspServerNotificationsHandler,
  ) : LspServerNotificationsHandler by delegate {

    private val analyzedDocuments: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
      delegate.publishDiagnostics(params)
      if (analyzedDocuments.add(params.uri)) {
        delegate.refreshSemanticTokens()
      }
    }
  }

  private class ManualSyncNagFilter(
    private val delegate: LspServerNotificationsHandler,
  ) : LspServerNotificationsHandler by delegate {

    override fun showMessage(params: MessageParams) {
      if (isManualSyncNag(params.message)) return
      delegate.showMessage(params)
    }

    override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
      if (isManualSyncNag(params.message)) {
        // A `null` action item means the user dismissed the popup without choosing an action.
        @Suppress("UNCHECKED_CAST")
        return CompletableFuture.completedFuture<MessageActionItem?>(null) as CompletableFuture<MessageActionItem>
      }
      return delegate.showMessageRequest(params)
    }

    private fun isManualSyncNag(message: String?): Boolean =
      message != null && (message.contains("xdl-gradle-sync") || message.contains("may be stale", ignoreCase = true))
  }

  override fun createInitializationOptions(): Any =
    XdlInitializationOptions.from(XdlSettings.getInstance(project))

  override val lspCustomization: LspCustomization = object : LspCustomization() {
    /**
     * Server-driven highlighting is the only highlighting there is — the plugin contributes no lexer.
     * Colors come from Settings | Editor | Color Scheme | Language Defaults.
     */
    override val semanticTokensCustomizer: LspSemanticTokensCustomizer
      get() = if (XdlSettings.getInstance(project).semanticTokens) LspSemanticTokensSupport()
      else LspSemanticTokensDisabled

    override val inlayHintCustomizer: LspInlayHintCustomizer = XdlInlayHintSupport()

    /**
     * The composition lens (`N contributions · M removed · ⚠ K conflicts — Explain`) is XDL's most
     * distinctive affordance, so Code Vision stays on.
     */
    override val codeLensCustomizer: LspCodeLensCustomizer = LspCodeLensSupport()

    /** XDL configs never import anything — imports are schema-side only, and there is no "organize" for them. */
    override val optimizeImportsCustomizer: LspOptimizeImportsCustomizer = LspOptimizeImportsDisabled

    /** Property assignment is `name value`; there are no call signatures to help with. */
    override val signatureHelpCustomizer: LspSignatureHelpCustomizer = LspSignatureHelpDisabled

    /** Traits are not inheritance in the override/implement sense; gutter markers would be noise. */
    override val inheritanceMarkersCustomizer: LspInheritanceMarkersCustomizer = LspInheritanceMarkersDisabled
  }

  /**
   * XDL provenance labels are long by design — `settings default for root greetingApp` is 37 characters,
   * and a composition chip can carry more. The platform default cap of 42 would truncate most of them.
   */
  private class XdlInlayHintSupport : LspInlayHintSupport() {
    override fun getMaxInlayHintChars(): Int = MAX_HINT_CHARS

    override fun shouldAskServerForInlayHints(file: VirtualFile): Boolean = XdlFileTypes.isXdlFile(file)

    override fun shouldDisplayInlayHint(file: VirtualFile, inlayHint: InlayHint): Boolean {
      // Provenance hints only make sense for configs; a schema has no effective values to explain.
      return XdlFileTypes.isConfig(file) || !isProvenanceHint(inlayHint)
    }

    private fun isProvenanceHint(hint: InlayHint): Boolean {
      val text = hint.label?.left ?: hint.label?.right?.joinToString("") { it.value.orEmpty() } ?: return false
      return text.contains('⊕') || text.contains('⊖') || text.contains("default")
    }

    companion object {
      const val MAX_HINT_CHARS: Int = 120
    }
  }

  companion object {
    /**
     * Resolves the server executable for [project], or `null` when the toolkit is not installed.
     */
    fun resolveServerExecutable(project: Project): Path? =
      XdlToolkit.findExecutable(XdlToolkit.LSP_EXECUTABLE, XdlSettings.getInstance(project).toolkitHome)
  }
}

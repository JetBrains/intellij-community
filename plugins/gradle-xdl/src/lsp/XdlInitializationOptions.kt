// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.lsp

import com.intellij.gradle.xdl.settings.XdlSettings

/**
 * Wire shape of `xdl-lsp`'s `initializationOptions`.
 *
 * Field names must match the server's contract exactly; they are serialized as-is by the LSP client's Gson.
 * Two values differ from the toolkit's published IntelliJ baseline, and both are deliberate:
 *
 *  - `tooltipFormat` is `markdown`, not `plaintext`. The toolkit pins plaintext because LSP4IJ renders
 *    `MarkupContent` on inlay-hint label parts as empty tooltips. The platform LSP client renders markdown.
 *  - `preserveLocations` stays `true`. The toolkit tells LSP4IJ users to disable it because that client ignores
 *    `location` on hint label parts; the platform client honors it, so click-to-navigate works.
 */
class XdlInitializationOptions(
  @JvmField val semanticTokens: Boolean,
  @JvmField val eagerDiagnostics: Boolean,
  @JvmField val inlayHints: InlayHints,
  @JvmField val provenance: Provenance,
  /** Mute noise from read-only library and bootstrap schemas; they are not the user's to fix. */
  @JvmField val suppressReadOnlySchemaDiagnostics: Boolean = true,
) {
  class InlayHints(
    @JvmField val defaults: Boolean,
    @JvmField val refinements: Boolean,
    @JvmField val branches: Boolean,
    @JvmField val extensions: Boolean,
    @JvmField val composition: Boolean,
    @JvmField val preserveLocations: Boolean = true,
    @JvmField val tooltipFormat: String = "markdown",
  )

  class Provenance(
    @JvmField val codeLens: Boolean,
    @JvmField val documentLens: Boolean,
  )

  companion object {
    fun from(settings: XdlSettings): XdlInitializationOptions = XdlInitializationOptions(
      semanticTokens = settings.semanticTokens,
      eagerDiagnostics = settings.eagerDiagnostics,
      inlayHints = InlayHints(
        defaults = settings.hintDefaults,
        refinements = settings.hintRefinements,
        branches = settings.hintBranches,
        extensions = settings.hintExtensions,
        composition = settings.hintComposition,
      ),
      provenance = Provenance(
        codeLens = settings.provenanceCodeLens,
        documentLens = settings.provenanceDocumentLens,
      ),
    )
  }
}

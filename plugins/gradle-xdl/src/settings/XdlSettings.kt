// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.settings

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.TestOnly

/**
 * Per-project XDL settings.
 *
 * Defaults mirror the toolkit's recommended IntelliJ baseline, with two deviations that the platform LSP client
 * makes safe and that LSP4IJ could not: markdown hint tooltips and click-to-navigate hint label parts.
 *
 * The properties are `var` because the store's XML serializer binds only mutable properties. With `val` fields
 * the class serializes to nothing, and every setting silently resets on project reopen. Treat the class as
 * immutable anyway: change it only through [XdlSettings], which goes through `updateState` and `copy`.
 */
data class XdlSettingsState(
  /** Toolkit root (or its `bin/`). Empty means "resolve from PATH". */
  var toolkitHome: String = "",

  /** Server-driven highlighting. Strongly recommended: the plugin ships no lexer. */
  var semanticTokens: Boolean = true,

  /** Evaluate every covered `.gradle.xdl` at workspace startup. Off by default — it costs a full pass. */
  var eagerDiagnostics: Boolean = false,

  var hintDefaults: Boolean = true,
  var hintRefinements: Boolean = true,
  var hintBranches: Boolean = true,
  var hintExtensions: Boolean = true,

  /** Per-property composition chips (`⊕N`, `⊖M`, `⚠`). Verbose, so opt-in. */
  var hintComposition: Boolean = false,

  /** `Explain` code lens above composed properties, rendered as Code Vision. */
  var provenanceCodeLens: Boolean = true,

  /**
   * The pinned `Show Effective Definition` lens at line 1.
   * Off by default: unlike LSP4IJ, this plugin registers real actions for that, so the lens is redundant.
   */
  var provenanceDocumentLens: Boolean = false,

  /** Refresh the schema manifest after a successful Gradle sync. */
  var syncOnGradleImport: Boolean = true,

  /** Refresh the schema manifest automatically after an edit stales it, following a short quiet period. */
  var autoSyncOnStale: Boolean = true,
)

@Service(Service.Level.PROJECT)
@State(name = "XdlSettings", storages = [Storage("xdl.xml")])
class XdlSettings : SerializablePersistentStateComponent<XdlSettingsState>(XdlSettingsState()) {

  var toolkitHome: String
    get() = state.toolkitHome
    set(value) { updateState { s -> s.copy(toolkitHome = value) } }

  var semanticTokens: Boolean
    get() = state.semanticTokens
    set(value) { updateState { s -> s.copy(semanticTokens = value) } }

  var eagerDiagnostics: Boolean
    get() = state.eagerDiagnostics
    set(value) { updateState { s -> s.copy(eagerDiagnostics = value) } }

  var hintDefaults: Boolean
    get() = state.hintDefaults
    set(value) { updateState { s -> s.copy(hintDefaults = value) } }

  var hintRefinements: Boolean
    get() = state.hintRefinements
    set(value) { updateState { s -> s.copy(hintRefinements = value) } }

  var hintBranches: Boolean
    get() = state.hintBranches
    set(value) { updateState { s -> s.copy(hintBranches = value) } }

  var hintExtensions: Boolean
    get() = state.hintExtensions
    set(value) { updateState { s -> s.copy(hintExtensions = value) } }

  var hintComposition: Boolean
    get() = state.hintComposition
    set(value) { updateState { s -> s.copy(hintComposition = value) } }

  var provenanceCodeLens: Boolean
    get() = state.provenanceCodeLens
    set(value) { updateState { s -> s.copy(provenanceCodeLens = value) } }

  var provenanceDocumentLens: Boolean
    get() = state.provenanceDocumentLens
    set(value) { updateState { s -> s.copy(provenanceDocumentLens = value) } }

  var syncOnGradleImport: Boolean
    get() = state.syncOnGradleImport
    set(value) { updateState { s -> s.copy(syncOnGradleImport = value) } }

  var autoSyncOnStale: Boolean
    get() = state.autoSyncOnStale
    set(value) { updateState { s -> s.copy(autoSyncOnStale = value) } }

  /** Restores defaults. Tests share one project, so state has to be reset between them. */
  @TestOnly
  fun resetForTests() {
    updateState { XdlSettingsState() }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): XdlSettings = project.service()
  }
}

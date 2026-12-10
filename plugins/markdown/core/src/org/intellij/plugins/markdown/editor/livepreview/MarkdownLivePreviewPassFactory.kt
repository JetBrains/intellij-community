// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.codeHighlighting.EditorBoundHighlightingPass
import com.intellij.codeHighlighting.Pass
import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactory
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactoryRegistrar
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.codeInsight.hints.InlayHintsRefresher
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.editor.tables.ui.MarkdownTableInlayProvider
import org.intellij.plugins.markdown.editor.tables.ui.alignment.MarkdownTableAlignmentSettingsListener
import org.intellij.plugins.markdown.lang.isMarkdownLanguage
import org.intellij.plugins.markdown.util.MarkdownPluginScope

/** Recomputes live-preview specs when the Markdown PSI changes. */
@Suppress("SplitModeApiUsage")
internal class MarkdownLivePreviewPassFactory:
  TextEditorHighlightingPassFactoryRegistrar,
  TextEditorHighlightingPassFactory,
  DumbAware {

  override fun registerHighlightingPassFactory(registrar: TextEditorHighlightingPassRegistrar, project: Project) {
    registrar.registerTextEditorHighlightingPass(this, TextEditorHighlightingPassRegistrar.Anchor.AFTER, Pass.UPDATE_FOLDING, false, false)
  }

  override fun createHighlightingPass(psiFile: PsiFile, editor: Editor): TextEditorHighlightingPass? {
    // A split-mode frontend gets the specs from the backend.
    if (IdeProductMode.isFrontend && !IdeProductMode.isLight) return null
    if (!psiFile.language.isMarkdownLanguage()) return null
    val shouldNotCreate = when {
      editor.computedLivePreviewConfiguration() != null -> editor.hasCurrentLivePreviewSpecs(psiFile.project)
      else -> editor.livePreviewSpecSetFlow().value == null
    }
    return if (shouldNotCreate) null else MarkdownLivePreviewPass(editor, psiFile)
  }
}

private class MarkdownLivePreviewPass(editor: Editor, psiFile: PsiFile):
  EditorBoundHighlightingPass(editor, psiFile, false), DumbAware {

  private var specSet: MarkdownLivePreviewSpecSet? = null

  override fun doCollectInformation(progress: ProgressIndicator) {
    val configuration = myEditor.computedLivePreviewConfiguration()
    specSet = if (configuration != null) computeLivePreviewSpecs(myFile, myEditor, configuration) else null
  }

  override fun doApplyInformationToEditor() {
    myEditor.publishLivePreviewSpecs(specSet)
  }
}

/**
 * Publishes the specs of the committed document at once, so an editor that turns live preview on does not wait
 * for the next highlighting pass. After that, the pass keeps the specs current.
 * With [force], the new specs also replace the specs of the same document.
 */
internal suspend fun Editor.publishCurrentLivePreviewSpecs(force: Boolean = false) {
  val project = project ?: return
  val specSet = readAction {
    val documentManager = PsiDocumentManager.getInstance(project)
    val file = documentManager.getPsiFile(document)?.takeIf { it.language.isMarkdownLanguage() }
    val configuration = computedLivePreviewConfiguration()
    when {
      file == null || configuration == null || !documentManager.isCommitted(document) -> null
      !force && hasCurrentLivePreviewSpecs(project) -> null
      else -> computeLivePreviewSpecs(file, this, configuration)
    }
  } ?: return
  // Document changes happen on the EDT, so the version check stays true until the publication.
  withContext(Dispatchers.EDT) {
    if (!specSet.documentVersion.matches(document, project)) return@withContext
    if (force) livePreviewSpecSetFlow().value = specSet else publishLivePreviewSpecs(specSet)
  }
}

private val LIVE_PREVIEW_PUBLICATION: Key<Job> = Key.create("markdown.live.preview.publication")

internal class MarkdownLivePreviewActionListener : AnActionListener {
  override fun afterActionPerformed(action: AnAction, event: AnActionEvent, result: AnActionResult) {
    if (IdeProductMode.isFrontend && !IdeProductMode.isLight) return
    val editor = event.getData(CommonDataKeys.EDITOR) ?: return
    val project = editor.project ?: return
    if (editor.computedLivePreviewConfiguration() == null || editor.hasCurrentLivePreviewSpecs(project)) return
    PsiDocumentManager.getInstance(project).performForCommittedDocument(editor.document) {
      editor.getUserData(LIVE_PREVIEW_PUBLICATION)?.cancel()
      editor.putUserData(LIVE_PREVIEW_PUBLICATION, MarkdownPluginScope.scope(project).launch { editor.publishCurrentLivePreviewSpecs() })
    }
  }
}

internal class MarkdownLivePreviewTrustListener : TrustedProjectsListener {
  override fun onProjectTrusted(project: Project) = republish(project)
  override fun onProjectUntrusted(project: Project) = republish(project)

  private fun republish(project: Project) {
    val editors = EditorFactory.getInstance().allEditors.filter { it.project == project && it.computedLivePreviewConfiguration() != null }
    if (editors.isEmpty()) return
    MarkdownPluginScope.scope(project).launch {
      editors.forEach { it.publishCurrentLivePreviewSpecs(force = true) }
    }
  }
}

/**
 * The table grid of live preview needs the visual alignment of the table cells.
 * So a change of that setting republishes the specs, and the inlay pass builds the table bars again.
 */
internal class MarkdownLivePreviewTableAlignmentListener : MarkdownTableAlignmentSettingsListener {
  override fun alignTableCellsSettingChanged() {
    val editors = EditorFactory.getInstance().allEditors.filter { it.project != null && it.computedLivePreviewConfiguration() != null }
    for ((project, projectEditors) in editors.groupBy { it.project!! }) {
      MarkdownPluginScope.scope(project).launch {
        for (editor in projectEditors) {
          if (editor.isDisposed) continue
          editor.publishCurrentLivePreviewSpecs(force = true)
          if (MarkdownTableInlayProvider.areTableInlaysEnabled()) {
            withContext(Dispatchers.EDT) { InlayHintsRefresher.refreshEditor(editor, "Markdown table alignment setting changed") }
          }
        }
      }
    }
  }
}

/**
 * Publishes [specSet] unless a spec set for the same document is already there.
 * That spec set can hold image sources that loaded after [specSet] was computed.
 */
private fun Editor.publishLivePreviewSpecs(specSet: MarkdownLivePreviewSpecSet?) {
  livePreviewSpecSetFlow().update { current ->
    if (specSet != null && current?.documentVersion?.matchesDocument(specSet.documentVersion) == true) current else specSet
  }
}

private fun Editor.hasCurrentLivePreviewSpecs(project: Project): Boolean {
  return livePreviewSpecSetFlow().value?.documentVersion?.matches(document, project) == true
}

/**
 * The configuration of the frontend state when it is visible on this editor, which is the monolith case,
 * or the configuration that the frontend requested over RPC, which is the split-mode case. Null means that live preview is off.
 */
internal fun Editor.computedLivePreviewConfiguration(): MarkdownLivePreviewConfiguration? =
  livePreviewConfiguration() ?: requestedLivePreviewConfiguration()

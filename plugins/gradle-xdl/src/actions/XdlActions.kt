// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.actions

import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.gradle.xdl.lsp.XdlLspCommands
import com.intellij.gradle.xdl.sync.XdlBuildLayout
import com.intellij.gradle.xdl.sync.XdlSyncReason
import com.intellij.gradle.xdl.sync.XdlSyncService
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Base for actions that act on an open XDL file.
 *
 * Everything here exists because the platform LSP client can invoke arbitrary server commands. Under LSP4IJ
 * these same features are reachable only by clicking a code lens — the toolkit's own docs call IntelliJ
 * "lens-only" and note there is "no command-palette entry, no Find Action item, nothing keymappable".
 */
internal abstract class XdlFileAction : AnAction(), DumbAware {

  final override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  final override fun update(e: AnActionEvent) {
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
    e.presentation.isEnabledAndVisible =
      e.project != null && file != null && isApplicable(file) && XdlLspCommands.clients(e.project!!).isNotEmpty()
  }

  final override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
    // The caret is captured here, on the EDT: the pooled task must not touch the editor, because the caret
    // can move and the editor can be disposed before the task runs.
    val caret = e.getData(CommonDataKeys.EDITOR)?.let(::lspCaret)
    // Commands round-trip to the server, so never block the EDT.
    ApplicationManager.getApplication().executeOnPooledThread {
      perform(project, file, caret)
    }
  }

  protected open fun isApplicable(file: VirtualFile): Boolean = XdlFileTypes.isXdlFile(file)

  protected abstract fun perform(project: Project, file: VirtualFile, caret: LspCaret?)

  /** The caret as a zero-based LSP position: a line, and a character in UTF-16 code units. */
  protected class LspCaret(val line: Int, val character: Int)

  /**
   * An LSP position counts UTF-16 code units, while a logical column does not: it expands a tab. The offset
   * math below counts UTF-16 code units exactly, because a document offset is a UTF-16 offset.
   */
  private fun lspCaret(editor: Editor): LspCaret {
    val document = editor.document
    val offset = editor.caretModel.offset
    val line = document.getLineNumber(offset)
    return LspCaret(line, offset - document.getLineStartOffset(line))
  }
}

/**
 * Explains the composed value under the caret: which contributions competed, in fold order, and which won.
 * Only meaningful in a config — a schema declares types, not effective values.
 */
internal class XdlExplainValueAction : XdlFileAction() {
  override fun isApplicable(file: VirtualFile): Boolean = XdlFileTypes.isConfig(file)

  override fun perform(project: Project, file: VirtualFile, caret: LspCaret?) {
    if (caret == null) return
    XdlLspCommands.explainValue(project, file, caret.line, caret.character)
  }
}

/** Renders the document's effective definition: every property resolved, each with its provenance. */
internal class XdlShowEffectiveDefinitionAction : XdlFileAction() {
  override fun isApplicable(file: VirtualFile): Boolean = XdlFileTypes.isConfig(file)

  override fun perform(project: Project, file: VirtualFile, caret: LspCaret?) {
    XdlLspCommands.showEffectiveDefinition(project, file)
  }
}

/** Forces the server to reload its schema registry from the manifest on disk. */
internal class XdlRefreshSchemasAction : AnAction(), DumbAware {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let { XdlLspCommands.clients(it).isNotEmpty() } == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    ApplicationManager.getApplication().executeOnPooledThread {
      XdlLspCommands.refreshSchemas(project)
    }
  }
}

/**
 * Re-runs `xdl-gradle-sync` for the build that owns the current file, or for the project's own build root.
 * This is the one Gradle step the validation loop needs; it is not a build.
 */
internal class XdlSyncSchemasAction : AnAction(), DumbAware {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project != null && resolveBuildRoot(e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val buildRoot = resolveBuildRoot(e) ?: return
    XdlSyncService.getInstance(project).scheduleSync(buildRoot, XdlSyncReason.MANUAL)
  }

  private fun resolveBuildRoot(e: AnActionEvent): java.nio.file.Path? {
    val project = e.project ?: return null
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
    val fromFile = file?.let { XdlBuildLayout.findBuildRoot(it) }
    return fromFile ?: XdlBuildLayout.findBuildRoot(project)
  }
}

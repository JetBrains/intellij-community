// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffViewerEx
import com.intellij.diff.EditorDiffViewer
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.actions.impl.SetEditorSettingsActionGroup
import com.intellij.diff.tools.fragmented.LineNumberConvertor
import com.intellij.diff.tools.holders.EditorHolder
import com.intellij.diff.tools.holders.TextEditorHolder
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.diff.tools.util.PrevNextDifferenceIterable
import com.intellij.diff.tools.util.PrevNextDifferenceIterableBase
import com.intellij.diff.tools.util.SimpleDiffPanel
import com.intellij.diff.tools.util.base.TextDiffViewerUtil
import com.intellij.diff.tools.util.side.OnesideContentPanel
import com.intellij.diff.util.DiffDrawUtil
import com.intellij.diff.util.DiffUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.LineNumberConverterAdapter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.changes.patch.tool.PatchChangeBuilder.Companion.computeInnerDifferences
import com.intellij.openapi.vcs.changes.patch.tool.PatchChangeBuilder.Hunk
import com.intellij.openapi.vcs.changes.patch.tool.PatchViewerHighlighters.createUnifiedViewerHighlighter
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.vcs.patch.shared.navigation.PatchHunkLineNavigationHandler
import com.intellij.pom.Navigatable
import com.intellij.util.concurrency.annotations.RequiresEdt
import it.unimi.dsi.fastutil.ints.IntConsumer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.cancel
import javax.swing.JComponent

internal class PatchDiffViewer(
  private val diffContext: DiffContext,
  private val diffRequest: PatchDiffRequest,
) : DiffViewerEx, EditorDiffViewer {
  private val project: Project? = diffContext.getProject()

  private val panel: SimpleDiffPanel
  private val editor: EditorEx
  private val editorHolder: EditorHolder

  private val prevNextDifferenceIterable: MyPrevNextDifferenceIterable
  private val editorSettingsAction: SetEditorSettingsActionGroup

  private var hunks: List<Hunk> = mutableListOf()
  private var lineConvertor1: LineNumberConvertor? = null
  private var lineConvertor2: LineNumberConvertor? = null
  private val sourceNavigation: PatchSourceNavigation? = project?.let { PatchSourceNavigation(it, diffRequest.patch, this) }

  @OptIn(DelicateCoroutinesApi::class)
  private val cs: CoroutineScope = GlobalScope.childScope("PatchDiffViewer")

  init {
    val document = EditorFactory.getInstance().createDocument("")
    editor = DiffUtil.createEditor(document, project, true, true)
    DiffUtil.setEditorCodeStyle(project, editor, null)

    editorHolder = TextEditorHolder(project, editor)

    val titles = DiffUtil.createPatchTextTitles(this,
                                                diffRequest,
                                                listOf(diffRequest.contentTitle1, diffRequest.contentTitle2))
      .filterNotNull()
    val titlePanel = if (titles.isNotEmpty()) DiffUtil.createStackedTitleComponents(titles) else null

    val contentPanel = OnesideContentPanel.createFromHolder(editorHolder)
    contentPanel.setTitle(titlePanel)

    prevNextDifferenceIterable = MyPrevNextDifferenceIterable()

    panel = object : SimpleDiffPanel(contentPanel, diffContext) {
      override fun uiDataSnapshot(sink: DataSink) {
        super.uiDataSnapshot(sink)
        sink[CommonDataKeys.PROJECT] = project
        sink[DiffDataKeys.PREV_NEXT_DIFFERENCE_ITERABLE] = prevNextDifferenceIterable
        sink[DiffDataKeys.CURRENT_EDITOR] = editor
        sink[DiffDataKeys.CURRENT_CHANGE_RANGE] = prevNextDifferenceIterable.currentLineRange
        sink[DiffDataKeys.NAVIGATABLE] = navigatable()
      }
    }
    editorSettingsAction = SetEditorSettingsActionGroup(TextDiffViewerUtil.getTextSettings(diffContext), editors)
    editorSettingsAction.applyDefaults()
    val gutterActionGroup = TextDiffViewerUtil.createEditorGutterActionGroup(editorSettingsAction)
    TextDiffViewerUtil.installGutterPopup(editors, gutterActionGroup)

    listenTypingAttempts(diffContext, editor)
  }

  override fun getComponent(): JComponent = panel

  override fun getPreferredFocusedComponent(): JComponent = editor.getContentComponent()

  override fun getEditors(): List<Editor> = listOf(editor)

  override fun getDifferenceIterable(): PrevNextDifferenceIterable = prevNextDifferenceIterable

  override fun init(): FrameDiffTool.ToolbarComponents {
    panel.setPersistentNotifications(DiffUtil.createCustomNotifications(this, diffContext, diffRequest))
    onInit()

    val toolbarComponents = FrameDiffTool.ToolbarComponents()
    toolbarComponents.toolbarActions = createToolbarActions()
    toolbarComponents.rightToolbarActions = listOf(editorSettingsAction)
    return toolbarComponents
  }

  override fun dispose() {
    cs.cancel()
    Disposer.dispose(editorHolder)
  }

  private fun onInit() {
    val state = PatchChangeBuilder().build(diffRequest.patch.hunks)
    hunks = state.hunks
    lineConvertor1 = state.lineConvertor1
    lineConvertor2 = state.lineConvertor2

    val patchDocument: Document = editor.getDocument()
    runWriteAction { patchDocument.setText(state.patchContent.toString()) }
    editor.highlighter = createUnifiedViewerHighlighter(project, editor.colorsScheme, diffRequest.patch, state, cs)

    editor.getGutter().setLineNumberConverter(
      LineNumberConverterAdapter(state.lineConvertor1.createConvertor()),
      LineNumberConverterAdapter(state.lineConvertor2.createConvertor())
    )

    state.separatorLines.forEach(IntConsumer { line: Int ->
      val offset = patchDocument.getLineStartOffset(line)
      DiffDrawUtil.createLineSeparatorHighlighter(editor, offset, offset)
    })

    for (hunk in hunks) {
      val innerFragments = computeInnerDifferences(patchDocument, hunk)
      DiffDrawUtil.createUnifiedChunkHighlighters(editor, hunk.patchDeletionRange, hunk.patchInsertionRange, innerFragments)
    }
    editor.getGutterComponentEx().revalidateMarkup()
  }

  /**
   * Returns the Jump to Source target of the caret line. The candidate lines are the after line, then the before line,
   * like `PatchHunkLineNavigationHandler`. A side without an exact line gives the approximate line.
   * A separator line has no exact line on any side, so it has no target.
   */
  private fun navigatable(): Navigatable? {
    val navigation = sourceNavigation ?: return null
    val convertor1 = lineConvertor1 ?: return null
    val convertor2 = lineConvertor2 ?: return null
    val line = editor.caretModel.logicalPosition.line
    if (convertor1.convert(line) < 0 && convertor2.convert(line) < 0) return null
    return navigation.navigatable(editor.document, line, listOf(convertor2.convertApproximate(line), convertor1.convertApproximate(line)))
  }

  @RequiresEdt
  private fun createToolbarActions(): List<AnAction> {
    return buildList {
      add(ActionManager.getInstance().getAction(IdeActions.DIFF_VIEWER_TOOLBAR))
    }
  }

  private inner class MyPrevNextDifferenceIterable : PrevNextDifferenceIterableBase<Hunk>() {
    override fun getChanges(): List<Hunk> = hunks
    override fun getEditor(): EditorEx = this@PatchDiffViewer.editor

    override fun getStartLine(change: Hunk): Int {
      return change.patchDeletionRange.start
    }

    override fun getEndLine(change: Hunk): Int {
      return change.patchInsertionRange.end
    }
  }
}

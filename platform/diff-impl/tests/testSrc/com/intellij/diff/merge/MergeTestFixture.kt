// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.merge

import com.intellij.diff.DiffContentFactoryImpl
import com.intellij.diff.DiffTestUtil.Trio
import com.intellij.diff.DiffTestUtil.assertEquals
import com.intellij.diff.DiffTestUtil.assertFalse
import com.intellij.diff.DiffTestUtil.assertTrue
import com.intellij.diff.DiffTestUtil.parseSource
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.merge.MergeTestFixture.SidesState.BOTH
import com.intellij.diff.merge.MergeTestFixture.SidesState.LEFT
import com.intellij.diff.merge.MergeTestFixture.SidesState.NONE
import com.intellij.diff.merge.MergeTestFixture.SidesState.RIGHT
import com.intellij.diff.tools.util.base.IgnorePolicy
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUtil
import com.intellij.diff.util.MergeRange
import com.intellij.diff.util.Side
import com.intellij.diff.util.TextDiffType
import com.intellij.diff.util.ThreeSide
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Couple
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration.Companion.minutes

/**
 * Gives each test a [MergeTestFixture] on the project of [projectFixture].
 *
 * Declare `projectFixture(openAfterCreation = true)` as an instance property, so that each test gets a new opened project.
 * Also declare `diffTestFixture()` in the test class.
 */
@TestOnly
fun mergeTestFixture(projectFixture: TestFixture<Project>): TestFixture<MergeTestFixture> = testFixture {
  initialized(MergeTestFixture(projectFixture.init())) {}
}

/**
 * Waits on the EDT until the first rediff of the viewer ends.
 */
@TestOnly
fun MergeThreesideViewer.waitWhileRediff() {
  PlatformTestUtil.waitWithEventsDispatching(
    "Rediff did not finish in time",
    { isInitialRediffFinished },
    2
  )
}

/**
 * Opens a merge viewer on the EDT for a test and gives the test a [TestBuilder] to drive and check it.
 * Get it from [mergeTestFixture].
 */
@TestOnly
class MergeTestFixture internal constructor(private val project: Project) {

  fun doTest1(left: String, base: String, right: String, f: TestBuilder.() -> Unit) {
    doTest(left, base, right, 1, f)
  }

  fun doTest2(left: String, base: String, right: String, f: TestBuilder.() -> Unit) {
    doTest(left, base, right, 2, f)
  }

  fun doTestN(left: String, base: String, right: String, f: TestBuilder.() -> Unit) {
    doTest(left, base, right, -1, f)
  }

  fun doTest(left: String, base: String, right: String, changesCount: Int, f: TestBuilder.() -> Unit) {
    doTest(left, base, right, changesCount, IgnorePolicy.DEFAULT, f)
  }

  fun doTest(
    left: String, base: String, right: String, changesCount: Int,
    conflictType: ConflictType, f: TestBuilder.() -> Unit,
  ) {
    doTest(left, base, right, changesCount, IgnorePolicy.DEFAULT, conflictType, f)
  }

  fun doTest(left: String, base: String, right: String, changesCount: Int, policy: IgnorePolicy, f: TestBuilder.() -> Unit) {
    doTest(left, base, right, changesCount, policy, ConflictType.DEFAULT, f)
  }

  fun doTest(
    left: String, base: String, right: String, changesCount: Int, policy: IgnorePolicy,
    conflictType: ConflictType, f: TestBuilder.() -> Unit,
  ) {
    doTest(left, base, right, "", changesCount, policy, conflictType, f)
  }

  /**
   * Tests a merge whose output starts with the [output] text, as a conflicted file with its markers does. The merge writes the base into
   * the output.
   */
  fun doTest(
    left: String, base: String, right: String, output: String, changesCount: Int, policy: IgnorePolicy,
    conflictType: ConflictType, f: TestBuilder.() -> Unit,
  ) {
    timeoutRunBlocking(timeout = 1.minutes) {
      withContext(Dispatchers.EDT) {
        val contentFactory = DiffContentFactoryImpl()
        val leftContent: DocumentContent = contentFactory.create(parseSource(left))
        val baseContent: DocumentContent = contentFactory.create(parseSource(base))
        val rightContent: DocumentContent = contentFactory.create(parseSource(right))
        val outputContent: DocumentContent = contentFactory.create(parseSource(output))
        outputContent.document.setReadOnly(false)

        val context = MockMergeContext(project)
        val request = MockMergeRequest(leftContent, baseContent, rightContent, outputContent, conflictType)

        val settings = TextDiffSettings()
        settings.ignorePolicy = policy
        context.putUserData(TextDiffSettings.KEY, settings)

        val viewer = TextMergeTool.INSTANCE.createComponent(context, request) as TextMergeViewer
        try {
          val toolbar = viewer.init()
          viewer.viewer.rediff()
          viewer.viewer.waitWhileRediff()
          UIUtil.dispatchAllInvocationEvents()

          val builder = TestBuilder(viewer, toolbar.toolbarActions ?: emptyList())
          builder.assertChangesCount(changesCount)
          builder.f()
        }
        finally {
          Disposer.dispose(viewer)
        }
      }
    }
  }

  inner class TestBuilder(val mergeViewer: TextMergeViewer, private val actions: List<AnAction>) {
    val viewer: MergeThreesideViewer = mergeViewer.viewer
    val changes: List<TextMergeChange>
      get() = viewer.allChanges
    val editor: EditorEx = viewer.editor
    val document: Document = editor.document

    private val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
    private val undoManager = UndoManager.getInstance(project)

    fun change(num: Int): TextMergeChange {
      if (changes.size < num) throw Exception("changes: ${changes.size}, index: $num")
      return changes[num]
    }

    fun activeChanges(): List<TextMergeChange> = viewer.changes

    //
    // Actions
    //

    fun runApplyNonConflictsAction(side: ThreeSide) {
      runActionById(side.select("Left", "All", "Right")!!)
    }

    private fun runActionById(text: String): Boolean {
      val action = actions.filter { text == it.templatePresentation.text }.single()
      return runAction(action)
    }

    private fun runAction(action: AnAction): Boolean {
      val actionEvent = AnActionEvent.createFromAnAction(action, null, ActionPlaces.MAIN_MENU, editor.dataContext)
      action.update(actionEvent)
      val success = actionEvent.presentation.isEnabledAndVisible
      if (success) action.actionPerformed(actionEvent)
      return success
    }

    //
    // Modification
    //

    fun command(affected: TextMergeChange, f: () -> Unit) {
      command(listOf(affected), f)
    }

    fun command(affected: List<TextMergeChange>? = null, f: () -> Unit) {
      viewer.executeMergeCommand(null, affected, f)
    }

    fun write(f: () -> Unit) {
      ApplicationManager.getApplication().runWriteAction { CommandProcessor.getInstance().executeCommand(project, f, null, null) }
    }

    fun Int.ignore(side: Side, modifier: Boolean = false) {
      val change = change(this)
      command(change) { viewer.model.ignoreChange(change.index, side, modifier) }
    }

    fun Int.apply(side: Side, modifier: Boolean = false) {
      val change = change(this)
      command(change) { viewer.model.replaceChange(change.index, side, modifier) }
    }

    fun Int.resolve() {
      val change = change(this)
      command(change) {
        assertTrue(change.isConflict && viewer.model.canResolveChangeAutomatically(change.index, ThreeSide.BASE))
        viewer.resolveChangeAutomatically(change, ThreeSide.BASE)
      }
    }

    fun Int.canResolveConflict(): Boolean {
      val change = change(this)
      return viewer.model.canResolveChangeAutomatically(change.index, ThreeSide.BASE)
    }

    fun resetAll() {
      command(changes) {
        viewer.model.resetAllChanges()
      }
    }

    //
    // Text modification
    //

    fun insertText(offset: Int, newContent: CharSequence) {
      replaceText(offset, offset, newContent)
    }

    fun deleteText(startOffset: Int, endOffset: Int) {
      replaceText(startOffset, endOffset, "")
    }

    fun replaceText(startOffset: Int, endOffset: Int, newContent: CharSequence) {
      write { document.replaceString(startOffset, endOffset, parseSource(newContent)) }
    }

    fun insertText(offset: LineCol, newContent: CharSequence) {
      replaceText(offset.toOffset(), offset.toOffset(), newContent)
    }

    fun deleteText(startOffset: LineCol, endOffset: LineCol) {
      replaceText(startOffset.toOffset(), endOffset.toOffset(), "")
    }

    fun replaceText(startOffset: LineCol, endOffset: LineCol, newContent: CharSequence) {
      write { replaceText(startOffset.toOffset(), endOffset.toOffset(), newContent) }
    }

    fun replaceText(oldContent: CharSequence, newContent: CharSequence) {
      write {
        val range = findRange(parseSource(oldContent))
        replaceText(range.first, range.second, newContent)
      }
    }

    fun deleteText(oldContent: CharSequence) {
      write {
        val range = findRange(parseSource(oldContent))
        replaceText(range.first, range.second, "")
      }
    }

    fun insertTextBefore(oldContent: CharSequence, newContent: CharSequence) {
      write { insertText(findRange(parseSource(oldContent)).first, newContent) }
    }

    fun insertTextAfter(oldContent: CharSequence, newContent: CharSequence) {
      write { insertText(findRange(parseSource(oldContent)).second, newContent) }
    }

    private fun findRange(oldContent: CharSequence): Couple<Int> {
      val text = document.charsSequence
      val index1 = StringUtil.indexOf(text, oldContent)
      assertTrue(index1 >= 0, "content - '\n$oldContent\n'\ntext - '\n$text'")
      val index2 = StringUtil.indexOf(text, oldContent, index1 + 1)
      assertTrue(index2 == -1, "content - '\n$oldContent\n'\ntext - '\n$text'")
      return Couple(index1, index1 + oldContent.length)
    }

    //
    // Undo
    //

    fun assertCantUndo() {
      assertFalse(undoManager.isUndoAvailable(textEditor))
    }

    fun undo(count: Int = 1) {
      if (count == -1) {
        while (undoManager.isUndoAvailable(textEditor)) {
          undoManager.undo(textEditor)
        }
      }
      else {
        for (i in 1..count) {
          assertTrue(undoManager.isUndoAvailable(textEditor))
          undoManager.undo(textEditor)
        }
      }
    }

    fun redo(count: Int = 1) {
      if (count == -1) {
        while (undoManager.isRedoAvailable(textEditor)) {
          undoManager.redo(textEditor)
        }
      }
      else {
        for (i in 1..count) {
          assertTrue(undoManager.isRedoAvailable(textEditor))
          undoManager.redo(textEditor)
        }
      }
    }

    fun checkUndo(count: Int = -1, f: TestBuilder.() -> Unit) {
      val initialState = ViewerState.recordState(viewer)
      f()
      UIUtil.dispatchAllInvocationEvents()

      val afterState = ViewerState.recordState(viewer)
      undo(count)
      UIUtil.dispatchAllInvocationEvents()

      val undoState = ViewerState.recordState(viewer)
      redo(count)
      UIUtil.dispatchAllInvocationEvents()

      val redoState = ViewerState.recordState(viewer)

      assertEquals(initialState, undoState)
      assertEquals(afterState, redoState)
    }

    //
    // Checks
    //

    fun assertChangesCount(expected: Int) {
      if (expected == -1) return
      val actual = activeChanges().size
      assertEquals(expected, actual)
    }

    fun Int.assertType(type: TextDiffType, changeType: SidesState) {
      assertType(type)
      assertType(changeType)
    }

    fun Int.assertType(type: TextDiffType) {
      val change = change(this)
      assertEquals(change.diffType, type)
    }

    fun Int.assertType(changeType: SidesState) {
      assertTrue(changeType != NONE)
      val change = change(this)
      val actual = change.conflictType
      val isLeftChange = changeType != RIGHT
      val isRightChange = changeType != LEFT
      assertEquals(Pair(isLeftChange, isRightChange), Pair(actual.isChange(Side.LEFT), actual.isChange(Side.RIGHT)))
    }

    fun Int.assertResolved(type: SidesState) {
      val change = change(this)
      val isLeftResolved = type == LEFT || type == BOTH
      val isRightResolved = type == RIGHT || type == BOTH
      assertEquals(Pair(isLeftResolved, isRightResolved), Pair(change.isResolved(Side.LEFT), change.isResolved(Side.RIGHT)))
    }

    fun Int.assertRange(start: Int, end: Int) {
      val change = change(this)
      assertEquals(Pair(start, end), Pair(change.resultStartLine, change.resultEndLine))
    }

    fun Int.assertRange(start1: Int, end1: Int, start2: Int, end2: Int, start3: Int, end3: Int) {
      val change = change(this)
      assertEquals(MergeRange(start1, end1, start2, end2, start3, end3),
                   MergeRange(change.getStartLine(ThreeSide.LEFT), change.getEndLine(ThreeSide.LEFT),
                              change.getStartLine(ThreeSide.BASE), change.getEndLine(ThreeSide.BASE),
                              change.getStartLine(ThreeSide.RIGHT), change.getEndLine(ThreeSide.RIGHT)))
    }

    fun Int.assertContent(expected: String, start: Int, end: Int) {
      assertContent(expected)
      assertRange(start, end)
    }

    fun Int.assertContent(expected: String) {
      val change = change(this)
      val document = editor.document
      val actual = DiffUtil.getLinesContent(document, change.resultStartLine, change.resultEndLine)
      assertEquals(parseSource(expected), actual)
    }

    fun assertContent(expected: String) {
      val actual = viewer.editor.document.charsSequence
      assertEquals(parseSource(expected), actual)
    }

    //
    // Helpers
    //

    operator fun Int.not(): LineColHelper = LineColHelper(this)
    operator fun LineColHelper.minus(col: Int): LineCol = LineCol(this.line, col)

    inner class LineColHelper(val line: Int)

    inner class LineCol(val line: Int, val col: Int) {
      fun toOffset(): Int = editor.document.getLineStartOffset(line) + col
    }
  }

  private class MockMergeContext(private val myProject: Project?) : MergeContext() {
    override fun getProject(): Project? = myProject

    override fun isFocusedInWindow(): Boolean = false

    override fun requestFocusInWindow() {
    }

    override fun finishMerge(result: MergeResult) {
    }
  }

  private class MockMergeRequest(
    val left: DocumentContent,
    val base: DocumentContent,
    val right: DocumentContent,
    val output: DocumentContent,
    private val requestConflictType: ConflictType = ConflictType.DEFAULT,
  ) : TextMergeRequest() {
    override fun getTitle(): String? = null

    override fun applyResult(result: MergeResult) {
    }

    override fun getContents(): List<DocumentContent> = listOf(left, base, right)

    override fun getOutputContent(): DocumentContent = output

    override fun getContentTitles(): List<String?> = listOf(null, null, null)

    override fun getConflictType(): ConflictType = requestConflictType
  }

  enum class SidesState {
    LEFT, RIGHT, BOTH, NONE
  }

  private data class ViewerState constructor(private val content: CharSequence,
                                             private val changes: List<ViewerState.ChangeState>) {
    companion object {
      fun recordState(viewer: MergeThreesideViewer): ViewerState {
        val content = viewer.editor.document.immutableCharSequence
        val changes = viewer.allChanges.map { recordChangeState(viewer, it) }
        return ViewerState(content, changes)
      }

      private fun recordChangeState(viewer: MergeThreesideViewer, change: TextMergeChange): ChangeState {
        val document = viewer.editor.document
        val content = DiffUtil.getLinesContent(document, change.resultStartLine, change.resultEndLine)

        val resolved =
          if (change.isResolved) BOTH
          else if (change.isResolved(Side.LEFT)) LEFT
          else if (change.isResolved(Side.RIGHT)) RIGHT
          else NONE

        val starts = Trio.from { change.getStartLine(it) }
        val ends = Trio.from { change.getStartLine(it) }

        return ChangeState(content, starts, ends, resolved)
      }
    }

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is ViewerState) return false

      if (!StringUtil.equals(content, other.content)) return false
      if (changes != other.changes) return false
      return true
    }

    override fun hashCode(): Int = StringUtil.stringHashCode(content)

    private data class ChangeState(private val content: CharSequence,
                                   private val starts: Trio<Int>,
                                   private val ends: Trio<Int>,
                                   private val resolved: SidesState) {
      override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChangeState) return false

        if (!StringUtil.equals(content, other.content)) return false
        if (starts != other.starts) return false
        if (ends != other.ends) return false
        if (resolved != other.resolved) return false
        return true
      }

      override fun hashCode(): Int = StringUtil.stringHashCode(content)
    }
  }
}
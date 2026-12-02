// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.FileLevelIntentionComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.UsePMarkerImplementation
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.ui.EditorNotificationsImpl
import com.intellij.ui.HyperlinkLabel
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.function.Function
import javax.swing.JComponent
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@TestApplication
@UsePMarkerImplementation
@Suppress("SuspiciousPackagePrivateAccess")
internal class FileLevelHighlighterTest {
  private val projectFixture: TestFixture<Project> = projectFixture()
  private val managerFixture: TestFixture<FileEditorManagerImpl> = projectFixture.fileEditorManagerFixture()

  @ParameterizedTest
  @EnumSource(Cleanup::class)
  fun `cleanup preserves a highlighter transferred to another result`(cleanup: Cleanup): Unit = timeoutRunBlocking {
    checkCleanup(cleanup)
  }

  @ParameterizedTest
  @EnumSource(Cleanup::class)
  @UsePMarkerImplementation(false)
  fun `legacy cleanup preserves a highlighter transferred to another result`(cleanup: Cleanup): Unit = timeoutRunBlocking {
    checkCleanup(cleanup)
  }

  @Test
  fun `the intention menu lists the fix of a file-level highlight once`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    EditorNotificationProvider.EP_NAME.getPoint(project).registerExtension(LinkPanelProvider(), disposable)
    val (textEditor, psiFile) = openFile("text")
    // the editor notifications skip an editor that is not showing, and the fixture shows no project window
    withContext(Dispatchers.EDT) {
      UIUtil.markAsShowing(textEditor.component, true)
    }
    try {
      checkMenuListsFileLevelFixOnce(project, textEditor, psiFile)
    }
    finally {
      withContext(Dispatchers.EDT) {
        UIUtil.markAsShowing(textEditor.component, false)
      }
    }
  }

  private suspend fun checkMenuListsFileLevelFixOnce(project: Project, textEditor: TextEditor, psiFile: PsiFile) {
    val manager = managerFixture.get()
    addFileLevelHighlight(psiFile, infoWithFix())
    waitUntil("The banner of the file-level highlight has no link") {
      withContext(Dispatchers.EDT) {
        val banner = manager.getTopComponents(textEditor).filterIsInstance<FileLevelIntentionComponent>().single()
        UIUtil.findComponentsOfType(banner, HyperlinkLabel::class.java).any { it.text == FIX_TEXT }
      }
    }

    // an update of the editor notifications that runs while the banner is a top component of the editor
    val editorNotifications = EditorNotifications.getInstance(project) as EditorNotificationsImpl
    editorNotifications.awaitUpdateJobs()
    withContext(Dispatchers.EDT) {
      editorNotifications.updateAllNotifications()
    }
    editorNotifications.awaitUpdateJobs()

    val menuTexts = menuTexts(textEditor, psiFile)
    assertThat(menuTexts.filter { it == FIX_TEXT }).hasSize(1)
    assertThat(menuTexts).contains(PROVIDER_LINK_TEXT)

    val storedTexts = withContext(Dispatchers.EDT) {
      editorNotifications.getStoredFileLevelIntentions(textEditor).map { it.text }
    }
    assertThat(storedTexts).contains(PROVIDER_LINK_TEXT).doesNotContain(FIX_TEXT)
  }

  @Test
  fun `the intention menu lists the fix of a file-level highlight outside the fix range`(): Unit = timeoutRunBlocking {
    val (textEditor, psiFile) = openFile(TWO_LINES)
    addFileLevelHighlight(psiFile, infoWithFix(fixRange = FIRST_LINE))
    withContext(Dispatchers.EDT) {
      textEditor.editor.caretModel.moveToOffset(TWO_LINES.length)
    }

    assertThat(menuTexts(textEditor, psiFile).filter { it == FIX_TEXT }).hasSize(1)
  }

  @Test
  fun `the tooltip finds the fix of a file-level highlight only in the fix range`(): Unit = timeoutRunBlocking {
    val (textEditor, psiFile) = openFile(TWO_LINES)
    addFileLevelHighlight(psiFile, infoWithFix(fixRange = FIRST_LINE))

    val found = readAction {
      listOf(FIRST_LINE.startOffset, TWO_LINES.length).map { offset ->
        findIntention(textEditor.editor, psiFile, offset, FIX_TEXT)?.text
      }
    }
    assertThat(found).containsExactly(FIX_TEXT, null)
  }

  @Test
  fun `the fix of a highlight in the text is available only in the fix range`(): Unit = timeoutRunBlocking {
    val (textEditor, psiFile) = openFile(TWO_LINES)
    val info = infoWithFix(fixRange = FIRST_LINE, fileLevel = false)

    val fixTexts = readAction {
      listOf(FIRST_LINE.startOffset, TWO_LINES.length).map { offset ->
        val fixes = ArrayList<HighlightInfo.IntentionActionDescriptor>()
        ShowIntentionsPass.addAvailableFixesForGroups(info, textEditor.editor, psiFile, fixes, -1, offset, true)
        fixes.map { it.action.text }
      }
    }
    assertThat(fixTexts).containsExactly(listOf(FIX_TEXT), emptyList())
  }

  private suspend fun openFile(text: String): Pair<TextEditor, PsiFile> {
    val project = projectFixture.get()
    // the banner and the intention menu skip a fix in the dumb mode, and a project that is not open stays dumb
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    val (textEditor, psiFile) = withContext(Dispatchers.EDT) {
      val textEditor = managerFixture.get().openFile(LightVirtualFile("test.txt", text), true).filterIsInstance<TextEditor>().single()
      textEditor to checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(textEditor.editor.document))
    }
    AsyncEditorLoader.awaitLoaded(textEditor.editor)
    return textEditor to psiFile
  }

  private suspend fun addFileLevelHighlight(psiFile: PsiFile, info: HighlightInfo) {
    withContext(Dispatchers.EDT) {
      val analyzer = DaemonCodeAnalyzerEx.getInstanceEx(projectFixture.get()) as DaemonCodeAnalyzerImpl
      analyzer.addFileLevelHighlight(HighlightInfoUpdaterImpl.MANAGED_HIGHLIGHT_INFO_GROUP, info, psiFile, null, null)
    }
  }

  /** The texts of the actions that the intention menu lists at the caret. */
  private suspend fun menuTexts(textEditor: TextEditor, psiFile: PsiFile): List<String> = readAction {
    val intentions = ShowIntentionsPass.getActionsToShow(textEditor.editor, psiFile)
    val descriptors = intentions.errorFixesToShow + intentions.inspectionFixesToShow + intentions.intentionsToShow +
                      intentions.notificationActionsToShow
    descriptors.map { it.action.text }
  }

  private suspend fun checkCleanup(cleanup: Cleanup) {
    withContext(Dispatchers.EDT) {
      val project = projectFixture.get()
      val manager = managerFixture.get()
      val virtualFile = LightVirtualFile("test.txt", "text")
      val editor = manager.openFile(virtualFile, true).filterIsInstance<TextEditor>().single().editor
      val psiFile = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
      val markup = DocumentMarkupModel.forDocument(editor.document, project, true) as MarkupModelEx
      val analyzer = DaemonCodeAnalyzerEx.getInstanceEx(project) as DaemonCodeAnalyzerImpl
      val updater = HighlightInfoUpdater.getInstance(project) as HighlightInfoUpdaterImpl
      val group = HighlightInfoUpdaterImpl.MANAGED_HIGHLIGHT_INFO_GROUP
      val oldInfo = info()
      val highlighter = updater.createOrReuseFakeFileLevelHighlighter(group, oldInfo, null, markup, project, null)
      analyzer.addFileLevelHighlight(group, oldInfo, psiFile, highlighter, null)
      val newInfo = info()
      assertSame(highlighter, updater.createOrReuseFakeFileLevelHighlighter(group, newInfo, highlighter, markup, project, null))

      when (cleanup) {
        Cleanup.REMOVE -> analyzer.removeFileLevelHighlight(psiFile, oldInfo)
        Cleanup.CLEAN -> analyzer.cleanFileLevelHighlights(group, psiFile)
        Cleanup.REPLACE -> analyzer.replaceFileLevelHighlight(oldInfo, info("Other warning"), psiFile, null, null)
        Cleanup.REMOVE_AFTER_REPLACEMENT -> {
          oldInfo.invalidate()
          analyzer.replaceFileLevelHighlight(oldInfo, newInfo, psiFile, highlighter, null)
          analyzer.removeFileLevelHighlight(psiFile, oldInfo)
          assertEquals(listOf(newInfo), analyzer.getFileLevelHighlights(project, psiFile))
        }
      }

      assertTrue(highlighter.isValid)
      assertSame(newInfo, HighlightInfo.fromRangeHighlighter(highlighter))
      oldInfo.invalidate()
      analyzer.addFileLevelHighlight(group, newInfo, psiFile, highlighter, null)
      analyzer.removeFileLevelHighlight(psiFile, newInfo)
      assertFalse(highlighter.isValid)
      assertTrue(analyzer.getFileLevelHighlights(project, psiFile).none { it === newInfo })
    }
  }

  private fun info(description: String = "Warning"): HighlightInfo =
    HighlightInfo.newHighlightInfo(HighlightInfoType.WARNING)
      .range(0, 4)
      .description(description)
      .fileLevelAnnotation()
      .createUnconditionally()

  private fun infoWithFix(fixRange: TextRange? = null, fileLevel: Boolean = true): HighlightInfo {
    val builder = HighlightInfo.newHighlightInfo(HighlightInfoType.WARNING)
      .range(0, 4)
      .description("Warning")
    if (fileLevel) {
      builder.fileLevelAnnotation()
    }
    return builder.registerFix(TestFix(), null, null, fixRange, null).createUnconditionally()
  }

  enum class Cleanup {
    REMOVE,
    CLEAN,
    REPLACE,
    REMOVE_AFTER_REPLACEMENT,
  }

  private class TestFix : IntentionAction {
    override fun getText(): String = FIX_TEXT

    override fun getFamilyName(): String = FIX_TEXT

    override fun isAvailable(project: Project, editor: Editor?, psiFile: PsiFile?): Boolean = true

    override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {
    }

    override fun startInWriteAction(): Boolean = false
  }

  private class LinkPanelProvider : EditorNotificationProvider, DumbAware {
    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?> {
      return Function { fileEditor ->
        EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Info).apply {
          createActionLabel(PROVIDER_LINK_TEXT) {}
        }
      }
    }
  }
}

private const val FIX_TEXT = "Test fix"
private const val PROVIDER_LINK_TEXT = "Provider link"
private const val TWO_LINES = "first\nsecond"
private val FIRST_LINE = TextRange(0, 5)

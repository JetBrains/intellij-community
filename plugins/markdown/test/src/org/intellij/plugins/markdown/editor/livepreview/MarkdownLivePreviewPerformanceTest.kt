// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.util.ui.ImageUtil
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.awt.image.BufferedImage
import java.lang.reflect.Method
import kotlin.time.Duration.Companion.minutes

@PerformanceUnitTest
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/plugins/markdown/test/data/performance")
internal class MarkdownLivePreviewPerformanceTest {
  private val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var testMethod: Method

  private val editorsWithStateChange = HashSet<Editor>()

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testMethod = testInfo.testMethod.get()
    EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorCreated(event: EditorFactoryEvent) {
        if (event.editor.editorKind != EditorKind.UNTYPED) return
        // A table shows a picture only in an editor with a visible width.
        EditorTestUtil.setEditorVisibleSizeInPixels(event.editor, EDITOR_WIDTH_PX, PAINT_HEIGHT_PX)
        event.editor.setLivePreviewEnabledness(true)
      }
    }, disposable)
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(
      MarkdownLivePreviewStateListener.TOPIC,
      MarkdownLivePreviewStateListener { editor, _, _ -> editorsWithStateChange.add(editor) },
    )
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `open a large file with live preview`(sample: Sample): Unit = onEdt {
    val file = myFixture.copyFileToProject(sample.file)
    benchmark("${sample.file}: open", setup = {
      FileEditorManager.getInstance(myFixture.project).closeFile(file)
      PsiManager.getInstance(myFixture.project).dropPsiCaches()
    }) {
      myFixture.configureFromExistingVirtualFile(file)
      waitForPresentation(myFixture.editor, true)
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `switch live preview on and off`(sample: Sample): Unit = onEdt(writeIntent = false) {
    val editor = open(sample)
    runInEdtAndWait {
      benchmark("${sample.file}: turn on", setup = { switchLivePreview(editor, false) }) { switchLivePreview(editor, true) }
      benchmark("${sample.file}: turn off", setup = { switchLivePreview(editor, true) }) { switchLivePreview(editor, false) }
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class, mode = EnumSource.Mode.EXCLUDE, names = ["NESTED_LISTS"])
  fun `reveal and conceal elements at offset`(sample: Sample): Unit = onEdt(writeIntent = false) {
    val editor = open(sample)
    runInEdtAndWait {
      // The line before the first target is blank, so a caret there touches no element.
      val away = sample.caretOffsets.first() - 1
      for (target in sample.caretOffsets) {
        assertRevealsFolds(editor, away, target)
        benchmark("${sample.file}: reveal at $target", setup = { moveCaret(editor, away) }) { moveCaret(editor, target) }
        benchmark("${sample.file}: conceal at $target", setup = { moveCaret(editor, target) }) { moveCaret(editor, away) }
      }
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class, mode = EnumSource.Mode.EXCLUDE, names = ["NESTED_LISTS"])
  fun `type at offset with live preview`(sample: Sample): Unit = onEdt(writeIntent = false) {
    benchmark("${sample.file}: type", setup = {
      val editor = open(sample)
      runInEdtAndWait {
        val offset = sample.caretOffsets.first()
        val endOffset = editor.document.getLineEndOffset(editor.document.getLineNumber(offset))
        editor.caretModel.moveToOffset(endOffset)
      }
    }) {
      runInEdtAndWait { myFixture.type('x') }
    }
    myFixture.doHighlighting()
    runInEdtAndWait { waitForPresentation(myFixture.editor, true) }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `zoom in and out`(sample: Sample): Unit = onEdt(writeIntent = false) {
    open(sample)
    runInEdtAndWait {
      benchmark("${sample.file}: zoom in and out") {
        repeat(ZOOM_STEPS) { myFixture.performEditorAction("EditorIncreaseFontSize") }
        repeat(ZOOM_STEPS) { myFixture.performEditorAction("EditorDecreaseFontSize") }
      }
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `scroll through the file with live preview`(sample: Sample): Unit = onEdt(writeIntent = false) {
    val editor = open(sample) as EditorImpl
    runInEdtAndWait {
      EditorTestUtil.setEditorVisibleSizeInPixels(editor, EDITOR_WIDTH_PX, PAINT_HEIGHT_PX)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val editorHeight = editor.preferredHeight
      val image = ImageUtil.createImage(EDITOR_WIDTH_PX, PAINT_HEIGHT_PX, BufferedImage.TYPE_INT_RGB)
      benchmark("${sample.file}: scroll") {
        for (y in 0 until editorHeight step PAINT_HEIGHT_PX) {
          val g = image.createGraphics()
          try {
            g.translate(0, -y)
            g.clipRect(0, y, EDITOR_WIDTH_PX, PAINT_HEIGHT_PX)
            editor.contentComponent.paintComponent(g)
          }
          finally {
            g.dispose()
          }
        }
      }
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `resize the editor width`(sample: Sample): Unit = onEdt(writeIntent = false) {
    val editor = open(sample)
    runInEdtAndWait {
      benchmark("${sample.file}: resize", setup = { resize(editor, EDITOR_WIDTH_PX) }) { resize(editor, NARROW_WIDTH_PX) }
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Sample::class)
  fun `change the font`(sample: Sample): Unit = onEdt(writeIntent = false) {
    val editor = open(sample)
    runInEdtAndWait {
      val livePreviewFont = editor.colorsScheme.editorFontName
      benchmark("${sample.file}: change the font", setup = { editor.colorsScheme.editorFontName = livePreviewFont }) {
        editor.colorsScheme.editorFontName = null
      }
      assertNotEquals(livePreviewFont, editor.colorsScheme.editorFontName)
    }
  }

  private fun onEdt(writeIntent: Boolean = true, body: () -> Unit) {
    val dispatcher = if (writeIntent) Dispatchers.EDT else Dispatchers.UiWithModelAccess
    timeoutRunBlocking(TIMEOUT, context = dispatcher) { body() }
  }

  private fun benchmark(name: String, setup: () -> Unit = {}, body: () -> Unit) {
    Benchmark.newBenchmark(name) { body() }
      .setup { setup() }
      .runAsStressTest()
      .start(testMethod, name)
  }

  private fun open(sample: Sample): Editor {
    val editor = runInEdtAndGet {
      myFixture.configureByFile(sample.file)
      PlatformTestUtil.waitWithEventsDispatching(
        "The live preview state did not change",
        { myFixture.editor in editorsWithStateChange },
        TIMEOUT.inWholeSeconds.toInt(),
      )
      myFixture.editor
    }
    myFixture.doHighlighting()
    runInEdtAndWait { waitForPresentation(editor, true) }
    return editor
  }

  private fun switchLivePreview(editor: Editor, enabled: Boolean) {
    editor.setLivePreviewEnabledness(enabled)
    waitForPresentation(editor, enabled)
  }

  private fun waitForPresentation(editor: Editor, presented: Boolean) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Live preview did not reach presented=$presented",
      { (MarkdownLivePreviewReconciler.getExisting(editor)?.hasCurrentSpecs() == true) == presented },
      TIMEOUT.inWholeSeconds.toInt(),
    )
  }

  private fun moveCaret(editor: Editor, offset: Int) {
    editor.caretModel.moveToOffset(offset)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun resize(editor: Editor, width: Int) {
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, width, PAINT_HEIGHT_PX)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun assertRevealsFolds(editor: Editor, away: Int, target: Int) {
    moveCaret(editor, away)
    val concealed = editor.foldingModel.allFoldRegions.size
    moveCaret(editor, target)
    val revealed = editor.foldingModel.allFoldRegions.size
    assertTrue(revealed < concealed) { "The caret at $target must reveal folds: $concealed concealed, $revealed revealed" }
  }

  @Suppress("unused")
  enum class Sample(val file: String, vararg val caretOffsets: Int) {
    CHANGELOG("CHANGELOG.md", 28),
    INDEX("index.md", 380, 1536),
    NESTED_LISTS("nested-lists.md"),
    TABLES("tables.md", 12, 251454),

    /** Tables with RTL, CJK, NBSP, grapheme clusters, punctuation and emphasis in their cells. */
    RICH_TABLES("rich-tables.md", 12, 246054);

    override fun toString(): String = file
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val TIMEOUT = 10.minutes
    private const val ZOOM_STEPS = 5
    private const val EDITOR_WIDTH_PX = 1000
    private const val NARROW_WIDTH_PX = 700
    private const val PAINT_HEIGHT_PX = 1000
  }
}

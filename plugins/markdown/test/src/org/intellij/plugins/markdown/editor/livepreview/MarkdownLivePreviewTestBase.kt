// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.markdown.frontend.editor.livepreview.MarkdownBlockQuotePainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewBulletPainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewCheckboxPainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewImageInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewListIndentInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.junit.jupiter.api.BeforeEach
import java.awt.Font
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

abstract class MarkdownLivePreviewTestBase {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  protected val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  protected var configuration = MarkdownLivePreviewConfiguration.DEFAULT_LIVE_PREVIEW_CONFIGURATION

  private val editorsWithStateChange = HashSet<Editor>()

  @BeforeEach
  fun setUp() {
    EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorCreated(event: EditorFactoryEvent) {
        if (event.editor.editorKind == EditorKind.UNTYPED) event.editor.setLivePreviewEnabledness(true, configuration)
      }
    }, disposable)
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(
      MarkdownLivePreviewStateListener.TOPIC,
      MarkdownLivePreviewStateListener { editor, _, _ -> editorsWithStateChange.add(editor) },
    )
  }

  protected fun isCaretEnabled(): Boolean {
    val editor = myFixture.editor as EditorEx
    val enabled = editor.setCaretEnabled(true)
    editor.setCaretEnabled(enabled)
    return enabled
  }

  /**
   * The folds that hide the opening `#` markers of the headings.
   */
  protected fun headingFolds(): List<FoldRegion> {
    val text = myFixture.editor.document.charsSequence
    return myFixture.editor.foldingModel.allFoldRegions
      .filter { it !is CustomFoldRegion && !it.isExpanded && it.placeholderText.isEmpty() && text[it.startOffset] == '#' }
      .sortedBy { it.startOffset }
  }

  /**
   * The highlighters that show the heading text in bold and in the heading font size.
   */
  protected fun headingHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter {
        it.layer == HighlighterLayer.ADDITIONAL_SYNTAX + 1 && it.textAttributesKey == null && it.getTextAttributes(null)?.fontType == Font.BOLD
      }
      .sortedBy { it.startOffset }

  protected suspend fun configure(content: String) {
    myFixture.configureByText("test.md", content)
    waitForLivePreviewStateChange()
    highlight()
    waitForCurrentSpecs()
  }

  protected fun checkboxes(): List<RangeHighlighter> =
    hiddenMarkers().filter { it.customRenderer === MarkdownLivePreviewCheckboxPainter }

  protected fun listIndentInlays(): List<Inlay<out MarkdownLivePreviewListIndentInlayRenderer>> =
    myFixture.editor.inlayModel.getInlineElementsInRange(
      0, myFixture.editor.document.textLength, MarkdownLivePreviewListIndentInlayRenderer::class.java,
    )

  protected suspend fun configureProjectFile(content: String) {
    myFixture.addFileToProject("docs/test.md", content)
    myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir("docs/test.md"))
    waitForLivePreviewStateChange()
    myFixture.editor.caretModel.moveToOffset(content.length)
    highlight()
    waitForCurrentSpecs()
  }

  protected suspend fun highlight() {
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
  }

  protected fun waitForLivePreviewStateChange() {
    PlatformTestUtil.waitWithEventsDispatching(
      "The live preview state did not change",
      { myFixture.editor in editorsWithStateChange },
      10,
    )
  }

  protected fun waitForCurrentSpecs() {
    PlatformTestUtil.waitWithEventsDispatching(
      "Live-preview specs were not reconciled",
      { MarkdownLivePreviewReconciler.getExisting(myFixture.editor)?.hasCurrentSpecs() == true },
      10,
    )
  }

  protected fun waitForConcealed(expected: List<String>) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Expected $expected to be concealed",
      { concealed() == expected },
      10,
    )
  }

  protected fun addPng(width: Int, height: Int): VirtualFile = addBinaryFile("docs/image.png", pngBytes(width, height))

  protected fun addBinaryFile(path: String, bytes: ByteArray): VirtualFile {
    return myFixture.addFileToProject(path, "").virtualFile.also {
      ApplicationManager.getApplication().runWriteAction { it.setBinaryContent(bytes) }
    }
  }

  protected fun pngBytes(width: Int, height: Int): ByteArray {
    val output = ByteArrayOutputStream()
    check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", output))
    return output.toByteArray()
  }

  protected fun waitForImageInlay(): Inlay<out MarkdownLivePreviewImageInlayRenderer> {
    waitForImageInlays(1)
    return imageInlays().single()
  }

  /** Waits until [count] image inlays exist. */
  protected fun waitForImageInlays(count: Int) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlays were not added",
      { imageInlays().size == count },
      10,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  protected fun moveCaretTo(offset: Int) {
    myFixture.editor.caretModel.moveToOffset(offset)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  protected fun moveCaretDown() {
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  protected fun select(start: Int, end: Int) {
    myFixture.editor.selectionModel.setSelection(start, end)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  /** The concealed markup, in document order. A blockquote or code fence marker counts as concealed while its glyph is hidden. */
  protected fun concealed(editor: Editor = myFixture.editor): List<String> {
    val text = editor.document.charsSequence
    return concealedRanges(editor).map { [range, _] -> text.subSequence(range.startOffset, range.endOffset).toString() }
  }

  /** The folds and the hidden bullet markers with their placeholders, in document order. */
  protected fun concealedWithPlaceholders(editor: Editor = myFixture.editor): List<Pair<String, String>> {
    val text = editor.document.charsSequence
    val folds = concealedLivePreviewRegions(editor).map { it.textRange to it.placeholderText }
    return (folds + bulletMarkers(editor).map { it.textRange to it.placeholder() })
      .sortedWith(compareBy({ it.first.startOffset }, { it.first.endOffset }))
      .map { [range, placeholder] -> text.subSequence(range.startOffset, range.endOffset).toString() to placeholder }
  }

  /** Returns the logical text with markup removed. Blank placeholders and hidden markers only reserve visual space. */
  protected fun visibleText(): String {
    val editor = myFixture.editor
    val text = editor.document.charsSequence
    val result = StringBuilder()
    var offset = 0
    for ([range, placeholder] in concealedRanges(editor)) {
      if (range.startOffset > offset) result.append(text, offset, range.startOffset)
      if (placeholder.any { !it.isWhitespace() }) result.append(placeholder)
      offset = maxOf(offset, range.endOffset)
    }
    result.append(text, offset, text.length)
    return result.toString()
  }

  protected fun concealedLivePreviewRegions(editor: Editor): List<FoldRegion> =
    editor.foldingModel.allFoldRegions
      .filter { it.isValid && it.shouldNeverExpand() }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  /** The fold ranges and the hidden markers with their placeholders, in document order. */
  protected fun concealedRanges(editor: Editor): List<Pair<TextRange, String>> =
    (concealedLivePreviewRegions(editor).map { it.textRange to it.placeholderText } +
     hiddenMarkers(editor).map { it.textRange to it.placeholder() })
      .sortedWith(compareBy({ it.first.startOffset }, { it.first.endOffset }))

  /** The bullet that the editor paints over a hidden marker. Other hidden markers have no placeholder. */
  protected fun RangeHighlighter.placeholder(): String = (customRenderer as? MarkdownLivePreviewBulletPainter)?.glyph ?: ""

  protected fun bulletMarkers(editor: Editor = myFixture.editor): List<RangeHighlighter> =
    hiddenMarkers(editor).filter { it.customRenderer is MarkdownLivePreviewBulletPainter }

  protected fun hiddenMarkers(editor: Editor = myFixture.editor): List<RangeHighlighter> =
    editor.markupModel.allHighlighters
      .filter { it.isValid && it.getTextAttributes(null)?.foregroundColor?.alpha == 0 }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  protected fun blockQuoteRules(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.customRenderer is MarkdownBlockQuotePainter }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  /** Paints each blockquote rule alone. Returns the painted bounds, keyed by the offset of the rule marker. */
  protected fun paintedRules(): Map<Int, Rectangle> = paintedBounds(blockQuoteRules())

  /** Paints the custom renderer of each highlighter alone. Returns the painted bounds, keyed by the start offset of the highlighter. */
  protected fun paintedBounds(highlighters: List<RangeHighlighter>): Map<Int, Rectangle> {
    return highlighters.associate { rule ->
      rule.startOffset to checkNotNull(paintedBounds(rule)) { "The renderer at ${rule.startOffset} must paint" }
    }
  }

  protected fun paintedBounds(highlighter: RangeHighlighter): Rectangle? {
    val editor = myFixture.editor
    val height = editor.offsetToXY(editor.document.textLength).y + 2 * editor.lineHeight
    val bitmap = BufferedImage(1000, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = bitmap.createGraphics()
    try {
      highlighter.customRenderer!!.paint(editor, highlighter, graphics)
    }
    finally {
      graphics.dispose()
    }
    var bounds: Rectangle? = null
    for (y in 0 until bitmap.height) {
      for (x in 0 until bitmap.width) {
        if (bitmap.getRGB(x, y) ushr 24 == 0) continue
        val current = bounds
        if (current == null) bounds = Rectangle(x, y, 0, 0) else current.add(x, y)
      }
    }
    return bounds
  }

  protected fun thematicBreakHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.customRenderer != null && it.textAttributesKey == MarkdownHighlighterColors.HRULE }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  protected fun imageInlays(): List<Inlay<out MarkdownLivePreviewImageInlayRenderer>> {
    val editor = myFixture.editor
    return editor.inlayModel
      .getBlockElementsInRange(0, editor.document.textLength, MarkdownLivePreviewImageInlayRenderer::class.java)
      .filter { it.isValid }
  }
}

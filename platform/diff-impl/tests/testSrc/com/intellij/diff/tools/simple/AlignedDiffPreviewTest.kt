// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.tools.simple

import com.intellij.diff.DiffContentFactoryImpl
import com.intellij.diff.DiffContext
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffDividerDrawUtil
import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ComponentUtil
import com.intellij.util.IntPair
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.withForcedRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.JPanel

@TestApplication
internal class AlignedDiffPreviewTest {
  @Test
  fun `heading and image insertion aligns the spacer with the divider`() {
    checkHeadingAndImage(Side.RIGHT)
  }

  @Test
  fun `heading and image deletion aligns the spacer with the divider`() {
    checkHeadingAndImage(Side.LEFT)
  }

  private fun checkHeadingAndImage(changedSide: Side) {
    val original = "Heading\nParagraph\nTail"
    val changed = "Heading\nNew heading\nImage\n\nParagraph\nTail"
    withViewer(changedSide.select(changed, original), changedSide.select(original, changed)) { viewer ->
      val changedEditor = viewer.getEditor(changedSide)
      val emptyEditor = viewer.getEditor(changedSide.other())
      // The inserted heading is 8 pixels taller than normal text. The image adds 300 pixels below line 2.
      addPreview(changedEditor, 1, 1, changedEditor.lineHeight + 8)
      addImage(changedEditor, 2, 300)
      rediff(viewer)

      // The inserted range [1, 4) has three visual lines, an extra 8 pixels, and a 300-pixel image.
      val height = 3 * changedEditor.lineHeight + 8 + 300
      val spacer = emptyEditor.inlayModel.getBlockElementsInRange(0, emptyEditor.document.textLength)
        .single { it.heightInPixels > 0 }
      assertEquals(height, spacer.heightInPixels, "The spacer must include the full heading and image heights")
      val spacerBounds = checkNotNull(spacer.bounds)
      assertEquals(lineY(emptyEditor, 1), spacerBounds.y + spacerBounds.height)
      assertEquals(lineY(changedEditor, 4), lineY(emptyEditor, 1), "The paragraphs must start at the same height")

      val change = viewer.diffChanges.single()
      val handler = DiffDividerDrawUtil.DividerPaintableHandlerImpl(viewer.editor1, viewer.editor2, IntPair(0, 1000))
      handler.processAligned(change.getStartLine(Side.LEFT), change.getEndLine(Side.LEFT),
                             change.getStartLine(Side.RIGHT), change.getEndLine(Side.RIGHT), change.diffType)
      val top = spacerBounds.y
      val bottom = top + spacerBounds.height
      val expected = DiffDividerDrawUtil.DividerPolygon(top, top, bottom, bottom,
                                                       change.diffType.getColor(viewer.editor2), null, false)
      assertArrayEquals(paint(expected), paint(handler.polygons.single()), "The divider must follow the spacer bounds")
    }
  }

  @Test
  fun `modified preview blocks align the following text`() = withViewer("Heading\nOld\nParagraph", "Heading\nNew\nParagraph") { viewer ->
    // The preview heights differ by 120 pixels. The shorter side needs exactly that much extra space.
    addPreview(viewer.editor1, 1, 1, 80)
    addPreview(viewer.editor2, 1, 1, 200)
    rediff(viewer)

    assertEquals(lineY(viewer.editor2, 2), lineY(viewer.editor1, 2))
    assertEquals(120, viewer.editor1.inlayModel.getBlockElementsInRange(0, viewer.editor1.document.textLength)
      .sumOf { it.heightInPixels })
  }

  @Test
  fun `preview heights before a change align its start`() = withViewer("Heading\nOld\nParagraph", "Heading\nNew\nParagraph") { viewer ->
    // Equal source lines can have different preview heights. The 120-pixel difference belongs before the change.
    addPreview(viewer.editor1, 0, 0, 80)
    addPreview(viewer.editor2, 0, 0, 200)
    rediff(viewer)

    assertEquals(lineY(viewer.editor2, 1), lineY(viewer.editor1, 1))
    assertEquals(lineY(viewer.editor2, 2), lineY(viewer.editor1, 2))
  }

  @Test
  fun `preview at the end of the document uses its full height`() = withViewer("Heading\nOld", "Heading\nNew\nLast") { viewer ->
    // Two source lines form one 200-pixel preview. The opposite 80-pixel preview needs a 120-pixel spacer.
    addPreview(viewer.editor1, 1, 1, 80)
    addPreview(viewer.editor2, 1, 2, 200)
    rediff(viewer)

    assertEquals(120, viewer.editor1.inlayModel.getBlockElementsInRange(0, viewer.editor1.document.textLength)
      .sumOf { it.heightInPixels })
  }

  @Test
  fun `preview changes refresh alignment without a rediff`() {
    withForcedRespectIsShowingClientProperty {
      withViewer("Heading\nOld\nParagraph", "Heading\nNew\nParagraph") { viewer ->
        val container = JPanel()
        ComponentUtil.forceMarkAsShowing(container, true)
        withShowingChanged { container.add(viewer.component) }
        UIUtil.dispatchAllInvocationEvents()

        // The preview first grows to 80 pixels, then to 200 pixels. Removing it restores the normal text height.
        val region = addPreview(viewer.editor2, 1, 1, 80)
        waitForAlignment(viewer)
        (region.renderer as PreviewRenderer).height = 200
        region.update()
        waitForAlignment(viewer)
        viewer.editor2.foldingModel.runBatchFoldingOperation { viewer.editor2.foldingModel.removeFoldRegion(region) }
        waitForAlignment(viewer)
      }
    }
  }

  private fun waitForAlignment(viewer: SimpleDiffViewer) {
    PlatformTestUtil.waitWithEventsDispatching("The preview change did not update alignment",
                                               { lineY(viewer.editor1, 2) == lineY(viewer.editor2, 2) }, 5)
  }

  private fun addPreview(editor: Editor, startLine: Int, endLine: Int, height: Int): CustomFoldRegion {
    lateinit var region: CustomFoldRegion
    editor.foldingModel.runBatchFoldingOperation {
      region = editor.foldingModel.addCustomLinesFolding(startLine, endLine, PreviewRenderer(height))!!
    }
    return region
  }

  private class PreviewRenderer(var height: Int) : CustomFoldRegionRenderer {
    // A fixed width of 100 pixels gives the preview a valid size. These tests check vertical coordinates.
    override fun calcWidthInPixels(region: CustomFoldRegion): Int = 100
    override fun calcHeightInPixels(region: CustomFoldRegion): Int = height
    override fun paint(region: CustomFoldRegion, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) = Unit
  }

  private fun addImage(editor: Editor, line: Int, height: Int) {
    editor.inlayModel.addBlockElement(editor.document.getLineEndOffset(line), true, false, 0, object : EditorCustomElementRenderer {
      override fun calcWidthInPixels(inlay: Inlay<*>): Int = 100
      override fun calcHeightInPixels(inlay: Inlay<*>): Int = height
    })!!
  }

  private fun lineY(editor: Editor, line: Int): Int = editor.offsetToXY(editor.document.getLineStartOffset(line)).y

  private fun paint(polygon: DiffDividerDrawUtil.DividerPolygon): IntArray {
    // The 40-pixel width shows the connector curve. The 1000-pixel height contains every tested change.
    val image = BufferedImage(40, 1000, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      polygon.paint(graphics, image.width, true)
    }
    finally {
      graphics.dispose()
    }
    return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
  }

  private fun rediff(viewer: SimpleDiffViewer) {
    runWriteAction { viewer.rediff(true) }
    assertFalse(viewer.hasPendingRediff())
  }

  private fun withViewer(left: String, right: String, action: (SimpleDiffViewer) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = DiffContentFactoryImpl()
      val context = object : DiffContext() {
        override fun getProject(): Project? = null
        override fun isWindowFocused(): Boolean = false
        override fun isFocusedInWindow(): Boolean = false
        override fun requestFocusInWindow() = Unit
      }
      context.putUserData(TextDiffSettings.KEY, TextDiffSettings().apply {
        isEnableAligningChangesMode = true
        isExpandByDefault = true
      })
      val viewer = SimpleDiffViewer(context, SimpleDiffRequest(null, factory.create(left), factory.create(right), null, null))
      try {
        viewer.init()
        rediff(viewer)
        action(viewer)
      }
      finally {
        Disposer.dispose(viewer)
      }
    }
  }
}

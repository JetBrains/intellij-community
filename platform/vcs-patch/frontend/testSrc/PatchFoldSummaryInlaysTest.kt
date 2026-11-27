// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage

@TestApplication
class PatchFoldSummaryInlaysTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val cs = CoroutineScope(SupervisorJob())
  private lateinit var updates: PatchEditorUpdates<*, *>

  @AfterEach
  fun cancelUpdates() {
    cs.cancel()
  }

  private val twoFiles =
    "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-a\n+b\n@@ -5 +5,2 @@\n c\n+d\n" +
    "diff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-x\n+y\n"

  @Test
  fun testCollapsedHunkShowsItsCounts(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("@@ -5 +5,2 @@")
      assertEquals(listOf("c\n+d| +1 -0"), summaries())
    }
  }

  @Test
  fun testCollapsedSectionHidesTheSummaryOfItsHunks(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("@@ -1 +1 @@", "@@ -5 +5,2 @@")
      collapse("diff --git a/a.txt")
      assertEquals(listOf("c\n+d| 2 hunks +2 -1"), summaries())
    }
  }

  @Test
  fun testEachOutermostRegionGetsASummary(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("@@ -5 +5,2 @@", "diff --git a/b.txt")
      assertEquals(listOf("c\n+d| +1 -0", "x\n+y| 1 hunk +1 -1"), summaries())
    }
  }

  @Test
  fun testExpandedRegionLosesItsSummary(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("diff --git a/b.txt")
      expand("diff --git a/b.txt")
      assertEquals(emptyList<String>(), summaries())
    }
  }

  @Test
  fun testDeletedRegionLosesItsSummary(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("@@ -5 +5,2 @@", "diff --git a/b.txt")
      val region = regionAt("@@ -5 +5,2 @@")
      WriteCommandAction.runWriteCommandAction(myFixture.project) {
        editor().document.deleteString(region.startOffset, region.endOffset)
      }
      assertEquals(listOf("x\n+y| 1 hunk +1 -1"), summaries())
    }
  }

  @Test
  fun testSectionCountsFollowAnEditOfItsHunk(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      val offset = editor().document.text.indexOf("\n c\n") + 1
      WriteCommandAction.runWriteCommandAction(myFixture.project) {
        editor().document.replaceString(offset, offset + 1, "+")
        PsiDocumentManager.getInstance(myFixture.project).commitDocument(editor().document)
      }
      collapse("diff --git a/a.txt")
      assertEquals(listOf("c\n+d| 2 hunks +3 -1"), summaries())
    }
  }

  @Test
  fun testContextHunkCountsChangedLinesOnBothSides(): Unit = timeoutRunBlocking {
    configure("*** a.txt\n--- a.txt\n***************\n*** 1,2 ****\n! a\n  b\n--- 1,3 ----\n! c\n+ d\n  b\n")
    withContext(Dispatchers.EDT) {
      collapse("***************")
      assertEquals(listOf("\n  b| +2 -1"), summaries())
    }
  }

  @Test
  fun testDiffstatRegionHasNoSummary(): Unit = timeoutRunBlocking {
    configure("Subject: [PATCH] Fix\n---\n a.txt | 2 +-\n b.txt | 4 ++--\n 2 files changed\n")
    withContext(Dispatchers.EDT) {
      collapse(" a.txt")
      assertEquals(emptyList<String>(), summaries())
    }
  }

  @Test
  fun testRegionsWithoutFoldingPassGetTheirCounts(): Unit = timeoutRunBlocking {
    myFixture.configureByText("a.patch", twoFiles)
    withContext(Dispatchers.EDT) {
      updates = PatchFoldSummaryInlays.install(editor(), cs)!!
      val text = editor().document.text
      val foldingModel = editor().foldingModel
      foldingModel.runBatchFoldingOperation {
        foldingModel.addFoldRegion(text.indexOf("@@ -5 +5,2 @@"), text.indexOf("\ndiff --git a/b.txt"), "@@ -5 +5,2 @@")!!.isExpanded = false
        foldingModel.addFoldRegion(text.indexOf("diff --git a/b.txt"), text.length - 1, "b.txt")!!.isExpanded = false
      }
      assertEquals(listOf("c\n+d| +1 -0", "x\n+y| 1 hunk +1 -1"), summaries())
    }
  }

  @Test
  fun testSummaryFollowsTheColorsScheme(): Unit = timeoutRunBlocking {
    configure(twoFiles)
    withContext(Dispatchers.EDT) {
      collapse("@@ -5 +5,2 @@")
      val inlay = summaryInlays().single()
      val width = inlay.widthInPixels
      editor().colorsScheme.editorFontSize = editor().colorsScheme.editorFontSize * 2
      editor().reinitSettings()
      assertTrue(inlay.widthInPixels > width, "the width follows the font of the scheme")

      editor().colorsScheme.setAttributes(PatchHighlighterColors.ADDED_LINE, TextAttributes().apply { errorStripeColor = Color.MAGENTA })
      assertTrue(paints(inlay, Color.MAGENTA), "the paint reads the color of the scheme")
    }
  }

  private fun paints(inlay: Inlay<*>, color: Color): Boolean {
    val image = BufferedImage(inlay.widthInPixels, inlay.heightInPixels, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF)
    val region = Rectangle2D.Double(0.0, 0.0, image.width.toDouble(), image.height.toDouble())
    inlay.renderer.paint(inlay, g, region, TextAttributes())
    g.dispose()
    return (0 until image.width).any { x -> (0 until image.height).any { y -> image.getRGB(x, y) == color.rgb } }
  }

  private suspend fun summaryInlays(): List<Inlay<*>> {
    updates.awaitUpdates()
    return editor().inlayModel.getAfterLineEndElementsInRange(0, editor().document.textLength)
  }

  private suspend fun configure(text: String) {
    myFixture.configureByText("a.patch", text)
    withContext(Dispatchers.EDT) {
      EditorTestUtil.buildInitialFoldingsInBackground(editor())
      updates = PatchFoldSummaryInlays.install(editor(), cs)!!
    }
  }

  private fun editor(): EditorEx = myFixture.editor as EditorEx

  private fun collapse(vararg starts: String) = setExpanded(false, *starts)

  private fun expand(vararg starts: String) = setExpanded(true, *starts)

  /** Changes the state of the region that starts at the first occurrence of each text of [starts]. */
  private fun setExpanded(expanded: Boolean, vararg starts: String) {
    val foldingModel = editor().foldingModel
    foldingModel.runBatchFoldingOperation {
      for (start in starts) regionAt(start).isExpanded = expanded
    }
  }

  private fun regionAt(start: String): FoldRegion {
    val offset = editor().document.text.indexOf(start)
    return editor().foldingModel.allFoldRegions.first { it.startOffset == offset }
  }

  /** Gives each summary inlay as the last four characters before its offset, a `|`, and its text. */
  private suspend fun summaries(): List<String> {
    updates.awaitUpdates()
    val text = editor().document.text
    return editor().inlayModel.getAfterLineEndElementsInRange(0, text.length).map {
      val renderer = it.renderer as PatchFoldSummaryInlays.SummaryRenderer
      "${text.substring(it.offset - 4, it.offset)}| ${renderer.text}"
    }
  }
}

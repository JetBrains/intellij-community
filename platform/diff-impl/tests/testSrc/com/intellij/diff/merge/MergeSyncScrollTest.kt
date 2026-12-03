// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.merge

import com.intellij.diff.DiffTestUtil.assertEquals
import com.intellij.diff.diffTestFixture
import com.intellij.diff.merge.MergeTestFixture.TestBuilder
import com.intellij.diff.util.ThreeSide
import com.intellij.idea.TestFor
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import org.junit.jupiter.api.Test

/**
 * The sync scroll of the merge viewer shows the line that only the right side adds above the first common line.
 */
@TestFor(issues = ["IJPL-263145"])
@TestApplication
class MergeSyncScrollTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val diff by diffTestFixture()
  private val merge by mergeTestFixture(projectFixture)

  private val commonText = (1..60).joinToString(separator = "") { "line $it\n" }

  @Test
  fun `test the result at the top shows the right line above the first common line`() {
    doTestWithRightLineAtTop {
      scrollTo(ThreeSide.BASE, 5)
      scrollTo(ThreeSide.BASE, 0)

      assertTopLine(ThreeSide.RIGHT, 0)
    }
  }

  @Test
  fun `test the left side at the top shows the right line above the first common line`() {
    doTestWithRightLineAtTop {
      scrollTo(ThreeSide.LEFT, 5)
      scrollTo(ThreeSide.LEFT, 0)

      assertTopLine(ThreeSide.RIGHT, 0)
    }
  }

  @Test
  fun `test the result below the top keeps the right side aligned by the anchor line`() {
    doTestWithRightLineAtTop {
      scrollTo(ThreeSide.BASE, 20)

      assertTopLine(ThreeSide.RIGHT, 21)
    }
  }

  private fun doTestWithRightLineAtTop(f: TestBuilder.() -> Unit) {
    merge.doTest1(commonText, commonText, "right\n$commonText") {
      ThreeSide.entries.forEach { EditorTestUtil.setEditorVisibleSize(viewer.getEditor(it), 80, 15) }
      f()
    }
  }

  private fun TestBuilder.scrollTo(side: ThreeSide, line: Int) {
    val scrollingModel = viewer.getEditor(side).scrollingModel
    scrollingModel.disableAnimation()
    scrollingModel.scrollVertically(line * viewer.getEditor(side).lineHeight)
    scrollingModel.enableAnimation()
    UIUtil.dispatchAllInvocationEvents()
  }

  private fun TestBuilder.assertTopLine(side: ThreeSide, line: Int) {
    val editor = viewer.getEditor(side)
    assertEquals(line * editor.lineHeight, editor.scrollingModel.verticalScrollOffset, "the top of the $side editor")
  }
}

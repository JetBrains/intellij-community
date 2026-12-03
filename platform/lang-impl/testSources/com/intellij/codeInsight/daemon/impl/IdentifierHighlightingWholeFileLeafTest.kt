// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

/**
 * A file with no fine-grained PSI has one leaf which spans the whole file.
 * [IdentifierHighlightingComputer] must not use that leaf as a cache target,
 * because the check then costs one symbol resolution per character.
 */
@TestApplication
class IdentifierHighlightingWholeFileLeafTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testWholeFileLeafIsNotACacheTarget(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "aaa b<caret>bb aaa")
    val psiFile = myFixture.file
    val caretOffset = readAction { myFixture.caretOffset }
    readAction {
      val leaf = psiFile.findElementAt(caretOffset)
      assertNotNull(leaf, "the test needs a leaf under the caret")
      assertEquals(psiFile.textRange, leaf!!.textRange, "the test needs a whole-file leaf")
    }

    val result = readActionBlocking { CodeInsightTestUtil.runIdentifierHighlighterPass(psiFile, myFixture.editor) }
    assertEquals(listOf(TextRange(caretOffset, caretOffset)), result.targets.map { TextRange.create(it) })
  }
}

// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.completion.ml.common

import com.intellij.codeInsight.completion.lightCompletionTestFixture
import com.intellij.codeInsight.completion.lightCompletionTestProjectFixture
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.textMatching.SimilarityScorer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test


@TestApplication
class ContextSimilarityFeaturesTest {
  companion object {
    private val projectFixture = lightCompletionTestProjectFixture()
  }

  private val completion by lightCompletionTestFixture(projectFixture)

  @Test
  fun `test line similarity features`() {
    val scorer = ContextSimilarityUtil.createLineSimilarityScorer("int filesCount = ")
    scorer.checkSimilarity("FileCountUtil", 0.666, 0.333)
    scorer.checkSimilarity("FileCount", 1.0, 0.5)
    scorer.checkSimilarity("new", 0.0, 0.0)
  }

  @Test
  fun `test parent similarity features`(): Unit = timeoutRunBlocking {
    val text =
      """|class Test {
         |  private String tests = "";
         |  
         |  String getTestData() {
         |    <caret>;
         |  }
         |}
      """.trimMargin()
    completion.configureFromFileText("Test.java", text)

    val scorer = readAction {
      val element = completion.file.findElementAt(completion.editor.caretModel.offset)
      ContextSimilarityUtil.createParentSimilarityScorer(element)
    }
    scorer.checkSimilarity("tests", 1.0, 1.0)
    scorer.checkSimilarity("TestData", 1.0, 0.75)
    scorer.checkSimilarity("TestDataUtil", 0.666, 0.5)
  }

  private fun SimilarityScorer.checkSimilarity(lookupString: String, expectedMax: Double, expectedMean: Double) {
    val delta = 0.001
    val scores = score(lookupString)
    assertEquals(expectedMax, scores.maxOrNull()!!, delta)
    assertEquals(expectedMean, scores.average(), delta)
  }
}
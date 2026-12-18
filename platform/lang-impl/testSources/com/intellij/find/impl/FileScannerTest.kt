// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find.impl

import com.intellij.find.FindModel
import com.intellij.find.impl.CandidateFilter.Source
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.project.ProjectManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.usages.FindUsagesProcessPresentation
import com.intellij.usages.UsageViewPresentation
import com.intellij.util.text.ChunkedStringSearch
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

@TestApplication
class FileScannerTest {
  @Test
  fun `the text scan of a file stops on a cancel`() {
    val indicator = ProgressIndicatorBase()
    val text = CancelingCharSequence(4 * ChunkedStringSearch.CHUNK_SIZE, cancelAt = 1000, indicator)
    val file = LightVirtualFile("large.txt", PlainTextFileType.INSTANCE, text)
    val project = ProjectManager.getInstance().defaultProject
    val model = FindModel().apply { stringToFind = "b" }
    val scanner = FileScanner(
      findModel = model,
      project = project,
      searchers = SearcherSet(emptyList()),
      progressIndicator = indicator,
      processPresentation = FindUsagesProcessPresentation(UsageViewPresentation()),
      usageConsumer = { true },
      searchStartedAtNs = 0,
      psiManagerFor = { PsiManager.getInstance(project) },
    )

    assertThatThrownBy {
      ProgressManager.getInstance().runProcess({ runReadAction { scanner.process(WorkItem.Candidate(file, Source.WALK), file) } },
                                               indicator)
    }.isInstanceOf(ProcessCanceledException::class.java)
  }

  /**
   * A text of `'a'` characters that cancels [indicator] at the [cancelAt]-th [get] call, so the cancel comes during the scan.
   */
  private class CancelingCharSequence(
    override val length: Int,
    private val cancelAt: Int,
    private val indicator: ProgressIndicatorBase,
  ) : CharSequence {
    private var charAtCount = 0

    override fun get(index: Int): Char {
      if (++charAtCount == cancelAt) {
        indicator.cancel()
      }
      return 'a'
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = "a".repeat(endIndex - startIndex)

    override fun toString(): String = "a".repeat(length)
  }
}

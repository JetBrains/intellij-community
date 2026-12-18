// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang.inject

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.text.ChunkedStringSearch
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class InjectorUtilsCommentInjectionCancelTest {
  private companion object {
    val projectFixture = projectFixture()
  }

  @Test
  fun `comment injection scan stops after cancellation`() {
    val indicator = ProgressIndicatorBase()
    val text = CancelingCharSequence(64 * ChunkedStringSearch.CHUNK_SIZE, 1000, indicator)
    val file = ReadAction.computeBlocking<PsiFile, Throwable> {
      PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("big.txt", PlainTextFileType.INSTANCE, text)
    }
    text.armed = true

    assertThrows(ProcessCanceledException::class.java) {
      ProgressManager.getInstance().runProcess(
        { ReadAction.computeBlocking<Any?, Throwable> { InjectorUtils.findClosestCommentInjectionData(file) } }, indicator)
    }
    // The cancel comes in the first chunk, so the scan must not read past the first chunk.
    val firstChunkEnd = ChunkedStringSearch.CHUNK_SIZE + "language=".length
    assertTrue(text.maxReadIndex < firstChunkEnd) {
      "the scan read the char at ${text.maxReadIndex}, but it must stop at the end of the first chunk ($firstChunkEnd)"
    }
  }

  /**
   * A text of `'a'` characters with no backing array, so that the scan reads it with [CharSequence.get].
   * When [armed], the text cancels [indicator] at the [cancelAt]-th [CharSequence.get] call, and records the highest index that it reads.
   */
  private class CancelingCharSequence(
    override val length: Int,
    private val cancelAt: Int,
    private val indicator: ProgressIndicatorBase,
  ) : CharSequence {
    @Volatile
    var armed: Boolean = false
    private var charAtCount: Int = 0
    var maxReadIndex: Int = -1
      private set

    override fun get(index: Int): Char {
      if (armed) {
        maxReadIndex = maxOf(maxReadIndex, index)
        if (++charAtCount == cancelAt) {
          indicator.cancel()
        }
      }
      return 'a'
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = "a".repeat(endIndex - startIndex)

    override fun toString(): String = "a".repeat(length)
  }
}

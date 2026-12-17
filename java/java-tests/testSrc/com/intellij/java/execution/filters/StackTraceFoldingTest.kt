// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution.filters

import com.intellij.execution.console.ConsoleFoldingSettings
import com.intellij.execution.filters.StackTraceFoldingSettings
import com.intellij.execution.impl.ConsoleViewImpl
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Disposer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class StackTraceFoldingTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun testHiddenPrefixLeavesFiveFramesVisible(): Unit = timeoutRunBlocking {
    val trace = """
      |java.lang.StringIndexOutOfBoundsException
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:1)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:2)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:3)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:4)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:5)
      |	at java.base/java.lang.String.checkIndex(String.java:5198)
      |	at java.base/java.lang.StringLatin1.charAt(StringLatin1.java:58)
      |	at java.base/java.lang.String.charAt(String.java:1785)
      |	at example.Main.main(Main.java:1)
      |	at example.Main.main(Main.java:2)
    """.trimMargin()
    val expected = """
      |java.lang.StringIndexOutOfBoundsException <5 internal lines>
      |	at java.base/java.lang.String.checkIndex(String.java:5198)
      |	at java.base/java.lang.StringLatin1.charAt(StringLatin1.java:58)
      |	at java.base/java.lang.String.charAt(String.java:1785)
      |	at example.Main.main(Main.java:1)
      |	at example.Main.main(Main.java:2)
    """.trimMargin()

    assertEquals("$expected\n", foldTrace(5, trace))
  }

  @Test
  fun testHiddenFramesWithinStackTracePrintedInChunks(): Unit = timeoutRunBlocking {
    val firstChunk = """
      |java.lang.StringIndexOutOfBoundsException
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:1)
      |	at example.Main.main(Main.java:1)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:2)
    """.trimMargin()
    val secondChunk = """
      |	at example.Main.main(Main.java:2)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:3)
      |	at example.Main.main(Main.java:3)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:4)
      |	at example.Main.main(Main.java:4)
    """.trimMargin()
    val expected = """
      |java.lang.StringIndexOutOfBoundsException <1 internal line>
      |	at example.Main.main(Main.java:1) <1 internal line>
      |	at example.Main.main(Main.java:2) <1 internal line>
      |	<3 folded frames>
    """.trimMargin()

    assertEquals("$expected\n", foldTrace(2, firstChunk, secondChunk))
  }

  @Test
  fun testExcludedFrameCountsAndHiddenSuffixStaysInternal(): Unit = timeoutRunBlocking {
    val trace = """
      |java.lang.StringIndexOutOfBoundsException
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:1)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:2)
      |	at example.Main.main(Main.java:1)
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:3)
      |	at example.Main.main(Main.java:2)
      |	at example.Main.main(Main.java:3)
    """.trimMargin()
    val expected = """
      |java.lang.StringIndexOutOfBoundsException <1 internal line>
      |	at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:2)
      |	at example.Main.main(Main.java:1) <1 internal line>
      |	<2 folded frames>
    """.trimMargin()

    assertEquals("$expected\n", foldTrace(2, trace, excludedFrame = "Preconditions.java:2"))
  }

  private suspend fun foldTrace(limit: Int, vararg chunks: String, excludedFrame: String? = null): String {
    val project = projectFixture.get()
    val settings = StackTraceFoldingSettings.getInstance()
    val exceptions = ConsoleFoldingSettings.getSettings().negativePatterns

    return withContext(Dispatchers.EDT) {
      val wasEnabled = settings.foldJavaStackTrace
      val previousLimit = settings.foldJavaStackTraceGreaterThan
      val console = ConsoleViewImpl(project, GlobalSearchScope.allScope(project), viewer = true, usePredefinedMessageFilter = false)
      try {
        settings.foldJavaStackTrace = true
        settings.foldJavaStackTraceGreaterThan = limit
        if (excludedFrame != null) exceptions.add(excludedFrame)

        console.component
        for (chunk in chunks) {
          console.print("$chunk\n", ConsoleViewContentType.ERROR_OUTPUT)
          console.waitAllRequests()
        }

        val editor = console.editor as EditorEx
        val text = editor.document.immutableCharSequence
        buildString {
          var offset = 0
          for (region in editor.foldingModel.fetchTopLevel().orEmpty()) {
            append(text, offset, region.startOffset)
            append(region.placeholderText)
            offset = region.endOffset
          }
          append(text, offset, text.length)
        }
      }
      finally {
        if (excludedFrame != null) exceptions.remove(excludedFrame)
        settings.foldJavaStackTrace = wasEnabled
        settings.foldJavaStackTraceGreaterThan = previousLimit
        Disposer.dispose(console)
      }
    }
  }
}

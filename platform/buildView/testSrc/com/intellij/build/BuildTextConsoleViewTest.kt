// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build

import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class BuildTextConsoleViewTest {

  private val console by testFixture {
    val project = projectFixture().init()
    val console = withContext(Dispatchers.EDT) {
      BuildTextConsoleView(project, true, emptyList()).also { it.component }
    }
    initialized(console) {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(console)
      }
    }
  }

  @Test
  fun `test cursor up removes the lines above`(): Unit = invokeAndWaitIfNeeded {
    print(PROGRESS)
    assertThat(getFlushedText())
      .isEqualTo(
        "[7,779 / 29,664] 11 actions, 1 running\n" +
        "    [Prepa] compile //python:python-plugin-modules (kt: 0, java: 0) ...\n"
      )

    // The first ERASE removes the flushed lines from the document, the second ERASE removes the lines that are not flushed.
    print(ERASE + INFO + PROGRESS + ERASE + COMPLETED)

    assertThat(getFlushedText()).isEqualTo(
      "INFO: From Extracting interface for jar dev/mockweblogic.jar:\n" +
      "ijar: skipping unknown attribute: \"SJ\".\n" +
      "INFO: Build completed successfully, 30749 total actions\n"
    )
  }

  private fun print(text: String) {
    BuildTextConsoleView.print(console, text, ProcessOutputType.STDOUT)
  }

  private fun getFlushedText(): String {
    console.flushDeferredText()
    return console.text
  }

  companion object {
    private const val PROGRESS = "\u001B[32m[7,779 / 29,664]\u001B[0m 11 actions, 1 running\n" +
                                 "    [Prepa] compile //python:python-plugin-modules (kt: 0, java: 0) ...\n"
    private const val ERASE = "\r\u001B[1A\u001B[K\r\u001B[1A\u001B[K"
    private const val INFO = "\u001B[32mINFO: \u001B[0mFrom Extracting interface for jar dev/mockweblogic.jar:\n" +
                             "ijar: skipping unknown attribute: \"SJ\".\n"
    private const val COMPLETED = "\u001B[32mINFO: \u001B[0mBuild completed successfully, 30749 total actions\n"
  }
}

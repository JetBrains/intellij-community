// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui

import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import org.junit.jupiter.api.Test

/**
 * The time of [JBHtmlPane.reloadCssStylesheets] and of the layout after it, for a long document with tables. The reload
 * reads the CSS of each view again, and the table cells lay out again.
 */
@PerformanceUnitTest
@StressTestApplication
internal class HtmlReapplyCssPerformanceTest {
  @Test
  fun `reload of the style sheets of a long document with tables`(): Unit = runInEdtAndWait {
    val pane = JBHtmlPane(JBHtmlPaneStyleConfiguration.builder().build(), JBHtmlPaneConfiguration.builder().build()).apply {
      text = "<html><body>$DOCUMENT</body></html>"
      setSize(PANE_WIDTH, Int.MAX_VALUE / 2)
      setSize(PANE_WIDTH, preferredSize.height)
    }
    val rootView = pane.ui.getRootView(pane)

    Benchmark.newBenchmark("JBHtmlPane CSS reload of a long document with tables") {
      repeat(RELOADS) {
        pane.reloadCssStylesheets()
        rootView.setSize(PANE_WIDTH.toFloat(), pane.height.toFloat())
      }
    }
      .warmupIterations(2)
      .attempts(10)
      // The benchmark runs on the EDT, so it cannot find the test method in the stack.
      .start(HtmlReapplyCssPerformanceTest::`reload of the style sheets of a long document with tables`)
  }

  private companion object {
    const val PANE_WIDTH = 700
    const val RELOADS = 20

    val PARAGRAPH = "The migration moves the settings of each project to the new storage and keeps the old files as a backup. ".repeat(4)

    /** 300 paragraphs and 20 tables of 15 rows, about 260 000 characters. */
    val DOCUMENT = buildString {
      repeat(20) { table ->
        repeat(15) { append("<p>$PARAGRAPH</p>") }
        append("<table><tr><th>Name</th><th>Value</th><th>Notes</th></tr>")
        repeat(15) { row ->
          append("<tr><td>Cell $table $row</td><td>$PARAGRAPH</td><td><code>x = $row</code></td></tr>")
        }
        append("</table>")
      }
    }
  }
}

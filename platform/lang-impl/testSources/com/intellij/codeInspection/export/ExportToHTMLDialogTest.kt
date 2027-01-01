// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.export

import com.intellij.codeEditor.printing.ExportToHTMLSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Font

@TestApplication
internal class ExportToHTMLDialogTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()
  private var savedOutputDirectory: String? = null
  private var savedOpenInBrowser: Boolean = false

  @BeforeEach
  fun setUp() {
    val settings = ExportToHTMLSettings.getInstance(project)
    savedOutputDirectory = settings.OUTPUT_DIRECTORY
    savedOpenInBrowser = settings.OPEN_IN_BROWSER
  }

  @AfterEach
  fun tearDown() {
    val settings = ExportToHTMLSettings.getInstance(project)
    settings.OUTPUT_DIRECTORY = savedOutputDirectory
    settings.OPEN_IN_BROWSER = savedOpenInBrowser
  }

  @Test
  fun `computePreferredFieldWidth sizes for title when path is short`() {
    val textFont = Font(Font.SANS_SERIF, Font.PLAIN, JBUI.scale(13))
    val titleFont = textFont.deriveFont(Font.BOLD)
    val shortPath = "/Users/dev/Desktop"
    val longTitle = "Generate Coverage Report for: 'ExampleUnitTest Coverage Results'"
    val minWidth = JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH)
    val maxWidth = JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH)
    val expectedTitleWidth = (GraphicsUtil.stringWidth(longTitle, titleFont) + JBUI.scale(ExportToHTMLDialog.TITLE_PADDING))
      .coerceIn(minWidth, maxWidth)
    val pathWidth = GraphicsUtil.stringWidth(shortPath, textFont) + JBUI.scale(ExportToHTMLDialog.PATH_PADDING)

    val width = ExportToHTMLDialog.computePreferredFieldWidth(
      pathText = shortPath,
      dialogTitle = longTitle,
      textFont = textFont,
      titleFont = titleFont,
    )

    assertThat(width).isEqualTo(expectedTitleWidth)
    assertThat(width).isGreaterThan(pathWidth)
    assertThat(width).isGreaterThan(minWidth)
  }

  @Test
  fun `computePreferredFieldWidth sizes for path when path is wider than title`() {
    val textFont = Font(Font.SANS_SERIF, Font.PLAIN, JBUI.scale(13))
    val titleFont = textFont.deriveFont(Font.BOLD)
    val longPath = "/Users/developer/workspace/my-project/app/build/reports/coverage/htmlReport"
    val shortTitle = "Export"
    val minWidth = JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH)
    val maxWidth = JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH)
    val expectedPathWidth = (GraphicsUtil.stringWidth(longPath, textFont) + JBUI.scale(ExportToHTMLDialog.PATH_PADDING))
      .coerceIn(minWidth, maxWidth)

    val width = ExportToHTMLDialog.computePreferredFieldWidth(
      pathText = longPath,
      dialogTitle = shortTitle,
      textFont = textFont,
      titleFont = titleFont,
    )

    assertThat(width).isEqualTo(expectedPathWidth)
    assertThat(width).isGreaterThan(minWidth)
  }

  @Test
  fun `computePreferredFieldWidth enforces minimum width for null or empty inputs`() {
    val textFont = Font(Font.SANS_SERIF, Font.PLAIN, JBUI.scale(13))
    val titleFont = textFont.deriveFont(Font.BOLD)
    val minWidth = JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH)

    assertThat(ExportToHTMLDialog.computePreferredFieldWidth(null, null, null, null)).isEqualTo(minWidth)
    assertThat(ExportToHTMLDialog.computePreferredFieldWidth("", "", textFont, titleFont)).isEqualTo(minWidth)
    assertThat(ExportToHTMLDialog.computePreferredFieldWidth(null, "Export", textFont, titleFont)).isEqualTo(minWidth)
  }

  @Test
  fun `computePreferredFieldWidth caps width at maximum`() {
    val textFont = Font(Font.SANS_SERIF, Font.PLAIN, JBUI.scale(13))
    val titleFont = textFont.deriveFont(Font.BOLD)
    val maxWidth = JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH)
    val veryLongText = "a".repeat(500)

    assertThat(ExportToHTMLDialog.computePreferredFieldWidth(veryLongText, "Export", textFont, titleFont)).isEqualTo(maxWidth)
    assertThat(ExportToHTMLDialog.computePreferredFieldWidth("/tmp", veryLongText, textFont, titleFont)).isEqualTo(maxWidth)
  }

  @Test
  fun `short path with long coverage title widens dialog field`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    settings.OUTPUT_DIRECTORY = "/Users/dev/Desktop"
    val longTitle = "Generate Coverage Report for: 'ExampleUnitTest Coverage Results'"

    val (shortTitleWidth, longTitleWidth) = withContext(Dispatchers.EDT) {
      withDialog { dialog ->
        dialog.setTitle("Export")
        dialog.reset()
        val initialWidth = dialog.targetDirectoryFieldPreferredWidth()

        dialog.setTitle(longTitle)
        val widenedWidth = dialog.targetDirectoryFieldPreferredWidth()
        initialWidth to widenedWidth
      }
    }

    assertThat(longTitleWidth).isGreaterThan(shortTitleWidth)
    assertThat(longTitleWidth).isGreaterThan(JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH))
    assertThat(longTitleWidth).isLessThanOrEqualTo(JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH))
  }

  @Test
  fun `long path wider than title widens dialog field`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    val longPath = "/Users/developer/workspace/my-project/app/build/reports/coverage/htmlReport"

    val (shortPathWidth, longPathWidth) = withContext(Dispatchers.EDT) {
      withDialog { dialog ->
        dialog.setTitle("Export")
        settings.OUTPUT_DIRECTORY = "/tmp"
        dialog.reset()
        val initialWidth = dialog.targetDirectoryFieldPreferredWidth()

        settings.OUTPUT_DIRECTORY = longPath
        dialog.reset()
        val widenedWidth = dialog.targetDirectoryFieldPreferredWidth()
        initialWidth to widenedWidth
      }
    }

    assertThat(longPathWidth).isGreaterThan(shortPathWidth)
    assertThat(longPathWidth).isGreaterThan(JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH))
    assertThat(longPathWidth).isLessThanOrEqualTo(JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH))
  }

  @Test
  fun `null and empty output directory enforce minimum field width`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)

    val (nullPathWidth, emptyPathWidth) = withContext(Dispatchers.EDT) {
      withDialog { dialog ->
        dialog.setTitle("Export")
        settings.OUTPUT_DIRECTORY = null
        dialog.reset()
        val widthForNull = dialog.targetDirectoryFieldPreferredWidth()

        settings.OUTPUT_DIRECTORY = ""
        dialog.reset()
        val widthForEmpty = dialog.targetDirectoryFieldPreferredWidth()
        widthForNull to widthForEmpty
      }
    }

    val minWidth = JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH)
    assertThat(nullPathWidth).isEqualTo(minWidth)
    assertThat(emptyPathWidth).isEqualTo(minWidth)
  }

  @Test
  fun `very long title and very long path are capped at maximum field width`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    val veryLongTitle = "Generate Coverage Report for: '" + "VeryLongSuiteName".repeat(25) + "'"
    val veryLongPath = "/" + "segment/".repeat(60)

    val (cappedTitleWidth, cappedPathWidth) = withContext(Dispatchers.EDT) {
      withDialog { dialog ->
        settings.OUTPUT_DIRECTORY = "/tmp"
        dialog.setTitle(veryLongTitle)
        dialog.reset()
        val widthForLongTitle = dialog.targetDirectoryFieldPreferredWidth()

        dialog.setTitle("Export")
        settings.OUTPUT_DIRECTORY = veryLongPath
        dialog.reset()
        val widthForLongPath = dialog.targetDirectoryFieldPreferredWidth()
        widthForLongTitle to widthForLongPath
      }
    }

    val maxWidth = JBUI.scale(ExportToHTMLDialog.MAX_FIELD_WIDTH)
    assertThat(cappedTitleWidth).isEqualTo(maxWidth)
    assertThat(cappedPathWidth).isEqualTo(maxWidth)
  }

  @Test
  fun `setTitle before reset and after reset produce identical field width`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    settings.OUTPUT_DIRECTORY = "/Users/dev/Desktop"
    val longTitle = "Generate Coverage Report for: 'ExampleUnitTest Coverage Results'"

    val (widthTitleFirst, widthResetFirst) = withContext(Dispatchers.EDT) {
      val titleFirst = withDialog { dialog ->
        dialog.setTitle(longTitle)
        dialog.reset()
        dialog.targetDirectoryFieldPreferredWidth()
      }
      val resetFirst = withDialog { dialog ->
        dialog.reset()
        dialog.setTitle(longTitle)
        dialog.targetDirectoryFieldPreferredWidth()
      }
      titleFirst to resetFirst
    }

    assertThat(widthTitleFirst).isEqualTo(widthResetFirst)
    assertThat(widthTitleFirst).isGreaterThan(JBUI.scale(ExportToHTMLDialog.MIN_FIELD_WIDTH))
  }

  @Test
  fun `apply persists output directory and open in browser setting`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    settings.OUTPUT_DIRECTORY = "/tmp/coverage-html-report"
    settings.OPEN_IN_BROWSER = true

    withContext(Dispatchers.EDT) {
      withDialog(canBeOpenInBrowser = true) { dialog ->
        dialog.reset()
        settings.OUTPUT_DIRECTORY = "/tmp/overwritten"
        settings.OPEN_IN_BROWSER = false
        dialog.apply()
      }
    }

    assertThat(settings.OUTPUT_DIRECTORY).isEqualTo("/tmp/coverage-html-report")
    assertThat(settings.OPEN_IN_BROWSER).isTrue()
  }

  @Test
  fun `apply preserves open in browser setting when checkbox is disabled`(): Unit = timeoutRunBlocking {
    val settings = ExportToHTMLSettings.getInstance(project)
    settings.OUTPUT_DIRECTORY = "/tmp/no-browser-report"
    settings.OPEN_IN_BROWSER = true

    withContext(Dispatchers.EDT) {
      withDialog(canBeOpenInBrowser = false) { dialog ->
        dialog.reset()
        settings.OUTPUT_DIRECTORY = "/tmp/overwritten"
        // Without the checkbox, apply() should leave the current OPEN_IN_BROWSER value untouched.
        settings.OPEN_IN_BROWSER = false
        dialog.apply()
      }
    }

    assertThat(settings.OUTPUT_DIRECTORY).isEqualTo("/tmp/no-browser-report")
    assertThat(settings.OPEN_IN_BROWSER).isFalse()
  }

  private fun <T> withDialog(canBeOpenInBrowser: Boolean = true, block: (ExportToHTMLDialog) -> T): T {
    val dialog = ExportToHTMLDialog(project, canBeOpenInBrowser)
    try {
      return block(dialog)
    }
    finally {
      Disposer.dispose(dialog.disposable)
    }
  }
}

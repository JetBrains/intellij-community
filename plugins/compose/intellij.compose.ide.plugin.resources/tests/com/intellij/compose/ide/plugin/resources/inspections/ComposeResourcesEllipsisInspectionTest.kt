// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.inspections

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.compose.ide.plugin.resources.ComposeResourcesAccessorsMode
import com.intellij.compose.ide.plugin.resources.ComposeResourcesCodeInsightTestCase
import com.intellij.compose.ide.plugin.resources.ComposeResourcesCommonMainOnly
import com.intellij.compose.ide.plugin.shared.ComposeIdeBundle
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val STRINGS_FILE_PATH = "composeApp/src/commonMain/composeResources/values/strings.xml"
private const val DRAWABLE_FILE_PATH = "composeApp/src/commonMain/composeResources/drawable/compose-multiplatform.xml"
private const val RAW_STRINGS_FILE_PATH = "composeApp/src/commonMain/composeResources/files/values/strings.xml"

@ComposeResourcesCommonMainOnly
internal class ComposeResourcesEllipsisInspectionTest : ComposeResourcesCodeInsightTestCase() {

  override val accessorsMode: ComposeResourcesAccessorsMode
    get() = ComposeResourcesAccessorsMode.PHYSICAL_FILES

  @Test
  fun `test reports each text with three dots once and highlights the whole text`() = doHighlightingTest(
    relativePath = STRINGS_FILE_PATH,
    content = """
      <resources>
        <string name="loading">Loading...</string>
        <string name="wait">Wait... and more...</string>
        <string-array name="array">
          <item>Item...</item>
        </string-array>
        <plurals name="plurals">
          <item quantity="one">One...</item>
        </plurals>
      </resources>
    """.trimIndent(),
  ) { problems ->
    assertEquals(listOf("Loading...", "Wait... and more...", "Item...", "One..."), problems.sortedBy { it.startOffset }.map { it.text })
  }

  @Test
  fun `test does not report other dots`() = doHighlightingTest(
    relativePath = STRINGS_FILE_PATH,
    content = """
      <resources>
        <string name="four_dots">Four....</string>
        <string name="two_dots">Two..</string>
        <string name="ellipsis">Ellipsis…</string>
        <string name="version">Version 1.2.3</string>
      </resources>
    """.trimIndent(),
  ) { problems ->
    assertEquals(0, problems.size)
  }

  @Test
  fun `test does not report item outside string-array and plurals`() = doHighlightingTest(
    relativePath = STRINGS_FILE_PATH,
    content = """
      <resources>
        <item name="item">Item...</item>
      </resources>
    """.trimIndent(),
  ) { problems ->
    assertEquals(0, problems.size)
  }

  @Test
  fun `test does not report outside values directory`() = doHighlightingTest(
    relativePath = DRAWABLE_FILE_PATH,
    content = """
      <resources>
        <string name="loading">Loading...</string>
      </resources>
    """.trimIndent(),
  ) { problems ->
    assertEquals(0, problems.size)
  }

  @Test
  fun `test does not report values directory in raw files`() = doHighlightingTest(
    relativePath = RAW_STRINGS_FILE_PATH,
    content = """
      <resources>
        <string name="loading">Loading...</string>
      </resources>
    """.trimIndent(),
  ) { problems ->
    assertEquals(0, problems.size)
  }

  @Test
  fun `test quick fix replaces three dots with ellipsis character`() = doQuickFixTest(
    before = """
      <resources>
        <string name="wait">Four.... &amp; three...</string>
      </resources>
    """.trimIndent(),
    after = """
      <resources>
        <string name="wait">Four.... &amp; three…</string>
      </resources>
    """.trimIndent(),
  )

  @Test
  fun `test quick fix replaces only the first three dots`() = doQuickFixTest(
    before = """
      <resources>
        <string name="wait">Wait... and more...</string>
      </resources>
    """.trimIndent(),
    after = """
      <resources>
        <string name="wait">Wait… and more...</string>
      </resources>
    """.trimIndent(),
  )

  /**
   * Writes [before] to the strings file, applies the first quick fix, and checks the text against [after].
   * The fix changes only the document, so [revertUnsavedDocuments] restores it.
   */
  private fun doQuickFixTest(before: String, after: String) = testComposeResourcesProject {
    writeTextAndCommit(STRINGS_FILE_PATH, before)
    try {
      codeInsightFixture.configureFromExistingVirtualFile(canonicalProjectFile(STRINGS_FILE_PATH))
      codeInsightFixture.enableInspections(ComposeResourcesEllipsisInspection())
      val quickFix = codeInsightFixture.getAllQuickFixes().single { it.text == quickFixName }
      runInEdtAndWait {
        codeInsightFixture.launchAction(quickFix)
        codeInsightFixture.checkResult(after)
      }
    }
    finally {
      runInEdtAndWait { revertUnsavedDocuments() }
    }
  }

  /**
   * Writes the content to the project file, then highlights it with the inspection.
   * `writeTextAndCommit` snapshots the file, so the Gradle fixture restores it after the test.
   */
  private fun doHighlightingTest(
    relativePath: String,
    content: String,
    assertions: (List<HighlightInfo>) -> Unit,
  ) = testComposeResourcesProject {
    writeTextAndCommit(relativePath, content)

    codeInsightFixture.configureFromExistingVirtualFile(canonicalProjectFile(relativePath))
    codeInsightFixture.enableInspections(ComposeResourcesEllipsisInspection())
    assertions(codeInsightFixture.doHighlighting().filter { it.description == problemDescription })
  }

  private val problemDescription: String
    get() = ComposeIdeBundle.message("compose.inspection.ellipsis.description")

  private val quickFixName: String
    get() = ComposeIdeBundle.message("compose.inspection.ellipsis.fix.name")
}

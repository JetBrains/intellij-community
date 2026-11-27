// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.impl.TrailingSpacesStripper
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val PATCH = "diff --git a/a.txt b/a.txt  \n" +
                          "--- a/a.txt\n" +
                          "+++ b/a.txt  \n" +
                          "@@ -1,3 +1,3 @@\n" +
                          " foo  \n" +
                          " \n" +
                          "-bar\t\n" +
                          "+baz \n" +
                          " end"

@TestApplication
class PatchTrailingSpacesTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private lateinit var oldSettings: EditorSettingsExternalizable.OptionSet

  @BeforeEach
  fun setUp() {
    val settings = EditorSettingsExternalizable.getInstance()
    oldSettings = settings.state
    settings.loadState(EditorSettingsExternalizable.OptionSet())
    settings.stripTrailingSpaces = EditorSettingsExternalizable.STRIP_TRAILING_SPACES_WHOLE
    settings.isVirtualSpace = false
  }

  @AfterEach
  fun tearDown() {
    if (::oldSettings.isInitialized) {
      EditorSettingsExternalizable.getInstance().loadState(oldSettings)
    }
  }

  @Test
  fun testPatchKeepsTrailingSpaces() {
    doTest("a.patch", PATCH)
  }

  @Test
  fun testDiffKeepsTrailingSpaces() {
    doTest("a.diff", PATCH)
  }

  @Test
  fun testTextLosesTrailingSpaces() {
    doTest("a.txt", PATCH.lines().joinToString("\n") { it.trimEnd(' ', '\t') })
  }

  /** Strips the trailing spaces of [PATCH] in a file of [fileName], and checks the result. */
  private fun doTest(fileName: String, after: String) {
    myFixture.configureByText(fileName, PATCH)
    WriteCommandAction.runWriteCommandAction(null) {
      TrailingSpacesStripper.strip(myFixture.editor.document, false, false)
    }
    myFixture.checkResult(after, false)
  }
}

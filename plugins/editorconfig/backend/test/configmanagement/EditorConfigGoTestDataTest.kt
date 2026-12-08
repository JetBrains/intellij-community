// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.configmanagement

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.fileEditor.TrailingSpacesOptionsProvider
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Checks the section of `community/.editorconfig` that keeps the Go test data unchanged on save.
 * The test copies that file into its fixture, so a removal of the section from the repository turns it red.
 * A Go file under a `testData` directory stays out of the formatter and keeps its whitespace.
 */
@TestApplication
class EditorConfigGoTestDataTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val settingsFixture by editorConfigFileSettingsFixture(projectFixture, "plugins/editorconfig/testData/org/editorconfig/configmanagement")

  @BeforeEach
  fun setUp() {
    val repositoryConfig = Paths.get(PathManagerEx.getCommunityHomePath(), ".editorconfig")
    Files.copy(repositoryConfig, settingsFixture.testDataPath.resolve(".editorconfig"))
  }

  @Test
  fun testGoTestData() {
    this.assertKeptUnchanged(settingsFixture.findPsiFile("impl/testData/highlighting/source.go"))
    this.assertKeptUnchanged(settingsFixture.findPsiFile("impl/testData/go.mod"))

    val sourceFile = settingsFixture.findPsiFile("impl/src/source.go")
    assertFalse(CodeStyle.getSettings(sourceFile).excludedFiles.contains(sourceFile),
                "The formatter must accept the file under src")
    val sourceOptions = this.trailingSpacesOptions(sourceFile.virtualFile)
    assertEquals(true, sourceOptions.stripTrailingSpaces, "trim_trailing_whitespace must stay on under src")
    assertEquals(true, sourceOptions.ensureNewLineAtEOF, "insert_final_newline must stay on under src")
  }

  /**
   * Asserts that the formatter skips [file] and that both whitespace options are off for it.
   */
  private fun assertKeptUnchanged(file: PsiFile) {
    val path = file.virtualFile.path
    assertTrue(CodeStyle.getSettings(file).excludedFiles.contains(file), "The formatter must skip $path")
    val options = this.trailingSpacesOptions(file.virtualFile)
    assertEquals(false, options.stripTrailingSpaces, "trim_trailing_whitespace must be off for $path")
    assertEquals(false, options.ensureNewLineAtEOF, "insert_final_newline must be off for $path")
  }

  /**
   * Trailing spaces options that the EditorConfig plugin reports for [file].
   */
  private fun trailingSpacesOptions(file: VirtualFile): TrailingSpacesOptionsProvider.Options {
    return TrailingSpacesOptionsProvider.EP_NAME.extensionList.firstNotNullOfOrNull { it.getOptions(settingsFixture.project, file) }
           ?: error("The EditorConfig plugin reports no trailing spaces options for ${file.path}")
  }
}

// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.formatting.commandLine

import com.intellij.formatting.commandLine.FileSetFormatValidator
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test
import java.io.File


@TestApplication
class FileSetFormatValidatorTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
  }

  private val fixture by fileSetCodeStyleProcessorFixture(projectFixture)

  @Test
  fun testFormatDryRun_needsFormatting() {
    FileSetFormatValidator(fixture.messageOutput, true, defaultCodeStyle = fixture.codeStyleSettings, project = fixture.project).let {
      it.addFileMask(Regex(".*\\.java"))
      val sourceDir = fixture.createSourceDir("baseTest/original")
      it.addEntry(sourceDir.canonicalPath)
      timeoutRunBlocking { withContext(Dispatchers.EDT) { it.processFiles() } }
      compareDirs(File(BASE_PATH).resolve("baseTest/original"), sourceDir) // No modifications expected
      assertNotSame(it.processed, it.succeeded)
    }
  }

  @Test
  fun testFormatDryRun_wellFormatted() {
    FileSetFormatValidator(fixture.messageOutput, true, defaultCodeStyle = fixture.codeStyleSettings, project = fixture.project).let {
      it.addFileMask(Regex(".*\\.java"))
      val sourceDir = fixture.createSourceDir("baseTest/expected")
      it.addEntry(sourceDir.canonicalPath)
      timeoutRunBlocking { withContext(Dispatchers.EDT) { it.processFiles() } }
      compareDirs(File(BASE_PATH).resolve("baseTest/expected"), sourceDir) // No modifications expected
      assertEquals(it.processed, it.succeeded)
    }
  }

}

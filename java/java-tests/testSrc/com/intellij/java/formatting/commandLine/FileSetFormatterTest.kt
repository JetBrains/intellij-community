// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.formatting.commandLine

import com.intellij.formatting.commandLine.FileSetFormatter
import com.intellij.formatting.commandLine.readSettings
import com.intellij.openapi.application.EDT
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.opentest4j.AssertionFailedError
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Path
import kotlin.text.Charsets.UTF_8

@TestApplication
class FileSetFormatterTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
  }

  private val fixture by fileSetCodeStyleProcessorFixture(projectFixture)

  private fun simpleTest(settings: CodeStyleSettings? = null) {
    FileSetFormatter(fixture.messageOutput, true, primaryCodeStyle = settings, defaultCodeStyle = fixture.codeStyleSettings, project = fixture.project).let {
      it.addFileMask(Regex(".*\\.java"))
      val sourceDir = fixture.createSourceDir("${fixture.getTestName(true)}/original")
      it.addEntry(sourceDir.canonicalPath)
      timeoutRunBlocking { withContext(Dispatchers.EDT) { it.processFiles() } }
      compareDirs(File(BASE_PATH).resolve("${fixture.getTestName(true)}/expected"), sourceDir)
    }
  }

  @Test
  fun testBaseTest(): Unit = simpleTest()
  @Test
  fun testProject(): Unit = simpleTest()
  @Test
  fun testTwoProjects(): Unit = simpleTest()
  @Test
  fun testUnwrappedProject(): Unit = simpleTest()
  @Test
  fun testUnwrappedProjectWithInner(): Unit = simpleTest()
  @Test
  fun testMixture(): Unit = simpleTest()

  @Test
  fun testEnforceFour() {
    val settingsFile = Path.of(BASE_PATH).resolve(fixture.getTestName(true)).resolve("code-style.xml")
    simpleTest(readSettings(settingsFile))
  }

  private fun testCustomEncoding(charset: Charset) {
    FileSetFormatter(fixture.messageOutput, true, charset, fixture.codeStyleSettings, project = fixture.project).let {
      val sourceDir = fixture.createSourceDir("encoding/original")
      it.addEntry(sourceDir.canonicalPath)
      timeoutRunBlocking { withContext(Dispatchers.EDT) { it.processFiles() } }
      val expectedBytes = File(BASE_PATH).resolve("encoding/expected").resolve("Test_ISO_8859_15.java").readBytes()
      val processedBytes = sourceDir.resolve("Test_ISO_8859_15.java").readBytes()

      assertEquals(expectedBytes.contentToString(), processedBytes.contentToString())
    }
  }

  @Test
  fun testCustomEncodingFail() {
    try {
      testCustomEncoding(UTF_8)
      fail("Missing the expected exception")
    }
    catch (_: AssertionFailedError) {
      // OK, expected exception
    }
  }

  @Test
  fun testCustomEncodingOk() {
    testCustomEncoding(Charset.forName("ISO-8859-15"))
  }
}

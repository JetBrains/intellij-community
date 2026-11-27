// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.formatting.commandLine

import com.intellij.JavaTestUtil
import com.intellij.application.options.CodeStyle
import com.intellij.formatting.commandLine.MessageOutput
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.io.PrintWriter
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path


val BASE_PATH: String
  get() = JavaTestUtil.getJavaTestDataPath() + "/psi/formatter/commandLine"

/**
 * The state of a test of a command-line code style processor. Create it with [fileSetCodeStyleProcessorFixture].
 */
@TestOnly
class FileSetCodeStyleProcessorFixture internal constructor(
  val project: Project,
  /**
   * The code style of the test: the Java indent is 2, the class braces go on the next line, and `if` always has braces.
   */
  val codeStyleSettings: CodeStyleSettings,
  /**
   * Writes the info messages to the debug log, and the errors to [System.err].
   */
  val messageOutput: MessageOutput,
  private val tempDir: Path,
  private val testMethodName: String,
) {
  /**
   * Returns the name of the test method without the `test` prefix.
   */
  fun getTestName(lowercaseFirstLetter: Boolean): String = PlatformTestUtil.getTestName(testMethodName, lowercaseFirstLetter)

  /**
   * Creates a new directory in the temp directory of the test. The fixture deletes the temp directory after the test.
   */
  fun createTempDirectory(): File = Files.createTempDirectory(tempDir, "unitTest").toFile()

  /**
   * Copies `<subDir>` of [BASE_PATH] to the `src` directory of a new project directory, and returns the `src` directory.
   */
  fun createSourceDir(subDir: String): File {
    val projectDir = createTempDirectory()
    check(projectDir.resolve(".idea").mkdir())
    val sourceDir = projectDir.resolve("src")
    FileUtil.copyDir(File(BASE_PATH).resolve(subDir), sourceDir)
    return sourceDir
  }
}

/**
 * Creates a [FileSetCodeStyleProcessorFixture] on the project of [projectFixture].
 * The fixture drops the temporary code style of the project, and resets its main code style before and after each test.
 * Declare [projectFixture] in a companion object with `LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR`.
 */
@TestOnly
fun fileSetCodeStyleProcessorFixture(projectFixture: TestFixture<LightJavaProject>): TestFixture<FileSetCodeStyleProcessorFixture> =
  testFixture("fileSetCodeStyleProcessorFixture") { context ->
    val project = projectFixture.init().project
    val tempDir = tempPathFixture().init()
    CodeStyle.dropTemporarySettings(project)
    resetToDefaults(project)
    val codeStyleSettings = CodeStyleSettingsManager.getInstance().createSettings().apply {
      getCommonSettings(JavaLanguage.INSTANCE).apply {
        indentOptions!!.INDENT_SIZE = 2
        CLASS_BRACE_STYLE = CommonCodeStyleSettings.NEXT_LINE
        IF_BRACE_FORCE = CommonCodeStyleSettings.FORCE_BRACES_ALWAYS
      }
    }
    val messageOutput = MessageOutput(PrintWriter(object : Writer() {
      override fun close() {
      }

      override fun flush() {
      }

      override fun write(cbuf: CharArray, off: Int, len: Int) {
        LOG.debug(String(cbuf, off, len))
      }
    }), PrintWriter(System.err))
    initialized(FileSetCodeStyleProcessorFixture(project, codeStyleSettings, messageOutput, tempDir,
                                                 context.extensionContext.requiredTestMethod.name)) {
      resetToDefaults(project)
    }
  }

private val LOG = logger<FileSetCodeStyleProcessorFixture>()

private fun resetToDefaults(project: Project) {
  CodeStyle.setMainProjectSettings(project, CodeStyleSettingsManager.getInstance().createSettings())
}

fun compareDirs(expectedDir: File, resultDir: File) {
  assertTrue(expectedDir.isDirectory && resultDir.isDirectory)

  expectedDir.listFiles()?.forEach { expected ->
    val actual = File(resultDir.canonicalPath + File.separator + expected.name)
    assertTrue(actual.exists(), "Cannot find expected " + actual.path)
    if (expected.isDirectory) {
      compareDirs(expected, actual)
    }
    else {
      assertContentEquals(expected, actual)
    }
  }
}

fun assertContentEquals(expectedFile: File, actualFile: File) {
  val expectedVFile = VfsUtil.findFileByIoFile(expectedFile, true)
  assertNotNull(expectedVFile)

  val actualVFile = VfsUtil.findFileByIoFile(actualFile, true)
  assertNotNull(actualVFile)

  assertEquals(VfsUtilCore.loadText(expectedVFile!!), VfsUtilCore.loadText(actualVFile!!))
}

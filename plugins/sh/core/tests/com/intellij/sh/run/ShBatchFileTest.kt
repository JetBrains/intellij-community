// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.execution.CommandLineUtil
import com.intellij.execution.Platform
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.sh.ShBundle
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class ShBatchFileTest {
  companion object {
    @JvmStatic
    fun comSpecValues(): List<Arguments> = listOf(
      Arguments.of("an absolute path of cmd", "C:\\WINDOWS\\system32\\cmd.exe", "D:\\Win", "C:\\WINDOWS\\system32\\cmd.exe"),
      Arguments.of("no ComSpec", null, "D:\\Win", "D:\\Win\\System32\\cmd.exe"),
      Arguments.of("no ComSpec and a SystemRoot with a trailing backslash", null, "D:\\Win\\", "D:\\Win\\System32\\cmd.exe"),
      Arguments.of("no ComSpec and no SystemRoot", null, null, "C:\\Windows\\System32\\cmd.exe"),
      Arguments.of("an empty ComSpec", "", "D:\\Win", "D:\\Win\\System32\\cmd.exe"),
      Arguments.of("a ComSpec of spaces and an empty SystemRoot", "   ", " ", "C:\\Windows\\System32\\cmd.exe"),
      Arguments.of("a path with leading and trailing whitespace", " \tC:\\WINDOWS\\system32\\cmd.exe \t", null, "C:\\WINDOWS\\system32\\cmd.exe"),
    )
  }

  private val comSpec = "C:\\WINDOWS\\system32\\cmd.exe"

  @Test
  fun `cmd with the c option calls the script and passes the script options without quotes for cmd`() {
    val script = "C:\\Program Files (x86)\\tool\\build.cmd"
    val command = batchProcessCommand(comSpec, "/c", script, "--fast \"a b\" x&y")
    assertThat(command).containsExactly(comSpec, "/c", "call", script, "--fast", "a b", "x&y")
    // Standard Windows quoting adds quotes only for a space or a tab, so cmd reads `&` as an operator.
    assertThat(windowsCommandLine(command))
      .isEqualTo("C:\\WINDOWS\\system32\\cmd.exe /c call \"C:\\Program Files (x86)\\tool\\build.cmd\" --fast \"a b\" x&y")
  }

  @Test
  fun `a script path with slashes gets backslashes`() {
    val command = batchProcessCommand(comSpec, "/c", "C:/work/run.bat", "")
    assertThat(command).containsExactly(comSpec, "/c", "call", "C:\\work\\run.bat")
  }

  @Test
  fun `the interpreter options of cmd pass as they are, and call follows them`() {
    for (options in listOf("/Q /K", "/d/c", "/v:on /c", "/c echo start &", "/d")) {
      val command = batchProcessCommand("C:\\Windows\\System32\\CMD.EXE", options, "C:\\work\\run.bat", "")
      assertThat(command).describedAs(options)
        .containsExactlyElementsOf(listOf("C:\\Windows\\System32\\CMD.EXE") + options.split(' ') + listOf("call", "C:\\work\\run.bat"))
    }
  }

  /** cmd reads these characters by its own rules. The IDE checks none of them and adds no quotes or escapes for them. */
  @Test
  fun `the script path and the script options reach cmd without a check, a quote, or an escape`() {
    val script = "C:\\a&b %X% !Y! ^z;\\run.bat"
    val options = listOf("x&y", "%PATH%", "!PATH!", "a^b", "a;b", "C:\\dir\\", "a\"b", "a\nb", "x\u00A0y")
    val scriptOptions = "x&y %PATH% !PATH! a^b a;b C:\\dir\\ a\\\"b \"a\nb\" x\u00A0y"
    val command = batchProcessCommand(comSpec, "/c", script, scriptOptions)
    assertThat(command).containsExactlyElementsOf(listOf(comSpec, "/c", "call", script) + options)
    assertThat(batchProcessCommand("", "", script, scriptOptions).drop(1))
      .containsExactlyElementsOf(listOf("/c", "call", script) + options)
  }

  @Test
  fun `another interpreter gets the script path and the script options without call`() {
    val command = batchProcessCommand("C:\\Tools\\runner.exe", "--verbose", "C:\\work\\run.bat", "x&y %A% !B!")
    assertThat(command).containsExactly("C:\\Tools\\runner.exe", "--verbose", "C:\\work\\run.bat", "x&y", "%A%", "!B!")
  }

  @Test
  fun `an empty interpreter runs the script with cmd and its c option, and ignores the interpreter options`() {
    val command = batchProcessCommand("", "/k echo start &", "C:\\work\\run.bat", "first")
    assertThat(command).containsExactly(cmdInterpreter(), "/c", "call", "C:\\work\\run.bat", "first")
  }

  @Test
  fun `an empty script option stays an argument`() {
    val command = batchProcessCommand(comSpec, "/c", "C:\\work\\run.bat", "a \"\" b")
    assertThat(windowsCommandLine(command)).isEqualTo("C:\\WINDOWS\\system32\\cmd.exe /c call C:\\work\\run.bat a \"\" b")
  }

  @Test
  fun `cmd rejects a working directory that starts with two separators, such as a UNC path`() {
    val forms = listOf("\\\\server\\share\\dir", "//server/share/dir", "\\\\server\\share", " \\\\server\\share\\dir",
                       "\\\\?\\UNC\\server\\share\\dir", "\\\\?\\C:\\dir", "\\\\wsl.localhost\\Ubuntu\\home")
    for (directory in forms) {
      assertThatThrownBy { checkCmdWorkingDirectory(directory) }.describedAs(directory)
        .hasMessage(ShBundle.message("sh.run.batch.unc.working.directory"))
    }
    for (directory in listOf("C:\\dir", "C:/dir", "Z:\\mapped\\share", "\\dir", "/home/user", "")) {
      checkCmdWorkingDirectory(directory)
    }
  }

  @Test
  fun `only a batch file that cmd runs in a Windows environment gets the working directory check`() {
    val unc = "\\\\server\\share\\dir"
    for (interpreter in listOf("", "cmd", "CMD.EXE", comSpec)) {
      assertThat(isBatchRunInUnsupportedWorkingDirectory(interpreter, "C:\\work\\run.bat", unc, WINDOWS)).describedAs(interpreter).isTrue()
    }
    assertThat(isBatchRunInUnsupportedWorkingDirectory(comSpec, "\\\\server\\share\\run.cmd", unc, WINDOWS)).isTrue()
    // A UNC script path runs with a working directory on a drive.
    assertThat(isBatchRunInUnsupportedWorkingDirectory(comSpec, "\\\\server\\share\\run.bat", "C:\\work", WINDOWS)).isFalse()
    // Another interpreter, a shell script, and another environment keep their behavior.
    assertThat(isBatchRunInUnsupportedWorkingDirectory("/bin/bash", "C:\\work\\run.bat", unc, WINDOWS)).isFalse()
    assertThat(isBatchRunInUnsupportedWorkingDirectory("C:\\Tools\\runner.exe", "C:\\work\\run.bat", unc, WINDOWS)).isFalse()
    assertThat(isBatchRunInUnsupportedWorkingDirectory(comSpec, "C:\\work\\run.sh", unc, WINDOWS)).isFalse()
    assertThat(isBatchRunInUnsupportedWorkingDirectory(comSpec, "C:\\work\\run.bat", unc, POSIX)).isFalse()
  }


  @ParameterizedTest(name = "{0}")
  @MethodSource("comSpecValues")
  fun `the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`(
    @Suppress("unused") case: String,
    comSpec: String?,
    systemRoot: String?,
    expectedInterpreter: String,
  ) {
    val interpreter = cmdInterpreter(comSpec, systemRoot)

    assertThat(interpreter).isEqualTo(expectedInterpreter)
    assertThat(batchProcessCommand(interpreter, CMD_OPTIONS, "C:\\work\\run.bat", ""))
      .containsExactly(expectedInterpreter, "/c", "call", "C:\\work\\run.bat")
  }

  private fun windowsCommandLine(command: List<String>): String =
    CommandLineUtil.toCommandLine(command.first(), command.drop(1), Platform.WINDOWS).joinToString(" ")
}

private val WINDOWS = object : EelDescriptor {
  override val name: String = "windows"
  override val osFamily: EelOsFamily = EelOsFamily.Windows
}

private val POSIX = object : EelDescriptor {
  override val name: String = "linux"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.util

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.sudo.LocalSudoCommandProvider
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(LowLevelLocalMachineAccess::class)
class LocalSudoCommandProviderTest {
  @Test
  fun `macOS sudoCommand quotes all arguments including double ampersand and escapes backslashes before quotes`() {
    assumeTrue(OS.CURRENT == OS.macOS, "macOS only")

    val command = GeneralCommandLine(
      "/usr/bin/printf",
      "&&",
      "\"",
      "\\",
      "\\\"",
      "arg with spaces",
      "it's quoted",
    )

    val sudoCommand = LocalSudoCommandProvider().sudoCommand(command, "Test prompt")
    assertNotNull(sudoCommand)
    assertEquals(ExecUtil.osascriptPath, sudoCommand.exePath)
    assertEquals(listOf("-e"), sudoCommand.parametersList.list.take(1))

    val expectedDoShellScript = listOf(
      "quoted form of \"/usr/bin/printf\"",
      "quoted form of \"&&\"",
      "quoted form of \"\\\"\"",
      "quoted form of \"\\\\\"",
      "quoted form of \"\\\\\\\"\"",
      "quoted form of \"arg with spaces\"",
      "quoted form of \"it's quoted\"",
    ).joinToString(separator = """ & " " & """)

    val expectedScript = """
      tell current application
          activate
          do shell script $expectedDoShellScript with prompt "Test prompt" with administrator privileges without altering line endings
      end tell
    """.trimIndent()

    assertEquals(expectedScript, sudoCommand.parametersList.list[1])
  }

  @Test
  fun `macOS osascript evaluates escaped arguments verbatim`() {
    assumeTrue(OS.CURRENT == OS.macOS, "macOS only")

    val args = listOf(
      "&&",
      "\"",
      "\\",
      "\\\"",
      "arg with spaces",
      "it's quoted",
    )
    val command = GeneralCommandLine(listOf("/usr/bin/printf", "%s\\n") + args)
    val sudoCommand = LocalSudoCommandProvider().sudoCommand(command, "Test prompt")
    assertNotNull(sudoCommand)

    val script = sudoCommand.parametersList.list[1]
    val nonPrivilegedScript = script
      .replace(""" with prompt "Test prompt" with administrator privileges""", "")
      .replace("activate\n", "")

    val output = ExecUtil.execAndGetOutput(GeneralCommandLine(ExecUtil.osascriptPath, "-e", nonPrivilegedScript), 10_000)
    assertEquals(0, output.exitCode, "osascript failed: ${output.stderr}")
    // `osascript` prints the AppleScript result followed by a trailing newline.
    assertEquals(args.joinToString(separator = "\n", postfix = "\n"), output.stdout.removeSuffix("\n"))
  }
}

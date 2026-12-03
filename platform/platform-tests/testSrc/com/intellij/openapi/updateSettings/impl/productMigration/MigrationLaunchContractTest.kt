// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.openapi.application.productMigration.MigrationLaunchParameters
import com.intellij.openapi.application.productMigration.MigrationLaunchReason
import com.intellij.openapi.application.productMigration.linuxDetachedCommand
import com.intellij.openapi.application.productMigration.macOpenCommand
import com.intellij.openapi.application.productMigration.migrationLaunchArguments
import com.intellij.openapi.application.productMigration.migrationLauncherCommand
import com.intellij.openapi.application.productMigration.readMigrationLaunchParameters
import com.intellij.openapi.application.productMigration.startMigrationLauncher
import com.intellij.util.system.OS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText

class MigrationLaunchContractTest {
  @TempDir
  lateinit var tempDir: Path

  @Test
  fun `launch arguments have the version, the reason, the source product and the projects`() {
    val arguments = migrationLaunchArguments(MigrationLaunchReason.MIGRATE, "GO", listOf("/Users/me/my project", "/Users/me/other"))
    assertEquals(listOf(
      "-Dide.migration.version=1",
      "-Dide.migration.reason=migrate",
      "-Dide.migration.source.product=GO",
      "/Users/me/my project",
      "/Users/me/other",
    ), arguments)
  }

  @Test
  fun `launch arguments without projects`() {
    assertEquals(listOf("-Dide.migration.version=1", "-Dide.migration.reason=migrate", "-Dide.migration.source.product=RR"),
                 migrationLaunchArguments(MigrationLaunchReason.MIGRATE, "RR", emptyList()))
  }

  @Test
  fun `redirect launch arguments have the redirect reason`() {
    assertEquals(listOf("-Dide.migration.version=1", "-Dide.migration.reason=redirect", "-Dide.migration.source.product=RM", "/a"),
                 migrationLaunchArguments(MigrationLaunchReason.REDIRECT, "RM", listOf("/a")))
  }

  @Test
  fun `migrate round trip`() {
    val projects = listOf("/Users/me/my project", "/Users/me/other")
    for (parse in PARSERS) {
      val parsed = parse(migrationLaunchArguments(MigrationLaunchReason.MIGRATE, "GO", projects))
      assertEquals(MigrationLaunchParameters(MigrationLaunchReason.MIGRATE, "GO"), readMigrationLaunchParameters(parsed.properties::get))
      assertEquals(projects, parsed.positional)
    }
  }

  @Test
  fun `redirect round trip`() {
    val forwarded = listOf("diff", "/Users/me/a.txt", "/Users/me/b.txt", "--wait")
    for (parse in PARSERS) {
      val parsed = parse(migrationLaunchArguments(MigrationLaunchReason.REDIRECT, "RR", forwarded))
      assertEquals(MigrationLaunchParameters(MigrationLaunchReason.REDIRECT, "RR"), readMigrationLaunchParameters(parsed.properties::get))
      assertEquals(forwarded, parsed.positional)
    }
  }

  @Test
  fun `no parameters without a supported version`() {
    assertNull(read(VALID - "ide.migration.version"))
    assertNull(read(VALID + ("ide.migration.version" to "2")))
    assertNull(read(VALID + ("ide.migration.version" to "one")))
  }

  @Test
  fun `no parameters without a known reason`() {
    assertNull(read(VALID - "ide.migration.reason"))
    assertNull(read(VALID + ("ide.migration.reason" to "upgrade")))
  }

  @Test
  fun `no parameters without a source product`() {
    assertNull(read(VALID - "ide.migration.source.product"))
    assertNull(read(VALID + ("ide.migration.source.product" to " ")))
  }

  @Test
  fun `an unknown key does not change the parameters`() {
    assertEquals(MigrationLaunchParameters(MigrationLaunchReason.MIGRATE, "GO"), read(VALID + ("ide.migration.future" to "x")))
  }

  @Test
  fun `open command starts a new instance with separate arguments`() {
    // the text of a path depends on the OS of the test machine
    val app = Path.of("/Users/me/Applications/Unified IDE.app")
    val command = macOpenCommand(app, listOf("-Da=b", "/Users/me/my project"))
    assertEquals(listOf("/usr/bin/open", "-n", "-a", app.toString(), "--args", "-Da=b", "/Users/me/my project"), command)
  }

  @Test
  fun `launcher command runs the launcher with the arguments of the contract first`() {
    val launcher = Path.of("C:\\Users\\John Smith\\AppData\\Local\\Programs\\JetBrains\\bin\\jetbrains64.exe")
    val arguments = migrationLaunchArguments(MigrationLaunchReason.MIGRATE, "GO", listOf("C:\\Users\\John Smith\\my project"))
    assertEquals(listOf(launcher.toString(),
                        "-Dide.migration.version=1",
                        "-Dide.migration.reason=migrate",
                        "-Dide.migration.source.product=GO",
                        "C:\\Users\\John Smith\\my project"),
                 migrationLauncherCommand(launcher, arguments))
  }

  @Test
  fun `Linux command with setsid starts with it, and without setsid it does not change`() {
    val command = listOf("/opt/ide/bin/jetbrains", "-Da=b", "/home/me/my project")
    val setsid = Path.of("/usr/bin/setsid")
    assertEquals(listOf(setsid.toString()) + command, linuxDetachedCommand(command, setsid))
    assertEquals(command, linuxDetachedCommand(command, setsid = null))
  }

  @Test
  fun `Linux launcher starts in a new session with no terminal`() {
    assumeTrue(OS.CURRENT == OS.Linux)
    assumeTrue(Files.isExecutable(Path.of("/usr/bin/setsid")) || Files.isExecutable(Path.of("/bin/setsid")), "no setsid")
    val stat = tempDir.resolve("stat.txt")
    val script = "read line < /proc/self/stat; echo \"\$line\" > '${stat}'"
    val process = startMigrationLauncher(listOf("/bin/sh", "-c", script), OS.Linux)!!
    try {
      assertTrue(process.waitFor(30, TimeUnit.SECONDS))
      assertEquals(0, process.exitValue())
    }
    finally {
      process.destroyForcibly()
    }
    val child = sessionAndTerminal(stat.readText())
    // setsid becomes the launcher, so the process is the leader of its own session
    assertEquals(process.pid().toString(), child.first)
    assertNotEquals(sessionAndTerminal(Files.readString(Path.of("/proc/self/stat"))).first, child.first)
    assertEquals("0", child.second)
  }
}

/** The session ID and the terminal of a `/proc/<pid>/stat` text. The fields start after the process name in parentheses. */
private fun sessionAndTerminal(stat: String): Pair<String, String> {
  val fields = stat.substringAfterLast(')').trim().split(' ')
  return fields[3] to fields[4]
}

private val VALID = mapOf(
  "ide.migration.version" to "1",
  "ide.migration.reason" to "migrate",
  "ide.migration.source.product" to "GO",
)

private fun read(properties: Map<String, String>): MigrationLaunchParameters? = readMigrationLaunchParameters(properties::get)

private fun isPropertyArgument(arg: String): Boolean = arg.startsWith("-D") && arg.contains('=')

private class ParsedArguments(val properties: Map<String, String>, val positional: List<String>)

/** The two forms of `Main.preprocessArgs`: a `-D` argument in any position, and only the leading `-D` arguments. */
private val PARSERS: List<(List<String>) -> ParsedArguments> = listOf(
  { rawArgs ->
    val parts = rawArgs.partition(::isPropertyArgument)
    ParsedArguments(toProperties(parts.first), parts.second)
  },
  { rawArgs ->
    val propertyArgs = rawArgs.takeWhile(::isPropertyArgument)
    ParsedArguments(toProperties(propertyArgs), rawArgs.drop(propertyArgs.size))
  },
)

private fun toProperties(propertyArgs: List<String>): Map<String, String> =
  propertyArgs.associate {
    val option = it.removePrefix("-D")
    option.substringBefore('=') to option.substringAfter('=')
  }

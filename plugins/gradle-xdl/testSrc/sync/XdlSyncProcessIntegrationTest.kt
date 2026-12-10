// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Exercises the real process path — `GeneralCommandLine`, argument order, exit codes, stdout and stderr — by
 * standing in a script where `xdl-gradle-sync` would be.
 *
 * This is the contract that matters: the CLI is invoked as `xdl-gradle-sync sync <build-dir>` with the build
 * root as an explicit argument. Passing the wrong directory is the documented cause of `'settings' is not a
 * valid root` on a script that is actually correct, so the assertion on the recorded argv is the point of
 * the test, not incidental to it.
 */
@TestApplication
class XdlSyncProcessIntegrationTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  private lateinit var tmp: Path
  private lateinit var buildRoot: Path
  private lateinit var toolkitBin: Path
  private lateinit var argvLog: Path

  @BeforeEach
  fun setUp() {
    // The light project — and therefore the sync service and its settings — is shared across test classes.
    XdlSettings.getInstance(project).resetForTests()
    XdlSyncService.getInstance(project).resetForTests()
    tmp = Files.createTempDirectory("xdl-cli-test")
    buildRoot = tmp.resolve("my-app").createDirectories()
    buildRoot.resolve("settings.gradle.xdl").writeText("settings { include [\"app\"] }")
    toolkitBin = tmp.resolve("toolkit/bin").createDirectories()
    argvLog = tmp.resolve("argv.txt")
    XdlSettings.getInstance(project).toolkitHome = tmp.resolve("toolkit").toString()
  }

  private fun service() = XdlSyncService.getInstance(project)

  private fun <T> offEdt(block: () -> T): T {
    var result: Result<T>? = null
    ApplicationManager.getApplication().executeOnPooledThread { result = runCatching(block) }
      .get(120, TimeUnit.SECONDS)
    return result!!.getOrThrow()
  }

  /** Installs a stand-in CLI that records its argv, then behaves as instructed. */
  private fun installFakeCli(succeed: Boolean) {
    val name = if (SystemInfo.isWindows) "xdl-gradle-sync.bat" else "xdl-gradle-sync"
    val script = toolkitBin.resolve(name)
    val body = if (SystemInfo.isWindows) windowsScript(succeed) else unixScript(succeed)
    script.writeText(body)
    script.toFile().setExecutable(true)
  }

  private fun unixScript(succeed: Boolean): String = buildString {
    appendLine("#!/bin/sh")
    appendLine("printf '%s\\n' \"\$@\" > '${argvLog.toUnix()}'")
    if (succeed) {
      appendLine("mkdir -p \"\$2/.gradle/xdl/lsp\"")
      appendLine("echo 0123456789abcdef > \"\$2/.gradle/xdl/lsp/multiverse-v1.manifest\"")
      appendLine("echo \"wrote \$2/.gradle/xdl/lsp/multiverse-v1.manifest (2 universes across 1 builds)\"")
      appendLine("exit 0")
    }
    else {
      appendLine("echo 'xdl-gradle-sync: could not connect to the build' 1>&2")
      appendLine("echo '  caused by: settings file uses an unsupported plugin' 1>&2")
      appendLine("exit 1")
    }
  }

  private fun windowsScript(succeed: Boolean): String = buildString {
    appendLine("@echo off")
    appendLine("> \"${argvLog}\" echo %1")
    appendLine(">> \"${argvLog}\" echo %2")
    if (succeed) {
      appendLine("mkdir \"%~2\\.gradle\\xdl\\lsp\" 2>nul")
      appendLine("> \"%~2\\.gradle\\xdl\\lsp\\multiverse-v1.manifest\" echo 0123456789abcdef")
      appendLine("echo wrote multiverse-v1.manifest (2 universes across 1 builds)")
      appendLine("exit /b 0")
    }
    else {
      appendLine("1>&2 echo xdl-gradle-sync: could not connect to the build")
      appendLine("1>&2 echo   caused by: settings file uses an unsupported plugin")
      appendLine("exit /b 1")
    }
  }

  private fun Path.toUnix(): String = toString().replace('\\', '/')

  @Test
  fun `test the CLI is invoked as sync with the build root and writes a manifest`() {
    installFakeCli(succeed = true)

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.GRADLE_IMPORT) }

    assertTrue(result is XdlSyncResult.Success, "expected success but got $result")

    assertTrue(argvLog.exists(), "the stand-in CLI was never executed")
    val argv = argvLog.readText().lines().map { it.trim() }.filter { it.isNotEmpty() }
    assertEquals("sync", argv[0], "first argument must be the 'sync' verb")
    assertEquals(
      buildRoot.toString().trimEnd('\\', '/'),
      argv[1].trim('"').trimEnd('\\', '/'),
      "second argument must be the build root, never a subproject",
    )

    // The manifest the CLI wrote must now be visible to the layout reader.
    assertTrue(XdlBuildLayout.hasManifest(buildRoot))
    assertEquals(1, XdlBuildLayout.latestManifestGeneration(buildRoot))
    assertFalse(service().isStale(buildRoot))
  }

  @Test
  fun `test the success summary from stdout is carried through`() {
    installFakeCli(succeed = true)

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    val success = result as XdlSyncResult.Success
    assertTrue(success.summary.contains("multiverse-v1.manifest"),
               "summary should carry the CLI's own line: ${success.summary}")
  }

  @Test
  fun `test a failing CLI surfaces every cause line`() {
    installFakeCli(succeed = false)

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    val failed = result as XdlSyncResult.Failed
    // The real cause is usually not on line one, so both lines must survive.
    assertEquals(2, failed.messages.size)
    assertTrue(failed.messages[0].contains("could not connect to the build"))
    assertTrue(failed.messages[1].contains("unsupported plugin"))
    // The `xdl-gradle-sync:` prefix is noise once the message is in an IDE notification.
    assertFalse(failed.messages[0].startsWith("xdl-gradle-sync:"))

    assertFalse(XdlBuildLayout.hasManifest(buildRoot))
    assertTrue(service().isStale(buildRoot))
  }

  @Test
  fun `test a second sync picks up the newer generation`() {
    installFakeCli(succeed = true)
    offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }
    assertEquals(1, XdlBuildLayout.latestManifestGeneration(buildRoot))

    // Simulate the CLI advancing a generation, as it does on every sync.
    XdlBuildLayout.lspDir(buildRoot).resolve(XdlBuildLayout.manifestFileName(2)).writeText("feedfacecafe\n")

    assertEquals(2, XdlBuildLayout.latestManifestGeneration(buildRoot))
  }
}

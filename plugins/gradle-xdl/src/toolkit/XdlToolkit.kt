// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.toolkit

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessOutput
import com.intellij.openapi.util.SystemInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.nio.file.Files
import java.nio.file.Path

/**
 * Locates the XDL developer toolkit executables.
 *
 * The toolkit is distributed as a zip the user unpacks themselves; its `bin/` directory holds `xdl-lsp`,
 * `xdl-lsp-client`, `xdl-gradle-sync`, and `xdl-fmt` (each with a `.bat` sibling on Windows).
 * Resolution order for each executable:
 *
 *  1. an explicit toolkit home configured in settings (`<home>/bin/<name>`),
 *  2. the IDE's inherited `PATH`.
 *
 * The `PATH` fallback is the documented install route, but it is also the most common failure mode: an IDE
 * launched from a desktop shell often does not inherit the user's shell `PATH`. That is why an explicit home
 * takes precedence and why [XdlToolkitPaths.problem] can explain a miss.
 */
object XdlToolkit {
  const val LSP_EXECUTABLE: String = "xdl-lsp"
  const val LSP_CLIENT_EXECUTABLE: String = "xdl-lsp-client"
  const val GRADLE_SYNC_EXECUTABLE: String = "xdl-gradle-sync"
  const val FORMATTER_EXECUTABLE: String = "xdl-fmt"

  private const val JAVA_HOME = "JAVA_HOME"

  /**
   * Builds the command line that starts a toolkit launcher.
   *
   * Every launcher is a script that starts a JVM, and it finds that JVM through `JAVA_HOME`. An IDE that
   * starts from a desktop shell often inherits no `JAVA_HOME`, so the launcher stops before it does any work.
   * The IDE always knows its own runtime, and that runtime runs the toolkit.
   *
   * A launcher that has no execute permission starts through `sh`. The toolkit comes as a zip, and a zip does
   * not always keep the permission. Windows has no execute permission, and the `.bat` launcher starts directly.
   */
  fun createLauncherCommandLine(launcher: Path, workingDirectory: Path, vararg arguments: String): GeneralCommandLine {
    val commandLine = if (!SystemInfo.isWindows && !Files.isExecutable(launcher)) {
      GeneralCommandLine("sh", launcher.toString())
    }
    else {
      GeneralCommandLine(launcher.toString())
    }
    return commandLine
      .withParameters(*arguments)
      .withWorkingDirectory(workingDirectory)
      .withEnvironment(JAVA_HOME, System.getProperty("java.home"))
  }

  /**
   * Starts a toolkit launcher and waits for it, up to [timeoutMs].
   *
   * [CapturingProcessHandler.runProcess] blocks and ignores both a thread interrupt and cancellation. A schema
   * sync is a whole Gradle configuration pass, so a cancelled progress or a closed project used to leave that
   * pass alive until the timeout.
   *
   * The wait runs in a child coroutine. `await` reacts to cancellation at once, and the `finally` block then
   * destroys the process. The destroy is also what lets the blocked child end.
   */
  suspend fun runLauncher(commandLine: GeneralCommandLine, timeoutMs: Int): ProcessOutput = coroutineScope {
    val handler = CapturingProcessHandler(commandLine)
    val output = async(Dispatchers.IO) { handler.runProcess(timeoutMs, true) }
    try {
      output.await()
    }
    finally {
      if (!handler.isProcessTerminated) {
        handler.destroyProcess()
      }
    }
  }

  /**
   * Resolves [name] against an optional [toolkitHome], then against `PATH`.
   * Returns `null` when the executable cannot be found.
   */
  fun findExecutable(name: String, toolkitHome: String?): Path? {
    resolveInToolkitHome(name, toolkitHome)?.let { return it }
    return PathEnvironmentVariableUtil.findInPath(platformExecutableName(name))?.toPath()
  }

  /**
   * Looks up [name] under an explicit toolkit home. Accepts either the toolkit root (which contains `bin/`)
   * or the `bin/` directory itself, since users reasonably point at either.
   */
  fun resolveInToolkitHome(name: String, toolkitHome: String?): Path? {
    val home = toolkitHome?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val root = runCatching { Path.of(home) }.getOrNull() ?: return null
    val executable = platformExecutableName(name)
    return sequenceOf(root.resolve("bin").resolve(executable), root.resolve(executable))
      .firstOrNull { Files.isRegularFile(it) }
  }

  fun platformExecutableName(name: String): String = if (SystemInfo.isWindows) "$name.bat" else name

  /**
   * Resolves everything the plugin needs in one shot so callers can report a single, actionable problem
   * instead of failing one executable at a time.
   */
  fun resolvePaths(toolkitHome: String?): XdlToolkitPaths {
    val lsp = findExecutable(LSP_EXECUTABLE, toolkitHome)
    val sync = findExecutable(GRADLE_SYNC_EXECUTABLE, toolkitHome)
    return XdlToolkitPaths(lsp = lsp, gradleSync = sync, toolkitHome = toolkitHome)
  }
}

data class XdlToolkitPaths(
  val lsp: Path?,
  val gradleSync: Path?,
  val toolkitHome: String?,
) {
  val isLanguageServerAvailable: Boolean get() = lsp != null
  val isGradleSyncAvailable: Boolean get() = gradleSync != null

  /** A human-readable reason the toolkit is unusable, or `null` when everything needed was found. */
  val problem: XdlToolkitProblem?
    get() = when {
      lsp == null && gradleSync == null ->
        if (toolkitHome.isNullOrBlank()) XdlToolkitProblem.NOT_ON_PATH else XdlToolkitProblem.BAD_TOOLKIT_HOME
      lsp == null -> XdlToolkitProblem.LSP_MISSING
      gradleSync == null -> XdlToolkitProblem.GRADLE_SYNC_MISSING
      else -> null
    }
}

enum class XdlToolkitProblem {
  /** Neither executable found and no explicit home configured. */
  NOT_ON_PATH,

  /** An explicit home is configured but does not contain the executables. */
  BAD_TOOLKIT_HOME,
  LSP_MISSING,
  GRADLE_SYNC_MISSING,
}

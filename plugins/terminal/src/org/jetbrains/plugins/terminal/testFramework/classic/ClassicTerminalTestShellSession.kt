// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.testFramework.classic

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.utils.EelProjectUtils
import com.intellij.terminal.JBTerminalWidget
import com.intellij.terminal.pty.PtyProcessTtyConnector
import com.jediterm.core.util.TermSize
import com.pty4j.windows.conpty.WinConPtyProcess
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.shellStartupOptions
import java.io.IOException
import java.nio.file.Path
import java.util.function.BooleanSupplier

/**
 * Use this class for testing Classic Terminal scenarios.
 *
 * It starts the terminal session with the provided shell command and attaches it to the [ShellTerminalWidget].
 * Allowing executing commands and checking the output state.
 */
@ApiStatus.Experimental
class ClassicTerminalTestShellSession(
  shellCommand: List<String>?,
  val widget: ShellTerminalWidget,
  workingDirectory: Path?,
) {

  constructor(shellCommand: List<String>?, widget: ShellTerminalWidget) : this(shellCommand, widget, null)

  constructor(project: Project, parentDisposable: Disposable) : this(
    null,
    ShellTerminalWidget(project, JBTerminalSystemSettingsProvider(), parentDisposable),
    null,
  )

  private val watcher: ClassicTerminalTestBufferWatcher = ClassicTerminalTestBufferWatcher(widget.terminalTextBuffer, widget.terminal)

  init {
    start(shellCommand, widget, workingDirectory)
  }

  @Throws(IOException::class)
  fun executeCommand(shellCommand: String) {
    widget.executeCommand(shellCommand)
  }

  fun awaitScreenLinesEndWith(expectedScreenLines: List<String>, timeoutMillis: Int) {
    watcher.awaitScreenLinesEndWith(expectedScreenLines, timeoutMillis.toLong())
  }

  fun awaitScreenLinesAre(expectedScreenLines: List<String>, timeoutMillis: Int) {
    watcher.awaitScreenLinesAre(expectedScreenLines, timeoutMillis.toLong())
  }

  fun awaitBufferCondition(condition: BooleanSupplier, timeoutMillis: Int) {
    watcher.awaitBuffer(condition, timeoutMillis.toLong())
  }

  val screenLines: String
    get() = watcher.screenLines

  companion object {
    private fun start(shellCommand: List<String>?, terminalWidget: JBTerminalWidget, customWorkingDirectory: Path?) {
      val runner = LocalTerminalDirectRunner.createTerminalRunner(terminalWidget.project)
      val initialTermSize = TermSize(80, 50)
      val deleteWorkingDirectoryOnDispose = customWorkingDirectory == null
      val workingDirectory = customWorkingDirectory
                             ?: EelProjectUtils.createTemporaryDirectory(terminalWidget.project, "intellij-terminal-working-dir")
      val baseOptions = shellStartupOptions(terminalWidget.project.basePath) {
        it.shellCommand = shellCommand
        it.initialTermSize = initialTermSize
        it.workingDirectory = workingDirectory.toString()
      }
      val configuredOptions = runner.configureStartupOptions(baseOptions)
      val connector = runner.createTtyConnector(configuredOptions)
      val process = (connector as PtyProcessTtyConnector).process
      terminalWidget.asNewWidget().connectToTty(connector, initialTermSize)

      Disposer.register(terminalWidget) {
        try {
          connector.close()
        }
        catch (t: Throwable) {
          logger<ClassicTerminalTestShellSession>().error("Error closing TtyConnector", t)
        }
        if (deleteWorkingDirectoryOnDispose) {
          NioFiles.deleteRecursively(workingDirectory)
        }
      }

      val targetDescriptor = configuredOptions.eelDescriptorNotNull
      if (targetDescriptor == LocalEelDescriptor && targetDescriptor.osFamily.isWindows) {
        val msg = "On Windows, the bundled ConPTY in required for test stability"
        if (process !is WinConPtyProcess) {
          throw IllegalStateException(msg + ", but got " + process::class.java)
        }
        if (!process.isBundledConPtyLibrary) {
          throw IllegalStateException(msg)
        }
      }
    }
  }

}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.util.annotations.paths.NioPath
import com.intellij.terminal.ui.TerminalWidget
import com.intellij.util.containers.CollectionFactory
import com.jediterm.core.util.TermSize
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.runner.InitialShellCommand
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.startup.ShellExecCommandImpl
import org.jetbrains.plugins.terminal.startup.ShellExecOptions
import org.jetbrains.plugins.terminal.startup.ShellExecOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.util.ShellIntegration
import java.nio.file.Path
import kotlin.io.path.pathString

class ShellStartupOptions private constructor(builder: Builder) {
  val workingDirectory: @NioPath String? = builder.workingDirectory
  private val finalWorkingDirectoryEelPath: EelPath? = builder.getFinalWorkingDirectoryEelPath()
  val shellCommand: List<String>? = builder.shellCommand
  @ApiStatus.Internal
  val initialShellCommand: InitialShellCommand? = builder.initialShellCommand
  val processType: TerminalProcessType = builder.processType
  val commandHistoryFileProvider: (() -> Path?)? = builder.commandHistoryFileProvider
  val initialTermSize: TermSize? = builder.initialTermSize

  @ApiStatus.Internal
  val initialCellPixelSize: CellPixelSizeDto? = builder.initialCellPixelSize

  val widget: TerminalWidget? = builder.widget
  val shellIntegration: ShellIntegration? = builder.shellIntegration
  val envVariables: Map<String, String> = builder.envVariables

  /**
   * The names of the variables that the terminal removes from the parent environment. The removal happens before the terminal
   * adds [envVariables] and the user-defined variables of the terminal settings, so those still apply.
   */
  @ApiStatus.Internal
  val removedEnvVariables: Set<String> = builder.removedEnvVariables

  @ApiStatus.Internal
  val emulatorType: TerminalEmulatorType? = builder.emulatorType

  /**
   * The id of the persistent session of this start.
   * If set to `null`: the frontend starts the process through Eel.
   * If not null: the backend owns the process. The start attaches to the existing session with this id, or starts it.
   */
  @ApiStatus.Internal
  val persistentSessionId: TerminalPersistentSessionId? = builder.persistentSessionId

  internal val startupMoment: TerminalStartupMoment? = builder.startupMoment

  @get:ApiStatus.Internal
  val eelDescriptorNotNull: EelDescriptor
    get() = workingDirectoryEelPathNotNull.descriptor

  @get:ApiStatus.Internal
  val workingDirectoryEelPathNotNull: EelPath
    get() = checkNotNull(finalWorkingDirectoryEelPath) {
      "Working directory has not been finalized by `setFinalWorkingDirectoryEelPath`."
    }

  fun builder(): Builder {
    return Builder(
      workingDirectory,
      finalWorkingDirectoryEelPath,
      shellCommand,
      initialShellCommand,
      processType,
      commandHistoryFileProvider,
      initialTermSize,
      initialCellPixelSize,
      widget,
      shellIntegration,
      envVariables,
      startupMoment,
      this@ShellStartupOptions.emulatorType,
      removedEnvVariables,
      persistentSessionId,
    )
  }

  override fun toString(): String {
    return "workingDirectory=$workingDirectory" +
           ", shellCommand=$shellCommand" +
           ", commandHistoryFileProvider=${commandHistoryFileProvider != null}" +
           ", initialTermSize=[$initialTermSize]" +
           ", initialCellPixelSize=$initialCellPixelSize" +
           ", shellIntegration=$shellIntegration" +
           ", envVariables=$envVariables" +
           ", removedEnvVariables=$removedEnvVariables" +
           ", processType=$processType" +
           ", widget=${widget != null}" +
           ", emulatorType=$emulatorType" +
           ", persistentSessionId=$persistentSessionId"
  }

  @ApiStatus.Internal
  @Throws(IllegalArgumentException::class)
  fun toExecOptions(): ShellExecOptions {
    return ShellExecOptionsImpl(
      ShellExecCommandImpl(checkNotNull(shellCommand) { "Shell command is null" }),
      workingDirectoryEelPathNotNull,
      envVariables
    )
  }

  class Builder internal constructor(
    private var workingDirectoryField: @NioPath String?,
    private var finalWorkingDirectoryEelPath: EelPath?,
    var shellCommand: List<String>?,
    var initialShellCommand: InitialShellCommand?,
    var processType: TerminalProcessType = TerminalProcessType.SHELL,
    var commandHistoryFileProvider: (() -> Path?)?,
    var initialTermSize: TermSize?,
    @get:ApiStatus.Internal
    var initialCellPixelSize: CellPixelSizeDto?,
    var widget: TerminalWidget?,
    var shellIntegration: ShellIntegration? = null,
    var envVariables: Map<String, String> = emptyMap(),
    internal var startupMoment: TerminalStartupMoment? = null,
    @get:ApiStatus.Internal
    var emulatorType: TerminalEmulatorType? = null,
    @get:ApiStatus.Internal
    var removedEnvVariables: Set<String> = emptySet(),
    @get:ApiStatus.Internal
    var persistentSessionId: TerminalPersistentSessionId? = null,
  ) {

    var workingDirectory: @NioPath String?
      get() = workingDirectoryField
      set(value) {
        if (finalWorkingDirectoryEelPath != null) {
          throw IllegalStateException("Cannot set workingDirectory: working directory has been finalized")
        }
        workingDirectoryField = value
      }

    internal fun getFinalWorkingDirectoryEelPath(): EelPath? = finalWorkingDirectoryEelPath

    fun setFinalWorkingDirectoryEelPath(finalWorkingDirectoryEelPath: EelPath): Builder = also {
      if (this.finalWorkingDirectoryEelPath != null) {
        throw IllegalStateException("Working directory has already been finalized and cannot be changed")
      }
      this.workingDirectory = finalWorkingDirectoryEelPath.asNioPath().pathString
      this.finalWorkingDirectoryEelPath = finalWorkingDirectoryEelPath
    }

    constructor() : this(null, null, null, null, TerminalProcessType.SHELL, null, null, null, null)

    fun workingDirectory(workingDirectory: @NioPath String?) = also { this.workingDirectory = workingDirectory }
    fun shellCommand(shellCommand: List<String>?) = also { this.shellCommand = shellCommand }
    fun envVariables(envs: Map<String, String>) = also { this.envVariables = envs }

    @ApiStatus.Internal
    fun removedEnvVariables(names: Set<String>): Builder = also { this.removedEnvVariables = names }

    fun processType(processType: TerminalProcessType) = also { this.processType = processType }
    fun commandHistoryFileProvider(commandHistoryFileProvider: (() -> Path?)?) =
      also { this.commandHistoryFileProvider = commandHistoryFileProvider }

    fun initialTermSize(initialTermSize: TermSize?) = also { this.initialTermSize = initialTermSize }

    @ApiStatus.Internal
    fun initialCellPixelSize(initialCellPixelSize: CellPixelSizeDto?): Builder = also { this.initialCellPixelSize = initialCellPixelSize }

    fun widget(widget: TerminalWidget?) = also { this.widget = widget }
    fun shellIntegration(shellIntegration: ShellIntegration?) = also { this.shellIntegration = shellIntegration }

    @JvmName("startupMoment")
    internal fun startupMoment(startupMoment: TerminalStartupMoment?) = also { this.startupMoment = startupMoment }

    @ApiStatus.Internal
    fun emulatorType(emulatorType: TerminalEmulatorType?): Builder = also { this.emulatorType = emulatorType }

    @ApiStatus.Internal
    fun persistentSessionId(persistentSessionId: TerminalPersistentSessionId?): Builder =
      also { this.persistentSessionId = persistentSessionId }

    fun modify(modifier: (Builder) -> Unit): Builder = also {
      modifier(this)
    }

    fun build() = ShellStartupOptions(this)

    override fun toString(): String = build().toString()
  }
}

@JvmOverloads
fun shellStartupOptions(workingDirectory: @NioPath String?, modifier: ((ShellStartupOptions.Builder) -> Unit)? = null): ShellStartupOptions {
  return ShellStartupOptions.Builder().workingDirectory(workingDirectory).modify(modifier ?: {}).build()
}

@JvmOverloads
fun createEnvVariablesMap(osFamily: EelOsFamily, content: Map<String, String> = emptyMap()): MutableMap<String, String> {
  return if (osFamily.isWindows) CollectionFactory.createCaseInsensitiveStringMap(content) else HashMap(content)
}
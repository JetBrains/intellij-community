// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.terminal

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.wsl.WslPath
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PathMacroManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.text.Strings
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelResult.Error
import com.intellij.platform.eel.EelResult.Ok
import com.intellij.platform.eel.fs.EelFileInfo
import com.intellij.platform.eel.fs.stat
import com.intellij.platform.eel.isMac
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.getRemoteProjectBaseNioPath
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.util.PathUtil
import com.intellij.util.text.nullize
import com.intellij.util.xmlb.annotations.Property
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.settings.TerminalLocalOptions
import org.jetbrains.plugins.terminal.settings.impl.TerminalProjectOptionsMigration
import org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.reflect.KMutableProperty0
import kotlin.reflect.KProperty

@Service(Service.Level.PROJECT)
@State(name = TerminalProjectOptionsProvider.COMPONENT_NAME, storages = [(Storage(StoragePathMacros.WORKSPACE_FILE))])
class TerminalProjectOptionsProvider(
  val project: Project,
  coroutineScope: CoroutineScope,
) : PersistentStateComponent<TerminalProjectOptionsProvider.State> {

  private val state = State()

  private val defaultStartingDirectoryFuture: CompletableFuture<String?> = coroutineScope.future(Dispatchers.IO) {
    callWorkingDirectoryCustomizers(project)
    ?: callDeprecatedWorkingDirectoryCustomizers(project)
    ?: PathUtil.toSystemDependentName(getDefaultWorkingDirectory())
  }

  override fun getState(): State {
    return state
  }

  override fun loadState(newState: State) {
    state.startingDirectory = newState.startingDirectory
    state.shellPath = newState.shellPath
    state.envDataOptions = newState.envDataOptions

    val backendState = TerminalProjectOptionsMigration.getInstance(project).getBackendStateOnce()
    if (backendState != null) {
      state.startingDirectory = backendState.startingDirectory
      state.shellPath = backendState.shellPath
      state.envDataOptions = backendState.envDataOptions
    }
  }

  override fun noStateLoaded() {
    loadState(State())
  }

  fun getEnvData(): EnvironmentVariablesData {
    return state.envDataOptions.get()
  }

  fun setEnvData(envData: EnvironmentVariablesData) {
    state.envDataOptions.set(envData)
  }

  /**
   * Returns [getEnvData] prepared for launching a process: values are expanded with [PathMacroManager],
   * and for untrusted projects user-defined variables are dropped (IJPL-111912)
   * while [EnvironmentVariablesData.isPassParentEnvs] is preserved.
   */
  @ApiStatus.Internal
  fun getEffectiveEnvData(): EnvironmentVariablesData {
    val envData = getEnvData()
    if (envData.envs.isEmpty()) return envData
    // user-defined envs are passed for trusted projects only (IJPL-111912)
    if (!TrustedProjects.isProjectTrusted(project)) return envData.with(emptyMap())
    val macroManager = PathMacroManager.getInstance(project)
    return envData.with(envData.envs.mapValues { (_, value) -> macroManager.expandPath(value) })
  }

  class State {
    var startingDirectory: String? = null
    var shellPath: String? = null
    @get:Property(surroundWithTag = false, flat = true)
    var envDataOptions: EnvironmentVariablesDataOptions = EnvironmentVariablesDataOptions()
  }

  var startingDirectory: String? by ValueWithDefault(state::startingDirectory) { defaultStartingDirectory }

  /**
   * The value is computed once, in the background, when the service is created.
   * The getter blocks the calling thread only if the computation is still running.
   */
  val defaultStartingDirectory: String?
    get() {
      try {
        return defaultStartingDirectoryFuture.get()
      }
      catch (e: ExecutionException) {
        throw e.cause ?: e
      }
    }

  private fun callWorkingDirectoryCustomizers(project: Project): String? {
    for (customizer in TerminalWorkingDirectoryCustomizer.EP_NAME.extensionList) {
      try {
        val dir = customizer.getDefaultStartWorkingDirectory(project)
        if (dir != null) {
          return dir.toString()
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(PluginException.createByClass(
          "Exception during getting start directory by ${customizer::class.java}",
          e,
          customizer::class.java
        ))
      }
    }
    return null
  }

  private fun callDeprecatedWorkingDirectoryCustomizers(project: Project): String? {
    @Suppress("DEPRECATION")
    for (customizer in LocalTerminalCustomizer.EP_NAME.extensionList) {
      try {
        val directory = customizer.getDefaultFolder(project)
        if (directory != null) {
          return PathUtil.toSystemDependentName(directory)
        }
      }
      catch (e: Exception) {
        LOG.error("Exception during getting default folder", e)
      }
    }
    return null
  }

  private fun getDefaultWorkingDirectory(): String? {
    return if (ApplicationManager.getApplication().isUnitTestMode) {
      // Use just `guessProjectDir` in unit tests because in this case it is "temp:///src"
      // and `EelPath.parse` call in `getRemoteProjectBaseNioPath` will fail for this path on Windows.
      project.guessProjectDir()?.canonicalPath
    }
    else {
      // Can't just use `guessProjectDir` because in RD case it would return a path to the fake thin client project.
      // While we need a true "MultiRoutingFileSystem" path that points to the remote project path.
      project.getRemoteProjectBaseNioPath()?.toCanonicalPath()
    }
  }

  var shellPath: String
    get() {
      return runBlockingMaybeCancellable {
        shellPathWithoutDefault ?: defaultShellPath()
      }
    }
    set(value) {
      return runBlockingMaybeCancellable {
        shellPathWithoutDefault = Strings.nullize(value, defaultShellPath())
      }
    }

  @get:ApiStatus.Internal
  @set:ApiStatus.Internal
  var shellPathWithoutDefault: String?
    get() {
      val workingDirectory = startingDirectory
      val shellPath = when {
        isProjectLevelShellPath(workingDirectory) && TrustedProjects.isProjectTrusted(project) -> state.shellPath
        else -> TerminalLocalOptions.getInstance().shellPath
      }
      return shellPath.nullize(nullizeSpaces = true)
    }
    set(value) {
      val valueToStore = value.nullize(nullizeSpaces = true)
      val workingDirectory = startingDirectory
      if (isProjectLevelShellPath(workingDirectory)) {
        state.shellPath = valueToStore
      }
      else {
        TerminalLocalOptions.getInstance().shellPath = valueToStore
      }
    }

  private fun isProjectLevelShellPath(workingDirectory: String?): Boolean {
    val eelDescriptor = toEelDescriptor(workingDirectory)
    return eelDescriptor !== LocalEelDescriptor
  }

  private fun toEelDescriptor(workingDirectory: String?): EelDescriptor {
    val path = workingDirectory?.let {
      NioFiles.toPath(it)
    }
    return path?.getEelDescriptor() ?: LocalEelDescriptor
  }

  suspend fun defaultShellPath(): String = findDefaultShellPath { startingDirectory }

  private suspend fun findDefaultShellPath(workingDirectory: () -> String?): String {
    if (shouldUseEelApi()) {
      return findDefaultShellPath(toEelDescriptor(workingDirectory()))
    }
    if (SystemInfo.isWindows) {
      val wslDistributionName = findWslDistributionName(workingDirectory())
      if (wslDistributionName != null) {
        return "wsl.exe --distribution $wslDistributionName"
      }
    }
    val shell = System.getenv("SHELL")?.let { NioFiles.toPath(it) }
    if (shell != null && Files.exists(shell)) {
      return shell.toString()
    }
    if (SystemInfo.isUnix) {
      val bashPath = NioFiles.toPath("/bin/bash")
      if (bashPath != null && Files.exists(bashPath)) {
        return bashPath.toString()
      }
      return "/bin/sh"
    }
    return "powershell.exe"
  }

  private fun findWslDistributionName(directory: String?): String? {
    return if (directory == null) null else WslPath.parseWindowsUncPath(directory)?.distributionId
  }

  private suspend fun findDefaultShellPath(eelDescriptor: EelDescriptor): String {
    if (eelDescriptor.osFamily.isWindows) {
      return "powershell.exe"
    }
    val eelApi = eelDescriptor.toEelApi()
    val envs = eelApi.fetchMinimalEnvironmentVariables()
    val candidates = listOfNotNull(
      envs["SHELL"],
      "/bin/zsh".takeIf { eelApi.platform.isMac },
      "/bin/bash"
    ).distinct()
    return candidates.firstOrNull { isFile(it, eelApi) } ?: "/bin/sh"
  }

  /**
   * Tests whether a file is a regular file, symlinks are followed.
   * Similar to `Files.isRegularFile(Path.of(absoluteFilePath))`.
   */
  private suspend fun isFile(absoluteFilePath: String, eelApi: EelApi): Boolean {
    val path = try {
      EelPath.parse(absoluteFilePath, eelApi.descriptor)
    }
    catch (_: EelPathException) {
      return false
    }
    return when (val result = eelApi.fs.stat(path).resolveAndFollow().eelIt()) {
      is Ok -> result.value.type is EelFileInfo.Type.Regular
      is Error -> false
    }
  }

  companion object {
    private val LOG = Logger.getInstance(TerminalProjectOptionsProvider::class.java)

    internal const val COMPONENT_NAME: String = "TerminalProjectNonSharedOptionsProvider"

    @JvmStatic
    fun getInstance(project: Project): TerminalProjectOptionsProvider {
      return project.getService(TerminalProjectOptionsProvider::class.java)
    }
  }

}

class ValueWithDefault<T : String?>(val prop: KMutableProperty0<T?>, val default: () -> T) {
  operator fun getValue(thisRef: Any?, property: KProperty<*>): T {
    val value : T? = prop.get()
    return if (value !== null) value else default()
  }

  operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
    prop.set(if (value == default() || value.isNullOrEmpty()) null else value)
  }
}

// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.console

import com.intellij.execution.target.TargetEnvironment
import com.intellij.execution.target.value.TargetEnvironmentFunction
import com.intellij.execution.target.value.constant
import com.intellij.execution.target.value.getRelativeTargetPath
import com.intellij.execution.target.value.getTargetEnvironmentValueForLocalPath
import com.intellij.execution.target.value.joinToStringFunction
import com.intellij.execution.target.value.targetPath
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.util.PathMapper
import com.intellij.util.SystemProperties
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.targetEnvironmentRequest
import com.intellij.python.sdk.backend.createMapper
import com.jetbrains.python.console.PyConsoleOptions.PyConsoleSettings
import com.jetbrains.python.debugger.PyDebuggerOptionsProvider
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.project.pyProject
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.remote.PyRemotePathMapper
import com.jetbrains.python.run.EnvironmentController
import com.jetbrains.python.run.PlainEnvironmentController
import com.jetbrains.python.run.PythonRunConfiguration
import com.jetbrains.python.run.collectPyProjectPythonPath
import com.jetbrains.python.run.collectPythonPath
import com.jetbrains.python.run.toStringLiteral
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.PythonEnvUtil
import com.jetbrains.python.sdk.destructured
import com.jetbrains.python.sdk.moduleIfExists
import org.jetbrains.annotations.ApiStatus
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.function.Function
import kotlin.io.path.exists

@ApiStatus.Internal
open class PydevConsoleRunnerFactory : PyConsoleRunnerFactoryAsync() {
  @ApiStatus.Experimental
  protected sealed class ConsoleParameters(val project: Project,
                                           val interpreter: PythonInterpreter?,
                                           @ApiStatus.ScheduledForRemoval
                                           @Deprecated("Use `ConstantConsoleParameters.workingDir`")
                                           open val workingDir: String?,
                                           val envs: Map<String, String>,
                                           val consoleType: PyConsoleType,
                                           val settingsProvider: PyConsoleSettings) {
    @ApiStatus.Internal
    var module: Module? = null
  }

  @ApiStatus.Experimental
  protected class ConstantConsoleParameters(project: Project,
                                            interpreter: PythonInterpreter?,
                                            @Suppress("OVERRIDE_DEPRECATION") override val workingDir: String?,
                                            envs: Map<String, String>,
                                            consoleType: PyConsoleType,
                                            settingsProvider: PyConsoleSettings,
                                            val setupFragment: Array<String>)
    : ConsoleParameters(project, interpreter, workingDir, envs, consoleType, settingsProvider)

  @ApiStatus.Experimental
  protected class TargetedConsoleParameters private constructor(project: Project,
                                                                interpreter: PythonInterpreter?,
                                                                workingDir: String?,
                                                                val workingDirFunction: TargetEnvironmentFunction<String>?,
                                                                envs: Map<String, String>,
                                                                consoleType: PyConsoleType,
                                                                settingsProvider: PyConsoleSettings,
                                                                val setupScript: TargetEnvironmentFunction<String>)
    : ConsoleParameters(project, interpreter, workingDir, envs, consoleType, settingsProvider) {
    constructor(project: Project, interpreter: PythonInterpreter?, workingDirFunction: TargetEnvironmentFunction<String>?,
                envs: Map<String, String>, consoleType: PyConsoleType, settingsProvider: PyConsoleSettings,
                setupScript: TargetEnvironmentFunction<String>)
      : this(project, interpreter, null, workingDirFunction, envs, consoleType, settingsProvider, setupScript)
  }

  protected open suspend fun createConsoleParametersAsync(moduleOrProject: ModuleOrProject): ConsoleParameters {
    val (interpreter, target) = findPythonSdkAndModule(moduleOrProject)
    val project = target.project
    val settingsProvider = PyConsoleOptions.getInstance(project).pythonConsoleSettings
    val pathMapper = interpreter?.createMapper(settingsProvider.mappingSettings) ?: PyRemotePathMapper()
    val envs = settingsProvider.envs.toMutableMap()
    putIPythonEnvFlag(project, envs)
    // Both read the module's content and source roots, and this now runs on a background thread rather than on the
    // EDT, which held read access on its own. This read action is what the former runReadActionBlocking around the
    // whole creation stood for.
    val (workingDirFunction, setupScriptFunction) = readAction {
      val workingDir = getWorkingDirFunction(target, pathMapper, settingsProvider)
      workingDir to createSetupScriptFunction(target, interpreter, workingDir, pathMapper, settingsProvider)
    }
    return TargetedConsoleParameters(project, interpreter, workingDirFunction, envs, PyConsoleType.PYTHON, settingsProvider, setupScriptFunction)
      .also { it.module = target.moduleIfExists }
  }

  override suspend fun createConsoleRunnerAsync(project: Project, contextPyProject: PyProject?): PydevConsoleRunner {
    val pyProject = PyConsoleCustomizer.EP_NAME.extensionList.firstNotNullOfOrNull { it.guessConsolePyProject(project, contextPyProject) }
    return when (val consoleParameters = createConsoleParametersAsync(consoleTargetOf(project, pyProject))) {
      is ConstantConsoleParameters -> PydevConsoleRunnerImpl(project, consoleParameters.interpreter, consoleParameters.consoleType,
                                                             consoleParameters.workingDir,
                                                             consoleParameters.envs, consoleParameters.settingsProvider,
                                                             *consoleParameters.setupFragment)
      is TargetedConsoleParameters -> PydevConsoleRunnerImpl(project, consoleParameters.interpreter, consoleParameters.consoleType,
                                                             consoleTabTitle(consoleParameters.module?.asPyProject(),
                                                                             consoleParameters.consoleType.title),
                                                             consoleParameters.workingDirFunction,
                                                             consoleParameters.envs, consoleParameters.settingsProvider,
                                                             consoleParameters.setupScript)
    }
  }

  override suspend fun createConsoleRunnerWithFileAsync(project: Project, config: PythonRunConfiguration): PydevConsoleRunner {
    val consoleParameters = createConsoleParametersAsync(toModuleOrProject(project, config.module))
    val interpreter = config.pythonInterpreter ?: consoleParameters.interpreter
    val consoleEnvs = mutableMapOf<String, String>()
    consoleEnvs.putAll(consoleParameters.envs)
    consoleEnvs.putAll(config.envs)
    return when (consoleParameters) {
      is ConstantConsoleParameters -> PydevConsoleWithFileRunnerImpl(project, interpreter, consoleParameters.consoleType, config.name,
                                                                     config.workingDirectory ?: consoleParameters.workingDir, consoleEnvs,
                                                                     consoleParameters.settingsProvider, config,
                                                                     *consoleParameters.setupFragment)
      is TargetedConsoleParameters -> PydevConsoleWithFileRunnerImpl(project, interpreter, consoleParameters.consoleType, config.name,
                                                                     config.workingDirectory?.let { targetPath(Path.of(it)) }
                                                                     ?: consoleParameters.workingDirFunction, consoleEnvs,
                                                                     consoleParameters.settingsProvider, config,
                                                                     consoleParameters.setupScript)
    }
  }

  companion object {
    fun putIPythonEnvFlag(project: Project, envs: MutableMap<String, String>) {
      putIPythonEnvFlag(project, PlainEnvironmentController(envs))
    }

    @JvmStatic
    fun putIPythonEnvFlag(project: Project, environmentController: EnvironmentController) {
      putIPythonEnvFlag(environmentController, PyConsoleOptions.getInstance(project).isIpythonEnabled)
    }

    /**
     * The Debug Console reads the same variable but keeps its own setting, so the debugger passes the value
     * of [PyConsoleOptions.isDebugConsoleIpythonEnabled] instead.
     */
    @ApiStatus.Internal
    @JvmStatic
    fun putDebugConsoleIPythonEnvFlag(project: Project, environmentController: EnvironmentController) {
      putIPythonEnvFlag(environmentController, PyDebuggerOptionsProvider.getInstance(project).isDebugConsoleIpythonEnabled)
    }

    private fun putIPythonEnvFlag(environmentController: EnvironmentController, enabled: Boolean) {
      environmentController.putFixedValue(PythonEnvUtil.IPYTHONENABLE, if (enabled) "True" else "False")
    }

    fun getWorkingDir(moduleOrProject: ModuleOrProject, pathMapper: PathMapper, settingsProvider: PyConsoleSettings): String {
      var workingDir = getWorkingDirFromSettings(moduleOrProject,  settingsProvider)
      workingDir = pathMapper.convertToRemote(workingDir)
      return workingDir
    }

    fun getWorkingDirFunction(moduleOrProject: ModuleOrProject,
                              pathMapper: PathMapper,
                              settingsProvider: PyConsoleSettings): TargetEnvironmentFunction<String>? {
      val workingDir = getWorkingDirFromSettings(moduleOrProject, settingsProvider)
      if (pathMapper.canReplaceLocal(workingDir)) {
        return constant(pathMapper.convertToRemote(workingDir))
      }

      var path: Path? = null
      try {
        path = workingDir.let { Path.of(it) }
      }
      catch (e: InvalidPathException) {
        thisLogger().warn(e)
      }
      if (path != null && !path.exists()) {
        thisLogger().warn("Can't find $path")
        path = null
      }
      return path?.let { targetPath(it) } ?: if (workingDir.isNotBlank()) constant(workingDir) else null
    }

    private fun getWorkingDirFromSettings(moduleOrProject: ModuleOrProject, settingsProvider: PyConsoleSettings): String {
      val workingDirectoryInSettings = settingsProvider.workingDirectory
      if (workingDirectoryInSettings.isNotEmpty()) {
        return workingDirectoryInSettings
      }
      if (moduleOrProject is ModuleOrProject.PyProjectWithoutModule) {
        return moduleOrProject.pyProject.baseDir.toString()
      }
      val moduleContentRoot = moduleOrProject.moduleIfExists?.pyProject?.contentRoots?.firstOrNull()
      if (moduleContentRoot != null) {
        return moduleContentRoot.path
      }
      val projectRoots = ProjectRootManager.getInstance(moduleOrProject.project).contentRoots
      for (root in projectRoots) {
        if (root.isInLocalFileSystem) {
          // we can't start Python Console in remote folder without additional connection configurations
          return root.path
        }
      }
      return SystemProperties.getUserHome()
    }

    private fun makeStartWithEmptyLine(line: String): String {
      if (line.startsWith("\n") || line.isBlank()) return line
      return "\n" + line
    }

    private fun createSetupScriptFunction(moduleOrProject: ModuleOrProject,
                                          interpreter: PythonInterpreter?,
                                          workingDir: TargetEnvironmentFunction<String>?,
                                          pathMapper: PyRemotePathMapper?,
                                          settingsProvider: PyConsoleSettings): TargetEnvironmentFunction<String> {
      val customStartScript = makeStartWithEmptyLine(settingsProvider.myCustomStartScript)
      val (project, module) = moduleOrProject.destructured
      val addContentRoots = settingsProvider.shouldAddContentRoots()
      val addSourceRoots = settingsProvider.shouldAddSourceRoots()
      val pythonPath = when (moduleOrProject) {
        is ModuleOrProject.PyProjectWithoutModule ->
          collectPyProjectPythonPath(project, moduleOrProject.pyProject, interpreter, pathMapper, addContentRoots, addSourceRoots)
        is ModuleOrProject.ModuleAndProject, is ModuleOrProject.ProjectOnly ->
          collectPythonPath(project, module, interpreter, pathMapper, addContentRoots, addSourceRoots)
      }
      val pythonPathFuns = pythonPath.toMutableSet()
      return constructPyPathAndWorkingDirCommand(pythonPathFuns, workingDir, customStartScript)
    }

    fun createSetupScriptWithHelpersAndProjectRoot(project: Project,
                                                   projectRoot: String,
                                                   interpreter: PythonInterpreter,
                                                   settingsProvider: PyConsoleSettings): TargetEnvironmentFunction<String> {
      val paths = ArrayList<Function<TargetEnvironment, String>>()
      paths.add(getTargetEnvironmentValueForLocalPath(Path.of(projectRoot)))

      val targetEnvironmentRequest = interpreter.targetEnvironmentRequest()
      val communityHelpers = targetEnvironmentRequest.preparePyCharmHelpers().helpers.find { it.localPath.endsWith("helpers") }
      if (communityHelpers != null) {
        for (helper in listOf("pycharm", "pydev")) {
          paths.add(communityHelpers.targetPathFun.getRelativeTargetPath(helper))
        }
      } else {
        Logger.getInstance(PydevConsoleRunnerFactory::class.java).error("Python Community helpers dir path not found")
      }

      val pathStr = paths.joinToStringFunction(separator = ", ", transform = String::toStringLiteral)
      val projectRootStr = getTargetEnvironmentValueForLocalPath(Path.of(projectRoot)).toStringLiteral()
      val replaces = listOf(PydevConsoleRunnerImpl.WORKING_DIR_AND_PYTHON_PATHS to pathStr,
                            PydevConsoleRunnerImpl.PROJECT_ROOT to projectRootStr)
      return ReplaceSubstringsFunction(makeStartWithEmptyLine(settingsProvider.myCustomStartScript), replaces)
    }
  }
}
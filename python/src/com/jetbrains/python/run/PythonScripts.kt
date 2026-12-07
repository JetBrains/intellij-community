// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PythonScripts")

package com.jetbrains.python.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.Platform
import com.intellij.execution.configurations.ParametersList
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.LocalPtyOptions
import com.intellij.execution.process.ProcessOutput
import com.intellij.execution.target.TargetEnvironment
import com.intellij.execution.target.TargetEnvironment.TargetPath
import com.intellij.execution.target.TargetEnvironment.UploadRoot
import com.intellij.execution.target.TargetEnvironmentRequest
import com.intellij.execution.target.TargetPlatform
import com.intellij.execution.target.TargetedCommandLine
import com.intellij.execution.target.TargetedCommandLineBuilder
import com.intellij.execution.target.local.LocalTargetPtyOptions
import com.intellij.execution.target.value.TargetEnvironmentFunction
import com.intellij.execution.target.value.TargetValue
import com.intellij.execution.target.value.constant
import com.intellij.execution.target.value.getRelativeTargetPath
import com.intellij.execution.target.value.joinToStringFunction
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.python.sdk.backend.PythonEnvironmentContext
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.activationEnvironmentBlocking
import com.intellij.python.sdk.backend.configureBuilderToRunPythonOnTarget
import com.intellij.python.sdk.backend.targetAdditionalData
import com.jetbrains.python.HelperPackage
import com.jetbrains.python.PYTHONIOENCODING
import com.jetbrains.python.PYTHONPATH
import com.jetbrains.python.PyBundle
import com.jetbrains.python.packaging.PyExecutionException
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.run.features.PyRunToolParameters
import com.jetbrains.python.run.target.HelpersAwareTargetEnvironmentRequest
import com.jetbrains.python.run.target.PathMapping
import com.jetbrains.python.run.target.PathPythonHelpersMapping
import com.jetbrains.python.run.target.tryResolveAsPythonHelperDir
import com.jetbrains.python.sdk.PythonSdkType
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor
import com.jetbrains.python.target.PyTargetAwareAdditionalData.Companion.pathsAddedByUser
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.io.path.pathString
import kotlin.text.Charsets.UTF_8

private val LOG = fileLogger()

/** The command line that runs this execution with Python of [interpreter] in [targetEnvironment]. */
@JvmOverloads
@ApiStatus.Internal
fun PythonExecution.buildTargetedCommandLine(
  targetEnvironment: TargetEnvironment,
  interpreter: PythonInterpreter,
  interpreterParameters: List<String>,
  isUsePty: Boolean = false,
  runTool: PyRunToolParameters? = null,
): TargetedCommandLine = buildTargetedCommandLine(
  targetEnvironment, interpreterParameters, isUsePty, runTool,
  configurePython = { interpreter.configureBuilderToRunPythonOnTarget(it) },
  userPaths = interpreter.targetAdditionalData?.pathsAddedByUser?.map { it.value }.orEmpty(),
  activateEnvironment = { PythonSdkType.applyActivationEnvironment(it, interpreter.activationEnvironmentBlocking().successOrNull) },
)

/** The command line that runs this execution with the Python of the environment of [context] in [targetEnvironment]. */
@JvmOverloads
@ApiStatus.Internal
fun PythonExecution.buildTargetedCommandLine(
  targetEnvironment: TargetEnvironment,
  context: PythonEnvironmentContext,
  interpreterParameters: List<String>,
  isUsePty: Boolean = false,
  runTool: PyRunToolParameters? = null,
): TargetedCommandLine = buildTargetedCommandLine(
  targetEnvironment, interpreterParameters, isUsePty, runTool,
  configurePython = { context.configureBuilderToRunPython(it) },
  userPaths = context.targetUserPaths,
  activateEnvironment = { PythonSdkType.applyActivationEnvironment(it, context.activationEnvironmentBlocking()) },
)

/**
 * The command line of this execution. [configurePython] sets the Python to run, and [activateEnvironment] adds the
 * variables of the activation of the environment. The variables of [runTool] go last, so the activation does not
 * replace them.
 */
internal fun PythonExecution.buildTargetedCommandLine(
  targetEnvironment: TargetEnvironment,
  interpreterParameters: List<String>,
  isUsePty: Boolean,
  runTool: PyRunToolParameters?,
  configurePython: (TargetedCommandLineBuilder) -> Unit,
  userPaths: List<String>,
  activateEnvironment: (MutableMap<String, String>) -> Unit,
): TargetedCommandLine {
  val commandLineBuilder = TargetedCommandLineBuilder(targetEnvironment.request)
  workingDir?.apply(targetEnvironment)?.let { commandLineBuilder.setWorkingDirectory(it) }
  commandLineBuilder.charset = charset
  inputFile?.let { commandLineBuilder.setInputFile(TargetValue.fixed(it.absolutePath)) }

  when (this) {
    is PythonToolExecution -> {
      toolPath.let {
        commandLineBuilder.exePath = TargetValue.fixed(it.pathString)
        commandLineBuilder.addParameters(listOf(*toolParams.toTypedArray()))
      }
    }
    else -> {
      configurePython(commandLineBuilder)
      commandLineBuilder.addParameters(interpreterParameters)
    }
  }

  if (runTool != null) {
    applyRunToolAsync(commandLineBuilder, runTool)
  }

  when (this) {
    is PythonScriptExecution -> pythonScriptPath?.let { commandLineBuilder.addParameter(it.apply(targetEnvironment)) }
                                ?: throw IllegalArgumentException("Python script path must be set")
    is PythonModuleExecution -> moduleName?.let { commandLineBuilder.addParameters(listOf("-m", it)) }
                                ?: throw IllegalArgumentException("Python module name must be set")
    is PythonToolScriptExecution -> commandLineBuilder.addParameter(pythonScriptPath.apply(targetEnvironment).pathString)
    is PythonToolModuleExecution -> commandLineBuilder.addParameters(listOf(moduleFlag, moduleName))
  }

  for (parameter in parameters) {
    val resolvedParameter = parameter.apply(targetEnvironment)
    if (resolvedParameter != PythonExecution.SKIP_ARGUMENT) {
      commandLineBuilder.addParameter(resolvedParameter)
    }
  }
  val userPathList = userPaths.mapTo(ArrayList()) { constant(it) }
  initPythonPath(envs, true, userPathList, targetEnvironment.request, false)
  for ((name, value) in envs) {
    commandLineBuilder.addEnvironmentVariable(name, value.apply(targetEnvironment))
  }
  val environmentVariablesForVirtualenv = mutableMapOf<String, String>()
  // TODO [Targets API] It would be cool to activate environment variables for any type of target
  activateEnvironment(environmentVariablesForVirtualenv)
  // TODO [Targets API] [major] PATH env for virtualenv should extend existing PATH env
  environmentVariablesForVirtualenv.forEach { (name, value) -> commandLineBuilder.addEnvironmentVariable(name, value) }
  // After the activation: the activate script of an environment holds the absolute path where the environment was made,
  // such as the path of the original project after a copy. The run tool names the environment where it is now.
  runTool?.envs?.forEach { (name, value) -> commandLineBuilder.addEnvironmentVariable(name, value) }
  // TODO [Targets API] [major] `PythonSdkFlavor` should be taken into account to pass (at least) "IRONPYTHONPATH" or "JYTHONPATH"
  //  environment variables for corresponding interpreters
  if (isUsePty) {
    commandLineBuilder.ptyOptions = LocalTargetPtyOptions(LocalPtyOptions.defaults())
  }

  return commandLineBuilder.build()
}


private fun applyRunToolAsync(
  commandLineBuilder: TargetedCommandLineBuilder,
  runTool: PyRunToolParameters,
) = commandLineBuilder.exePath.localValue
  // GeneralCommandLine starts the run tool from the MRFS path, but the run tool gets the original exe as an argument,
  // so on an eel this argument must be the path on the remote machine.
  .then { originalExe: String? ->
    when (runTool.exe) {
      is PathHolder.Eel -> originalExe?.let { PathHolder.Eel(Path.of(it)).toStringOnRemoteMachine() }
      is PathHolder.Target -> originalExe
    }
  }
  .onSuccess { originalExe: String? ->
    commandLineBuilder.exePath = TargetValue.fixed(runTool.exe.toStringPossiblyMRFS())
    commandLineBuilder.addFixedParametersAt(0, runTool.args)
    if (originalExe != null && runTool.includeOriginalExe) {
      commandLineBuilder.addParameterAt(runTool.args.size, originalExe)
    }
  }
  .onError {
    throw ExecutionException(PyBundle.message("dialog.message.failed.to.resolve.original.executable.for.run.tool",
                                              runTool.exe.toStringPossiblyMRFS()))
  }

@ApiStatus.Internal
data class Upload(val localPath: String, val targetPath: TargetEnvironmentFunction<String>)

private fun resolveUploadPath(localPath: String, uploads: List<PathMapping>): TargetEnvironmentFunction<String> {
  val localFileSeparator = Platform.current().fileSeparator
  val matchUploads = uploads.mapNotNull { upload ->
    if (FileUtil.isAncestor(upload.localPath.toString(), localPath, false)) {
      FileUtil.getRelativePath(upload.localPath.toString(), localPath, localFileSeparator)?.let { upload to it }
    }
    else {
      null
    }
  }
  if (matchUploads.size > 1) {
    LOG.warn("Several uploads matches the local path '$localPath': $matchUploads")
  }
  val (upload, localRelativePath) = matchUploads.firstOrNull()
                                    ?: throw IllegalStateException("Failed to find uploads for the local path '$localPath'")
  return upload.targetPathFun.getRelativeTargetPath(localRelativePath)
}

private fun PythonExecution.setHelpersCharset() {
  charset = UTF_8
  addEnvironmentVariable(PYTHONIOENCODING, UTF_8.name())
}

@ApiStatus.Internal
fun prepareHelperScriptExecution(
  helperPackage: HelperPackage,
  helpersAwareTargetRequest: HelpersAwareTargetEnvironmentRequest,
): PythonScriptExecution =
  PythonScriptExecution().apply {
    val uploads = applyHelperPackageToPythonPath(helperPackage, helpersAwareTargetRequest)
    pythonScriptPath = resolveUploadPath(helperPackage.asParamString(), uploads)
    setHelpersCharset()
  }

@ApiStatus.Internal
fun prepareHelperScriptViaToolExecution(
  helperPackage: HelperPackage,
  helpersAwareTargetRequest: HelpersAwareTargetEnvironmentRequest,
  toolPath: Path,
  toolParams: List<String>,
): PythonToolScriptExecution {
  val envs: MutableMap<String, TargetEnvironmentFunction<String>> = mutableMapOf()
  val uploads = addHelperEntriesToPythonPath(envs, helperPackage.pythonPathEntries, helpersAwareTargetRequest)
  val execution = PythonToolScriptExecution(
    toolPath,
    toolParams,
    resolveUploadPath(helperPackage.asParamString(), uploads).andThen { Path.of(it) }
  )
  execution.envs += envs
  execution.setHelpersCharset()
  return execution
}


/**
 * Requests the upload of PyCharm helpers root directory to the target.
 */
@ApiStatus.Internal
fun PythonExecution.applyHelperPackageToPythonPath(
  helperPackage: HelperPackage,
  helpersAwareTargetRequest: HelpersAwareTargetEnvironmentRequest,
): List<PathMapping> {
  return applyHelperPackageToPythonPath(helperPackage.pythonPathEntries, helpersAwareTargetRequest)
}

@ApiStatus.Internal
fun PythonExecution.applyHelperPackageToPythonPath(
  pythonPathEntries: List<String>,
  helpersAwareTargetRequest: HelpersAwareTargetEnvironmentRequest,
): List<PathMapping> {
  return addHelperEntriesToPythonPath(envs, pythonPathEntries, helpersAwareTargetRequest)
}

/**
 * @param envs the environment variables to be modified
 * @param pythonPathEntries the paths located either in PyCharm Community or in PyCharm helpers directories
 * @param helpersAwareTargetRequest the request
 * @param failOnError specifies whether the method should fail if one of [pythonPathEntries] is not located within PyCharm helpers dirs
 *
 * **Note.** This method assumes that PyCharm Community and PyCharm helpers are uploaded to the same root path on the target.
 * This assumption comes from [HelpersAwareTargetEnvironmentRequest.preparePyCharmHelpers] method that returns the single path value.
 */
@ApiStatus.Internal
fun addHelperEntriesToPythonPath(
  envs: MutableMap<String, TargetEnvironmentFunction<String>>,
  pythonPathEntries: List<String>,
  helpersAwareTargetRequest: HelpersAwareTargetEnvironmentRequest,
  failOnError: Boolean = true,
): List<PathMapping> {
  val targetPlatform = helpersAwareTargetRequest.targetEnvironmentRequest.targetPlatform
  val pythonHelpersMappings = helpersAwareTargetRequest.preparePyCharmHelpers()
  val pythonHelpersRoots = pythonHelpersMappings.helpers.map(PathPythonHelpersMapping::localPath)
  val targetPathSeparator = targetPlatform.platform.pathSeparator

  fun <T> T?.onResolutionFailure(message: String): T? {
    if (this != null)
      return this
    if (failOnError)
      error(message)
    LOG.error(message)
    return null
  }

  val uploads = pythonPathEntries.mapNotNull { pythonPathEntry ->
    pythonPathEntry
      .tryResolveAsPythonHelperDir(pythonHelpersMappings)
      .onResolutionFailure(message = "$pythonPathEntry cannot be resolved against Python helpers roots: ${pythonHelpersRoots}")
  }
  val pythonPathEntriesOnTarget = uploads.map { it.targetPathFun }
  val pythonPathValue = pythonPathEntriesOnTarget.joinToStringFunction(separator = targetPathSeparator.toString())
  appendToPythonPath(envs, pythonPathValue, targetPlatform)
  return uploads
}

/**
 * Suits for coverage and profiler scripts.
 */
@ApiStatus.Internal
fun PythonExecution.addPythonScriptAsParameter(targetScript: PythonExecution) {
  when (targetScript) {
    is PythonScriptExecution -> targetScript.pythonScriptPath?.let { pythonScriptPath -> addParameter(pythonScriptPath) }
                                ?: throw IllegalArgumentException("Python script path must be set")

    is PythonModuleExecution -> targetScript.moduleName?.let { moduleName -> addParameters("-m", moduleName) }
                                ?: throw IllegalArgumentException("Python module name must be set")

    is PythonToolScriptExecution -> addParameter(targetScript.pythonScriptPath.andThen { it.pathString })
    is PythonToolModuleExecution -> addParameters(targetScript.moduleFlag, targetScript.moduleName)
  }
}

@ApiStatus.Internal
fun PythonExecution.addParametersString(parametersString: String) {
  ParametersList.parse(parametersString).forEach { parameter -> addParameter(parameter) }
}

private fun PythonExecution.appendToPythonPath(value: TargetEnvironmentFunction<String>, targetPlatform: TargetPlatform) {
  appendToPythonPath(envs, value, targetPlatform)
}

@ApiStatus.Internal
fun appendToPythonPath(
  envs: MutableMap<String, TargetEnvironmentFunction<String>>,
  value: TargetEnvironmentFunction<String>,
  targetPlatform: TargetPlatform,
) {
  envs.merge(PYTHONPATH, value) { whole, suffix ->
    listOf(whole, suffix).joinToPathValue(targetPlatform)
  }
}

@ApiStatus.Internal
fun appendToPythonPath(
  envs: MutableMap<String, TargetEnvironmentFunction<String>>,
  paths: Collection<TargetEnvironmentFunction<String>>,
  targetPlatform: TargetPlatform,
) {
  if (paths.isEmpty()) return
  val value = paths.joinToPathValue(targetPlatform)
  envs.merge(PYTHONPATH, value) { whole, suffix ->
    listOf(whole, suffix).joinToPathValue(targetPlatform)
  }
}

/**
 * Joins the provided paths collection to single [TargetValue] using target
 * platform's path separator.
 *
 * The result is applicable for `PYTHONPATH` and `PATH` environment variables.
 */

@ApiStatus.Internal
fun Collection<TargetEnvironmentFunction<String>>.joinToPathValue(targetPlatform: TargetPlatform): TargetEnvironmentFunction<String> =
  this.joinToStringFunction(separator = targetPlatform.platform.pathSeparator.toString())

// TODO: Make this code python-agnostic, get red of path hardcode
fun PythonExecution.extendEnvs(additionalEnvs: Map<String, TargetEnvironmentFunction<String>>, targetPlatform: TargetPlatform) {
  for ((key, value) in additionalEnvs) {
    if (key == PYTHONPATH) {
      appendToPythonPath(value, targetPlatform)
    }
    else {
      addEnvironmentVariable(key, value)
    }
  }
}

/**
 * Execute this command in a given environment, throwing an `ExecutionException` in case of a timeout or a non-zero exit code.
 */
@Throws(ExecutionException::class)

@ApiStatus.Internal
fun TargetedCommandLine.execute(env: TargetEnvironment, indicator: ProgressIndicator): ProcessOutput {
  // Don't even start the process if we're already cancelled (e.g. the SDK was disposed and cancelled the indicator).
  indicator.checkCanceled()
  val process = env.createProcess(this, indicator)
  val capturingHandler = CapturingProcessHandler(process, charset, getCommandPresentation(env))
  // Poll the indicator so the process is destroyed if it gets cancelled mid-run (createProcess/runProcess don't do this on their own).
  val output = capturingHandler.runProcessWithProgressIndicator(indicator)
  // Surface a cancellation as ProcessCanceledException rather than a spurious non-zero-exit ExecutionException below.
  indicator.checkCanceled()
  if (output.isTimeout || output.exitCode != 0) {
    val fullCommand = collectCommandsSynchronously()
    throw PyExecutionException("", fullCommand[0], fullCommand.drop(1), output)
  }
  return output
}


/**
 * Checks whether the base directory of [project] is registered in [this] request. Adds it if it is not.
 * You can also provide [pyProjects] to add their content roots and [Sdk] for which user added custom paths
 */

@ApiStatus.Internal
fun TargetEnvironmentRequest.ensureProjectSdkAndModuleDirsAreOnTarget(project: Project, vararg pyProjects: PyProject) {
  fun TargetEnvironmentRequest.addPathToVolume(basePath: Path) {
    if (uploadVolumes.none { basePath.startsWith(it.localRootPath) }) {
      uploadVolumes += UploadRoot(localRootPath = basePath, targetRootPath = TargetPath.Temporary())
    }
  }
  for (pyProject in pyProjects) {
    pyProject.contentRoots.forEach {
      try {
        addPathToVolume(it.toNioPath())
      }
      catch (_: UnsupportedOperationException) {
        // VirtualFile.toNioPath throws UOE if VirtualFile has no associated path which is common case for JupyterRemoteVirtualFile
      }
    }
  }
  project.basePath?.let { addPathToVolume(Path.of(it)) }
}

/** [disableBuiltinBreakpoint] for a Python of [languageLevel]: Python 3.7 and later have the built-in `breakpoint()`. */
@ApiStatus.Internal
fun PythonExecution.disableBuiltinBreakpoint(languageLevel: LanguageLevel) {
  if (languageLevel.isAtLeast(LanguageLevel.PYTHON37)) {
    addEnvironmentVariable("PYTHONBREAKPOINT", "0")
  }
}

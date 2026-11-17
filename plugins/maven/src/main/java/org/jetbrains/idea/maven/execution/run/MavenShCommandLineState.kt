// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.idea.maven.execution.run

import com.intellij.build.BuildDescriptor
import com.intellij.build.BuildView
import com.intellij.build.BuildViewManager
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.WeakFilterableSupplier
import com.intellij.build.createFilteringActionsGroup
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.impl.StartBuildEventImpl
import com.intellij.debugger.impl.GenericDebuggerRunner
import com.intellij.execution.CommandLineUtil
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.JavaRunConfigurationExtensionManager
import com.intellij.execution.configurations.ParametersList
import com.intellij.execution.configurations.RemoteConnection
import com.intellij.execution.configurations.RemoteConnectionCreator
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testDiscovery.JvmToggleAutoTestAction
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.util.ProgramParametersUtil
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.readAction
import com.intellij.openapi.extensions.forEachExtensionSafeInline
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemRunConfigurationViewManager
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.convertToJVMProcess
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.EelPathUtils.TransferTarget
import com.intellij.platform.eel.provider.utils.EelPathUtils.transferLocalContentToRemote
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.search.ExecutionSearchScopes
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.io.outputStream
import com.intellij.util.text.nullize
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.idea.maven.artifactResolver.common.MavenModuleMap
import org.jetbrains.idea.maven.buildtool.BuildToolConsoleProcessAdapter
import org.jetbrains.idea.maven.buildtool.MavenBuildEventProcessor
import org.jetbrains.idea.maven.execution.MavenExecutionOptions
import org.jetbrains.idea.maven.execution.MavenExternalParameters
import org.jetbrains.idea.maven.execution.MavenExternalParameters.encodeProfiles
import org.jetbrains.idea.maven.execution.MavenRebuildAction
import org.jetbrains.idea.maven.execution.MavenResumeAction
import org.jetbrains.idea.maven.execution.MavenRunConfiguration
import org.jetbrains.idea.maven.execution.MavenRunConfigurationType
import org.jetbrains.idea.maven.execution.MavenRunner
import org.jetbrains.idea.maven.execution.MavenRunnerSettings
import org.jetbrains.idea.maven.execution.RunnerBundle
import org.jetbrains.idea.maven.externalSystemIntegration.output.MavenParsingContext
import org.jetbrains.idea.maven.project.BundledMaven
import org.jetbrains.idea.maven.project.BundledMaven3
import org.jetbrains.idea.maven.project.MavenHomeType
import org.jetbrains.idea.maven.project.MavenProjectBundle
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.idea.maven.project.MavenSettingsCache
import org.jetbrains.idea.maven.project.MavenWrapper
import org.jetbrains.idea.maven.server.DaemonedMavenDistribution
import org.jetbrains.idea.maven.server.MavenDistribution
import org.jetbrains.idea.maven.server.MavenDistributionsCache
import org.jetbrains.idea.maven.server.MavenServerEmbedder
import org.jetbrains.idea.maven.server.MavenServerManager
import org.jetbrains.idea.maven.server.isMaven4
import org.jetbrains.idea.maven.utils.MavenLog
import org.jetbrains.idea.maven.utils.MavenUtil
import java.io.BufferedOutputStream
import java.nio.charset.Charset
import java.nio.charset.UnsupportedCharsetException
import java.nio.file.Path
import java.util.Locale
import java.util.Properties
import java.util.function.Function
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

class MavenShCommandLineState(val environment: ExecutionEnvironment, private val myConfiguration: MavenRunConfiguration) : RunProfileState,
                                                                                                                           RemoteConnectionCreator {
  private var mavenConnectionWrapper: MavenRemoteConnectionWrapper? = null
  private val workingDir: EelPath by lazy {
    Path(myConfiguration.runnerParameters.workingDirPath).asEelPath()
  }


  private suspend fun collectParameters(eelApi: EelApi, debug: Boolean): MavenProcessExecutionData {
    val jdk = getJdk()
    val env = getEnv(eelApi.exec.fetchLoginShellEnvVariables(), jdk, debug)

    val charset = tryToGetCharset(env, eelApi) ?: Charsets.UTF_8
    val envWithCharsets = applyCharset(env, charset)

    val script = getScript(eelApi)
    val params = collectArguments(eelApi, script.path)
    val context = MavenExecutionContext(eelApi, script.distribution, script.mavenHome, jdk)
    MAVEN_EXECUTION_CONFIGURATOR.forEachExtensionSafeInline {
      it.createConfigurator(environment, myConfiguration, context)?.configureParameters(envWithCharsets, params)
    }

    return MavenProcessExecutionData(envWithCharsets, charset, params)
  }

  @Throws(ExecutionException::class)

  private fun startProcess(debug: Boolean): ProcessHandler {
    return runWithModalProgressBlocking(myConfiguration.project, RunnerBundle.message("maven.target.run.label")) {
      val eelApi = myConfiguration.project.getEelDescriptor().toEelApi()

      val executionParameters = collectParameters(eelApi, debug)

      val processHandler = runProcessInEel(eelApi, executionParameters)
      JavaRunConfigurationExtensionManager.instance
        .attachExtensionsToProcess(myConfiguration, processHandler, environment.runnerSettings)
      return@runWithModalProgressBlocking processHandler
    }
  }

  private fun applyCharset(env: MutableMap<String, String>, charset: Charset): MutableMap<String, String> {
    val mavenOpts = env["MAVEN_OPTS"]
    if (mavenOpts != null && mavenOpts.contains("-Dfile.encoding")) return env
    val newOpts = listOf(mavenOpts, "-Dfile.encoding=${charset.name()}").joinToString(" ").trim()
    env["MAVEN_OPTS"] = newOpts
    return env
  }

  /**
   * Starts the Maven script at the first parameter.
   * On Windows, Eel starts the script directly, and the Eel implementation escapes the arguments for `cmd.exe`.
   * On POSIX, `/bin/sh` runs the script.
   */
  private suspend fun runProcessInEel(
    eelApi: EelApi,
    parameters: MavenProcessExecutionData,
  ): KillableColoredProcessHandler.Silent {
    val command = parameters.parametersList.list
    if (command.isEmpty()) throw ExecutionException(RunnerBundle.message("maven.execution.empty.command"))
    val [exe, args] = if (isWindows()) command.first() to command.drop(1) else "/bin/sh" to command
    val commandLine = presentableCommandLine(listOf(exe) + args, isWindows())
    MavenLog.LOG.debug("Running $commandLine")
    val launch = if (isWindows()) movePercentPropertiesToEnv(parameters.env, args) else MavenLaunch(parameters.env, args)
    val processOptions = eelApi.exec.spawnProcess(exe)
      .env(launch.env)
      .workingDirectory(workingDir)
      .args(launch.args)

    try {
      val result = processOptions.eelIt()
      return KillableColoredProcessHandler.Silent(result.convertToJVMProcess(), commandLine, parameters.charset, emptySet())
        .also { it.setShouldKillProcessSoftly(true) }
    }
    catch (e: ExecuteProcessException) {
      MavenLog.LOG.warn("Cannot execute maven goal: errcode: ${e.errno}, message:  ${e.message}")
      throw ExecutionException(e.message)
    }
  }

  private suspend fun tryToGetCharset(env: Map<String, String>, eelApi: EelApi): Charset? {
    try {
      extractCharsetFromEnv(env["MAVEN_OPTS"])?.let {
        MavenLog.LOG.debug("extracted charset $it from MAVEN_OPTS")
        return Charset.forName(it)
      }
      extractCharsetFromEnv(env["JAVA_TOOL_OPTIONS"])?.let {
        MavenLog.LOG.debug("extracted charset $it from JAVA_TOOL_OPTIONS")
        return Charset.forName(it)
      }
      if (eelApi.descriptor.osFamily.isWindows) {
        return null
      }
      eelApi.exec.getCodepage()?.let {
        MavenLog.LOG.debug("extracted charset $it executing command")
        return Charset.forName(it)
      }
    }
    catch (uce: UnsupportedCharsetException) {
      MavenLog.LOG.warn("Unsupported charset found, reverting to UTF-8", uce)
    }
    catch (epe: ExecuteProcessException) {
      MavenLog.LOG.warn("Cannot determine process exception", epe)
    }
    return null
  }


  private fun extractCharsetFromEnv(envValue: String?): String? {
    if (envValue == null) return null
    val prefix = "-Dfile.encoding="
    val index = envValue.indexOf(prefix)
    if (index == -1) return null
    return envValue.substring(index + prefix.length)
      .substringBefore(" ")
      .trim('"', '\'')
      .nullize(true)

  }

  override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
    try {
      val debug = runner is GenericDebuggerRunner
      val taskId =
        ExternalSystemTaskId.create(MavenUtil.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, myConfiguration.getProject())
      val descriptor =
        DefaultBuildDescriptor(taskId, myConfiguration.name, myConfiguration.runnerParameters.workingDirPath, System.currentTimeMillis())
      val processHandler = startProcess(debug)

      if (MavenRunConfigurationType.isDelegate(environment)) {
        return doDelegateBuildExecute(executor, taskId, descriptor, processHandler, runner)
      }
      else {
        return doRunExecute(taskId, descriptor, processHandler, runner)
      }
    }
    catch (e: Exception) {
      MavenLog.LOG.error(e)
      throw e
    }
  }

  @Throws(ExecutionException::class)
  fun doRunExecute(
    taskId: ExternalSystemTaskId,
    descriptor: DefaultBuildDescriptor,
    processHandler: ProcessHandler,
    runner: ProgramRunner<*>,
  ): ExecutionResult {
    val buildView: BuildView? = createBuildView(descriptor)

    if (buildView == null) {
      MavenLog.LOG.warn("buildView is null for " + myConfiguration.getName())
    }
    val eventProcessor =
      MavenBuildEventProcessor(myConfiguration,
                               buildView!!,
                               descriptor,
                               taskId,
                               { it },
                               Function { ctx: MavenParsingContext? -> StartBuildEventImpl(descriptor, "") })

    processHandler.addProcessListener(BuildToolConsoleProcessAdapter(eventProcessor))
    buildView.attachToProcess(MavenHandlerFilterSpyWrapper(processHandler, isWrapperedOutput()))

    val actions = arrayOf<AnAction>(createFilteringActionsGroup(WeakFilterableSupplier(buildView)))

    val res = DefaultExecutionResult(buildView, processHandler, *actions)
    val restartActions = ArrayList<AnAction>()
    restartActions.add(JvmToggleAutoTestAction())

    if (MavenResumeAction.isApplicable(myConfiguration)) {
      val resumeAction =
        MavenResumeAction(res.getProcessHandler(), runner, environment, eventProcessor.parsingContext, myConfiguration)
      restartActions.add(resumeAction)
    }
    res.setRestartActions(*restartActions.toTypedArray())
    return res
  }

  @Throws(ExecutionException::class)
  private fun createBuildView(
    descriptor: BuildDescriptor,
  ): BuildView? {
    val console = createConsole()
    val project = myConfiguration.project
    val viewManager = project.getService<ExternalSystemRunConfigurationViewManager>(ExternalSystemRunConfigurationViewManager::class.java)
    return object : BuildView(project, console, descriptor, "build.toolwindow.run.selection.state", viewManager) {
      override fun onEvent(buildId: Any, event: BuildEvent) {
        super.onEvent(buildId, event)
        viewManager.onEvent(buildId, event)
      }
    }
  }

  private fun createConsole(): ConsoleView {
    val searchScope = ExecutionSearchScopes.executionScope(environment.project, environment.runProfile)
    return TextConsoleBuilderFactory.getInstance().createBuilder(environment.project, searchScope).console
  }


  @Throws(ExecutionException::class)
  fun doDelegateBuildExecute(
    executor: Executor,
    taskId: ExternalSystemTaskId,
    descriptor: DefaultBuildDescriptor,
    processHandler: ProcessHandler,
    runner: ProgramRunner<*>,
  ): ExecutionResult {
    val consoleView = createConsole()
    val viewManager = environment.project.getService<BuildViewManager>(BuildViewManager::class.java)

    descriptor.withProcessHandler(MavenBuildHandlerFilterSpyWrapper(processHandler, isWindows()), null)
    descriptor.withExecutionEnvironment(environment)
    val startBuildEvent = StartBuildEventImpl(descriptor, "")
    val withResumeAction = MavenResumeAction.isApplicable(myConfiguration)
    val commandLine: @NlsSafe String? = (processHandler as? OSProcessHandler)?.commandLine
    val eventProcessor =
      MavenBuildEventProcessor(myConfiguration, viewManager, descriptor, taskId, { it },
                               { context ->
                                 startBuildEvent.withRestartActions(*buildRestartActions(runner, processHandler, context, withResumeAction))
                               },
                               commandLine)

    processHandler.addProcessListener(BuildToolConsoleProcessAdapter(eventProcessor))
    val res = DefaultExecutionResult(consoleView, processHandler, DefaultActionGroup())
    res.setRestartActions(JvmToggleAutoTestAction())
    return res
  }

  /** The Build tool window shows a rerun action for a delegated build, and a resume action when Maven can resume from a module. */
  private fun buildRestartActions(
    runner: ProgramRunner<*>,
    processHandler: ProcessHandler,
    context: MavenParsingContext?,
    withResumeAction: Boolean,
  ): Array<AnAction> {
    val rebuildAction = MavenRebuildAction(environment)
    if (!withResumeAction) return arrayOf(rebuildAction)
    return arrayOf(rebuildAction, MavenResumeAction(processHandler, runner, environment, context, myConfiguration))
  }


  private fun collectArguments(eel: EelApi, scriptPath: String): ParametersList {
    val args = ParametersList()
    args.add(scriptPath)
    addIdeaParameters(args, eel)
    addSettingParameters(args)

    args.addAll(myConfiguration.runnerParameters.options)
    args.addAll(myConfiguration.runnerParameters.goals)

    myConfiguration.runnerParameters.pomFileName?.let { args.addAll("-f", it) }

    return args
  }

  private fun addSettingParameters(args: ParametersList) {
    val mavenVersion = MavenDistributionsCache.getInstance(myConfiguration.project)
      .getMavenDistribution(myConfiguration.runnerParameters.workingDirPath).version
    val encodeProfiles = encodeProfiles(myConfiguration.runnerParameters.profilesMap, mavenVersion)
    val runnerSettings = effectiveRunnerSettings
    val generalSettings = myConfiguration.generalSettings ?: MavenProjectsManager.getInstance(myConfiguration.project).generalSettings
    if (encodeProfiles.isNotEmpty()) {
      args.addAll("-P", encodeProfiles)
    }
    runnerSettings.mavenProperties?.forEach {
      args.addProperty(it.key, it.value)
    }

    if (runnerSettings.isSkipTests) {
      MavenRunnerSettings.SKIP_TESTS_PROPERTIES.forEach { args.addProperty(it, "true") }
    }
    if (generalSettings.isWorkOffline) {
      args.add("--offline")
    }
    if (generalSettings.outputLevel == MavenExecutionOptions.LoggingLevel.DEBUG) {
      args.add("--debug")
    }
    if (generalSettings.isNonRecursive) {
      args.add("--non-recursive")
    }
    if (generalSettings.isPrintErrorStackTraces) {
      args.add("--errors")
    }
    if (generalSettings.isAlwaysUpdateSnapshots) {
      args.add("--update-snapshots")
    }
    val threads = generalSettings.threads
    if (!threads.isNullOrBlank()) {
      args.addAll("-T", threads)
    }

    if (generalSettings.userSettingsFile.isNotBlank()) {
      args.addAll("-s", generalSettings.userSettingsFile.asTargetPathString())
    }
    if (generalSettings.localRepository.isNotBlank()) {
      args.addProperty("maven.repo.local", Path.of(generalSettings.localRepository).asEelPath().toString())
    }
    else {
      args.addProperty("maven.repo.local",
                       MavenSettingsCache.getInstance(myConfiguration.project).getEffectiveUserLocalRepo().asEelPath().toString())
    }
  }

  private fun addIdeaParameters(args: ParametersList, eel: EelApi) {
    args.addProperty("idea.version", MavenUtil.getIdeaVersionToPassToMavenProcess())
    addMavenEventListener(args, eel)
    createDumpFileIfRequired(args, eel)
    args.addProperty("jansi.passthrough", "true")
    args.addProperty("style.color", "always")
  }

  private fun createDumpFileIfRequired(args: ParametersList, eel: EelApi) {
    if (!myConfiguration.runnerParameters.isResolveToWorkspace) {
      return
    }
    val map = MavenExternalParameters.getProjectModuleMap(myConfiguration.project)
    val remoteMapFile = transferLocalContentToRemote(
      source = FileUtil.createTempFile("idea-" + myConfiguration.project.getLocationHash(), "-mvn.properties").toPath(),
      target = TransferTarget.Temporary(eel.descriptor)
    )
    val remoteMap = toRemotePaths(map)

    remoteMapFile.outputStream().use { os ->
      remoteMap.store(BufferedOutputStream(os), null)
    }

    args.addProperty(MavenModuleMap.PATHS_FILE_PROPERTY, remoteMapFile.asEelPath().toString())

  }

  private fun toRemotePaths(map: Properties): Properties {
    if (myConfiguration.project.getEelDescriptor() is LocalEelDescriptor) return map
    val result = Properties()
    map.keys.forEach {
      val key = it.toString()
      val path = map.getProperty(key)
      result.setProperty(key, Path.of(path).asEelPath().toString())
    }
    return result
  }

  private fun addMavenEventListener(args: ParametersList, eel: EelApi) {
    val path = prepareMavenListener()

    args.addProperty(
      MavenServerEmbedder.MAVEN_EXT_CLASS_PATH,
      transferLocalContentToRemote(
        source = path,
        target = TransferTarget.Temporary(eel.descriptor)
      ).asEelPath().toString()
    )
  }

  private fun prepareMavenListener(): Path {
    val pathToMavenListener = MavenServerManager.getInstance().getMavenEventListener().toPath()
    if (!pathToMavenListener.exists()) {
      throw IllegalStateException("$pathToMavenListener does not exist")
    }
    if (pathToMavenListener.isRegularFile()) return pathToMavenListener
    throw IllegalStateException("$pathToMavenListener does not exist")
  }

  /**
   * The runner settings of the configuration, or the project settings when the configuration inherits them.
   *
   * [MavenRunConfiguration.getRunnerSettings] returns null while the "Inherit from settings" option is on.
   * A direct read of that property drops the project environment variables and the project VM options.
   */
  private val effectiveRunnerSettings: MavenRunnerSettings
    get() = myConfiguration.runnerSettings ?: MavenRunner.getInstance(myConfiguration.project).state

  private suspend fun getJdk(): Sdk {
    val runnerSettings = effectiveRunnerSettings
    val isGlobalRunnerSettings = runnerSettings === MavenRunner.getInstance(myConfiguration.project).state
    return readAction {
      MavenExternalParameters.getJdk(myConfiguration.project, runnerSettings.jreName, isGlobalRunnerSettings)
    }
  }

  private fun getEnv(existingEnv: Map<String, String>, jdk: Sdk, debug: Boolean): MutableMap<String, String> {
    val runnerSettings = effectiveRunnerSettings
    val map = HashMap<String, String>()
    map.putAll(existingEnv)
    val javaHome = jdk.homePath ?: throw ExecutionException(MavenProjectBundle.message("exec.message.failed.to.find.maven.jdk"))
    map["JAVA_HOME"] = Path.of(javaHome).asEelPath().toString()
    map.putAll(runnerSettings.environmentProperties)
    val optsBuilder = StringBuilder(map["MAVEN_OPTS"] ?: "")
    runnerSettings.vmOptions.nullize(nullizeSpaces = true)?.let {
      if (optsBuilder.isNotEmpty()) optsBuilder.append(" ")
      optsBuilder.append(ProgramParametersUtil.expandPathAndMacros(it, null, myConfiguration.project))
    }
    val mavenOpts = if (debug && mavenConnectionWrapper != null) {
      mavenConnectionWrapper!!.enhanceMavenOpts(optsBuilder.toString())
    }
    else {
      optsBuilder.toString()
    }
    map["MAVEN_OPTS"] = mavenOpts
    myConfiguration.runnerParameters.multimoduleDir?.nullize()?.let {
      map["MAVEN_BASEDIR"] = ProgramParametersUtil.expandPathAndMacros(it, null, myConfiguration.project)
    }
    return map
  }


  private fun getScript(eel: EelApi): MavenScript {
    val distribution = MavenDistributionsCache.getInstance(myConfiguration.project)
      .getMavenDistribution(myConfiguration.runnerParameters.workingDirPath)
    val type: MavenHomeType = MavenProjectsManager.getInstance(myConfiguration.project).getGeneralSettings().getMavenHomeType()
    if (type is MavenWrapper) {
      val path = getPathToWrapperScript()
      val file = workingDir.resolve(path)
      if (file.asNioPath().exists()) {
        // The Eel contract accepts no relative executable path. `/bin/sh` resolves a relative path in the working directory.
        val scriptPath = if (isWindows()) file.normalize().toString() else path
        return MavenScript(scriptPath, distribution, mavenHome = null)
      }
      return getMavenExecutable(distribution, BundledMaven3, eel)
    }

    return getMavenExecutable(distribution, type, eel)
  }

  private fun getMavenExecutable(distribution: MavenDistribution, type: MavenHomeType, eel: EelApi): MavenScript {
    var mavenHome = distribution.mavenHome

    if (type is BundledMaven) {
      mavenHome = transferLocalContentToRemote(mavenHome, TransferTarget.Temporary(eel.descriptor))
    }

    val path = if (distribution is DaemonedMavenDistribution) {
      distribution.daemonHome.resolve("bin").resolve(if (isWindows()) "mvnd.cmd" else "mvnd.sh").asEelPath().toString()
    }
    else {
      mavenHome.resolve("bin").resolve(if (isWindows()) "mvn.cmd" else "mvn").asEelPath().toString()
    }
    return MavenScript(path, distribution, mavenHome)
  }

  private fun getPathToWrapperScript(): String {
    val multimoduleDir = MavenDistributionsCache.getInstance(myConfiguration.project)
      .getMultimoduleDirectory(myConfiguration.runnerParameters.workingDirPath)
      .let { Path.of(it) }
    val workingDirPath = Path(myConfiguration.runnerParameters.workingDirPath)
    val relativePath = workingDirPath.relativizeWithTargetOsSeparators(multimoduleDir)
    return when {
      relativePath.isEmpty() || relativePath == "." ->
        when {
          isWindows() -> "mvnw.cmd"
          else -> "./mvnw"
        }
      else -> {
        when {
          isWindows() -> "$relativePath\\mvnw.cmd"
          else -> "$relativePath/mvnw"
        }
      }
    }
  }

  private fun Path.relativizeWithTargetOsSeparators(other: Path): String {
    val relativePath = relativize(other).toString()
    val hostSeparator = if (LocalEelDescriptor.osFamily.isWindows) "\\" else "/"
    val targetSeparator = if (getEelDescriptor().osFamily.isWindows) "\\" else "/"
    return if (hostSeparator == targetSeparator) {
      relativePath
    }
    else {
      relativePath.replace(hostSeparator, targetSeparator)
    }
  }

  private fun createRemoteConnection(): MavenRemoteConnectionWrapper? {
    for (creator in MavenExtRemoteConnectionCreator.EP_NAME.extensionList) {
      val connection = creator.createRemoteConnectionForScript(myConfiguration)
      if (connection != null) {
        mavenConnectionWrapper = connection
        return connection
      }
    }
    return null
  }

  private fun isWindows() =
    when (myConfiguration.project.getEelDescriptor().osFamily) {
      EelOsFamily.Posix -> false
      EelOsFamily.Windows -> true
    }

  private fun isWrapperedOutput(): Boolean {
    val mavenDistribution =
      MavenDistributionsCache.getInstance(myConfiguration.project).getMavenDistribution(myConfiguration.runnerParameters.workingDirPath)
    return mavenDistribution.isMaven4() || mavenDistribution is DaemonedMavenDistribution
  }

  private fun String.asTargetPathString(): String = Path.of(this).asEelPath().toString()

  override fun createRemoteConnection(environment: ExecutionEnvironment?): RemoteConnection? {
    return createRemoteConnection()?.myRemoteConnection
  }

  override fun isPollConnection(): Boolean = true

}

/**
 * The script at the first parameter of a Maven process.
 *
 * @property path the script path in the execution environment.
 * @property mavenHome the home of the Maven that the script runs, or null for the Maven wrapper script of the project.
 */
private class MavenScript(val path: String, val distribution: MavenDistribution, val mavenHome: Path?)

/** The environment and the script arguments that start a Maven process. */
private class MavenLaunch(val env: Map<String, String>, val args: List<String>)

/**
 * Moves the `%` property values of a Windows Maven launch into the environment of the child process.
 *
 * `cmd.exe` expands `%` in the command line of a batch script, and a quote does not stop the expansion.
 * This function replaces the value of each `-Dname=value` argument that contains `%` with a reference to a new variable.
 * The variable holds the exact value, for example `-Dprobe=%IDEA_MVN_ARG_1%` and `IDEA_MVN_ARG_1=100% complete`.
 * `cmd.exe` expands each reference one time and does not expand the value again.
 *
 * The function keeps a value that contains `"` or ends with `\` in its argument.
 * The value would close or escape the quote around the reference, and a shell character could then execute.
 * The function also keeps all other arguments and their order.
 * A new variable name does not match an existing name in [env], with no case sensitivity.
 *
 * @param env the environment of the child process.
 * @param args the arguments after the script path.
 * @return a copy of [env] with the new variables, and a copy of [args] with the references.
 */
private fun movePercentPropertiesToEnv(env: Map<String, String>, args: List<String>): MavenLaunch {
  val launchEnv = HashMap(env)
  val usedNames = env.keys.mapTo(HashSet()) { it.uppercase(Locale.ROOT) }
  var lastNumber = 0
  val launchArgs = args.map { arg ->
    val value = percentPropertyValue(arg) ?: return@map arg
    var name: String
    do {
      name = "IDEA_MVN_ARG_${++lastNumber}"
    }
    while (!usedNames.add(name))
    launchEnv[name] = value
    arg.removeSuffix(value) + "%$name%"
  }
  return MavenLaunch(launchEnv, launchArgs)
}

/** The value of a `-Dname=value` argument that [movePercentPropertiesToEnv] moves, or null for an argument that it keeps. */
private fun percentPropertyValue(arg: String): String? {
  if (!arg.startsWith("-D")) return null
  val separatorIndex = arg.indexOf('=')
  if (separatorIndex <= "-D".length) return null
  val value = arg.substring(separatorIndex + 1)
  return value.takeIf { '%' in it && '"' !in it && !it.endsWith('\\') }
}

/**
 * Makes the command line text that the console shows for a Maven process.
 *
 * Each argument gets the quotes that a shell of the execution environment needs, so the user can copy the text into a terminal.
 * On POSIX, `=` does not cause quotes, because it is a special character only in the first word of a command.
 *
 * @param command the executable and its arguments.
 * @param windows true if the process runs on Windows.
 */
@ApiStatus.Internal
fun presentableCommandLine(command: List<String>, windows: Boolean): String {
  if (windows) return ParametersListUtil.join(command)
  return command.joinToString(" ") { CommandLineUtil.posixQuote(it, listOf('=')) }
}

private class MavenProcessExecutionData(
  val env: Map<String, String>,
  val charset: Charset,
  val parametersList: ParametersList,
)

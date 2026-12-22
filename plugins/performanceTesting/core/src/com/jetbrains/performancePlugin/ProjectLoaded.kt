// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("CompanionObjectInExtension")

package com.jetbrains.performancePlugin

import com.intellij.diagnostic.MessagePool
import com.intellij.diagnostic.ThreadDumper
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.ApplicationInitializedListener
import com.intellij.ide.lightEdit.LightEditService
import com.intellij.ide.lightEdit.LightEditorInfo
import com.intellij.ide.lightEdit.LightEditorListener
import com.intellij.idea.AppMode
import com.intellij.internal.performanceTests.ProjectInitializationDiagnostic
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.DumbService.Companion.isDumb
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.InitProjectActivity
import com.intellij.openapi.util.Pair
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.StatusBarEx
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.diagnostic.startUpPerformanceReporter.StartUpPerformanceReporter.Companion.logStats
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.EelInitialization
import com.intellij.platform.eel.provider.EelNioFsBackend
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.tools.ide.starter.bus.EventsBus
import com.intellij.util.Alarm
import com.intellij.util.SystemProperties
import com.jetbrains.performancePlugin.commands.CodeAnalysisStateListener
import com.jetbrains.performancePlugin.commands.OpenProjectCommand.Companion.shouldOpenInSmartMode
import com.jetbrains.performancePlugin.commands.takeFullScreenshot
import com.jetbrains.performancePlugin.commands.takeScreenshotOfAllWindows
import com.jetbrains.performancePlugin.events.StopProfilerEvent
import com.jetbrains.performancePlugin.jmxDriver.InvokerService
import com.jetbrains.performancePlugin.profilers.Profiler.Companion.getCurrentProfilerHandler
import com.jetbrains.performancePlugin.profilers.ProfilersController
import com.jetbrains.performancePlugin.utils.ReporterCommandAsTelemetrySpan
import io.opentelemetry.context.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import java.io.IOException
import java.net.ConnectException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function
import kotlin.time.Duration.Companion.minutes

private val LOG: Logger
  get() = Logger.getInstance("PerformancePlugin")

private fun getTestFile(): Path {
  val file = Path.of(ProjectLoaded.TEST_SCRIPT_FILE_PATH!!)
  if (!Files.isRegularFile(file)) {
    System.err.println(PerformanceTestingBundle.message("startup.noscript", file.toAbsolutePath().toString()))
    ApplicationManagerEx.getApplicationEx().exit(true, true, 1)
  }
  return file
}

/** Outcome of a host-side `readdir` of the project directory. */
private enum class ProjectDirState {
  UNREADABLE,
  MISSING,
  EMPTY,
  NON_EMPTY,
}

private fun probeProjectDir(path: Path): ProjectDirState {
  val attributes = try {
    Files.readAttributes(path, BasicFileAttributes::class.java)
  }
  // Keep this qualified: unqualified `NoSuchFileException` resolves to `kotlin.io.NoSuchFileException` (`kotlin.io` is
  // a default import), which `Files` never throws, so a missing directory would be reported as UNREADABLE instead.
  catch (_: java.nio.file.NoSuchFileException) {
    return ProjectDirState.MISSING
  }
  if (!attributes.isDirectory) return ProjectDirState.MISSING
  return Files.newDirectoryStream(path).use {
    if (it.iterator().hasNext()) ProjectDirState.NON_EMPTY else ProjectDirState.EMPTY
  }
}

/**
 * Reads [projectPath] once over the (possibly remote) EEL/IJent filesystem, so that the command-line project-open
 * detection that runs right after does not race a still-mounting `\\wsl.localhost\...` (WSL) or container (Docker) FS
 * and fall back to a LightEdit frame.
 *
 * A host-side listing is used because that is exactly what the platform reads. Single attempt, no retries and no
 * timeout: on a correctly provisioned target the mount answers right away, and when it does not, this only logs -
 * normal open behavior still applies. The logged state is the diagnostic for a run that ends up in LightEdit anyway:
 * `MISSING` means the project was never provisioned into the target, so waiting would not have helped either.
 *
 * IJPL-250122
 */
private suspend fun warmUpProjectContents(projectPath: Path) {
  val start = System.currentTimeMillis()
  var failure: Throwable? = null
  val state = withContext(Dispatchers.IO) {
    try {
      probeProjectDir(projectPath)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      failure = e
      ProjectDirState.UNREADABLE
    }
  }

  val details = "state=$state, elapsedMs=${System.currentTimeMillis() - start}, path='$projectPath'" +
                ", routedToEelBackend=${EelNioFsBackend.instance?.resolveDescriptor(projectPath) != null}" +
                ", fs=${projectPath.fileSystem.javaClass.name}"
  if (state == ProjectDirState.NON_EMPTY) {
    LOG.info("Project contents warmup: $details")
  }
  else {
    LOG.warn("Project contents warmup: $details" +
             (if (state == ProjectDirState.MISSING) "; the project was not provisioned into the target (mount or copy)" else "") +
             "; project open may fall back to LightEdit", failure)
  }
}

private object ProjectLoadedService {
  @JvmField
  var scriptStarted = false

  @JvmField
  val screenshotJobs: MutableSet<kotlinx.coroutines.Job> = ConcurrentHashMap.newKeySet()

  fun registerScreenshotTaking(folder: String, coroutineScope: CoroutineScope) {
    val job = coroutineScope.launch {
      while (true) {
        delay(1.minutes)
        takeScreenshotOfAllWindows(folder)
      }
    }
    screenshotJobs += job
    job.invokeOnCompletion {
      screenshotJobs -= job
    }
  }
}

private fun subscribeToStopProfile() {
  try {
    EventsBus.subscribe("ProfileStopSubscriber") { event: StopProfilerEvent ->
      try {
        getCurrentProfilerHandler().stopProfiling(event.data)
      }
      catch (t: Throwable) {
        LOG.info("Error stop profiling", t)
      }
    }
  }
  catch (connectException: ConnectException) {
    // Some integration tests do not start the event bus server.
    LOG.info("Subscription to stop profiling failed", connectException)
  }
}

private fun runOnProjectInit(project: Project) {
  if (System.getProperty("ide.performance.screenshot") != null) {
    val coroutineScope = project.service<CoreUiCoroutineScopeHolder>().coroutineScope
    (ProjectLoadedService.registerScreenshotTaking(System.getProperty("ide.performance.screenshot"), coroutineScope))
    LOG.info("Option ide.performance.screenshot is initialized, screenshots will be captured")
  }

  if (System.getProperty("ide.performance.run.on.welcome.screen.project") == null
     && WelcomeScreenProjectProvider.isWelcomeScreenProject(project)) {
    LOG.info("Option ide.performance.run.on.welcome.screen.project is not initialized, script will not be executed on welcome screen")
    return
  }

  if (ProjectLoaded.TEST_SCRIPT_FILE_PATH == null || ProjectLoadedService.scriptStarted) {
    if (!ApplicationManager.getApplication().isUnitTestMode) {
      LOG.info(PerformanceTestingBundle.message("startup.silent"))
    }
    return
  }

  ProjectLoadedService.scriptStarted = true

  LOG.info("Start Execution")
  PerformanceTestSpan.startSpan()

  if (ApplicationManagerEx.isInIntegrationTest() && !java.lang.Boolean.getBoolean("ide.startup.no.profiler")) {
    project.service<CoreUiCoroutineScopeHolder>().coroutineScope.launch {
      subscribeToStopProfile()
    }
  }

  val profilerSettings = initializeProfilerSettingsForIndexing()
  if (profilerSettings != null) {
    try {
      ProfilersController.getInstance().currentProfilerHandler.startProfiling(profilerSettings.first, profilerSettings.second)
    }
    catch (e: Exception) {
      System.err.println("Start profile failed: ${e.message}")
      ApplicationManagerEx.getApplicationEx().exit(true, true, 1)
    }
  }

  fun createAlarm(): Alarm = Alarm(project.service<CodeAnalysisStateListener>().cs, Alarm.ThreadToUse.SWING_THREAD)

  // the command classes load here, not on the EDT when the runner resolves the first script line
  for (provider in CommandProvider.EP_NAME.extensionList) {
    provider.commands
  }

  fun startTestScript() {
    if (shouldOpenInSmartMode(project)) {
      runScriptWhenInitializedAndIndexed(project, createAlarm())
    }
    else if (SystemProperties.getBooleanProperty("performance.execute.script.after.scanning", false)) {
      runScriptDuringIndexing(project, createAlarm())
    }
    else {
      runScriptFromFile(project)
    }
  }

  val setupScript = getSetupFile()
  if (setupScript == null) {
    startTestScript()
  }
  else {
    runSetupScript(project, setupScript, ::startTestScript)
  }
}

/**
 * Runs the setup script right after the project opens, and then calls [startTestScript].
 *
 * Starter writes the commands that prepare the IDE for the test to the setup script, for example `%setupSDK`. They need
 * no indexes. [CommandsRunner.haveCommandsFinished] stays `false` until the test script ends.
 */
private fun runSetupScript(project: Project, setupScript: Path, startTestScript: () -> Unit) {
  // the test script replaces this callback when it starts
  val testScriptStart = CompletableFuture<Any?>()
  CommandsRunner.setActionCallback(testScriptStart)
  val setupCallback = runScript(project, setupScript)
  CommandsRunner.setSetupCallback(setupCallback)
  registerOnFinishRunnables(future = setupCallback, mustExitOnFailure = true)
  setupCallback.whenComplete { _, error ->
    if (error == null) {
      startTestScript()
    }
    else {
      testScriptStart.completeExceptionally(error)
    }
  }
}

internal class PerformancePluginInitProjectActivity : InitProjectActivity {
  override val isParallelExecution: Boolean
    get() = true

  override suspend fun run(project: Project) {
    runOnProjectInit(project)
  }
}

private const val TIMEOUT = 500

private fun runScriptWhenInitializedAndIndexed(project: Project, alarm: Alarm) {
  DumbService.getInstance(project).smartInvokeLater(Context.current().wrap(
    Runnable {
      alarm.addRequest(Context.current().wrap(
        Runnable {
          val statusBar = WindowManager.getInstance().getIdeFrame(project)?.statusBar as? StatusBarEx
          val hasUserVisibleIndicators = statusBar != null && statusBar.backgroundProcessModels.isNotEmpty()
          if (isDumb(project) || hasUserVisibleIndicators ||
              !ProjectInitializationDiagnostic.isProjectInitializationAndIndexingFinished(project)) {
            runScriptWhenInitializedAndIndexed(project, alarm)
          }
          else {
            runScriptFromFile(project)
          }
        }), TIMEOUT)
    }))
}

private fun runScriptDuringIndexing(project: Project, alarm: Alarm) {
  ApplicationManager.getApplication().executeOnPooledThread(Context.current().wrap(
    Runnable {
      alarm.addRequest(Context.current().wrap(Runnable {
        val indicators = CoreProgressManager.getCurrentIndicators()
        var indexingInProgress = false
        for (indicator in indicators) {
          val indicatorText = indicator.text
          @Suppress("HardCodedStringLiteral")
          if (indicatorText != null && indicatorText.contains("Analyzing")) {
            indexingInProgress = true
            break
          }
        }
        if (indexingInProgress) {
          runScriptFromFile(project)
        }
        else {
          runScriptDuringIndexing(project, alarm)
        }
      }), TIMEOUT)
    }))
}

@Internal
class ProjectLoaded : ApplicationInitializedListener {
  override suspend fun execute() {
    // TODO: Under flag since a proper solution should be implemented in the platform later
    if (SystemProperties.getBooleanProperty("STARTER_TESTS_SUPPORT_TARGETS", false)
        || System.getenv("STARTER_TESTS_SUPPORT_TARGETS").toBoolean()) {
      IntegrationTestApplicationLoadListener.data?.let {
        val projectPath = Path.of(it.projectPath)
        try {
          EelInitialization.runEelInitialization(projectPath.getEelDescriptor())
        }
        catch (e: EelUnavailableException) {
          LOG.error(e)
        }
        // Warm the EEL/IJent remote FS mount BEFORE re-evaluating the flags, so detection does not race a
        // still-mounting WSL/Docker FS and fall back to a LightEdit frame (IJPL-250122).
        warmUpProjectContents(projectPath)
        // Re-evaluate AppMode flags: the first setFlags call in Main.kt runs before EPs are loaded,
        // so MultiRoutingFileSystemBackend (Docker/WSL) isn't registered yet and mayHappenToBeAFile
        // can't resolve remote paths, incorrectly setting isLightEdit=true.
        AppMode.setFlags(it.args)
      }
    }

    if (System.getProperty("com.sun.management.jmxremote") == "true") {
      serviceAsync<InvokerService>().register({ PerformanceTestSpan.TRACER },
                                               { PerformanceTestSpan.getContext() },
                                               { takeFullScreenshot(it) })
    }
    if (AppMode.isLightEdit()) {
      serviceAsync<LightEditService>().editorManager.addListener(object : LightEditorListener {
        override fun afterSelect(editorInfo: LightEditorInfo?) {
          runWithModalProgressBlocking(ModalTaskOwner.guess(), "") {
            logStats("LightEditor")
          }
          runOnProjectInit(LightEditService.getInstance().project!!)
        }
      })
    }
    if (ApplicationManagerEx.isInIntegrationTest() && AppMode.isHeadless() && AppMode.isCommandLine()) {
      MessagePool.getInstance().addAdvisor(toErrorDirReporter)
      sweepExistingErrors()
      LOG.info("Error watcher has started in headless mode")
    }
  }

  internal class MyAppLifecycleListener : AppLifecycleListener {
    init {
      if (TEST_SCRIPT_FILE_PATH == null) {
        throw ExtensionNotApplicableException.create()
      }
    }

    override fun appFrameCreated(commandLineArgs: List<String>) {
      val messagePool = MessagePool.getInstance()
      LOG.info("Error watcher has started")
      messagePool.addAdvisor(toErrorDirReporter)
      @Suppress("RAW_RUN_BLOCKING")
      runBlocking { sweepExistingErrors() }
    }

    override fun appClosing() {
      ProjectLoadedService.screenshotJobs.forEach { it.cancel() }
      PerformanceTestSpan.endSpan()
    }
  }

  companion object {
    @JvmField
    val TEST_SCRIPT_FILE_PATH: String? = System.getProperty("testscript.filename")

    /** The script that runs right after the project opens, before the test script. */
    @JvmField
    val SETUP_SCRIPT_FILE_PATH: String? = System.getProperty("testscript.setup.filename")
  }
}

internal fun runPerformanceScript(project: Project?, script: String?, mustExitOnFailure: Boolean) {
  val playback = PlaybackRunnerExtended(script, CommandLogger(), project!!)
  val scriptCallback = playback.run()
  CommandsRunner.setActionCallback(scriptCallback)
  registerOnFinishRunnables(scriptCallback, mustExitOnFailure)
}

private const val INDEXING_PROFILER_PREFIX = "%%profileIndexing"

private fun initializeProfilerSettingsForIndexing(): Pair<String, List<String>>? {
  try {
    val lines = Files.readAllLines(getTestFile())
    for (line in lines) {
      if (line.startsWith(INDEXING_PROFILER_PREFIX)) {
        val command = line.substring(INDEXING_PROFILER_PREFIX.length).trim().split("\\s+".toRegex(), limit = 2)
        val indexingActivity = command[0]
        val profilingParameters = if (command.size > 1) {
          command[1].trim().split(',').dropLastWhile { it.isEmpty() }
        }
        else {
          ArrayList()
        }
        return Pair(indexingActivity, profilingParameters)
      }
    }
  }
  catch (_: IOException) {
    System.err.println(PerformanceTestingBundle.message("startup.script.read.error"))
    ApplicationManagerEx.getApplicationEx().exit(true, true, 1)
  }
  return null
}

/** Whether the test script or the setup script has a line to run. A missing script has none. */
internal fun hasStartupScriptCommands(): Boolean {
  return listOfNotNull(ProjectLoaded.TEST_SCRIPT_FILE_PATH, ProjectLoaded.SETUP_SCRIPT_FILE_PATH).any { path ->
    val file = Path.of(path)
    Files.isRegularFile(file) && Files.readAllLines(file).any { it.isNotBlank() }
  }
}

/** The setup script, or `null` when Starter gave none. */
private fun getSetupFile(): Path? {
  val file = Path.of(ProjectLoaded.SETUP_SCRIPT_FILE_PATH ?: return null)
  if (!Files.isRegularFile(file)) {
    System.err.println(PerformanceTestingBundle.message("startup.noscript", file.toAbsolutePath().toString()))
    ApplicationManagerEx.getApplicationEx().exit(true, true, 1)
  }
  return file
}

private fun runScriptFromFile(project: Project) {
  val scriptCallback = runScript(project, getTestFile())
  CommandsRunner.setActionCallback(scriptCallback)
  registerOnFinishRunnables(future = scriptCallback, mustExitOnFailure = true)
}

private fun runScript(project: Project, file: Path): CompletableFuture<*> {
  val playback = PlaybackRunnerExtended("%include $file", CommandLogger(), project)
  playback.scriptDir = file.parent.toFile()
  if (SystemProperties.getBooleanProperty(ReporterCommandAsTelemetrySpan.USE_SPAN_WRAPPER_FOR_COMMAND, false)) {
    playback.setCommandStartStopProcessor(ReporterCommandAsTelemetrySpan())
  }
  return playback.run()
}

@Suppress("RAW_RUN_BLOCKING")
private fun registerOnFinishRunnables(future: CompletableFuture<*>, mustExitOnFailure: Boolean) {
  future
    .thenRun { LOG.info("Execution of the script has been finished successfully") }
    .exceptionally(Function { e ->
      ApplicationManager.getApplication().executeOnPooledThread {
        if (ApplicationManagerEx.isInIntegrationTest()) {
          storeFailureToFile(e)
        }
        runBlocking {
          takeScreenshotOfAllWindows("onFailure")
        }
        val threadDump = """
            Thread dump before IDE termination:
            ${ThreadDumper.dumpThreadsToString()}
            """.trimIndent()
        LOG.info(threadDump)
        if (mustExitOnFailure) {
          ApplicationManagerEx.getApplicationEx().exit(true, true, 1)
        }
      }
      null
    })
}

/**
 * Starter framework reads the file failure_cause.txt to fail the test if a command failed.
 */
private fun storeFailureToFile(errorMessage: Throwable) {
  try {
    val failureCauseFile = LogDirHandler.currentLogDir().resolve("failure_cause.txt")
    Files.writeString(failureCauseFile, errorMessage.message + "\n" + errorMessage.stackTraceToString())
  }
  catch (e: Exception) {
    LOG.error(e.message)
  }
}

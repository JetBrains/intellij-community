package com.intellij.tools.ide.starter.dockerized

import com.github.dockerjava.api.exception.DockerException
import com.intellij.tools.ide.starter.dockerized.ssh.filesToCopy
import com.intellij.tools.ide.starter.dockerized.ssh.prepareSshClientIn
import com.intellij.tools.ide.starter.dockerized.ssh.sshProjectServedHere
import com.intellij.tools.ide.starter.dockerized.ssh.sshClientLaunchedHere
import com.intellij.tools.ide.starter.dockerized.ssh.trustSshHostKeys
import com.intellij.ide.starter.ide.InstalledIde
import com.intellij.ide.starter.models.BindMode
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.models.SystemBind
import com.intellij.ide.starter.models.VMOptions
import com.intellij.ide.starter.path.GlobalPaths
import com.intellij.ide.starter.ide.LinuxIdeDistribution
import com.intellij.ide.starter.report.ErrorReporter
import com.intellij.ide.starter.runner.IDEProcess
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.runner.SetupException
import com.intellij.ide.starter.runner.events.IdeAfterLaunchEvent
import com.intellij.ide.starter.runner.events.IdeBeforeLaunchEvent
import com.intellij.ide.starter.runner.events.IdeLaunchEvent
import com.intellij.ide.starter.screenRecorder.IDEScreenRecorder
import com.intellij.tools.ide.starter.bus.EventsBus
import com.intellij.tools.ide.util.common.logOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.testcontainers.containers.GenericContainer
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.isRegularFile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** How long one `ps` exec of the poll loop may take. It takes well under a second in a running container. */
private val PROCESS_LIST_TIMEOUT: Duration = 10.seconds

/** How long the waits for the IDE start and the IDE exit pause between two polls of the processes. */
private val PROCESS_POLL_INTERVAL: Duration = 2.seconds

/** How long `awaitIdeStart` waits for the first IDE process in a started container. */
private val IDE_PROCESS_START_TIMEOUT: Duration = 30.seconds

class DockerIDEProcess : IDEProcess {
  override suspend fun run(runContext: IDERunContext): IDEStartResult {
    var isRunSuccessful = true
    try {
      with(runContext) {
        EventsBus.postAndWaitProcessing(IdeBeforeLaunchEvent(runContext))
        val ideArgs = commandLine(this).args
        val role = containerRole(ideArgs)
        val isHeadless = role == DockerAliasResolverProvider.backendAlias
        addVMOptionsPatch {
          // Bind JMX on all interfaces inside the container, but never advertise 0.0.0.0 as the RMI host.
          // Child RMI clients inside the IDE (for example Maven server startup) reuse java.rmi.server.hostname
          // and then try to connect to 0.0.0.0, which fails in dockerized runs.
          val rmiAdvertisedHost = if (role == DockerAliasResolverProvider.backendAlias) DockerAliasResolverProvider.backendAlias else "127.0.0.1"
          addSystemProperty("java.rmi.server.hostname", rmiAdvertisedHost)
          addSystemProperty("com.sun.management.jmxremote.host", "0.0.0.0")
          // The system directory is a bind mount. On Docker Desktop for macOS a socket there takes no permission change,
          // and the IDE could not lock the directory, so the socket of `DirectoryLock` goes into /tmp of the container (AT-5778).
          addSystemProperty("ij.dir.lock.redirect", true)
          if (data().any { it.contains("-Drdct.tests.backendJmxHost") }) {
            addSystemProperty("rdct.tests.backendJmxHost", DockerAliasResolverProvider.backendAlias)
          }
        }
        val repoDir = GlobalPaths.instance.intelliJOutDirectory.toAbsolutePath().toString().substringBefore("/out")

        val vmOptions: VMOptions = calculateVmOptions()
        val startConfig = testContext.ide.startConfig(vmOptions, logsDir)

        val portOptionPrefixes = setOf(
          "-agentlib:jdwp",
          "-Dcom.sun.management.jmxremote.port",
          "-Dcom.sun.management.jmxremote.rmi.port",
          "-Drpc.port",
        )

        val portsToPopulate = vmOptions.data()
          .asSequence()
          .filter { option -> portOptionPrefixes.any(option::startsWith) }
          .mapNotNull { option -> option.split("=", ":").last().toIntOrNull() }
          .toList()

        if (startConfig is Closeable) {
          EventsBus.subscribeOnce(this) { event: IdeAfterLaunchEvent ->
            if (event.runContext === this) {
              startConfig.close()
            }
          }
        }
        // the backend reads its options only up to the project path
        val finalArgs: List<String> = startConfig.commandLine + ideArgs.flatMap { arg ->
          if (arg == "serverMode") listOf(arg, "-l", DockerAliasResolverProvider.backendAlias) else listOf(arg)
        }

        val extraBinds = buildContainerExtraBinds(commandLine = startConfig.commandLine, ide = testContext.ide,
                                                  projectHome = testContext._resolvedProjectHome, repoDir = Path.of(repoDir))
        // this container serves the run's SSH project, or connects to it, or neither - the two launches of a split run
        // ask this of different context objects, so at most one of the two answers
        val servedProject = testContext.sshProjectServedHere
        val sshClient = testContext.sshClientLaunchedHere
        // before the copy list below: the client's keys are copied in, so its `known_hosts` has to be written by now
        sshClient?.trustSshHostKeys()
        val filesToCopy = servedProject?.filesToCopy ?: sshClient?.filesToCopy ?: emptyList()
        // a dockerized run records itself, on the only display there is one of, so all this side does is name the file -
        // under the launch's log directory, which is on a bind mount, so nothing has to be copied out of the container
        // afterwards. A headless container runs no X server, so there is nothing in it to record.
        val screenRecordingFile = if (isHeadless) null
                                  else IDEScreenRecorder.recordingDirIn(lastIdeReportingData.logsDir).createDirectories()
                                    .resolve("${IDEScreenRecorder.recordingFilePrefix()}.mkv")

        val config = ContainerConfig(arguments = finalArgs,
                                     portsToPopulate = portsToPopulate,
                                     env = vmOptions.environmentVariables,
                                     workingDir = repoDir,
                                     networkAlias = role,
                                     isHeadless = isHeadless,
                                     extraBinds = extraBinds,
                                     filesToCopy = filesToCopy,
                                     screenRecordingFile = screenRecordingFile)
        logOutput("[DOCKER] Launching ${role} container for '${testContext.testName}':" +
                  "\n   portsToPopulate=$portsToPopulate" +
                  "\n   env keys=${vmOptions.environmentVariables.keys.sorted()}" +
                  "\n   testProject=${this.testContext._resolvedProjectHome}" +
                  "\n   workingDir=$repoDir" +
                  "\n   extraBinds=${extraBinds.map { "${it.source}->${it.target}(${it.mode})" }}" +
                  "\n   filesToCopy=${filesToCopy.map { "${it.local}->${it.pathInContainer}" }}" +
                  "\n   screenRecordingFile=${screenRecordingFile ?: "<none>"}" +
                  "\n   args.size=${finalArgs.size}  tail=${finalArgs.takeLast(4)}")
        val isIdeProcess = ideProcessMatcher(startConfig.commandLine)
        val executionTime = measureTime {
          cleanupStaleDirectoryLockFiles()
          val ideContainer = IdeContainer(config)
          val docker = ideContainer.container
          currentCoroutineContext().ensureActive()
          docker.start()
          try {
            logContainerRuntimeInfo(docker)
            // each side claims the copies the container was built with before the IDE gets to them; the serving side
            // also gets its sshd, up before the frontend container - its only client - exists
            servedProject?.startSshdIn(docker)
            sshClient?.prepareSshClientIn(docker)
            EventsBus.postAndWaitProcessing(IdeLaunchEvent(runContext = this, ideProcess = DockerIDEHandle(ideContainer)))
            awaitIdeStart(docker, isIdeProcess)
            awaitIdeExit(docker, isIdeProcess)
            awaitOwnExit(docker)
          }
          finally {
            // anything throwing in there - sshd's start included - would leave the container behind; its output is
            // streamed as it comes and its logs are on bind mounts, so stopping it takes no diagnostics away
            runCatching { docker.stop() }.onFailure { logOutput("[DOCKER] failed to stop ${docker.shortId}: ${it.message}") }
          }
        }
        return IDEStartResult(runContext = this, executionTime = executionTime, vmOptionsDiff = startConfig.vmOptionsDiff())
      }
    }
    catch (e: Exception) {
      isRunSuccessful = false
      throw e
    }
    finally {
      try {
        EventsBus.postAndWaitProcessing(IdeAfterLaunchEvent(runContext = runContext, isRunSuccessful = isRunSuccessful))
        LinuxIdeDistribution.reportMissingWindowManager(runContext.originalIdeReportingData.logsDir)
        ErrorReporter.instance.reportErrorsAsFailedTests(runContext)
      }
      finally {
        runContext.publishArtifacts()
      }
    }
  }

  /**
   * Waits for the container to exit by itself, because [GenericContainer.stop] is a `docker kill`: no grace period, and
   * so no file the container still has open. A headful run's PID 1 outlives the IDE to close one - `ffmpeg` writes the
   * recording when it closes it, and leaves 0 bytes if killed first.
   *
   * Bounded: a container that will not exit is no reason to hang a run, since that kill follows either way.
   */
  private suspend fun awaitOwnExit(container: GenericContainer<*>, timeout: Duration = 15.seconds) {
    val exited = withTimeoutOrNull(timeout) {
      while (container.isRunning) {
        delay(200.milliseconds)
      }
    }
    if (exited == null) {
      logOutput("[DOCKER] ${container.shortId} is still running $timeout after its IDE exited, so it is stopped the hard way now")
    }
  }

  /**
   * Waits until a poll of [container] shows an IDE process.
   * Throws [SetupException] when the container stops first, or when no poll within [IDE_PROCESS_START_TIMEOUT] shows one.
   * A poll without a process list does not end the wait.
   */
  private suspend fun awaitIdeStart(container: GenericContainer<*>, isIdeProcess: (String) -> Boolean) {
    var lastPoll = "none"
    val started = withTimeoutOrNull(IDE_PROCESS_START_TIMEOUT) {
      while (container.isRunning) {
        val processes = processList(container)
        if (processes != null && processes.any(isIdeProcess)) return@withTimeoutOrNull true
        lastPoll = processes?.toString() ?: "no process list"
        delay(PROCESS_POLL_INTERVAL)
      }
      false
    }
    if (started == true) return
    val outcome = if (started == false) "stopped, and no poll showed an IDE process"
                  else "showed no IDE process within $IDE_PROCESS_START_TIMEOUT"
    throw SetupException("[DOCKER] ${container.shortId} $outcome. The last poll: $lastPoll")
  }

  /**
   * Waits until a poll of [container] shows no IDE process, or until the container stops.
   * A poll without a process list does not end the wait.
   */
  private suspend fun awaitIdeExit(container: GenericContainer<*>, isIdeProcess: (String) -> Boolean) {
    while (container.isRunning) {
      val processes = processList(container)
      if (processes != null && processes.none(isIdeProcess)) return
      delay(PROCESS_POLL_INTERVAL)
    }
  }

  /**
   * The command lines of the processes in [container].
   * Null when the `ps` exec does not end within [PROCESS_LIST_TIMEOUT], fails, or Docker rejects it.
   * An empty output of such an exec does not mean that the container has no process.
   */
  private suspend fun processList(container: GenericContainer<*>): List<String>? {
    val result = try {
      withTimeoutOrNull(PROCESS_LIST_TIMEOUT) {
        runInterruptible(Dispatchers.IO) { container.execInContainer("ps", "-eo", "args=") }
      }
    }
    catch (e: DockerException) {
      // The container can stop before or during the exec. Docker then answers with an error, such as 404 or 409.
      logOutput("[DOCKER] ps exec failed in Docker with HTTP ${e.httpStatus}: ${e.message}")
      return null
    }
    if (result == null) {
      logOutput("[DOCKER] ps exec did not end within $PROCESS_LIST_TIMEOUT")
      return null
    }
    if (result.exitCode != 0) {
      logOutput("[DOCKER] ps exec failed with exit code ${result.exitCode}: ${result.stderr.trim()}")
      return null
    }
    return result.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
  }

  /**
   * Matches the command line of the IDE process.
   * The native launcher of an installer runs the JVM in its own process, so that process has the launcher path.
   * The launcher is the last element of [commandLine], after the window manager script.
   * An IDE from the sources runs in a `java` process.
   */
  private fun IDERunContext.ideProcessMatcher(commandLine: List<String>): (String) -> Boolean {
    if (testContext.ide.isFromSources) {
      return { process -> process.substringBefore(' ').substringAfterLast('/') == "java" }
    }
    val launcher = commandLine.last()
    return { process -> process == launcher || process.startsWith("$launcher ") }
  }

  private fun containerRole(args: List<String>): String = when {
    args.contains("serverMode") -> DockerAliasResolverProvider.backendAlias
    // 'unifiedIde' is the frontend of an IJ Light run: it opens the project on its own and joins the backend only later,
    // but it is a frontend from the first moment, so it gets the frontend's alias and its headful container
    args.contains("thinClient") || args.contains("thinClient-headless") || args.contains("unifiedIde") -> DockerAliasResolverProvider.frontendAlias
    else -> "MONOLITH"
  }

  private fun buildContainerExtraBinds(commandLine: List<String>, ide: InstalledIde, projectHome: Path?, repoDir: Path): List<SystemBind> = buildList {
    /**
     * Derive the host-downloaded JBR mount from the resolved IDE start config.
     *
     * `IdeFromCodeInstaller`'s command line has an absolute `javaBin` path after the window manager prefix
     * of `LinuxIdeDistribution.linuxCommandLine`. On CI it lives outside `workingDir` (under `agent.persistent.cache`).
     * Installer-based runs have no `java` arg, so the fileName check below skips them.
     */
    commandLine.asSequence()
      .mapNotNull { runCatching { Path.of(it) }.getOrNull() }
      .firstOrNull { it.isAbsolute && it.fileName?.toString() == "java" }
      ?.parent?.parent
      ?.let { add(SystemBind(it.toString(), it.toString(), BindMode.READ_ONLY)) }

    /**
     * Shared `ide-tests` root — covers the argsFile (`<testHomePath>/tmp/perf-vmOps-*`),
     * `testContext.paths.testHome` (logs, snapshots, reports, config, system), caches, etc.
     */
    val testHome = GlobalPaths.instance.testHomePath
    add(SystemBind(testHome.toString(), testHome.toString(), BindMode.READ_WRITE))

    // a prebuilt dev distribution lives in the Bazel output tree, behind a runfiles symlink that the command line spells;
    // the composed tree holds real files and relative links within the home only (build/openspec/specs/composition/spec.md), so it is bound alone
    fun bindIfNotShared(path: Path, mode: BindMode) {
      if (!path.startsWith(repoDir) && !path.startsWith(testHome)) {
        add(SystemBind(path.toRealPath().toString(), path.toString(), mode))
      }
    }

    // the launcher of a build reads the VM options file next to the IDE home, so the parent is bound with the build.
    // All docker runs on the build share that file. The backend and the frontend of a split-mode run both write it,
    // and this is safe: RemDevDriverRunner starts the frontend only after the backend IDE gives its join link.
    val installationPath = ide.installationPath
    bindIfNotShared(if (ide.isFromSources) installationPath else installationPath.parent, BindMode.READ_ONLY)
    projectHome?.let { bindIfNotShared(it, BindMode.READ_WRITE) }
  }

  private fun IDERunContext.cleanupStaleDirectoryLockFiles() {
    val configDir = testContext.paths.configDir
    val systemDir = testContext.paths.systemDir
    val portFile = systemDir.resolve(".port")

    // Each dockerized IDE launch runs in a fresh container but reuses the host-mounted config/system
    // directories. DirectoryLock creates these files with CREATE_NEW, so stale markers from the
    // previous container prevent the restarted IDE from acquiring its single-instance lock.
    runCatching {
      if (portFile.isRegularFile()) {
        val redirectedSocketPath = Files.readString(portFile).trim()
        if (redirectedSocketPath.startsWith("/")) {
          Path.of(redirectedSocketPath).deleteIfExists()
        }
      }
    }.onFailure {
      logOutput("[DOCKER] Failed to inspect stale directory lock port file at $portFile: ${it.message}")
    }

    listOf(
      configDir.resolve(".lock"),
      systemDir.resolve(".port"),
      systemDir.resolve("port.lock"),
      systemDir.resolve("token"),
    ).forEach { path ->
      runCatching { path.deleteIfExists() }
        .onFailure { logOutput("[DOCKER] Failed to delete stale directory lock file $path: ${it.message}") }
    }
  }


  private fun logContainerRuntimeInfo(container: GenericContainer<*>) {
    val info = runCatching { container.containerInfo }.getOrNull()
    val ip = info?.networkSettings?.ipAddress ?: "<unknown>"
    val mappedPorts = info?.networkSettings?.ports?.bindings
                        ?.mapValues { (_, bindings) -> bindings?.joinToString(",") { "${it.hostIp}:${it.hostPortSpec}" } ?: "<none>" }
                      ?: emptyMap()
    logOutput("[DOCKER]   started id=${container.shortId}  containerIp=$ip  mappedPorts=$mappedPorts")
  }
}
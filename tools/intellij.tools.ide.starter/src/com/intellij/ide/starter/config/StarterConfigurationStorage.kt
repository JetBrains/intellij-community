package com.intellij.ide.starter.config

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.runner.CurrentTestMethod
import com.intellij.ide.starter.runner.DevBuildServerRunner
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val SPLIT_MODE_ENABLED = "SPLIT_MODE_ENABLED"
private const val ENV_ENABLE_CLASS_FILE_VERIFICATION = "ENABLE_CLASS_FILE_VERIFICATION"
private const val ENV_USE_LATEST_DOWNLOADED_IDE_BUILD = "USE_LATEST_DOWNLOADED_IDE_BUILD"
private const val ENV_JUNIT_RUNNER_USE_INSTALLER = "JUNIT_RUNNER_USE_INSTALLER"
private const val INSTALLER_INCLUDE_RUNTIME_MODULE_REPOSITORY = "INSTALLER_INCLUDE_RUNTIME_MODULE_REPOSITORY"
private const val ENV_LOG_ENVIRONMENT_VARIABLES = "LOG_ENVIRONMENT_VARIABLES"
private const val IGNORED_TEST_FAILURE_PATTERN = "IGNORED_TEST_FAILURE_PATTERN"
private const val ENV_USE_DOCKER_CONTAINER = "USE_DOCKER_CONTAINER"
private const val AFTER_EACH_MESSAGE_BUS_CLEANUP = "AFTER_EACH_MESSAGE_BUS_CLEANUP"
private const val ENV_JBR_DEV_SERVER_VERSION = "JBR_DEV_SERVER_VERSION"
private const val ENABLE_SCRAMBLING_FOR_DEVSERVER = "ENABLE_SCRAMBLING_FOR_DEVSERVER"
private const val ENV_MONITORING_DUMPS_INTERVAL_SECONDS = "MONITORING_DUMPS_INTERVAL_SECONDS"
private const val ENV_SKIP_PERIODIC_IDE_THREAD_DUMPS = "SKIP_PERIODIC_IDE_THREAD_DUMPS"
private const val ENV_COROUTINE_SCOPES_CANCEL_TIMEOUT_MS = "COROUTINE_SCOPES_CANCEL_TIMEOUT_MS"
private const val ENV_DEBUG_LOGGING_ENABLED = "DEBUG_LOGGING_ENABLED"
private const val ENV_SCREEN_RECORDING_ENABLED = "SCREEN_RECORDING_ENABLED"
private const val ENV_DRIVER_INFO_OVERLAYS_ENABLED = "DRIVER_INFO_OVERLAYS_ENABLED"
private const val ENV_DRIVER_TRACE_ENABLED = "DRIVER_TRACE_ENABLED"
private const val ENV_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT = "STARTER_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT"

val starterConfigurationStorageDefaults = mapOf<String, String>(
  ENV_ENABLE_CLASS_FILE_VERIFICATION to System.getenv(ENV_ENABLE_CLASS_FILE_VERIFICATION),
  ENV_USE_LATEST_DOWNLOADED_IDE_BUILD to System.getenv(ENV_USE_LATEST_DOWNLOADED_IDE_BUILD),
  ENV_JUNIT_RUNNER_USE_INSTALLER to System.getenv(ENV_JUNIT_RUNNER_USE_INSTALLER),
  ENV_USE_DOCKER_CONTAINER to System.getenv(ENV_USE_DOCKER_CONTAINER),
  INSTALLER_INCLUDE_RUNTIME_MODULE_REPOSITORY to "false",
  IGNORED_TEST_FAILURE_PATTERN to System.getenv(IGNORED_TEST_FAILURE_PATTERN),
  AFTER_EACH_MESSAGE_BUS_CLEANUP to System.getenv().getOrDefault(AFTER_EACH_MESSAGE_BUS_CLEANUP, "false"),
  ENV_LOG_ENVIRONMENT_VARIABLES to CIServer.instance.isBuildRunningOnCI.toString(),
  SPLIT_MODE_ENABLED to System.getenv().getOrDefault("REMOTE_DEV_RUN", "false"),
  ENV_JBR_DEV_SERVER_VERSION to System.getenv(ENV_JBR_DEV_SERVER_VERSION),
  ENABLE_SCRAMBLING_FOR_DEVSERVER to System.getenv().getOrDefault("ENABLE_SCRAMBLING_FOR_DEVSERVER", "false"),
  ENV_MONITORING_DUMPS_INTERVAL_SECONDS to System.getenv().getOrDefault(ENV_MONITORING_DUMPS_INTERVAL_SECONDS, "60"),
  ENV_SKIP_PERIODIC_IDE_THREAD_DUMPS to System.getenv().getOrDefault(ENV_SKIP_PERIODIC_IDE_THREAD_DUMPS, "false"),
  ENV_DEBUG_LOGGING_ENABLED to System.getenv().getOrDefault(ENV_DEBUG_LOGGING_ENABLED, "false"),
  ENV_SCREEN_RECORDING_ENABLED to System.getenv().getOrDefault(ENV_SCREEN_RECORDING_ENABLED, "false"),
  ENV_DRIVER_INFO_OVERLAYS_ENABLED to System.getenv(ENV_DRIVER_INFO_OVERLAYS_ENABLED),
  ENV_DRIVER_TRACE_ENABLED to System.getenv().getOrDefault(ENV_DRIVER_TRACE_ENABLED, ""),
  ENV_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT to System.getenv().getOrDefault(ENV_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT, "false"),
).filter { entry ->
  @Suppress("SENSELESS_COMPARISON")
  entry.value != null
}

fun ConfigurationStorage.Companion.useLatestDownloadedIdeBuild() = instance().getBoolean(ENV_USE_LATEST_DOWNLOADED_IDE_BUILD)

// installer is used by default when intellij.tools.ide.starter.build.server is not available -> DevBuildServerRunner.instance.isDevBuildSupported() == false (e.g. for clients)
fun ConfigurationStorage.Companion.useInstaller(): Boolean = instance().getOrDefault(ENV_JUNIT_RUNNER_USE_INSTALLER, DevBuildServerRunner.instance.isDevBuildSupported().not().toString()).toBoolean()
fun ConfigurationStorage.Companion.useInstaller(value: Boolean) = instance().put(ENV_JUNIT_RUNNER_USE_INSTALLER, value)

fun ConfigurationStorage.Companion.useDockerContainer(): Boolean = instance().getBoolean(ENV_USE_DOCKER_CONTAINER)
fun ConfigurationStorage.Companion.useDockerContainer(value: Boolean) = instance().put(ENV_USE_DOCKER_CONTAINER, value)

/** The name of the test machine inside the container of an IDE. */
const val DOCKER_TEST_MACHINE_HOST: String = "host.docker.internal"

/** The name of the backend container of a split mode run. The frontend container reaches the backend by it. */
const val DOCKER_BACKEND_HOST: String = "ide-starter-backend"

/**
 *  Is it necessary to include [runtime module repository](psi_element://com.intellij.platform.runtime.repository) in the installed IDE?
 */
fun ConfigurationStorage.Companion.includeRuntimeModuleRepositoryInIde(): Boolean = instance().getBoolean(INSTALLER_INCLUDE_RUNTIME_MODULE_REPOSITORY)
fun ConfigurationStorage.Companion.includeRuntimeModuleRepositoryInIde(value: Boolean) = instance().put(INSTALLER_INCLUDE_RUNTIME_MODULE_REPOSITORY, value)

/** Log env variables produced by [com.intellij.ide.starter.process.exec.ProcessExecutor] */
fun ConfigurationStorage.Companion.logEnvVariables() = instance().getBoolean(ENV_LOG_ENVIRONMENT_VARIABLES)

/**
 * This flag is supposed to be used only from the test framework/command handlers, not from tests themselves.
 * Tests should know nothing about the environment they are running in and only contain the test scenario.
 */
fun ConfigurationStorage.Companion.splitMode(): Boolean = instance().getBoolean(SPLIT_MODE_ENABLED)
fun ConfigurationStorage.Companion.splitMode(value: Boolean) = instance().put(SPLIT_MODE_ENABLED, value)

fun ConfigurationStorage.Companion.classFileVerification(): Boolean = instance().getBoolean(ENV_ENABLE_CLASS_FILE_VERIFICATION)
fun ConfigurationStorage.Companion.classFileVerification(value: Boolean) = instance().put(ENV_ENABLE_CLASS_FILE_VERIFICATION, value)

fun ConfigurationStorage.Companion.logEnvironmentVariables(): Boolean = instance().getBoolean(ENV_LOG_ENVIRONMENT_VARIABLES)
fun ConfigurationStorage.Companion.logEnvironmentVariables(value: Boolean) = instance().put(ENV_LOG_ENVIRONMENT_VARIABLES, value)

fun ConfigurationStorage.Companion.useLastDownloadedBuild(): Boolean = instance().getBoolean(ENV_USE_LATEST_DOWNLOADED_IDE_BUILD)
fun ConfigurationStorage.Companion.useLastDownloadedBuild(value: Boolean) = instance().put(ENV_USE_LATEST_DOWNLOADED_IDE_BUILD, value)

fun ConfigurationStorage.Companion.ignoredTestFailuresPattern(pattern: String) = instance().put(IGNORED_TEST_FAILURE_PATTERN, pattern)
fun ConfigurationStorage.Companion.ignoredTestFailuresPattern(): String? = instance().get(IGNORED_TEST_FAILURE_PATTERN)

fun ConfigurationStorage.Companion.monitoringDumpsIntervalSeconds(value: Int) = instance().put(ENV_MONITORING_DUMPS_INTERVAL_SECONDS, value.toString())
fun ConfigurationStorage.Companion.monitoringDumpsIntervalSeconds(): Int = instance().get(ENV_MONITORING_DUMPS_INTERVAL_SECONDS)?.toIntOrNull()
                                                                           ?: error("No value for $ENV_MONITORING_DUMPS_INTERVAL_SECONDS")

/**
 * Whether to skip the periodic `jstack` thread dumps that [com.intellij.ide.starter.runner.IDERunContext.startCollectThreadDumpsLoop]
 * takes of the IDE under test every [monitoringDumpsIntervalSeconds].
 */
fun ConfigurationStorage.Companion.skipPeriodicIdeThreadDumps(): Boolean = instance().getBoolean(ENV_SKIP_PERIODIC_IDE_THREAD_DUMPS)
fun ConfigurationStorage.Companion.skipPeriodicIdeThreadDumps(value: Boolean) = instance().put(ENV_SKIP_PERIODIC_IDE_THREAD_DUMPS, value)

/**
 * By default, Message bus cleanup is performed after each test container run. This is needed to prevent side effects when once IDE run is used among several tests methods.
 * To prevent subscriptions of the current test affecting other tests in one test container, consider using `EventsBus.subscribeOnce` or unsubscribing.
 */
fun ConfigurationStorage.Companion.afterEachMessageBusCleanup() = instance().getBoolean(AFTER_EACH_MESSAGE_BUS_CLEANUP)
fun ConfigurationStorage.Companion.afterEachMessageBusCleanup(value: Boolean) = instance().put(AFTER_EACH_MESSAGE_BUS_CLEANUP, value)

const val JBR_PATH_SYSTEM_PROPERTY: String = "intellij.test.jbr.path"

/**
 * If ENV variable like `17.0.10b1171.14` otherwise the value will be read from `community/build/dependencies/dependencies.properties`
 */
fun ConfigurationStorage.Companion.jbrVersionForDevServer(): String? = instance().getOrNull(ENV_JBR_DEV_SERVER_VERSION)

/**
 * Path to a JBR home on the local filesystem.
 * on macOS that is usually the directory ending in `Contents/Home`
 */
fun ConfigurationStorage.Companion.localJbrPath(): String? =
  System.getProperty(JBR_PATH_SYSTEM_PROPERTY)?.takeIf { it.isNotBlank() }

fun ConfigurationStorage.Companion.isScramblingEnabled(): Boolean = instance().getBoolean(ENABLE_SCRAMBLING_FOR_DEVSERVER)

/**
 * To enable scrambling on TC, you have to have:
 * `jps.auth.spaceUsername` and `jps.auth.spacePassword` otherwise you will get error: `Credentials are missing, unable to download from`
 *
 * Note that enabling scrambling increase the run of dev server by 5 minutes tests might require bigger timeout.
 */
fun ConfigurationStorage.Companion.enableScrambling() = instance().put(ENABLE_SCRAMBLING_FOR_DEVSERVER, true)
fun ConfigurationStorage.Companion.disableScrambling() = instance().put(ENABLE_SCRAMBLING_FOR_DEVSERVER, false)

fun ConfigurationStorage.Companion.isScreenRecordingEnabled(): Boolean = instance().getBoolean(ENV_SCREEN_RECORDING_ENABLED)
fun ConfigurationStorage.Companion.enableScreenRecording() = instance().put(ENV_SCREEN_RECORDING_ENABLED, true)

/**
 * Tells if a Driver step shows its name in an overlay on the IDE, and a failed step shows its failure, in every test.
 * Without a value, the overlays are on in every test, except a test with `com.intellij.ide.starter.junit5.PerformanceTest`.
 */
fun ConfigurationStorage.Companion.driverInfoOverlaysEnabled(): Boolean? = instance().getOrNull(ENV_DRIVER_INFO_OVERLAYS_ENABLED)?.toBoolean()
fun ConfigurationStorage.Companion.driverInfoOverlaysEnabled(value: Boolean): Unit = instance().put(ENV_DRIVER_INFO_OVERLAYS_ENABLED, value)

/**
 * Performance tests require `DRIVER_TRACE_ENABLED=true` to record a trace.
 * By default, Starter records each outer Driver context in the reports directory of the test.
 * The trace contains the steps, failures, and screenshots of the whole screen. Set `DRIVER_TRACE_ENABLED=false` to disable recording.
 * Open the archive locally with `npx playwright show-trace <path-to-zip>`.
 */
fun ConfigurationStorage.Companion.driverTraceEnabled(): Boolean =
  instance().getOrNull(ENV_DRIVER_TRACE_ENABLED)?.toBoolean() ?: (CurrentTestMethod.get()?.isPerformanceTest != true)
fun ConfigurationStorage.Companion.driverTraceEnabled(value: Boolean): Unit = instance().put(ENV_DRIVER_TRACE_ENABLED, value)

var ConfigurationStorage.Companion.coroutineScopesCancellationTimeout: Duration
  get() = instance().get(ENV_COROUTINE_SCOPES_CANCEL_TIMEOUT_MS) { (it ?: "10000").toLong().milliseconds }
  set(value) = instance().put(ENV_COROUTINE_SCOPES_CANCEL_TIMEOUT_MS, value.inWholeMilliseconds.toString())

var ConfigurationStorage.Companion.starterDebugEnabled: Boolean
  get() = instance().get(ENV_DEBUG_LOGGING_ENABLED).toBoolean()
  set(value) = instance().put(ENV_DEBUG_LOGGING_ENABLED, value)

/**
 * Whether local IDE runs terminate leftover Windows descendants after a normal IDE exit by default.
 */
fun ConfigurationStorage.Companion.cleanUpWindowsDescendantsOnExit(): Boolean =
  instance().getBoolean(ENV_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT)

fun ConfigurationStorage.Companion.cleanUpWindowsDescendantsOnExit(value: Boolean) =
  instance().put(ENV_CLEAN_UP_WINDOWS_DESCENDANTS_ON_EXIT, value)
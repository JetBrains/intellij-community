// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.execution.CommandLineUtil
import com.intellij.execution.Platform
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.execution.configurations.PathEnvironmentVariableUtil.getPathDirs
import com.intellij.execution.process.LocalProcessService
import com.intellij.execution.process.LocalPtyOptions
import com.intellij.execution.process.RawCommandLineString
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.SystemInfo
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecApi.EnvironmentVariablesDeferred
import com.intellij.platform.eel.EelExecPosixApi
import com.intellij.platform.eel.EelExecWindowsApi
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.EelPosixProcess
import com.intellij.platform.eel.EelProcessManagementPosixApi
import com.intellij.platform.eel.EelProcessManagementWindowsApi
import com.intellij.platform.eel.EelUserPosixInfo
import com.intellij.platform.eel.EelWindowsProcess
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.LocalEelExecApi
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.environmentVariablesAwaitReporter
import com.intellij.platform.eel.impl.base.EelExecApiEnvironmentVariableCache
import com.intellij.platform.eel.impl.base.bindProcessToScopeIfSet
import com.intellij.platform.eel.impl.base.commandLineForDebug
import com.intellij.platform.eel.impl.base.envWithPwd
import com.intellij.platform.eel.impl.base.lpCommandLine
import com.intellij.platform.eel.impl.base.needsCreateProcessW
import com.intellij.platform.eel.impl.local.windowsProcessApi.WindowsProcess
import com.intellij.platform.eel.impl.local.windowsProcessApi.WindowsProcessCreationException
import com.intellij.platform.eel.impl.local.windowsProcessApi.WindowsProcessException
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.utils.awaitProcessResult
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.eel.toSafeDeferred
import com.intellij.platform.util.annotations.VisibleToClasses
import com.intellij.util.EnvironmentUtil
import com.intellij.util.ShellEnvironmentReader
import com.intellij.util.fastutil.skip
import com.intellij.util.system.LowLevelLocalMachineAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.isDirectory
import kotlin.time.Duration.Companion.nanoseconds

@OptIn(EelDelicateApi::class)
@ApiStatus.Internal
@VisibleToClasses(
    "com.intellij.platform.ijent.functional.processes.EelExecApiTest",
)
class EelLocalExecPosixApi(
  private val platform: EelPlatform.Posix,
  private val userInfo: EelUserPosixInfo,
) : EelExecPosixApi, LocalEelExecApi {
  override suspend fun spawnProcess(
    generatedBuilder: EelExecApi.ExecuteProcessOptions,
  ): EelPosixProcess {
    val process = executeImpl(generatedBuilder)
    // `create` suspends, so cancellation here would leave a running process that no caller can kill.
    val r = try {
      val control = LocalProcessService.getInstance().getPtyControl(process)
      LocalEelPosixProcess.create(process, control?.let { it::setWindowSize }, platform)
    }
    catch (e: Throwable) {
      destroyUndeliveredProcess(process, e)
      throw e
    }
    generatedBuilder.bindProcessToScopeIfSet(r)
    return r
  }

  override val descriptor: EelDescriptor = LocalEelDescriptor

  private val environmentVariablesCache = EelExecApiEnvironmentVariableCache(::makeEnvironmentVariablesDeferred)

  @TestOnly
  fun clearCaches() {
    environmentVariablesCache.clear()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun environmentVariables(opts: EelExecApi.EnvironmentVariablesOptions): EnvironmentVariablesDeferred {
    val opts =
      opts as? EelExecPosixApi.PosixEnvironmentVariablesOptions
      ?: object : EelExecPosixApi.PosixEnvironmentVariablesOptions, EelExecApi.EnvironmentVariablesOptions by opts {}

    return when (val mode = opts.mode) {
      EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT -> {
        EnvironmentVariablesDeferred(SafeDeferred(CompletableDeferred(EnvironmentUtil.getEnvironmentMap())))
      }

      EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL -> {
        EnvironmentVariablesDeferred(SafeDeferred(CompletableDeferred(EnvironmentUtil.getSystemEnv())))
      }

      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE,
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> {
        environmentVariablesCache.getDeferred(mode, opts)
      }

      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL -> {
        environmentVariablesCache.getDeferred(EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE, opts)
      }
    }
  }

  private fun makeEnvironmentVariablesDeferred(mode: EelExecApi.EnvironmentVariablesOptions.Mode): SafeDeferred<Map<String, String>> {
    val interactive = when (mode) {
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_NON_INTERACTIVE -> false
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE -> true

      EelExecApi.EnvironmentVariablesOptions.Mode.DEFAULT,
      EelExecApi.EnvironmentVariablesOptions.Mode.MINIMAL,
      EelExecApi.EnvironmentVariablesOptions.Mode.LOGIN_INTERACTIVE_VIA_SHELL,
        -> error("unreachable")
    }

    return service<CoroutineScopeService>().coroutineScope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
      val reporter = environmentVariablesAwaitReporter()
      reporter?.started(descriptor, mode)
      val startNs = System.nanoTime()
      try {
        val shell = getUserShell()
        // Timeout is chosen at random.
        @OptIn(LowLevelLocalMachineAccess::class)
        val envs = ShellEnvironmentReader.readEnvironment(ShellEnvironmentReader.shellCommand(shell, null, interactive, null), 30_000).first
        reporter?.finished(descriptor, mode, (System.nanoTime() - startNs).nanoseconds, Result.success(envs))
        envs
      }
      catch (err: CancellationException) {
        reporter?.finished(descriptor, mode, (System.nanoTime() - startNs).nanoseconds, Result.failure(err))
        throw err
      }
      catch (err: Exception) {
        val wrapped = EelExecApi.EnvironmentVariablesException(err.message.orEmpty(), err)
        reporter?.finished(descriptor, mode, (System.nanoTime() - startNs).nanoseconds, Result.failure(wrapped))
        throw wrapped
      }
    }.toSafeDeferred { it }
  }

  private suspend fun getUserShell(): String {
    // Keep in sync with `get_shell` in ijent_service/processes/unix.rs
    //
    // Reasons for such complicated logic of getting the desired shell:
    // * The IDE process can inherit a different shell than the preferred user shell.
    // * Some tests run this code inside a Docker container with no defined `SHELL`.
    //   F.i., `docker run --rm ubuntu:24.04 printenv` shows no shell.
    val errorsToAttach = mutableListOf<Throwable>()

    var shell = when (platform) {
      is EelPlatform.Darwin -> {
        try {
          spawnProcess("dscl", ".", "-read", userInfo.home.toString(), "UserShell").eelIt()
            .awaitProcessResult()
            .takeIf { it.exitCode == 0 }
            ?.stdoutString
            ?.removePrefix("UserShell:")
            ?.trim()
        }
        catch (err: ExecuteProcessException) {
          // `getent` is absent in some busybox builds.
          errorsToAttach += err
          null
        }
      }

      is EelPlatform.FreeBSD, is EelPlatform.Linux -> {
        // TODO This code wasn't checked on BSD.
        var passwdLines =
          try {
            spawnProcess("getent", "passwd", userInfo.uid.toString()).eelIt()
              .awaitProcessResult()
              .takeIf { it.exitCode == 0 }
              ?.stdoutString
              ?.lines()
          }
          catch (err: ExecuteProcessException) {
            // `getent` is absent in some busybox builds.
            errorsToAttach += err
            null
          }

        if (passwdLines == null) {
          passwdLines = try {
            withContext(Dispatchers.IO) {
              Files.readAllLines(Path("/etc/passwd"))
            }
          }
          catch (err: IOException) {
            // It's an exceptional case. Unlikely a caller can handle this problem anyhow.
            // If it happens, it looks like a problem with the user's machine.
            errorsToAttach += err
            listOf()
          }
        }

        getShellFromPasswdRecords(passwdLines, userInfo.uid)
      }

      is EelPlatform.OHOS -> null // no OS-specific shell detection yet; use SHELL fallback below
    }

    if (shell == null) {
      // The last resort. It may be not what the user wants to see.
      LOG.info("Failed to get OS-specific shell. Falling back to environment variables.", errorsToAttach.lastOrNull())
      shell = System.getenv("SHELL")
    }

    if (shell == null) {
      // The last resort. It may be not what the user wants to see.
      LOG.info("Failed to get OS-specific shell. Using /bin/sh as a fallback", errorsToAttach.lastOrNull())
      shell = "/bin/sh"
    }

    return shell
  }


  override suspend fun findExeFilesInPath(binaryName: String): List<EelPath> =
    findExeFilesInPath(binaryName, LOG)

  override val processManagement: EelProcessManagementPosixApi
    get() = LocalEelPosixProcessManagementApi

  override suspend fun getUserLoginShell(): EelPath {
    return EelPath.parse(getUserShell(), descriptor)
  }

  override suspend fun createExternalCli(options: EelExecApi.ExternalCliOptions): EelExecApi.ExternalCliEntrypoint {
    TODO("Not yet implemented")
  }

  private companion object {
    val LOG = logger<EelLocalExecPosixApi>()
  }
}

@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.testFramework.junit5.eel.impl.EelTestWindowsApi",
)
class EelLocalExecWindowsApi : EelExecWindowsApi, LocalEelExecApi {
  override suspend fun spawnProcess(
    generatedBuilder: EelExecApi.ExecuteProcessOptions,
  ): EelWindowsProcess {
    val windowsOptions = generatedBuilder as? EelExecWindowsApi.ExecuteProcessWindowsOptions
    val process =
      if (windowsOptions != null && windowsOptions.needsCreateProcessW) executeWindowsImpl(windowsOptions)
      else executeImpl(generatedBuilder)
    val commandLineForDebug = generatedBuilder.commandLineForDebug
    // `create` suspends, so cancellation here would leave a running process that no caller can kill.
    val r = try {
      val control = LocalProcessService.getInstance().getPtyControl(process)
      LocalEelWindowsProcess.create(process, control?.let { it::setWindowSize }, commandLineForDebug)
    }
    catch (e: Throwable) {
      destroyUndeliveredProcess(process, e)
      throw e
    }
    generatedBuilder.bindProcessToScopeIfSet(r)
    return r
  }

  override val descriptor: EelDescriptor = LocalEelDescriptor

  override fun environmentVariables(opts: EelExecApi.EnvironmentVariablesOptions): EnvironmentVariablesDeferred =
    EnvironmentVariablesDeferred(SafeDeferred(CompletableDeferred(EnvironmentUtil.getEnvironmentMap())))

  override suspend fun findExeFilesInPath(binaryName: String): List<EelPath> =
    findExeFilesInPath(binaryName, LOG)

  override val processManagement: EelProcessManagementWindowsApi
    get() = LocalEelWindowsProcessManagementApi

  override suspend fun getUserLoginShell(): EelPath {
    for (name in listOf("pwsh.exe", "powershell.exe")) {
      val found = findExeFilesInPath(name, LOG).firstOrNull()
      if (found != null) return found
    }
    val systemRoot = System.getenv("SystemRoot") ?: "C:\\Windows"
    return EelPath.parse("$systemRoot\\System32\\cmd.exe", descriptor)
  }

  override suspend fun createExternalCli(options: EelExecApi.ExternalCliOptions): EelExecApi.ExternalCliEntrypoint {
    TODO("Not yet implemented")
  }

  private companion object {
    val LOG = logger<EelLocalExecWindowsApi>()
  }
}

/**
 * JVM on all OSes report IO error as `error=(code), (text)`. See `ProcessImpl_md.c` for Unix and Windows.
 */
// Year 2025 comes to the end. We keep parsing error messages.
//
// Error message in Java 21: "java.io.IOException: Cannot run program "sdfgfdhsdfdgdf": error=2, No such file or directory"
//
//  src/java.base/unix/native/libjava/ProcessImpl_md.c:
//
//    #define IOE_FORMAT "error=%d, %s"
//
//    snprintf(errmsg, fmtsize, IOE_FORMAT, errnum, detail);
//    s = JNU_NewStringPlatform(env, errmsg);
//    if (s != NULL) {
//        jobject x = JNU_NewObjectByName(env, "java/io/IOException",
//                                       "(Ljava/lang/String;)V", s);
//
//  src/java.base/windows/native/libjava/ProcessImpl_md.c
//    size_t n = os_error_message(errnum, utf16_OSErrorMsg, ARRAY_SIZE(utf16_OSErrorMsg));
//    n = (n > 0)
//        ? swprintf(utf16_javaMessage, MESSAGE_LENGTH, L"%s error=%d, %s", functionName, errnum, utf16_OSErrorMsg)
//        : swprintf(utf16_javaMessage, MESSAGE_LENGTH, L"%s failed, error=%d", functionName, errnum);
//
//
// Error message in Java 25: "java.io.IOException: Cannot run program "sdfgfdhsdfdgdf": Exec failed, error: 2 (No such file or directory)"
//
//  src/java.base/unix/native/libjava/ProcessImpl_md.c changed in https://github.com/JetBrains/JetBrainsRuntime/commit/5c73dfc28cbd6801ac85c6685fb8c77aad3ab0b7
//
//    #define IOE_FORMAT "%s, error: %d (%s) %s"
//
//  src/java.base/windows/native/libjava/ProcessImpl_md.c remained unchanged:
//
//    size_t n = os_error_message(errnum, utf16_OSErrorMsg, ARRAY_SIZE(utf16_OSErrorMsg));
//    n = (n > 0)
//        ? swprintf(utf16_javaMessage, MESSAGE_LENGTH, L"%s error=%d, %s", functionName, errnum, utf16_OSErrorMsg)
//        : swprintf(utf16_javaMessage, MESSAGE_LENGTH, L"%s failed, error=%d", functionName, errnum);
@Suppress("RegExpRepeatedSpace", "RegExpSimplifiable", "RegExpRedundantEscape")  // This inspection doesn't understand the verbose regex format.
private val errorPattern = Regex("""
  .*
error
(?:
  =  # Java 21 on any os, Java 25 on Windows
  |
  :\   # Java 25 on Unix
)
(-?[0-9]{1,9})
(?:
  ,  # Java 21 on any os, Java 25 on Windows
  |
  \  # Java 25 on Unix
)
.*
""", RegexOption.COMMENTS)

/**
 * The OS process exists as soon as [ProcessBuilder.start] returns, but the caller can only kill it once it receives the handle.
 * Cancellation in between makes `withContext` discard the result, and a process nobody holds a handle to can never be killed,
 * so destroy it here instead of leaking it.
 */
private suspend fun executeImpl(builder: EelExecApi.ExecuteProcessOptions): Process {
  val startedProcess = AtomicReference<Process?>()
  try {
    return startProcessImpl(builder, startedProcess::set)
  }
  catch (e: Throwable) {
    startedProcess.get()?.let { process -> destroyUndeliveredProcess(process, e) }
    throw e
  }
}

/**
 * Destroys a process and its descendants when its handle is not going to reach the caller. A failure to destroy it must not replace
 * [propagatedError], which is the reason the handle is dropped in the first place.
 */
private fun destroyUndeliveredProcess(process: Process, propagatedError: Throwable) {
  try {
    process.destroyTreeForcibly()
  }
  catch (destroyError: Throwable) {
    propagatedError.addSuppressed(destroyError)
  }
}

@Suppress("DEPRECATION")  // Reads the deprecated `RedirectStdErr` for the callers that still pass it.
private suspend fun startProcessImpl(
  builder: EelExecApi.ExecuteProcessOptions,
  onStarted: (Process) -> Unit,
): Process = withContext(Dispatchers.IO) {
  val pty = builder.run {
    require(interactionOptions == null || ptyOrStdErrSettings == null)
    interactionOptions ?: (ptyOrStdErrSettings as EelExecApi.InteractionOptions?)
  }

  try {
    // Inherit env vars because lack of `PATH` might break things
    val environment = System.getenv().toMutableMap()
    environment.putAll(builder.envWithPwd())
    val platform = Platform.current()
    val escapedCommandLine = CommandLineUtil.toCommandLine(builder.exe, builder.args, platform)
    val process = when (val p = pty) {
      is EelExecApi.Pty -> {
        builder.requireNoRedirection()
        if (platform == Platform.UNIX && "TERM" !in environment) {
          environment["TERM"] = "xterm"
        }
        LocalProcessService.getInstance().startPtyProcess(
          escapedCommandLine,
          builder.workingDirectory?.toString(),
          environment,
          LocalPtyOptions.defaults().builder().also {
            it.consoleMode(!p.echo)
            it.initialColumns(p.columns)
            it.initialRows(p.rows)
          }.build(),
          false,
        )
      }
      is EelExecApi.RedirectStdErr, null -> {
        ProcessBuilder(escapedCommandLine).apply {
          environment().putAll(environment)
          applyRedirection(builder.stdIn, builder.stdOut, effectiveStdErr(p, builder.stdErr))
          builder.workingDirectory?.let {
            directory(File(it.toString()))
          }
        }.start()
      }
    }
    onStarted(process)
    process
  }
  catch (e: ExecuteProcessException) {
    // Already the right exception. It is an `IOException` too, so it must not fall through to the wrapping below.
    throw e
  }
  catch (e: IOException) {
    throw ExecuteProcessException(errnoFromJvmMessage(e), e.toString())
  }
}

/**
 * Recovers the OS error code the JVM buried in the message of [e]. See [errorPattern].
 */
private fun errnoFromJvmMessage(e: IOException): Int =
  errorPattern.find(e.message ?: e.toString())?.let { result ->
    if (result.groupValues.size == 2) {
      try {
        result.groupValues[1].toInt()
      }
      catch (_: NumberFormatException) {
        null
      }
    }
    else {
      null
    }
  } ?: -3003 // Just a random code which isn't used by any OS and not zero


/**
 * The arguments for `CreateProcessW` as one string: [EelExecWindowsApi.ExecuteProcessWindowsOptions.commandLine] as the caller
 * wrote it, or the quoted [EelExecApi.ExecuteProcessOptions.args] when the caller gave a list.
 *
 * [CommandLineUtil.toCommandLine] quotes the list the same way for `ProcessBuilder`, so both spawn paths give the child one shape.
 */
private val EelExecWindowsApi.ExecuteProcessWindowsOptions.windowsArguments: String
  get() = commandLine.ifEmpty { CommandLineUtil.toCommandLine(exe, args, Platform.WINDOWS).drop(1).joinToString(" ") }

/**
 * Spawns a process through `CreateProcessW`. [EelLocalExecWindowsApi.spawnProcess] sends the options here when
 * [needsCreateProcessW] is `true`.
 *
 * A pty goes through pty4j, which accepts a raw command line already. Everything else goes through [WindowsProcess], because
 * `ProcessBuilder` builds the command line itself and cannot pass one through unchanged.
 */
private suspend fun executeWindowsImpl(
  builder: EelExecWindowsApi.ExecuteProcessWindowsOptions,
): Process = withContext(Dispatchers.IO) {
  if (builder.commandLine.isNotEmpty() && builder.args.isNotEmpty()) {
    throw ExecuteProcessException(
      -3004,
      "The options set both an argument list and a command line. Set one of the two: args=${builder.args}, commandLine=${builder.commandLine}",
    )
  }

  // Inherit env vars because lack of `PATH` might break things
  val environment = System.getenv().toMutableMap()
  environment.putAll(builder.env)

  // Windows reads `argv[0]` from the first token of the command line, so this string begins with the quoted `exe`.
  val lpCommandLine = lpCommandLine(builder.exe, builder.windowsArguments)

  try {
    when (val interactionOptions = builder.interactionOptions) {
      is EelExecApi.Pty -> {
        builder.requireNoRedirection()
        if (builder.newConsole) {
          throw ExecuteProcessException(-3004, "A process with a pty cannot have a console of its own")
        }
        if (builder.startSuspended) {
          throw ExecuteProcessException(-3004, "A process with a pty cannot start suspended")
        }
        // pty4j takes the whole command line, and the first token of it names the program.
        LocalProcessService.getInstance().startPtyProcess(
          RawCommandLineString(lpCommandLine),
          builder.workingDirectory?.toString(),
          environment,
          LocalPtyOptions.defaults().builder().also {
            it.consoleMode(!interactionOptions.echo)
            it.initialColumns(interactionOptions.columns)
            it.initialRows(interactionOptions.rows)
          }.build(),
          false,
        )
      }
      else -> {
        WindowsProcess(
          exePath = builder.exe,
          commandLine = lpCommandLine,
          environment = environment,
          directory = builder.workingDirectory?.toString(),
          redirection = WindowsProcess.Redirection(
            stdIn = builder.stdIn,
            stdOut = builder.stdOut,
            stdErr = effectiveStdErr(interactionOptions, builder.stdErr),
          ),
          startSuspended = builder.startSuspended,
          newConsole = builder.newConsole,
        )
      }
    }
  }
  catch (e: ExecuteProcessException) {
    // Already the right exception. It is an `IOException` too, so it must not fall through to the wrapping below.
    throw e
  }
  catch (e: WindowsProcessCreationException) {
    throw ExecuteProcessException(e.errorCode, e.toString())
  }
  catch (e: WindowsProcessException) {
    throw ExecuteProcessException(e.errorCode, e.toString())
  }
  catch (e: IllegalArgumentException) {
    // `WindowsProcess` rejects a combination of options it cannot honour.
    throw ExecuteProcessException(-3004, e.toString())
  }
  catch (e: IOException) {
    throw ExecuteProcessException(errnoFromJvmMessage(e), e.toString())
  }
}

/**
 * The null device of this OS. `ProcessBuilder.Redirect.DISCARD` covers only the two output streams, so a discarded standard input
 * needs the device itself.
 */
// `ProcessBuilder.Redirect` accepts `java.io.File` only, so `nio.Path` is not an option here.
@Suppress("SSBasedInspection")
private val nullDeviceFile: File = File(if (SystemInfo.isWindows) "NUL" else "/dev/null")

/**
 * Resolves the standard error target. The deprecated [EelExecApi.RedirectStdErr] wins while a caller still passes it, so that
 * migrating to [EelExecApi.ExecuteProcessOptions.stdErr] changes nothing for the callers that did not migrate yet.
 */
@Suppress("DEPRECATION")
private fun effectiveStdErr(
  interactionOptions: EelExecApi.InteractionOptions?,
  stdErr: EelExecApi.RedirectStdErrTo,
): EelExecApi.RedirectStdErrTo =
  when (interactionOptions) {
    is EelExecApi.RedirectStdErr -> when (interactionOptions.to) {
      EelExecApi.RedirectTo.NULL -> EelExecApi.RedirectStdErrTo.Null
      EelExecApi.RedirectTo.STDOUT -> EelExecApi.RedirectStdErrTo.Stdout
    }
    else -> stdErr
  }

// `ProcessBuilder.Redirect` accepts `java.io.File` only, so `nio.Path` is not an option here.
@Suppress("SSBasedInspection")
private fun ProcessBuilder.applyRedirection(
  stdIn: EelExecApi.Redirect,
  stdOut: EelExecApi.Redirect,
  stdErr: EelExecApi.RedirectStdErrTo,
) {
  when (stdIn) {
    EelExecApi.Redirect.Pipe -> Unit
    EelExecApi.Redirect.Null -> redirectInput(ProcessBuilder.Redirect.from(nullDeviceFile))
    is EelExecApi.Redirect.File -> redirectInput(ProcessBuilder.Redirect.from(File(stdIn.path.toString())))
  }
  when (stdOut) {
    EelExecApi.Redirect.Pipe -> Unit
    EelExecApi.Redirect.Null -> redirectOutput(ProcessBuilder.Redirect.DISCARD)
    is EelExecApi.Redirect.File -> redirectOutput(ProcessBuilder.Redirect.to(File(stdOut.path.toString())))
  }
  when (stdErr) {
    EelExecApi.RedirectStdErrTo.Pipe -> Unit
    EelExecApi.RedirectStdErrTo.Null -> redirectError(ProcessBuilder.Redirect.DISCARD)
    EelExecApi.RedirectStdErrTo.Stdout -> redirectErrorStream(true)
    is EelExecApi.RedirectStdErrTo.File -> redirectError(ProcessBuilder.Redirect.to(File(stdErr.path.toString())))
  }
}

/**
 * A pty owns all three standard streams, so no redirection can apply to it.
 */
private fun EelExecApi.ExecuteProcessOptions.requireNoRedirection() {
  val redirected = buildList {
    if (stdIn != EelExecApi.Redirect.Pipe) add("stdIn=$stdIn")
    if (stdOut != EelExecApi.Redirect.Pipe) add("stdOut=$stdOut")
    if (stdErr != EelExecApi.RedirectStdErrTo.Pipe) add("stdErr=$stdErr")
  }
  if (redirected.isNotEmpty()) {
    throw ExecuteProcessException(-3004, "A process with a pty cannot redirect a standard stream: ${redirected.joinToString()}")
  }
}


private suspend fun findExeFilesInPath(binaryName: String, logger: Logger): List<EelPath> = withContext(Dispatchers.IO) {
  val result = if (binaryName.contains('/') || binaryName.contains('\\')) {
    val absolutePath = Path(binaryName)
    if (!absolutePath.isAbsolute) {
      logger.warn("Should be either absolute path to executable of plain filename to search, got: $binaryName")
      emptyList()
    }
    else {
      executableCandidateNames(binaryName).map { Path(it) }.filter { exeFile -> exeFile.canBeExecuted() }
    }
  }
  else {
    val pathEnvVarValue = PathEnvironmentVariableUtil.getPathVariableValue()
    val pathDirs = pathEnvVarValue?.let { getPathDirs(pathEnvVarValue) }?.mapNotNull { toPath(it, logger) }.orEmpty()
    val names = executableCandidateNames(binaryName)
    mutableListOf<Path>().also { collector ->
      for (dir in pathDirs) {
        if (dir.isAbsolute && dir.isDirectory()) {
          for (name in names) {
            val exeFile = dir.resolve(name)
            if (exeFile.canBeExecuted()) {
              collector.add(exeFile)
            }
          }
        }
      }
    }
  }
  return@withContext result.map { EelPath.parse(it.absolutePathString(), LocalEelDescriptor) }
}

/**
 * Returns the file names to probe for [binaryName], in the order of preference.
 * On Windows, a name without an executable extension comes after the names with the `PATHEXT` extensions.
 * In all other cases, the name comes first.
 */
private fun executableCandidateNames(binaryName: String): List<String> {
  if (!SystemInfo.isWindows) return listOf(binaryName)
  val extensions = PathEnvironmentVariableUtil.getWindowsExecutableFileExtensions()
  val withExtensions = extensions.map { ext -> binaryName + ext }
  return if (extensions.any { ext -> binaryName.endsWith(ext, ignoreCase = true) }) {
    listOf(binaryName) + withExtensions
  }
  else {
    withExtensions + binaryName
  }
}

/**
 * @return true if this file can be specified as executable when spawning a process
 */
private fun Path.canBeExecuted(): Boolean {
  if (!Files.isExecutable(this)) return false
  // On Windows and Unix, directories pass the isExecutable check.
  // Files.isRegularFile is not used because it returns false for Windows reparse points.
  return !Files.isDirectory(this)
}

private fun toPath(pathStr: String, log: Logger): Path? =
  try {
    Path(pathStr)
  }
  catch (e: InvalidPathException) {
    log.info("skipping $pathStr", e)
    null
  }

@VisibleToClasses(
  "com.intellij.execution.eel.EelLocalExecApiTest",
)
fun getShellFromPasswdRecords(records: Iterable<String>, uid: Int): String? {
  val uid = uid.toString()
  return records.firstNotNullOfOrNull mapper@{ line ->
    val line = line.trim()
    if (line.startsWith("#")) return@mapper null
    val split = line.splitToSequence(':').iterator()
    split.skip(2)
    if (!split.hasNext() || split.next() != uid) return@mapper null
    split.skip(3)
    if (!split.hasNext()) return@mapper null
    // An empty shell field means `/bin/sh`, see passwd(5). The caller falls back to it.
    split.next().takeIf { it.isNotEmpty() }
  }
}

@Service
private class CoroutineScopeService(val coroutineScope: CoroutineScope)

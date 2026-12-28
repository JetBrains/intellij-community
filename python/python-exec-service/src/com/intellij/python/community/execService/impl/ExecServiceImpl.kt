// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.execService.impl

import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.BinOnTarget
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.community.execService.ConcurrentProcessWeight
import com.intellij.python.community.execService.ExecGetProcessOptions
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecOptionsBase
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.ExecuteGetProcessError
import com.intellij.python.community.execService.ProcessInteractiveHandler
import com.intellij.python.community.execService.ProcessWithForwardedPorts
import com.intellij.python.community.execService.impl.processLaunchers.LaunchRequest
import com.intellij.python.community.execService.impl.processLaunchers.ProcessLauncher
import com.intellij.python.community.execService.impl.processLaunchers.createProcessLauncherOnEel
import com.intellij.python.community.execService.impl.processLaunchers.createProcessLauncherOnTarget
import com.intellij.python.processOutput.common.ProcessId
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.ExecErrorImpl
import com.jetbrains.python.errorProcessing.ExecErrorReason
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.failure
import com.jetbrains.python.onFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.jetbrains.annotations.Nls


@Service(Service.Level.APP)
internal class ExecServiceImpl private constructor(private val defaultScope: CoroutineScope) : ExecService {
  private val execLimiter = ConcurrencyLimiter {
    when (it) {
      ConcurrentProcessWeight.LIGHT -> Registry.intValue("python.execService.limit.light")
      ConcurrentProcessWeight.MEDIUM -> Registry.intValue("python.execService.limit.medium")
      ConcurrentProcessWeight.HEAVY -> Registry.intValue("python.execService.limit.heavy")
    }
  }

  override suspend fun executeGetProcess(
    binary: BinaryToExec,
    args: Args,
    scopeToBind: CoroutineScope?,
    options: ExecGetProcessOptions,
  ): Result<Process, ExecuteGetProcessError<*>> =
    executeGetProcessForwardingPorts(binary, emptySet(), args, scopeToBind, options).mapSuccess { it.process }

  override suspend fun executeGetProcessForwardingPorts(
    binary: BinaryToExec,
    portsToForward: Set<UShort>,
    args: Args,
    scopeToBind: CoroutineScope?,
    options: ExecGetProcessOptions,
  ): Result<ProcessWithForwardedPorts, ExecuteGetProcessError<*>> {
    val launcher = create(binary, args, options, scopeToBind, portsToForward).getOr { return it }
    val process = launcher.start().getOr {
      val createExecError = launcher.createExecError(options.processDescription ?: "", it.error).error
      return Result.failure(ExecuteGetProcessError.CanStart(createExecError))
    }
    return Result.success(ProcessWithForwardedPorts(process, launcher.forwardedPorts))
  }

  private suspend fun create(
    binary: BinaryToExec,
    args: Args,
    options: ExecOptionsBase,
    scopeToBind: CoroutineScope? = null,
    portsToForward: Set<UShort> = emptySet(),
  ): Result<ProcessLauncher, ExecuteGetProcessError.EnvironmentError> {
    val scope = scopeToBind ?: defaultScope
    val request = LaunchRequest(scope, args, options.env, options.tty, options.uploadBeforeExecution, options.downloadAfterExecution,
                                portsToForward)
    val launcher = when (binary) {
      is BinOnEel -> createProcessLauncherOnEel(binary, request)
      is BinOnTarget -> createProcessLauncherOnTarget(binary, request)
    }
    return launcher.onFailure {
      options.processDescription?.let { message ->
        it.pyError.addMessage(message) // TODO: 18n
      }
    }
  }

  override suspend fun <T> executeAdvanced(
    binary: BinaryToExec,
    args: Args,
    options: ExecOptions,
    processInteractiveHandler: ProcessInteractiveHandler<T>,
  ): PyResult<T> {
    return coroutineScope {
      val processLauncher = create(binary, args, options, this).getOr {
        return@coroutineScope it.asPyError()
      }

      return@coroutineScope execLimiter.exec(options.weight) {
        executeProcessGetResultImpl(binary, options, processLauncher, processInteractiveHandler)
      }
    }
  }

  private suspend fun <T> executeProcessGetResultImpl(
    binary: BinaryToExec,
    options: ExecOptions,
    processLauncher: ProcessLauncher,
    processInteractiveHandler: ProcessInteractiveHandler<T>,
  ): Result<T, ExecError> {
    val description = options.processDescription ?: PyExecBundle.message("py.exec.defaultName.process",
                                                                         (listOf(processLauncher.exeForError.toString()) + processLauncher.args).joinToString(
                                                                           " "))
    val process = processLauncher.start(options.weight).getOr {
      val message = PyExecBundle.message("py.exec.start.error", description, it.error.cantExecProcessError, it.error.errNo ?: "unknown")
      return processLauncher.createExecError(messageToUser = message, errorReason = it.error)
    }

    return coroutineScope<Result<T, ExecError>> {
      // The handler can block in a read of the process output, and a cancel does not stop a blocking read.
      // So do not put the handler into `withTimeout`: `withTimeout` waits for its children and then throws only after the process exits.
      // Wait for the handler with a timeout instead, and kill the process when the time ends. The kill closes the output and ends the read.
      val handlerResult = async {
        processInteractiveHandler.getResultFromProcess(binary, processLauncher.args, process)
      }
      val interactiveResult = try {
        withTimeout(options.timeout) {
          handlerResult.await()
        }
      }
      catch (_: TimeoutCancellationException) {
        // Cancel before the kill: the kill ends the output, and an active handler would then continue with incomplete output.
        handlerResult.cancel()
        processLauncher.killAndJoin()
        handlerResult.join()
        return@coroutineScope processLauncher.createExecError(
          messageToUser = PyExecBundle.message("py.exec.timeout.error", description, options.timeout),
          errorReason = ExecErrorReason.Timeout,
          loggedProcessId = process.loggedProcess.id,
        )
      }

      val successResult = interactiveResult.getOr { failure ->
        val (output, customErrorMessage) = failure.error
        return@coroutineScope processLauncher.createExecError(
          messageToUser = customErrorMessage,
          errorReason = ExecErrorReason.UnexpectedProcessTermination(output),
          loggedProcessId = process.loggedProcess.id,
        )
      }
      Result.success(successResult)
    }
  }
}

private fun <T : ExecErrorReason> ProcessLauncher.createExecError(
  messageToUser: @Nls String,
  errorReason: T,
  loggedProcessId: ProcessId? = null,
): Result.Failure<ExecErrorImpl<T>> = ExecErrorImpl(
  exe = exeForError,
  args = args.toTypedArray(),
  additionalMessageToUser = messageToUser,
  errorReason = errorReason,
  loggedProcessId = loggedProcessId,
).logAndFail()


private fun <T : ExecErrorReason> ExecErrorImpl<T>.logAndFail(): Result.Failure<ExecErrorImpl<T>> {
  fileLogger().warn(message)
  return failure(this)
}

private fun Result.Failure<ExecuteGetProcessError<*>>.asPyError(): Result.Failure<PyError> = PyResult.failure(this.error.pyError)
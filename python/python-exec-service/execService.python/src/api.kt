// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.execService.python

import com.intellij.openapi.util.NlsSafe
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.ProcessOutputTransformer
import com.intellij.python.community.execService.PyProcessListener
import com.intellij.python.community.execService.ZeroCodeStdoutTransformer
import com.intellij.python.community.execService.python.advancedApi.ExecutablePython
import com.intellij.python.community.execService.python.advancedApi.executeHelperAdvanced
import com.intellij.python.community.execService.python.impl.execGetStdoutBoolImpl
import com.intellij.python.community.execService.python.impl.execGetStdoutImpl
import com.intellij.python.community.execService.python.impl.validatePythonAndGetInfoImpl
import com.jetbrains.python.PythonInfo
import com.jetbrains.python.errorProcessing.PyResult
import org.jetbrains.annotations.ApiStatus

/**
 * Python binary itself (i.e python.exe)
 */
typealias PythonBinaryOnEelOrTarget = BinaryToExec

/**
 * Execute [helper] on [python]. For a remote eel, we copy the full helpers directory, because helpers can import other helpers.
 * To write data to the `stdin` of [helper], give it in [dataForStdIn]. The helper gets `EOF` after the data.
 * The process output is reported as progress.
 * Returns `stdout`.
 * Provide [processOutputTransformer] if you want to ignore non-null exit code, or take a part in descicion if result is success.
 */
suspend fun ExecService.executeHelper(
  python: BinaryToExec,
  helper: PyHelper,
  helperArgs: Args = Args(),
  options: ExecOptions = ExecOptions(),
  procListener: PyProcessListener? = null,
  dataForStdIn: ByteArray? = null,
  processOutputTransformer: ProcessOutputTransformer<String> = ZeroCodeStdoutTransformer,
): PyResult<String> = executeHelperAdvanced(
  ExecutablePython.vanillaExecutablePython(python),
  helper,
  helperArgs,
  options,
  procListener,
  dataForStdIn,
  processOutputTransformer,
)

/**
 * Ensures that this python is executable and returns its info. Error if python is broken.
 */
@Deprecated("Currently used only for targets, for eel paths use PythonBinary.detectPythonEnvironment()", ReplaceWith(
  "PythonBinary.detectPythonEnvironment().mapResult { it.getPythonInfo() }"
))
suspend fun PythonBinaryOnEelOrTarget.validatePythonAndGetInfo(): PyResult<PythonInfo> = probePythonInfo()

/**
 * Runs this python once and returns what it reports: its version, its threading model and its PEP 508 environment
 * markers, see [PythonInfo.markers]. It is for the probe of the facts of an environment, which must ask the interpreter.
 * A caller that needs only the version reads it from the files of the environment, see `PythonEnvironment.getPythonInfo`.
 */
@ApiStatus.Internal
suspend fun PythonBinaryOnEelOrTarget.probePythonInfo(): PyResult<PythonInfo> =
  ExecService().validatePythonAndGetInfoImpl(ExecutablePython.vanillaExecutablePython(this))

/**
 * Execute [pythonCode] on [ExecutablePython] and (if exitcode is 0) return stdout
 */
suspend fun ExecutablePython.execGetStdout(pythonCode: @NlsSafe String, execService: ExecService = ExecService()): PyResult<String> =
  execService.execGetStdoutImpl(this, pythonCode, ZeroCodeStdoutTransformer)

suspend fun PythonBinaryOnEelOrTarget.execGetStdout(
  pythonCode: @NlsSafe String,
  execService: ExecService = ExecService(),
): PyResult<String> = execService.execGetStdoutImpl(ExecutablePython.vanillaExecutablePython(this), pythonCode, ZeroCodeStdoutTransformer)

/**
 * Execute [pythonCode] on [ExecutablePython] and (if exitcode is 0) return stdout converted to [Boolean]. Useful for things like:
 * ```kotlin
 *  when (val r = executeGetBoolFromStdout("print(some_system_check()")) {
 *    is Success<*> -> {/*r is true of false*/}
 *    is Failure<*> ->  {/*r is an error here*/}
 *  }
 * ```
 */
suspend fun ExecutablePython.execGetBoolFromStdout(
  pythonCode: @NlsSafe String,
  execService: ExecService = ExecService(),
): PyResult<Boolean> = execService.execGetStdoutBoolImpl(this, pythonCode)

suspend fun PythonBinaryOnEelOrTarget.execGetBoolFromStdout(
  pythonCode: @NlsSafe String,
  execService: ExecService = ExecService(),
): PyResult<Boolean> = execService.execGetStdoutBoolImpl(ExecutablePython.vanillaExecutablePython(this), pythonCode)



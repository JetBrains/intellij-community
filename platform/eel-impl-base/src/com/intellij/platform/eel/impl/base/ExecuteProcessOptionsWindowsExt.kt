// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.base

import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecWindowsApi
import org.jetbrains.annotations.ApiStatus

/**
 * `true` when the options ask for what only a direct `CreateProcessW` call gives: a raw
 * [EelExecWindowsApi.ExecuteProcessWindowsOptions.commandLine], [EelExecWindowsApi.ExecuteProcessWindowsOptions.startSuspended] or
 * [EelExecWindowsApi.ExecuteProcessWindowsOptions.newConsole]. `ProcessBuilder` and the IJent protocol offer none of the three.
 *
 * Options without them run the same way as [EelExecApi.ExecuteProcessOptions], with the argument list.
 */
@get:ApiStatus.Internal
val EelExecWindowsApi.ExecuteProcessWindowsOptions.needsCreateProcessW: Boolean
  get() = commandLine.isNotEmpty() || startSuspended || newConsole

/**
 * The `lpCommandLine` that `CreateProcessW` gets for these options. See [lpCommandLine] for the rule.
 *
 * The value of [EelExecWindowsApi.ExecuteProcessWindowsOptions.commandLine] reaches the child without a change. An empty one gives
 * the child the quoted `exe` alone.
 */
@get:ApiStatus.Internal
val EelExecWindowsApi.ExecuteProcessWindowsOptions.lpCommandLine: String
  get() = lpCommandLine(exe, commandLine)

/**
 * The `lpCommandLine` that `CreateProcessW` gets for [exe] and [arguments].
 *
 * Windows hands the child one string, and the child reads its own `argv[0]` from the first token of that string. So the first
 * token must be [exe]. This function puts [exe] in double quotes, then it adds [arguments] after a space.
 *
 * A Windows path holds no double quote, so nothing inside the quotes needs an escape. An [exe] that already carries the quotes
 * keeps them. Empty [arguments] give the quoted [exe] alone.
 */
@ApiStatus.Internal
fun lpCommandLine(exe: String, arguments: String): String {
  val trimmedExe = exe.trim()
  val quotedExe =
    if (trimmedExe.length >= 2 && trimmedExe.startsWith('"') && trimmedExe.endsWith('"')) trimmedExe
    else "\"$trimmedExe\""
  return if (arguments.isEmpty()) quotedExe else "$quotedExe $arguments"
}

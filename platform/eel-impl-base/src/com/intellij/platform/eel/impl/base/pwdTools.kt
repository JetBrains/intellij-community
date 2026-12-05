// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.platform.eel.impl.base

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.util.annotations.VisibleToClasses
import org.jetbrains.annotations.ApiStatus

/**
 * The name of the environment variable that a POSIX shell sets to its current directory.
 * `PWD` belongs to a process, not to the environment of a machine, so a snapshot of the environment must not keep it.
 */
private const val PWD: String = "PWD"

/**
 * The environment variables that the process gets on top of the inherited ones: [EelExecApi.ExecuteProcessOptions.env],
 * and `PWD` of [EelExecApi.ExecuteProcessOptions.workingDirectory] on a POSIX eel.
 *
 * A child process inherits `PWD` of its parent: the IDE, or the IJent agent, which starts in a temporary directory.
 * A POSIX shell corrects a wrong `PWD`, but a process that runs with no shell, for example `python`, does not (PY-93389).
 * A `PWD` in [EelExecApi.ExecuteProcessOptions.env] wins.
 */
@VisibleToClasses(
  "com.intellij.platform.eel.impl.local.EelLocalExecApiKt",
  "com.intellij.platform.ijent.impl.base.GrpcIjentExecApiDelegate",
)
fun EelExecApi.ExecuteProcessOptions.envWithPwd(): Map<String, String> {
  val workingDirectory = workingDirectory
  if (workingDirectory == null || PWD in env) return env
  return processIfPosix(workingDirectory.descriptor, env) {
    env + (PWD to workingDirectory.toString())
  }
}

/**
 * Removes [PWD] from this snapshot of the environment on [descriptor].
 *
 * A snapshot has `PWD` of the process that made it, for example of IJent, which starts in a temporary directory.
 * A caller passes the snapshot to a new process, and that `PWD` would win over the working directory (PY-93389).
 */
@VisibleToClasses("com.intellij.platform.ijent.impl.base.GrpcIjentExecApiDelegate")
fun Map<String, String>.withoutPwd(descriptor: EelDescriptor): Map<String, String> =
  processIfPosix(descriptor, this) {
    this - PWD
  }

private fun processIfPosix(descriptor: EelDescriptor, windows: Map<String, String>, posix: () -> Map<String, String>): Map<String, String> =
  when (descriptor.osFamily) {
    EelOsFamily.Posix -> posix()
    // Only a POSIX shell reads PWD. Return the map unchanged: `-` would lose the case-insensitive map of Windows.
    EelOsFamily.Windows -> windows
  }

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelSendChannel
import com.intellij.platform.eel.impl.ToJvmConvertableProcess
import com.intellij.platform.eel.provider.utils.asEelChannel
import com.intellij.util.io.awaitExit
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

/**
 * The common part of [LocalEelPosixProcess] and [LocalEelWindowsProcess].
 *
 * This class cannot implement [EelProcess], because that interface is sealed in another module.
 * Thus, the members have no `override` here: they implement [EelProcess] in the subclasses.
 */
@Suppress("RedundantSuspendModifier") // `EelProcess` declares these functions as `suspend`
internal sealed class LocalEelProcessBase(
  protected val process: Process,
  private val resizeWindow: ((Int, Int) -> Unit)?,
  scope: CoroutineScope,
  nameForDebug: String,
) : ToJvmConvertableProcess {
  private val output = DestroyAwareOutput(process)

  val pid: EelApi.Pid = LocalPid(process.pid())
  val stdin: EelSendChannel = process.outputStream.asEelChannel()
  val stdout: EelReceiveChannel = output.stdout
  val stderr: EelReceiveChannel = output.stderr
  val exitCode: SafeDeferred<Int> = SafeDeferred(scope.async(CoroutineName("$nameForDebug pid=${process.pid()}")) {
    process.awaitExit()
  })

  /**
   * Kills the process and all its descendants, see [DestroyAwareOutput.destroyForcibly].
   */
  suspend fun kill() {
    output.destroyForcibly()
  }

  final override fun convertToJVMProcess(): Process = process

  @Throws(EelProcess.ResizePtyError::class)
  suspend fun resizePty(columns: Int, rows: Int) {
    if (!process.isAlive) {
      throw EelProcess.ResizePtyError.ProcessExited()
    }
    val resizeWindow = this.resizeWindow ?: throw EelProcess.ResizePtyError.NoPty()
    resizeWindow(columns, rows)
  }
}

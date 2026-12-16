// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent

import com.intellij.execution.process.ProcessTreeKiller
import com.intellij.execution.process.PtyProcessControl
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.EelProcessManagementApi
import com.intellij.platform.util.annotations.VisibleToClasses
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * An adapter for PTY processes created by IJent.
 *
 * See also [IjentChildProcessAdapter].
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.execution.process.IjentPtyProcessControlTest",
  "com.intellij.execution.wsl.WslIjentUtil",
  "com.intellij.platform.ijent.impl.base.GrpcIjentChildProcessDelegate",
  "org.jetbrains.plugins.terminal.LocalTerminalTtyConnector",
  "org.jetbrains.plugins.terminal.arrangement.ProcessInfoUtil",
)
class IjentChildPtyProcessAdapter(
  private val coroutineScope: CoroutineScope,
  private val ijentChildProcess: EelProcess,
  private val processManagement: EelProcessManagementApi? = null,
) : Process(), PtyProcessControl, ProcessTreeKiller {
  private val delegate = IjentChildProcessAdapterDelegate(
    coroutineScope,
    ijentChildProcess,
  )

  override fun toString(): String = "${javaClass.simpleName}($ijentChildProcess)"

  override fun getOutputStream(): OutputStream = delegate.outputStream

  override fun getInputStream(): InputStream = delegate.inputStream

  override fun getErrorStream(): InputStream = delegate.errorStream

  @Throws(InterruptedException::class)
  override fun waitFor(): Int = delegate.waitFor()

  override fun exitValue(): Int = delegate.exitValue()

  override fun destroy(): Unit = delegate.destroy()

  @Throws(InterruptedException::class)
  override fun setWindowSize(columns: Int, rows: Int): Unit = delegate.runBlockingInContext {
    try {
      delegate.ijentChildProcess.resizePty(columns = columns, rows = rows)
    }
    catch (err: EelProcess.ResizePtyError) {
      // The other implementation throw IllegalStateException in such cases,
      //  but when the process just finished the callers can be not ready to exception.
      when (err) {
        is EelProcess.ResizePtyError.ProcessExited -> Unit
        is EelProcess.ResizePtyError.NoPty,
        is EelProcess.ResizePtyError.Errno -> throw IllegalStateException(err.message, err)
      }
    }
  }

  override val enterKeyCode: Byte get() = 13

  @Throws(InterruptedException::class)
  override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = delegate.waitFor(timeout, unit)

  override fun destroyForcibly(): Process = apply { delegate.destroyForcibly() }

  override fun supportsNormalTermination(): Boolean = delegate.supportsNormalTermination()

  override fun isAlive(): Boolean = delegate.isAlive()

  /**
   * It's important to NOT return the real pid, even though it's known. The API of [Process] assumes that the process runs locally,
   * and the pid may be used for manipulations with a process running on a wrong machine.
   * Users who know that it's a remote process are welcome to use [ijentChildProcess] directly.
   */
  override fun pid(): Long =
    throw UnsupportedOperationException()

  /**
   * Returns a [ProcessHandle] for the remote process backed by [ijentChildProcess].
   *
   * Unlike [pid], the handle intentionally exposes the environment-side pid and the process tree of the environment, so that callers
   * can navigate [ProcessHandle.children] / [ProcessHandle.descendants] and terminate subtrees.
   */
  override fun toHandle(): ProcessHandle =
    if (processManagement != null)
      IjentChildProcessHandlerAdapter(processManagement, coroutineScope, ijentChildProcess.pid.value, ownProcess = ijentChildProcess, cachedInfo = null)
    else
      super.toHandle()

  override fun onExit(): CompletableFuture<Process> =
    delegate.onExit().thenApply { this }

  override fun tryDestroyGracefully(): Boolean =
    delegate.tryDestroyGracefully()

  override fun killProcessTree(): Boolean =
    delegate.killProcessTree()
}

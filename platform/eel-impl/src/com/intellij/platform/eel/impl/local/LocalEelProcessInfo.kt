// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcessInfo
import com.intellij.platform.eel.EelProcessManagementPosixApi
import com.intellij.platform.eel.EelProcessManagementWindowsApi
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.util.system.WindowsProcessInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.jvm.optionals.getOrNull

internal class LocalEelProcessInfo(
  override val pid: EelApi.Pid,
  override val parentPid: EelApi.Pid?,
  override val executable: String?,
  override val arguments: SafeDeferred<List<String>>,
  override val startInstant: Instant?,
  override val user: String?,
) : EelProcessInfo {
  override fun toString(): String =
    "LocalEelProcessInfo(pid=${pid.value}, parentPid=${parentPid?.value}, executable=$executable)"
}

/**
 * `EelProcessManagementApi` for the local (IDE host) POSIX machine, backed by `java.lang.ProcessHandle`.
 */
internal object LocalEelPosixProcessManagementApi : EelProcessManagementPosixApi {
  override val descriptor: EelDescriptor = LocalEelDescriptor

  override suspend fun listProcesses(): List<EelProcessInfo> = localListProcesses(null, null)

  override suspend fun processInfo(pid: Long): EelProcessInfo? = localProcessInfo(pid, null, null)

  override suspend fun terminate(pid: Long): Boolean {
    val handle = ProcessHandle.of(pid).orElse(null) ?: return false
    return handle.destroy()
  }

  override suspend fun kill(pid: Long): Boolean = localKill(pid)
}

/**
 * `EelProcessManagementApi` for the local (IDE host) Windows machine, backed by `java.lang.ProcessHandle`.
 */
internal object LocalEelWindowsProcessManagementApi : EelProcessManagementWindowsApi {
  override val descriptor: EelDescriptor = LocalEelDescriptor

  override suspend fun listProcesses(): List<EelProcessInfo> =
    withContext(Dispatchers.IO) {
      localListProcesses(::getWindowsParentId, ::windowsArgumentsDeferred)
    }

  override suspend fun processInfo(pid: Long): EelProcessInfo? =
    withContext(Dispatchers.IO) {
      localProcessInfo(pid, ::getWindowsParentId, ::windowsArgumentsDeferred)
    }

  override suspend fun kill(pid: Long): Boolean = localKill(pid)
}

private fun localListProcesses(
  parentIdFallback: ((pid: Long) -> Long?)?,
  lazyArguments: ((pid: Long) -> SafeDeferred<List<String>>)?,
): List<LocalEelProcessInfo> =
  ProcessHandle.allProcesses().toList().map { it.toEelProcessInfo(parentIdFallback, lazyArguments) }

private fun localProcessInfo(
  pid: Long,
  parentIdFallback: ((pid: Long) -> Long?)?,
  lazyArguments: ((pid: Long) -> SafeDeferred<List<String>>)?,
): LocalEelProcessInfo? =
  ProcessHandle.of(pid).map { it.toEelProcessInfo(parentIdFallback, lazyArguments) }.orElse(null)

private fun localKill(pid: Long): Boolean {
  val handle = ProcessHandle.of(pid).orElse(null) ?: return false
  return handle.destroyForcibly()
}

private fun ProcessHandle.toEelProcessInfo(
  parentIdFallback: ((pid: Long) -> Long?)?,
  lazyArguments: ((pid: Long) -> SafeDeferred<List<String>>)?,
): LocalEelProcessInfo {
  val info = info()
  val processPid = pid()
  val arguments = lazyArguments?.invoke(processPid) ?: run {
    // On POSIX, `info()` already fetches the arguments together with everything else.
    SafeDeferred(CompletableDeferred(info.arguments().getOrNull()?.asList() ?: emptyList()))
  }
  return LocalEelProcessInfo(
    pid = LocalPid(processPid),
    parentPid = (parent().getOrNull()?.pid() ?: parentIdFallback?.invoke(processPid))?.let(::LocalPid),
    executable = info.command().getOrNull(),
    arguments = arguments,
    startInstant = info.startInstant().getOrNull(),
    user = info.user().getOrNull(),
  )
}

/**
 * Defers the Windows native PEB read until the caller awaits [EelProcessInfo.arguments].
 *
 * Uses [GlobalScope] so unawaited lazy deferreds are not retained as children of an application scope.
 */
@OptIn(DelicateCoroutinesApi::class)
private fun windowsArgumentsDeferred(pid: Long): SafeDeferred<List<String>> =
  SafeDeferred(GlobalScope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
    getWindowsArgs(pid)
  })

/**
 * Reads the process arguments that `java.lang.ProcessHandle` omits on Windows (see IJPL-255154 and JDK-8263139).
 *
 * The native API cannot read a protected process, a service, or a process of another user. Such a process
 * returns an empty list, matching [EelProcessInfo.arguments].
 */
private fun getWindowsArgs(pid: Long): List<String> {
  val nativeInfo = WindowsProcessInfo.get(pid).getOrElse { err ->
    LOG.debug(err) { "Cannot read the process $pid with the native API" }
    return emptyList()
  }
  // The first element of an argument vector is the executable, so drop it: `EelProcessInfo.arguments` holds the
  // arguments alone, as `ProcessHandle.Info.arguments()` does on POSIX.
  return nativeInfo.arguments.drop(1)
}

/**
 * Reads only the parent PID when `ProcessHandle.parent()` is empty on Windows, without reading the remote PEB.
 */
private fun getWindowsParentId(pid: Long): Long? =
  WindowsProcessInfo.getParentId(pid).getOrElse { err ->
    LOG.debug(err) { "Cannot read the parent pid of process $pid with the native API" }
    null
  }

private val LOG = logger<LocalEelProcessInfo>()

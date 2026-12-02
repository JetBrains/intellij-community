// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent.utils

import com.intellij.platform.eel.EelProcessManagementApi
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.ijent.IjentLogger.CONN_MGR_LOG
import com.intellij.platform.util.annotations.VisibleToClasses
import org.jetbrains.annotations.ApiStatus
import java.util.UUID

private val WSL_PROCESS_NAMES = setOf("wslhost.exe", "wslrelay.exe")

/**
 * There is a reliable way to get the VmId of WSL by the use of `HcsEnumerateComputeSystems`, see the script `ComputeVmId.ps1`.
 * Unfortunately, this approach requires elevated privileges.
 * This is very inconvenient: WSL changes its VmId on restarts, and they can happen quite frequently:
 * either on explicit `wsl --shutdown`, or because WSL simply dies because no one touches it. We would have to annoy the user
 * by frequent request of administrator access.
 *
 * Instead, we employ a _heuristic_: VmId is often passed as an argument to other Windows processes.
 * We filter processes by executable name first and read arguments only for matching WSL helper processes.
 * This operation does not require administrator access.
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.ide.impl.wsl.WslIjentUtil",
  "com.intellij.platform.ijent.functional.transport.IjentVirtualMachineSocketTest",
  "com.intellij.platform.ijent.impl.base.GrpcIjentSessionProviderKt",
)
suspend fun guessVmIdOfWsl(): UUID? = localEel.exec.processManagement.guessVmIdOfWsl()

internal suspend fun EelProcessManagementApi.guessVmIdOfWsl(): UUID? {
  val vmIds = listProcesses()
    .mapNotNullTo(hashSetOf()) { process ->
      val executable = process.executable ?: return@mapNotNullTo null

      val exeName = executable.substringAfterLast('\\').substringAfterLast('/').lowercase()
      if (exeName !in WSL_PROCESS_NAMES) {
        return@mapNotNullTo null
      }

      val args = try {
        process.arguments.await()
      }
      catch (e: SafeDeferred.DeferredException) {
        CONN_MGR_LOG.info("Command line is unavailable for $exeName (pid=${process.pid})", e)
        return@mapNotNullTo null
      }

      if (args.isEmpty()) {
        CONN_MGR_LOG.trace("Command line is unavailable for $exeName (pid=${process.pid})")
        return@mapNotNullTo null
      }

      CONN_MGR_LOG.trace("Finding vmId in arguments: $args")
      parseVmIdFromArguments(args)
    }
  return selectSingleVmId(vmIds)
}

internal fun selectSingleVmId(vmIds: Set<UUID>): UUID? {
  if (vmIds.size > 1) {
    // This should not be possible, but who knows.
    // We can have multiple _distro ids_ though, but there is a single VmId of WSL that everyone shares.
    CONN_MGR_LOG.warn("Unexpected multiple VmId from helper processes: $vmIds")
    return null
  }
  return vmIds.singleOrNull()
}

internal fun parseVmIdFromArguments(arguments: List<String>): UUID? {
  for ((i, arg) in arguments.withIndex()) {
    val vmIdOption = "--vm-id"
    val raw = when {
      !arg.startsWith(vmIdOption) -> null
      arg.length == vmIdOption.length -> arguments.getOrNull(i + 1)
      arg[vmIdOption.length] == '=' -> arg.substring(vmIdOption.length + 1)
      else -> null
    }
    if (raw != null) {
      val uuid = parseUuid(raw)
      if (uuid != null) {
        return uuid
      }
    }
  }
  return null
}

private fun parseUuid(raw: String): UUID? {
  val normalized = raw.trim().removeSurrounding("\"").removeSurrounding("{", "}")
  return try {
    UUID.fromString(normalized)
  }
  catch (_: IllegalArgumentException) {
    null
  }
}

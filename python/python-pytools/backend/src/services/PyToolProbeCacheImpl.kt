// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.backend.services

import com.github.benmanes.caffeine.cache.AsyncCache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.getResolvedEelMachine
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.pytools.backend.GenericPyToolManagerProvider
import com.intellij.python.pytools.backend.InstalledInfo
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolProbe
import com.intellij.python.pytools.backend.PyToolProbeCache
import com.intellij.python.pytools.backend.getOrLoad
import com.intellij.python.pytools.backend.getToolVersion
import com.intellij.python.pytools.common.FusId
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.ExecErrorReason
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.errorProcessing.PyError
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope

/**
 * Caffeine-backed [PyToolProbeCache]. Both caches run through an [AsyncCache], so racing callers share one
 * in-flight run: a settings page and a row it expands at the same time cost one listing and one version run
 * between them. The load runs on the service scope, so a cancelled caller does not kill it.
 *
 * The TTL of the listing and of a tool that runs matches `PyExecutableCacheImpl`, so a tool installed or upgraded outside the IDE surfaces within the
 * same window as one that appears on `PATH`. An install or upgrade made through the IDE invalidates the machine
 * instead of waiting for the TTL.
 */
internal class PyToolProbeCacheImpl(private val coroutineScope: CoroutineScope) : PyToolProbeCache {
  private data class ProbeKey(val machineInternalName: String, val fusId: FusId, val path: String)

  private val listingCache: AsyncCache<String, Map<PyTool, InstalledInfo>> = Caffeine.newBuilder()
    .expireAfterWrite(10, TimeUnit.MINUTES)
    .buildAsync()

  private val probeCache: AsyncCache<ProbeKey, PyToolProbe> = Caffeine.newBuilder()
    .expireAfter(Expiry.writing { _: ProbeKey, probe: PyToolProbe -> probe.timeToLive })
    .buildAsync()

  override suspend fun listing(eel: EelApi): Map<PyTool, InstalledInfo> {
    // No resolvable machine (shouldn't normally happen): list without caching.
    val machine = eel.descriptor.getResolvedEelMachine() ?: return list(eel)
    return listingCache.getOrLoad(machine.internalName, coroutineScope) { list(eel) }
  }

  override suspend fun probe(eelDescriptor: EelDescriptor, tool: PyTool, path: Path): PyToolProbe {
    val machine = eelDescriptor.getResolvedEelMachine() ?: return run(tool, path)
    val key = ProbeKey(machine.internalName, tool.fusId, path.toString())
    return probeCache.getOrLoad(key, coroutineScope) { run(tool, path) }
  }

  override fun invalidate(eelDescriptor: EelDescriptor) {
    val machine = eelDescriptor.getResolvedEelMachine() ?: return
    listingCache.synchronous().invalidate(machine.internalName)
    // A probe belongs to a file, and an upgrade replaces the file behind an unchanged path, so every probe of
    // the machine goes. What follows re-runs only what a caller asks for.
    probeCache.synchronous().asMap().keys.removeIf { it.machineInternalName == machine.internalName }
  }

  /**
   * Every known tool, asked of the machine's backends in order. The backends narrow the list between them, so the
   * uv backend answers for its own tools in the two calls it always costs, and only what it disowns — uv itself when
   * uv cannot self-update, a tool that pip placed — reaches the pip backend.
   */
  private suspend fun list(eel: EelApi): Map<PyTool, InstalledInfo> =
    GenericPyToolManagerProvider.listAll(eel, PyTool.EP_NAME.extensionList)

  private suspend fun run(tool: PyTool, path: Path): PyToolProbe {
    val options = ExecOptions(timeout = Registry.intValue("python.tool.probe.timeout.seconds").seconds)
    return when (val version = BinOnEel(path).getToolVersion(tool.packageName.name, options)) {
      is Result.Success -> PyToolProbe.Works(version.result)
      is Result.Failure -> version.error.toProbe()
    }
  }
}

/** How long the cache keeps an answer, see [PyToolProbeCache.probe]. */
private val PyToolProbe.timeToLive: Duration
  get() = when (this) {
    is PyToolProbe.Works -> Duration.ofMinutes(10)
    is PyToolProbe.Broken -> Duration.ofSeconds(10)
    is PyToolProbe.Unknown -> Duration.ZERO
  }

private fun PyError.toProbe(): PyToolProbe = when (this) {
  is ExecError -> when (val reason = errorReason) {
    is ExecErrorReason.UnexpectedProcessTermination -> PyToolProbe.Broken(this)
    is ExecErrorReason.CantStart -> {
      // A positive number is an error of the operating system about this file. Any other start failure comes from the
      // IDE, such as for a project that is not trusted, so it says nothing about the tool.
      val fromSystem = (reason.errNo ?: 0) > 0
      if (fromSystem) PyToolProbe.Broken(this) else PyToolProbe.Unknown(this)
    }
    ExecErrorReason.Timeout -> PyToolProbe.Unknown(this)
  }
  // The process ended with exit code 0, and its output has no version.
  is MessageError -> PyToolProbe.Works(version = null)
}

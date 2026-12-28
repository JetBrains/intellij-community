// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.backend

import com.intellij.openapi.components.service
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * Short-TTL cache of the two process-backed answers a tool state needs: the managed-tool listing of an Eel
 * machine, and whether one tool executable runs, with its version.
 *
 * Both are expensive. [GenericPyToolManager.list] runs `uv tool list --show-paths` and `uv tool list --outdated`,
 * and the second one reaches the package repository. A version costs a `<path> --version` run. The settings pages
 * ask for a tool state when a page opens, when a row expands, and after every install, so each answer is fetched
 * once and shared instead of on every request.
 *
 * Callers that change what an answer would be — installing or upgrading a tool — call [invalidate], so the change
 * is seen at once instead of after the TTL. Mirrors [PyExecutableCache], including its TTL, and is a hidden
 * application service: obtain the instance through [getInstance].
 */
@ApiStatus.Internal
interface PyToolProbeCache {
  /** The managed tools installed on [eel]'s machine. Empty when none is installed. */
  suspend fun listing(eel: EelApi): Map<PyTool, InstalledInfo>

  /**
   * Whether [tool] runs at [path] on [eelDescriptor]'s machine, from the cache or by running `<path> --version` now.
   *
   * Racing callers share one run. A [PyToolProbe.Broken] answer is kept for a shorter time than a
   * [PyToolProbe.Works] one, because the user can repair the tool outside the IDE without a change of [path]. A
   * [PyToolProbe.Unknown] answer is not kept. This is about an already-resolved executable; validating a path the
   * user just typed stays uncached, because the answer is about the file as it is right now.
   */
  suspend fun probe(eelDescriptor: EelDescriptor, tool: PyTool, path: Path): PyToolProbe

  /** The version of [probe], or `null` when the tool does not run or gives no version that the IDE can read. */
  suspend fun version(eelDescriptor: EelDescriptor, tool: PyTool, path: Path): Version? =
    (probe(eelDescriptor, tool, path) as? PyToolProbe.Works)?.version

  /** Drop the cached listing and every cached probe of [eelDescriptor]'s machine (no-op if unresolved). */
  fun invalidate(eelDescriptor: EelDescriptor)

  companion object {
    fun getInstance(): PyToolProbeCache = service()
  }
}

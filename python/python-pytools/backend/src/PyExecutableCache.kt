// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.backend

import com.intellij.openapi.components.service
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * Single source of truth for resolving a [PyExecutable]'s executable path on a given Eel machine: the
 * user-chosen custom path if set, otherwise short-TTL-cached auto-detection. A `null` result means
 * neither a custom path nor detection found the executable.
 *
 * Callers that change what detection would find (installing a tool, or writing a custom path) call
 * [invalidate] so the change is seen immediately instead of after the TTL. The implementation is a
 * hidden application service — obtain the instance via [getInstance].
 *
 * This cache answers where an executable is, and nothing else. The version of a resolved executable, and
 * what the environment's tool manager reports about a tool, live in [PyToolProbeCache].
 */
@ApiStatus.Internal
interface PyExecutableCache {
  /**
   * A number that grows after each [invalidate], for all executables and machines together. A reader that keeps an answer
   * about a tool reads the number before it computes the answer. A different number later makes the answer stale.
   */
  val changes: StateFlow<Long>

  /**
   * The resolved executable path for [executable] on [eelDescriptor]'s machine, or `null` if not found.
   *
   * The path is always one that exists right now. A tool removed from the machine leaves a stale answer behind, in
   * the custom-path store and in the detection cache alike, and neither is handed out.
   */
  suspend fun get(eelDescriptor: EelDescriptor, executable: PyExecutable): Path?

  /**
   * Drop the cached detection for [executable] on [eelDescriptor]'s machine (no-op if unresolved), and then count the
   * change in [changes].
   */
  fun invalidate(eelDescriptor: EelDescriptor, executable: PyExecutable)

  companion object {
    fun getInstance(): PyExecutableCache = service()
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject

/**
 * A state of the host. Each write to the host gives a later version.
 *
 * A reader of the host has seen a write when the version of its last read is at this version or later.
 */
@JvmInline
internal value class HostVersion(val value: Long) : Comparable<HostVersion> {
  override fun compareTo(other: HostVersion): Int = value.compareTo(other.value)
}

/** Writes the discovered projects into the host. Each mode has its own implementation. */
internal interface HostWriter {
  /** Writes [projects] and replaces what the last write wrote. Returns a version at or after the last change of the write. */
  suspend fun write(projects: List<DiscoveredPyProject>): HostVersion

  /** Removes what the writer wrote, because the model is off. Returns a version at or after the last change of the cleanup. */
  suspend fun cleanup(): HostVersion
}

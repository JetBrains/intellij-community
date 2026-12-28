// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.backend

import com.intellij.platform.eel.EelDescriptor
import com.jetbrains.python.errorProcessing.PyError
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/** Whether a tool can be used on one machine, see [statusOn]. */
@ApiStatus.Internal
sealed interface PyToolStatus {
  /** The machine has no executable of the tool. */
  data object Missing : PyToolStatus

  /** The executable at [path] does not run, see [PyToolProbe.Broken]. */
  data class Broken(val path: Path, val error: PyError) : PyToolStatus

  /** The executable at [path] runs, see [PyToolProbe.Works]. */
  data class Works(val path: Path, val version: Version?) : PyToolStatus

  /** The executable is at [path], and nothing says whether it runs, see [PyToolProbe.Unknown]. */
  data class Unknown(val path: Path, val error: PyError) : PyToolStatus
}

/**
 * The status of this tool on the machine of [eelDescriptor]: where its executable is, see [PyExecutableCache], and
 * whether it runs, see [PyToolProbeCache]. [knownPath] is the executable to check in place of the one that the machine
 * has. It can start a process, so do not hold back the UI for it.
 */
@ApiStatus.Internal
suspend fun PyTool.statusOn(eelDescriptor: EelDescriptor, knownPath: Path? = null): PyToolStatus {
  val path = knownPath ?: PyExecutableCache.getInstance().get(eelDescriptor, this) ?: return PyToolStatus.Missing
  return when (val probe = PyToolProbeCache.getInstance().probe(eelDescriptor, this, path)) {
    is PyToolProbe.Works -> PyToolStatus.Works(path, probe.version)
    is PyToolProbe.Broken -> PyToolStatus.Broken(path, probe.error)
    is PyToolProbe.Unknown -> PyToolStatus.Unknown(path, probe.error)
  }
}

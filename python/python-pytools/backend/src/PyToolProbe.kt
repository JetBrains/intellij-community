// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.backend

import com.jetbrains.python.errorProcessing.PyError
import org.jetbrains.annotations.ApiStatus

/** What one run of `<tool> --version` says about the executable of a tool, see [PyToolProbeCache.probe]. */
@ApiStatus.Internal
sealed interface PyToolProbe {
  /** The executable runs. [version] is `null` when its output has no version that the IDE can read. */
  data class Works(val version: Version?) : PyToolProbe

  /**
   * The executable is there and does not run: the machine cannot start it, or it ends with an error code. An example is
   * the `poetry.exe` of a Python that was removed.
   */
  data class Broken(val error: PyError) : PyToolProbe

  /**
   * The run gives no answer about the executable, such as after a timeout or in a project that is not trusted. Do not
   * treat the tool as broken.
   */
  data class Unknown(val error: PyError) : PyToolProbe
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.psi.PsiFile
import org.jetbrains.annotations.ApiStatus

/**
 * Runs shell code through a Shell Script run configuration, so the Run widget shows the run.
 * [ShRunFileAction] uses it.
 *
 * The project service exists only where the run configuration module loads. Look it up at each call.
 */
@ApiStatus.Internal
interface ShRunConfigurationStarter {
  /**
   * Finds the run configuration of [file], or adds a temporary one, selects it and runs it.
   * Returns `false` when no Shell Script run configuration fits [file]. Then nothing runs.
   */
  suspend fun start(file: PsiFile): Boolean
}

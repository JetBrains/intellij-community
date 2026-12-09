// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.ApiStatus

/**
 * Gives a run of shell code a Shell Script run configuration, so the Run widget shows the run.
 * [ShRunFileAction] and the Markdown code block runner use it.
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

  /**
   * Finds the run configuration with the script text [command], the [workingDirectory] and the [shell], or adds a temporary one
   * with the [name]. It reuses only a configuration that an earlier call created. Then it selects the configuration.
   * The call does not run the configuration: the caller runs [command] itself. The call returns at once,
   * and the configuration appears later. The [shell] is a shell name, such as `bash`. A `null` shell means the default shell.
   * The call keeps the [com.intellij.codeWithMe.ClientId] of the caller.
   */
  fun addCommand(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?)
}

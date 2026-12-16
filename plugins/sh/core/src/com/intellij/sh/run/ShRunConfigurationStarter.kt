// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * Gives a run of shell code a Shell Script run configuration, so the Run widget shows the run.
 * [ShRunFileAction], [ShModifyRunConfigurationAction] and the Markdown code block runner use it.
 *
 * The project service exists only where the run configuration module loads. Look it up at each call.
 */
@ApiStatus.Internal
interface ShRunConfigurationStarter {
  /** Checks whether a Shell Script run configuration can run [file]. */
  @RequiresReadLock
  fun canConfigure(file: PsiFile): Boolean

  /**
   * Finds the run configuration of [file], or adds a temporary one, selects it and runs it.
   * Returns `false` when no Shell Script run configuration fits [file]. Then nothing runs.
   */
  suspend fun start(file: PsiFile): Boolean

  /**
   * Finds the run configuration of [file], or creates a new one, and opens it in the editor dialog.
   * The OK button adds a new configuration as a saved configuration and selects it. The Cancel button adds nothing.
   * Returns `false` when no Shell Script run configuration fits [file]. Then no dialog opens.
   */
  suspend fun edit(file: PsiFile): Boolean

  /**
   * Finds the run configuration with the script text [command], the [workingDirectory] and the [shell], or adds a temporary one
   * with the [name]. It reuses only a configuration that an earlier call created. Then it selects the configuration.
   * The call does not run the configuration: the caller runs [command] itself.
   * The [shell] is a shell name, such as `bash`. A `null` shell means the default shell.
   * When [matchesName] is `true`, the configuration must also have the [name], or the [name] with a number.
   * A Markdown file passes `true`, so the same command in two files gets two configurations.
   * An Air chat passes `false`, so a renamed configuration still matches.
   * A frontend calls it through [ShRunConfigurationStarterApi].
   */
  suspend fun addCommand(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?, matchesName: Boolean)

  /**
   * Finds the run configuration that [addCommand] gives the same arguments with `matchesName = true`, or creates a new one,
   * and opens it in the editor dialog.
   * The OK button adds a new configuration as a saved configuration and selects it. The Cancel button adds nothing.
   * A frontend calls it through [ShRunConfigurationStarterApi].
   */
  suspend fun editCommand(command: String, workingDirectory: String, name: @NlsSafe String, shell: String?)
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.util.function.Consumer

@ApiStatus.Internal
interface ShSelectedTerminalRunner {
  /**
   * Sends [command] to the selected terminal when it fits. Otherwise it calls [runInNewTerminal].
   * When the shell starts the command, [onRunInExistingTerminal] gets the working directory of the command.
   * The directory is `null` when a run configuration cannot run the command there again,
   * for example when the terminal has no shell integration.
   */
  fun run(
    project: Project,
    command: String,
    @NlsContexts.TabTitle title: String,
    workingDirectory: String,
    runInNewTerminal: Runnable,
    onRunInExistingTerminal: Consumer<String?>,
    shell: String? = null,
  ): Boolean

  fun hasTerminalStartedFrom(project: Project, sourceFileUrl: String): Boolean

  /**
   * Shows a popup with a new terminal and the Markdown terminals. A pick of a new terminal calls [runInNewTerminal].
   * A pick of a Markdown terminal sends [command] to it. Then [onRunInExistingTerminal] gets the working directory
   * of the command, or `null`, as in [run].
   */
  fun showChooser(
    project: Project,
    command: String,
    @NlsContexts.TabTitle title: String,
    component: Component,
    x: Int,
    y: Int,
    runInNewTerminal: Runnable,
    onRunInExistingTerminal: Consumer<String?>,
    shell: String? = null,
  ): Boolean

  fun createNewTerminal(
    project: Project,
    command: String,
    workingDirectory: String,
    @NlsContexts.TabTitle title: String,
    sourceFileUrl: String?,
    shell: String? = null,
  )
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import org.jetbrains.annotations.ApiStatus

/** Gives the shell of the terminal to the Shell Script plugin. The integration with the Terminal plugin implements it. */
@ApiStatus.Internal
interface ShDefaultShellPathProvider {
  /**
   * The executable of the terminal shell for [eelDescriptor], without the startup arguments of the terminal.
   * The shell command line of the terminal settings gives it when its executable exists in [eelDescriptor], as a file or on `PATH`.
   * Else the default shell of the terminal for [eelDescriptor] gives it.
   * Modal progress on the EDT can wait for the method, so the method must not need the EDT.
   *
   * @return the executable, or `null` when [eelDescriptor] has no file for the default shell of the terminal
   */
  suspend fun getDefaultShellPath(eelDescriptor: EelDescriptor): EelPath?
}

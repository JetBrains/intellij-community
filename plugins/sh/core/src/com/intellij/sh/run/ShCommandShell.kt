// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object ShCommandShell {
  /**
   * Gives the shell of a command configuration for the shell [name], such as a fence language or the shell of a terminal tab.
   * `bash`, `sh` and `zsh` give that shell. Another name gives `null`, so the run uses the default shell.
   */
  @JvmStatic
  fun of(name: String?): String? = name?.lowercase()?.takeIf { it == "bash" || it == "sh" || it == "zsh" }
}
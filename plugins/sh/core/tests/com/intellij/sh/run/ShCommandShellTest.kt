// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/air-chat-code-block-run-configuration.spec.md
// @spec plugins/sh/spec/markdown-code-block-run-configuration.spec.md

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class ShCommandShellTest {
  @Test
  fun `bash, sh and zsh give the same shell`() {
    assertThat(listOf("bash", "sh", "zsh").map(ShCommandShell::of)).containsExactly("bash", "sh", "zsh")
  }

  @Test
  fun `another shell gives the default shell`() {
    assertThat(ShCommandShell.of("fish")).isNull()
    assertThat(ShCommandShell.of("pwsh")).isNull()
    assertThat(ShCommandShell.of(null)).isNull()
  }
}
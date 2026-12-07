// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.pipenv

import com.intellij.openapi.util.SystemInfo
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.pipenv.PIPENV_DEFAULT_ENV_REF
import com.jetbrains.python.sdk.pipenv.pipenvEnvRefOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The env ref that names a pipenv environment in a shared `.iml`. An environment outside the project has a hash of the
 * project path in its folder name, so a fixed token names it (PY-94645).
 */
@Subsystems.Interpreters
@Components.Pipenv
@Layers.Functional
internal class PipenvEnvRefTest {
  @Test
  fun `an environment outside the project gets the default env ref`() {
    val binary = binaryOf(Path.of("home", "user", ".local", "share", "virtualenvs", "app-bSfb-NRp").toAbsolutePath())

    assertThat(pipenvEnvRefOf(PathHolder.Eel(binary))).isEqualTo(PIPENV_DEFAULT_ENV_REF)
  }

  @Test
  fun `the in-project environment is named by its path`() {
    val binary = binaryOf(Path.of("home", "user", "app", ".venv").toAbsolutePath())

    assertThat(pipenvEnvRefOf(PathHolder.Eel(binary)))
      .describedAs("the relative path `.venv` names it, also without a call of pipenv")
      .isNull()
  }

  @Test
  fun `an environment on a target is named by its path`() {
    assertThat(pipenvEnvRefOf(PathHolder.Target("/home/user/.local/share/virtualenvs/app-bSfb-NRp/bin/python"))).isNull()
  }

  /** The Python binary of the environment at [home], in the layout of this OS: `Scripts` on Windows, `bin` elsewhere. */
  private fun binaryOf(home: Path): Path =
    if (SystemInfo.isWindows) home.resolve("Scripts").resolve("python.exe") else home.resolve("bin").resolve("python")
}

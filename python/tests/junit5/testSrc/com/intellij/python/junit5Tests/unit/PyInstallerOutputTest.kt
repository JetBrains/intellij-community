// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.InstallerOutput
import com.jetbrains.python.sdk.parseInstallerOutput
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The output of `pycharm_package_installer.py`: the path of the installed tool, and the reason when the helper could
 * not put its folder on PATH, which the IDE then shows to the user (PY-95112).
 */
@Subsystems.Packaging
@Layers.Functional
internal class PyInstallerOutputTest {
  @Test
  fun `an install that updated PATH reports only the path`() {
    val output = "Collecting uv\nSuccessfully installed uv-0.5.1\nC:\\Users\\me\\AppData\\Roaming\\Python\\Scripts\\uv.exe\n"

    assertThat(parseInstallerOutput(output)).isEqualTo(InstallerOutput("C:\\Users\\me\\AppData\\Roaming\\Python\\Scripts\\uv.exe", null))
  }

  @Test
  fun `an install that left PATH alone reports the reason`() {
    val output = "Successfully installed uv-0.5.1\nPYCHARM-PATH-NOT-UPDATED: access to the registry is denied\n/home/me/.local/bin/uv\n"

    assertThat(parseInstallerOutput(output)).isEqualTo(InstallerOutput("/home/me/.local/bin/uv", "access to the registry is denied"))
  }
}

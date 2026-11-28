// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LinuxUiUtilTest {
  @Test
  fun `the orca executable is Orca`() {
    assertThat(isOrcaProcess("/usr/local/bin/orca")).isTrue()
  }

  @Test
  fun `a Python process with the orca script as the first argument is Orca`() {
    assertThat(isOrcaProcess("/usr/bin/python3.14", arrayOf("/usr/bin/orca", "--debug"))).isTrue()
  }

  @Test
  fun `a Python process with no argument and the process title orca is Orca`() {
    assertThat(isOrcaProcess("/usr/bin/python3.14", emptyArray(), processTitle = "orca")).isTrue()
  }

  @Test
  fun `a Python process with no argument and another process title is not Orca`() {
    assertThat(isOrcaProcess("/usr/bin/python3.14", emptyArray(), processTitle = "/usr/bin/python3")).isFalse()
  }

  @Test
  fun `a Python process with another script is not Orca`() {
    assertThat(isOrcaProcess("/usr/bin/python3.14", arrayOf("/usr/bin/update-notifier"), processTitle = "orca")).isFalse()
  }

  @Test
  fun `a process of another executable with the process title orca is not Orca`() {
    assertThat(isOrcaProcess("/usr/bin/bash", emptyArray(), processTitle = "orca")).isFalse()
  }

  private fun isOrcaProcess(command: String, arguments: Array<String>? = null, processTitle: String? = null): Boolean {
    return LinuxUiUtil.isOrcaProcess(command, arguments) { processTitle }
  }
}

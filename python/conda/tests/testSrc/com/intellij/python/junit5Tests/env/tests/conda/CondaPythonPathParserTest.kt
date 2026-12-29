// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.conda

import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.conda.execution.CondaExecutionParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** PY-95133: activation scripts print to the same stdout as the script that prints the path of Python. */
@Subsystems.Interpreters
@Components.Conda
@Layers.Functional
internal class CondaPythonPathParserTest {
  @Test
  fun `path without other output`() {
    assertThat(parse("PYCHARM_PYTHON_PATH:/envs/foo/bin/python\n")).isEqualTo("/envs/foo/bin/python")
  }

  @Test
  fun `message on the lines before and after the path`() {
    assertThat(parse("activating heasoft\n\nPYCHARM_PYTHON_PATH:/envs/my env/bin/python\nbye\n")).isEqualTo("/envs/my env/bin/python")
  }

  @Test
  fun `message without a line end before the path`() {
    assertThat(parse("helloPYCHARM_PYTHON_PATH:/envs/foo/bin/python\n")).isEqualTo("/envs/foo/bin/python")
  }

  @Test
  fun `command echoed on Windows before the path`() {
    val stdout = "C:\\work>SET MSMPI_BIN=C:\\MPI\\Bin\\\r\n" +
                 "C:\\work>python -c \"${CondaExecutionParser.PRINT_PYTHON_PATH_SCRIPT}\"\r\n" +
                 "PYCHARM_PYTHON_PATH:C:\\anaconda3\\python.exe\r\n"
    assertThat(parse(stdout)).isEqualTo("C:\\anaconda3\\python.exe")
  }

  @Test
  fun `no path in the output`() {
    assertThat(parse("hello\n/envs/foo/bin/python\n")).isNull()
    assertThat(parse("PYCHARM_PYTHON_PATH:\nhello")).isNull()
  }

  private fun parse(stdout: String): String? = CondaExecutionParser.parsePythonPath(stdout)
}

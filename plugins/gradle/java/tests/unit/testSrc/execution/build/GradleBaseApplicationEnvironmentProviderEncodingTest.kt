// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.build

import com.intellij.execution.configurations.ParametersList
import com.intellij.util.lang.JavaVersion
import org.jetbrains.plugins.gradle.service.execution.loadApplicationInitScript
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GradleBaseApplicationEnvironmentProviderEncodingTest {

  @Test
  fun `adds standard stdout and stderr UTF-8 encoding properties on JDK 19 and newer`() {
    val vmParameters = ParametersList()
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.parse("JetBrains Runtime 25.0.4"))

    assertEquals(
      listOf("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"),
      vmParameters.parameters,
    )
  }

  @Test
  fun `adds legacy sun stdout and stderr UTF-8 encoding properties on JDK 18 and older`() {
    for (version in listOf(JavaVersion.compose(18), JavaVersion.compose(17), JavaVersion.compose(8))) {
      val vmParameters = ParametersList()
      GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, version)

      assertEquals(
        listOf("-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"),
        vmParameters.parameters,
        "Unexpected encoding properties for JDK $version",
      )
    }
  }

  @Test
  fun `adds both standard and legacy encoding properties when JDK version is unknown`() {
    val vmParameters = ParametersList()
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, null)

    assertEquals(
      listOf(
        "-Dstdout.encoding=UTF-8",
        "-Dsun.stdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
        "-Dsun.stderr.encoding=UTF-8",
      ),
      vmParameters.parameters,
    )
  }

  @Test
  fun `preserves explicit stdout encoding and still sets stderr encoding`() {
    val vmParameters = ParametersList()
    vmParameters.add("-Dstdout.encoding=ISO-8859-1")
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.compose(25))

    assertEquals(
      listOf("-Dstdout.encoding=ISO-8859-1", "-Dstderr.encoding=UTF-8"),
      vmParameters.parameters,
    )
  }

  @Test
  fun `preserves explicit legacy stdout encoding and still sets stderr encoding`() {
    val vmParameters = ParametersList()
    vmParameters.add("-Dsun.stdout.encoding=windows-1254")
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.compose(25))

    assertEquals(
      listOf("-Dsun.stdout.encoding=windows-1254", "-Dstderr.encoding=UTF-8"),
      vmParameters.parameters,
    )
  }

  @Test
  fun `preserves explicit stderr encoding and still sets stdout encoding`() {
    val vmParameters = ParametersList()
    vmParameters.add("-Dstderr.encoding=ISO-8859-1")
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.compose(25))

    assertEquals(
      listOf("-Dstderr.encoding=ISO-8859-1", "-Dstdout.encoding=UTF-8"),
      vmParameters.parameters,
    )
  }

  @Test
  fun `adds stdout and stderr encoding even when file encoding is set`() {
    val vmParameters = ParametersList()
    vmParameters.add("-Dfile.encoding=UTF-8")
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.compose(25))

    assertEquals(
      listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"),
      vmParameters.parameters,
    )
  }

  @Test
  fun `embeds console encoding jvmArgs in generated application init script`() {
    val vmParameters = ParametersList()
    GradleBaseApplicationEnvironmentProvider.appendConsoleEncodingParameters(vmParameters, JavaVersion.compose(25))
    val escapedParams = GradleBaseApplicationEnvironmentProvider.createEscapedParameters(vmParameters.parameters, "jvmArgs")

    val script = loadApplicationInitScript(
      gradlePath = ":app",
      runAppTaskName = "Variables.main()",
      mainClassToRun = "Variables",
      javaExePath = "/jdk/bin/java",
      sourceSetName = "main",
      params = escapedParams,
      definitions = "",
      intelliJRtPath = null,
      workingDirectory = null,
      useManifestJar = false,
      useArgsFile = false,
      useClasspathFile = false,
      javaModuleName = null,
    )

    assertTrue(script.contains("jvmArgs '-Dstdout.encoding=UTF-8'"), script)
    assertTrue(script.contains("jvmArgs '-Dstderr.encoding=UTF-8'"), script)
  }
}

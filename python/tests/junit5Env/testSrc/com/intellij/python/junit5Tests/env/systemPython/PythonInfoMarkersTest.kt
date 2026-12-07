// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.systemPython

import com.intellij.python.community.execService.asBinToExec
import com.intellij.python.community.execService.python.probePythonInfo
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.packaging.requirement.PyRequirementEnvMarkerType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * The one run that gives the version of an interpreter also gives its PEP 508 environment markers. A requirement whose
 * marker does not match them does not apply to the interpreter (PY-94737).
 */
@PyEnvTestCase
internal class PythonInfoMarkersTest {
  @Test
  fun testTheInfoHasTheEnvironmentMarkers(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(2.minutes) {
    val info = python.asBinToExec().probePythonInfo().getOrThrow()
    val markers = info.markers

    assertThat(markers.keys).contains(
      PyRequirementEnvMarkerType.OS_NAME,
      PyRequirementEnvMarkerType.SYS_PLATFORM,
      PyRequirementEnvMarkerType.PLATFORM_SYSTEM,
      PyRequirementEnvMarkerType.PLATFORM_PYTHON_IMPLEMENTATION,
      PyRequirementEnvMarkerType.PYTHON_VERSION,
    )
    assertThat(markers).doesNotContainKey(PyRequirementEnvMarkerType.EXTRA)
    assertThat(markers[PyRequirementEnvMarkerType.PYTHON_FULL_VERSION]).isEqualTo(info.version)
    assertThat(markers[PyRequirementEnvMarkerType.PYTHON_VERSION]).isEqualTo(info.languageLevel.toPythonVersion())
  }
}

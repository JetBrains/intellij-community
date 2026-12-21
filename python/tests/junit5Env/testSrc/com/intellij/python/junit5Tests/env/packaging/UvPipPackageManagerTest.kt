// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.packaging

import com.intellij.idea.TestFor
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.RequiresUv
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.test.env.junit5.pyUvVenvFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.packageRequirements.packagesUnavailable
import com.jetbrains.python.sdk.uv.UvMode
import com.jetbrains.python.sdk.uv.UvPipPackageManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * The texts that the uv package manager in uv pip mode shows to the user. The project has no `requirements.txt`.
 */
@PyEnvTestCase
@Subsystems.Packaging
@Components.Uv
@Layers.Functional
@RequiresUv
@TestFor(issues = ["PY-95234"], classes = [UvPipPackageManager::class])
class UvPipPackageManagerTest {
  private val tempPathFixture = tempPathFixture()
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture(tempPathFixture)
  private val interpreterFixture = pyEnvironmentFixture().pyUvVenvFixture(pyProjectFixture = pyProjectFixture, mode = UvMode.Pip())

  @Test // junit5-skill
  fun `the fix of a failed uv pip tree is named Install requirements`(): Unit = timeoutRunBlocking(1.minutes) {
    val state = manager().packagesUnavailable(MessageError("uv pip tree failed"))

    assertThat(state.fixCommand).isEqualTo("Install requirements")
  }

  @Test // junit5-skill
  fun `a sync without a requirements file says that the file is missing`(): Unit = timeoutRunBlocking(1.minutes) {
    val error = manager().syncLocked().errorOrNull

    assertThat(error?.message).isEqualTo("No requirements file is set for this uv environment")
  }

  private fun manager(): UvPipPackageManager =
    PythonPackageManager.forPythonInterpreter(interpreterFixture.get()) as UvPipPackageManager
}

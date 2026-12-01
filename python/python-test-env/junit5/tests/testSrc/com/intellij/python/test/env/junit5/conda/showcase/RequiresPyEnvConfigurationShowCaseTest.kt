// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.junit5.conda.showcase

import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.isExecutable

/**
 * Ensures that [RequiresPyEnvConfiguration] disables a [RunOnEnvironments] class under TeamCity without `PYCHARM_ENV`.
 */
@RequiresPyEnvConfiguration
@PyEnvTestCase
@RunOnEnvironments(PredefinedPyEnvironments.VANILLA_3_13, PredefinedPyEnvironments.VANILLA_3_14)
internal class RequiresPyEnvConfigurationShowCaseTest {
  @Test
  fun runsOnEachEnvironment(@PythonBinaryPath python: Path) {
    Assertions.assertTrue(python.isExecutable(), "$python isn't executable")
  }
}

/**
 * Ensures that [RequiresPyEnvConfiguration] disables a class with [TestOnEnvironments] methods under TeamCity without `PYCHARM_ENV`.
 */
@RequiresPyEnvConfiguration
@PyEnvTestCase
internal class RequiresPyEnvConfigurationMethodShowCaseTest {
  @TestOnEnvironments(PredefinedPyEnvironments.VANILLA_3_13, PredefinedPyEnvironments.VANILLA_3_14)
  fun runsOnEachEnvironment(@PythonBinaryPath python: Path) {
    Assertions.assertTrue(python.isExecutable(), "$python isn't executable")
  }
}

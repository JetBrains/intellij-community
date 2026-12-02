// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.pyInterpreterFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Disabled

// Tests local pip
@Disabled("AT-3959")
@RequiresPyEnvConfiguration
@PyEnvTestCase
class PipPackageManagerTest : PipPackageManagerTestBase() {
  private val pyInterpreterFixture = projectFixture().pyProjectFixture().pyInterpreterFixture()

  override val interpreter: PythonInterpreter get() = pyInterpreterFixture.get().interpreter
}
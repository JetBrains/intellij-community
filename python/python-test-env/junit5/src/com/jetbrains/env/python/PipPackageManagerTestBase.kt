// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.openapi.util.Disposer
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.packaging.pip.PipPythonPackageManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Tests pip package manager.
 * * Extend this class
 * * Implement [interpreter], for example with a fixture of the subclass
 */
@OptIn(PyInternalExecApi::class)
abstract class PipPackageManagerTestBase {
  private val disposableFixture = disposableFixture()

  protected abstract val interpreter: PythonInterpreter

  @Test
  fun testList(): Unit =  timeoutRunBlocking(5.minutes) {
    PipPythonPackageManager(interpreter).apply {
      Disposer.register(disposableFixture.get(), this)
      val packages = reloadPackages().successOrNull
      Assertions.assertTrue(packages == null || packages.isNotEmpty(), "No packages return")
      Assertions.assertTrue(listInstalledPackages().isNotEmpty(), "Installed packages shouldn't be empty")
    }
  }
}

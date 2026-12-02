// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.pythonPackageManager

import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.env.PyExecutionFixtureTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.packaging.PyPackageUtil
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.toInstallRequest
import com.jetbrains.python.packaging.pip.PipManagementInstaller
import com.jetbrains.python.packaging.repository.PyPiPackageRepository
import com.jetbrains.python.psi.LanguageLevel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test


@Subsystems.PackagingRequirements
@Layers.Functional
@RequiresPyEnvConfiguration
@RunOnEnvironments(
  PredefinedPyEnvironments.VENV_3_8_FULL,
  PredefinedPyEnvironments.VENV_3_9,
  PredefinedPyEnvironments.VENV_3_10,
  PredefinedPyEnvironments.VENV_3_11,
  PredefinedPyEnvironments.VENV_3_12_DJANGO,
)
class PythonPackageManagerManagementInstallationTest {
  private val PKG_TO_INSTALL = PythonRepositoryPackageSpecification(PyPiPackageRepository, "pytest")
  private val runner by pyTaskRunnerFixture()

  @Test
  fun testManagementInstallation() {
    runner.run(PythonPackageManagerManagementInstallationTask(PKG_TO_INSTALL))
  }
}

open class PythonPackageManagerManagementInstallationTask(private val pkgToInstall: PythonRepositoryPackageSpecification) : PyExecutionFixtureTestTask("") {

  override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
    requireNotNull(interpreter) { "The interpreter should not be null" }

    val manager = PythonPackageManager.forPythonInterpreter(interpreter)
    val managementInstaller = PipManagementInstaller(manager)

    runBlocking {
      manager.reloadPackages()
      uninstallManagement(manager)

      if (interpreter.getPythonInfo().getOrThrow().languageLevel > LanguageLevel.PYTHON27) {
        assertTrue(!managementInstaller.hasManagement(), "Management packages should be uninstalled")
      }

      installPackage(manager, pkgToInstall)
      assertTrue(managementInstaller.hasManagement(), "Management packages should be installed")
    }
  }

  private suspend fun uninstallManagement(manager: PythonPackageManager) {
    manager.uninstallPackage(PyPackageUtil.PIP)
    manager.uninstallPackage(PyPackageUtil.SETUPTOOLS)
  }

  private suspend fun installPackage(manager: PythonPackageManager, spec: PythonRepositoryPackageSpecification) {
    manager.installPackage(spec.toInstallRequest(), emptyList())
  }

}
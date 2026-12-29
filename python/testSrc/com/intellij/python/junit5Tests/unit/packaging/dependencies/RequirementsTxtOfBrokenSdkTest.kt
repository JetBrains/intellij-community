// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.packaging.dependencies

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.packaging.PyPackageUtil
import com.jetbrains.python.sdk.PythonSdkType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A Python SDK without the Python data is broken. A module with such an SDK still has its `requirements.txt`. */
@TestFor(issues = ["PY-95348"])
@Subsystems.PackagingRequirements
@Layers.Functional
@TestApplication
internal class RequirementsTxtOfBrokenSdkTest {
  private val module = projectFixture(openAfterCreation = true).moduleFixture("broken-sdk")
  private val requirements = module.sourceRootFixture().virtualFileFixture("requirements.txt", "requests\n")
  private lateinit var sdk: Sdk

  @BeforeEach
  fun setBrokenSdk() {
    sdk = ProjectJdkTable.getInstance().createSdk("Python without data", PythonSdkType.getInstance())
    runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(sdk) }
    ModuleRootModificationUtil.setModuleSdk(module.get(), sdk)
  }

  @AfterEach
  fun removeBrokenSdk() {
    runWriteActionAndWait { ProjectJdkTable.getInstance().removeJdk(sdk) }
  }

  @Test
  fun `the default file is found`(): Unit = timeoutRunBlocking {
    val expected = requirements.get()
    assertNull(sdk.sdkAdditionalData, "The SDK must have no data")

    assertEquals(expected, readAction { PyPackageUtil.findRequirementsTxt(module.get()) })
  }
}

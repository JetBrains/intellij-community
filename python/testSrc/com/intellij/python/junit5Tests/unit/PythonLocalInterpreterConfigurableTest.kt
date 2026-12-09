// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.python.sdk.backend.asItem
import com.intellij.python.sdk.backend.pythonInterpreterAsync
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.components.JBCheckBox
import com.intellij.util.ui.UIUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.configuration.PythonLocalInterpreterConfigurable
import com.jetbrains.python.sdk.associatedModulePath
import com.jetbrains.python.sdk.setAssociationToPath
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The association check box of [PythonLocalInterpreterConfigurable], the details pane of the Python Interpreters dialog. */
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
class PythonLocalInterpreterConfigurableTest {

  companion object {
    private val projectFixture = projectFixture()
  }

  private lateinit var sdk: Sdk

  /** A mock SDK has the virtualenv flavor, so the pane shows the association check box. */
  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    sdk = PythonMockSdk.create()
    runWriteActionAndWait {
      ProjectJdkTable.getInstance().addJdk(sdk, disposable)
    }
  }

  @Test
  fun testClearingTheCheckBoxRemovesTheAssociation(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    sdk.setAssociationToPath(checkNotNull(project.basePath))
    val item = sdk.pythonInterpreterAsync().asItem()

    withContext(Dispatchers.EDT) {
      val configurable = PythonLocalInterpreterConfigurable(project, null, sdk, item)
      try {
        val component = checkNotNull(configurable.createComponent())
        UIUtil.findComponentsOfType(component, JBCheckBox::class.java).single().isSelected = false
        configurable.apply()
      }
      finally {
        configurable.disposeUIResources()
      }
    }

    assertThat(sdk.associatedModulePath).describedAs("the association after the check box is cleared").isNull()
  }
}

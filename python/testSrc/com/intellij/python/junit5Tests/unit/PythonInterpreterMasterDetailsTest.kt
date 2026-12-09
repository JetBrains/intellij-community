// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.python.community.helpersLocator.PythonHelpersLocator
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.configuration.PythonInterpreterDetailsConfigurable
import com.jetbrains.python.configuration.PythonInterpreterMasterDetails
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.PythonSdkType
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JComponent

/** The interpreter list of the Python Interpreters dialog. */
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
class PythonInterpreterMasterDetailsTest {

  companion object {
    private val projectFixture = projectFixture()
    private const val OLD_NAME = "Interpreter before the rename"
    private const val NEW_NAME = "Interpreter after the rename"
  }

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    val mockSdkPath = PythonHelpersLocator.getPythonCommunityPath().toString() + "/testData/MockSdk"
    val sdk = PythonMockSdk.create(OLD_NAME, mockSdkPath, PythonSdkType.getInstance(), LanguageLevel.getLatest())
    runWriteActionAndWait {
      ProjectJdkTable.getInstance().addJdk(sdk, disposable)
    }
  }

  @Test
  fun testTheRowShowsTheNewNameAfterARename(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    withContext(Dispatchers.EDT) {
      val details = PythonInterpreterMasterDetails(ModuleOrProject.ProjectOnly(project), NoConfigurable)
      try {
        details.reset()
        details.selectNodeInTree(OLD_NAME)
        val configurable = checkNotNull(details.selectedNode).configurable as PythonInterpreterDetailsConfigurable

        details.renameSelectedSdk(configurable.sdk, NEW_NAME)

        assertThat(configurable.item.name).describedAs("the name that the row draws after the rename").isEqualTo(NEW_NAME)
      }
      finally {
        details.disposeUIResources()
      }
    }
  }

  /** The dialog that holds the list. The local interpreter pane does not read it. */
  private object NoConfigurable : Configurable {
    override fun getDisplayName(): String = "Python Interpreters"
    override fun createComponent(): JComponent? = null
    override fun isModified(): Boolean = false
    override fun apply() = Unit
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.externalSystem.util.environment.TestEnvironment
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.roots.ui.configuration.SdkComboBox
import com.intellij.openapi.roots.ui.configuration.SdkComboBoxTestUtil
import com.intellij.openapi.roots.ui.configuration.SdkComboBoxTestUtil.ComboBoxChecker
import com.intellij.openapi.roots.ui.configuration.SdkListItem
import com.intellij.openapi.roots.ui.configuration.SdkLookupProvider
import com.intellij.openapi.roots.ui.configuration.SdkLookupProviderImpl
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.replaceService
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * The JUnit 6 replacement of [ExternalSystemJdkComboBoxUtilTestCase].
 *
 * The fixture calls [SdkTestUtil.setUpTestSdkTypes] and replaces [Environment] with [TestEnvironment].
 * After the test, it removes the internal JDK and undoes these changes.
 * Pass `projectFixture(openAfterCreation = true)`. The JUnit 3 base used the light project, which is open.
 *
 * [setSelectedJdkReference], [getSelectedJdkReference] and [resolveJdkReference] replace the overrides of a subclass.
 * By default, they use the external system JDK references.
 * Run the combo box sequence in one `withContext(Dispatchers.EDT)` block, as [SdkComboBoxTestUtil] says.
 */
@TestOnly
fun externalSystemJdkComboBoxFixture(
  projectFixture: TestFixture<Project>,
  setSelectedJdkReference: (comboBox: SdkComboBox, sdkLookupProvider: SdkLookupProvider, jdkReference: String?) -> Unit =
    { comboBox, sdkLookupProvider, jdkReference -> comboBox.setSelectedJdkReference(sdkLookupProvider, jdkReference) },
  getSelectedJdkReference: (comboBox: SdkComboBox, sdkLookupProvider: SdkLookupProvider) -> String? =
    { comboBox, sdkLookupProvider -> comboBox.getSelectedJdkReference(sdkLookupProvider) },
  resolveJdkReference: (sdkLookupProvider: SdkLookupProvider, item: SdkListItem) -> String? =
    { sdkLookupProvider, item -> sdkLookupProvider.resolveJdkReference(item) },
): TestFixture<ExternalSystemJdkComboBoxFixture> = testFixture {
  val project = projectFixture.init()
  val disposable = Disposer.newDisposable("externalSystemJdkComboBoxFixture")
  SdkTestUtil.setUpTestSdkTypes(disposable)

  val application = ApplicationManager.getApplication()
  application.replaceService(Environment::class.java, TestEnvironment(), disposable)

  val fixture = ExternalSystemJdkComboBoxFixture(project, disposable, SdkLookupProviderImpl(),
                                                 setSelectedJdkReference, getSelectedJdkReference, resolveJdkReference)
  fixture.environment.variables(ExternalSystemJdkUtil.JAVA_HOME to null)

  initialized(fixture) {
    try {
      edtWriteAction {
        JavaAwareProjectJdkTableImpl.removeInternalJdkInTests()
      }
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}

/**
 * The test SDKs and the JDK reference checks of a combo box. Get it from [externalSystemJdkComboBoxFixture].
 */
@TestOnly
class ExternalSystemJdkComboBoxFixture internal constructor(
  val project: Project,
  /**
   * The disposable of the fixture. It is disposed after the test.
   */
  val testRootDisposable: Disposable,
  val sdkLookupProvider: SdkLookupProvider,
  private val setSelectedJdkReferenceHook: (SdkComboBox, SdkLookupProvider, String?) -> Unit,
  private val getSelectedJdkReferenceHook: (SdkComboBox, SdkLookupProvider) -> String?,
  private val resolveJdkReferenceHook: (SdkLookupProvider, SdkListItem) -> String?,
) {
  val environment: TestEnvironment get() = Environment.getInstance() as TestEnvironment

  fun createAndRegisterSdk(isProjectSdk: Boolean = false): Sdk {
    return SdkTestUtil.createAndRegisterSdk(project, testRootDisposable, isProjectSdk)
  }

  fun createJdkComboBox(): SdkComboBox {
    return SdkComboBoxTestUtil.createJdkComboBox(project, testRootDisposable)
  }

  fun setSelectedJdkReference(comboBox: SdkComboBox, jdkReference: String?) {
    setSelectedJdkReferenceHook(comboBox, sdkLookupProvider, jdkReference)
  }

  fun getSelectedJdkReference(comboBox: SdkComboBox): String? {
    return getSelectedJdkReferenceHook(comboBox, sdkLookupProvider)
  }

  fun resolveJdkReference(item: SdkListItem): String? {
    return resolveJdkReferenceHook(sdkLookupProvider, item)
  }

  /**
   * Checks the items of [comboBox] one by one, as [SdkComboBoxTestUtil.assertComboBoxContent] does, and also their JDK references.
   */
  fun assertComboBoxContent(comboBox: SdkComboBox): JdkReferenceChecker {
    return JdkReferenceChecker(SdkComboBoxTestUtil.assertComboBoxContent(comboBox), this)
  }

  inline fun <reified I : SdkListItem> assertComboBoxSelection(comboBox: SdkComboBox, expectedSdk: Sdk?, expectedReference: String?) {
    SdkComboBoxTestUtil.assertComboBoxSelection<I>(comboBox, expectedSdk)
    assertEquals(expectedReference, getSelectedJdkReference(comboBox))
  }

  fun assertReferenceItem(item: SdkListItem.SdkReferenceItem, name: String, isValid: Boolean) {
    assertEquals(name, item.name)
    assertEquals(isValid, item.hasValidPath)
  }

  class JdkReferenceChecker(val checker: ComboBoxChecker, val fixture: ExternalSystemJdkComboBoxFixture) {
    inline fun <reified I : SdkListItem> reference(
      sdk: Sdk,
      isSelected: Boolean = false,
      noinline assertItem: SdkComboBox.(I) -> Unit = {}
    ): JdkReferenceChecker = reference(sdk.name, isSelected, assertItem)

    inline fun <reified I : SdkListItem> reference(
      reference: String?,
      isSelected: Boolean = false,
      noinline assertItem: SdkComboBox.(I) -> Unit = {}
    ): JdkReferenceChecker {
      checker.item<I>(isSelected) {
        assertEquals(reference, fixture.resolveJdkReference(it))
        assertItem(it)
      }
      return this
    }

    fun nothing() {
      checker.nothing()
    }
  }
}

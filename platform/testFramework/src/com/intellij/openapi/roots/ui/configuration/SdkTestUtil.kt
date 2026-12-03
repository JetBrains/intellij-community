// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ui.configuration.projectRoot.SdkDownload
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.use
import com.intellij.testFramework.roots.ui.configuration.DependentTestSdkAdditionalData
import com.intellij.testFramework.roots.ui.configuration.DependentTestSdkType
import com.intellij.testFramework.roots.ui.configuration.TestSdkDownloader
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * The JUnit 6 replacement of [SdkTestCase].
 *
 * A test class declares `projectFixture(openAfterCreation = true)` and a `@TestDisposable` disposable.
 * The JUnit 3 base used the light project, which is open.
 * The class calls [setUpTestSdkTypes] in a `@BeforeEach` method, as `SdkTestCase.setUp` did.
 * The helpers do the SDK table changes in a write action, so a test can call them off the EDT.
 *
 * The combo box helpers of [SdkComboBoxTestCase] are in [SdkComboBoxTestUtil].
 */
@TestOnly
object SdkTestUtil {
  /**
   * Resets [TestSdkGenerator] and registers [TestSdkType], [DependentTestSdkType] and [TestSdkDownloader] until [parentDisposable] is disposed.
   * [TestSdkGenerator] is global, so call this in `@BeforeEach`, not in `@BeforeAll`.
   */
  @JvmStatic
  fun setUpTestSdkTypes(parentDisposable: Disposable) {
    TestSdkGenerator.reset()
    SdkType.EP_NAME.point.registerExtension(TestSdkType, parentDisposable)
    SdkType.EP_NAME.point.registerExtension(DependentTestSdkType, parentDisposable)
    SdkDownload.EP_NAME.point.registerExtension(TestSdkDownloader, parentDisposable)
  }

  /**
   * Creates the next test SDK and registers it until [parentDisposable] is disposed.
   * With [isProjectSdk], the SDK is also the project SDK until [parentDisposable] is disposed.
   */
  @JvmStatic
  @JvmOverloads
  fun createAndRegisterSdk(project: Project, parentDisposable: Disposable, isProjectSdk: Boolean = false): Sdk {
    val sdk = TestSdkGenerator.createNextSdk()
    registerSdk(project, sdk, parentDisposable, isProjectSdk)
    return sdk
  }

  /**
   * Creates and registers a parent SDK and a dependent SDK of it, as [createAndRegisterSdk] does.
   * Returns the dependent SDK. Get the parent SDK with [parent].
   */
  @JvmStatic
  @JvmOverloads
  fun createAndRegisterDependentSdk(project: Project, parentDisposable: Disposable, isProjectSdk: Boolean = false): Sdk {
    val parentSdk = TestSdkGenerator.createNextSdk()
    registerSdk(project, parentSdk, parentDisposable)

    val sdk = TestSdkGenerator.createNextDependentSdk(parentSdk)
    registerSdk(project, sdk, parentDisposable, isProjectSdk)
    return sdk
  }

  private fun registerSdk(project: Project, sdk: Sdk, parentDisposable: Disposable, isProjectSdk: Boolean = false) {
    registerSdk(sdk, parentDisposable)
    if (isProjectSdk) {
      setProjectSdk(project, sdk, parentDisposable)
    }
  }

  /**
   * The registered parent SDK of a [DependentTestSdkType] SDK.
   */
  val Sdk.parent: Sdk
    get() {
      if (sdkType != DependentTestSdkType) error("Unexpected state")
      val parentSdkName = (sdkAdditionalData as DependentTestSdkAdditionalData).patentSdkName
      return ProjectJdkTable.getInstance().findJdk(parentSdkName)!!
    }

  inline fun <R> assertUnexpectedSdksRegistration(action: () -> R): R {
    return assertNewlyRegisteredSdks({ null }, action = action)
  }

  /**
   * Runs [action], then removes the SDKs that it registered.
   * When [action] completes, checks that it registered only the SDK of [getExpectedNewSdk], or no SDK for `null`.
   */
  inline fun <R> assertNewlyRegisteredSdks(getExpectedNewSdk: () -> Sdk?, isAssertSdkName: Boolean = true, action: () -> R): R {
    val projectSdkTable = ProjectJdkTable.getInstance()
    val beforeSdks = projectSdkTable.allJdks.toSet()

    val result = runCatching(action)

    val afterSdks = projectSdkTable.allJdks.toSet()
    val newSdks = afterSdks - beforeSdks
    removeSdks(*newSdks.toTypedArray())

    result.onSuccess {
      val expectedNewSdk = getExpectedNewSdk()
      if (expectedNewSdk != null) {
        assertTrue(newSdks.size == 1, "Expected registration of $expectedNewSdk but found $newSdks")
        val newSdk = newSdks.single()
        assertSdk(expectedNewSdk, newSdk, isAssertSdkName)
      }
      else {
        assertTrue(newSdks.isEmpty(), "Unexpected sdk registration $newSdks")
      }
    }

    return result.getOrThrow()
  }

  @JvmStatic
  @JvmOverloads
  fun assertSdk(expected: Sdk?, actual: Sdk?, isAssertSdkName: Boolean = true) {
    if (expected != null && actual != null) {
      if (isAssertSdkName) {
        assertEquals(expected.name, actual.name)
      }
      assertEquals(expected.sdkType, actual.sdkType)
      assertEquals(expected, TestSdkGenerator.findTestSdk(actual))
    }
    else {
      assertEquals(expected, actual)
    }
  }

  @JvmStatic
  fun registerSdk(sdk: Sdk, parentDisposable: Disposable) {
    WriteAction.runAndWait<Throwable> {
      val jdkTable = ProjectJdkTable.getInstance()
      jdkTable.addJdk(sdk, parentDisposable)
    }
  }

  @JvmStatic
  fun registerSdks(vararg sdks: Sdk, parentDisposable: Disposable) {
    sdks.forEach { registerSdk(it, parentDisposable) }
  }

  @JvmStatic
  fun removeSdk(sdk: Sdk) {
    WriteAction.runAndWait<Throwable> {
      val jdkTable = ProjectJdkTable.getInstance()
      jdkTable.removeJdk(sdk)
    }
  }

  @JvmStatic
  fun removeSdks(vararg sdks: Sdk) {
    sdks.forEach(::removeSdk)
  }

  /**
   * Sets the project SDK, and restores the previous project SDK when [parentDisposable] is disposed.
   */
  @JvmStatic
  fun setProjectSdk(project: Project, sdk: Sdk?, parentDisposable: Disposable) {
    val rootManager = ProjectRootManager.getInstance(project)
    val projectSdk = rootManager.projectSdk
    WriteAction.runAndWait<Throwable> {
      rootManager.projectSdk = sdk
    }
    Disposer.register(parentDisposable, Disposable {
      WriteAction.runAndWait<Throwable> {
        rootManager.projectSdk = projectSdk
      }
    })
  }

  inline fun <R> withProjectSdk(project: Project, sdk: Sdk, action: () -> R): R {
    return Disposer.newDisposable().use { disposable ->
      setProjectSdk(project, sdk, parentDisposable = disposable)
      action()
    }
  }

  inline fun <R> withRegisteredSdks(vararg sdks: Sdk, action: () -> R): R {
    return Disposer.newDisposable().use { disposable ->
      registerSdks(*sdks, parentDisposable = disposable)
      action()
    }
  }
}

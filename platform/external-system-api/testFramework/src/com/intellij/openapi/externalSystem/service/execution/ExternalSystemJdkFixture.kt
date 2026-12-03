// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.externalSystem.util.environment.TestEnvironment
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil
import com.intellij.openapi.roots.ui.configuration.UnknownSdkResolver
import com.intellij.openapi.util.Disposer
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import org.jetbrains.annotations.TestOnly

/**
 * The JUnit 6 replacement of [ExternalSystemJdkUtilTestCase].
 *
 * The fixture calls [SdkTestUtil.setUpTestSdkTypes], replaces [Environment] with [TestEnvironment],
 * replaces [ExternalSystemJdkProvider] with [ExternalSystemTestJdkProvider], and leaves only [ExternalSystemTestUnknownSdkResolver] as [UnknownSdkResolver].
 * It undoes these changes after the test.
 *
 * Pass `projectFixture(openAfterCreation = true)`. The JUnit 3 base used the light project, which is open.
 * Declare the fixture as an instance property, so that each test gets a new [TestSdkGenerator] state:
 * `private val jdk by externalSystemJdkFixture(projectFixture)`.
 */
@TestOnly
fun externalSystemJdkFixture(projectFixture: TestFixture<Project>): TestFixture<ExternalSystemJdkFixture> = testFixture {
  val project = projectFixture.init()
  val disposable = Disposer.newDisposable("externalSystemJdkFixture")
  SdkTestUtil.setUpTestSdkTypes(disposable)

  val application = ApplicationManager.getApplication()
  application.replaceService(Environment::class.java, TestEnvironment(), disposable)
  application.replaceService(ExternalSystemJdkProvider::class.java, ExternalSystemTestJdkProvider(), disposable)

  ExtensionTestUtil.maskExtensions(UnknownSdkResolver.EP_NAME, listOf(ExternalSystemTestUnknownSdkResolver), disposable)

  val fixture = ExternalSystemJdkFixture(project, disposable)
  fixture.environment.variables(ExternalSystemJdkUtil.JAVA_HOME to null)

  ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX

  initialized(fixture) {
    Disposer.dispose(disposable)
  }
}

/**
 * The test services and the test SDK helpers of the external system JDK tests. Get it from [externalSystemJdkFixture].
 */
@TestOnly
class ExternalSystemJdkFixture internal constructor(
  val project: Project,
  /**
   * The disposable of the fixture. It is disposed after the test.
   */
  val testRootDisposable: Disposable,
) {
  val environment: TestEnvironment get() = Environment.getInstance() as TestEnvironment
  val jdkProvider: ExternalSystemTestJdkProvider get() = ExternalSystemJdkProvider.getInstance() as ExternalSystemTestJdkProvider

  fun createAndRegisterSdk(isProjectSdk: Boolean = false): Sdk {
    return SdkTestUtil.createAndRegisterSdk(project, testRootDisposable, isProjectSdk)
  }

  fun <R> withProjectSdk(sdk: Sdk, action: () -> R): R {
    return SdkTestUtil.withProjectSdk(project, sdk, action)
  }
}

/**
 * An [ExternalSystemJdkProvider] of [TestSdkType] SDKs. It replaces `ExternalSystemJdkUtilTestCase.TestJdkProvider`.
 */
@TestOnly
class ExternalSystemTestJdkProvider : ExternalSystemJdkProvider, Disposable {
  private val lazyInternalJdk by lazy { TestSdkGenerator.createNextSdk() }

  override fun getJavaSdkType(): SdkType = TestSdkType

  override fun getInternalJdk(): Sdk = lazyInternalJdk

  override fun createJdk(jdkName: String?, homePath: String): Sdk {
    val sdk = TestSdkGenerator.findTestSdk(homePath)!!
    Disposer.register(this, Disposable { SdkTestUtil.removeSdk(sdk) })
    return sdk
  }

  override fun dispose() {}
}

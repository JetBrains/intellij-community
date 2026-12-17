// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleProjectSdkResolverFixtures")

package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.jvm.GradleJvmResolver
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkProvider
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemTestJdkProvider
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.externalSystem.util.environment.TestEnvironment
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertSdk
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestObservation.awaitProjectActivity
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import com.intellij.util.lang.JavaVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.service.project.open.linkAndSyncGradleProject
import java.util.function.Consumer

/**
 * Adds the setup of a project SDK resolver test: a test environment, a test JDK provider and a test SDK type.
 *
 * The importing fixture needs [GradleProjectSdkResolverTestFixture.IMPORTING_OPTIONS].
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleProjectSdkResolverFixture(): TestFixture<GradleProjectSdkResolverTestFixture> =
  testFixture("gradleProjectSdkResolverFixture") {
    val importing = this@gradleProjectSdkResolverFixture.init()
    val testRootDisposable = importing.testRootDisposable
    TestSdkGenerator.reset()
    val application = ApplicationManager.getApplication()
    application.replaceService(Environment::class.java, TestEnvironment(), testRootDisposable)
    application.replaceService(ExternalSystemJdkProvider::class.java, ExternalSystemTestJdkProvider(), testRootDisposable)
    importing.setRegistryPropertyForTest("unknown.sdk.auto", "false")
    importing.setRegistryPropertyForTest("use.jdk.vendor.in.suggested.jdk.name", "false") //we have inconsistency between SDK names in JDK
    SdkType.EP_NAME.point.registerExtension(TestSdkType, testRootDisposable)
    val fixture = GradleProjectSdkResolverTestFixture(importing)
    fixture.environment.variables(ExternalSystemJdkUtil.JAVA_HOME to null)
    ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX
    initialized(fixture) { }
  }

/**
 * The helpers of a project SDK resolver test: the project load and reload, the test SDKs and the SDK assertions.
 */
class GradleProjectSdkResolverTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  val environment: TestEnvironment get() = Environment.getInstance() as TestEnvironment

  suspend fun loadProject() {
    awaitProjectActivity(importing.project) {
      linkAndSyncGradleProject(importing.project, importing.projectPath)
    }
  }

  suspend fun reloadProject() {
    awaitProjectActivity(importing.project) {
      val importSpec = ImportSpecBuilder(importing.project, importing.externalSystemId)
      ExternalSystemUtil.refreshProject(importing.projectPath, importSpec)
    }
  }

  fun resolveRealTestSdk(): Sdk {
    val homePath = GradleJvmResolver.resolveGradleJvmHomePath(importing.currentGradleVersion, JavaVersionRestriction.NO)
    val sdkInfo = createSdkInfo(JavaSdk.getInstance(), homePath)
    return TestSdkGenerator.createTestSdk(sdkInfo)
  }

  private fun createSdkInfo(sdkType: SdkType, homePath: String): TestSdkGenerator.SdkInfo {
    val name = sdkType.suggestSdkName(null, homePath)
    val versionString = sdkType.getVersionString(homePath)!!
    return TestSdkGenerator.SdkInfo(name, versionString, homePath)
  }

  @JvmOverloads
  fun assertSdks(sdk: Sdk?, vararg moduleNames: String, isAssertSdkName: Boolean = true) {
    runAll(
      { assertProjectSdk(sdk, isAssertSdkName = isAssertSdkName) },
      { assertModuleSdks(sdk, *moduleNames, isAssertSdkName = isAssertSdkName) }
    )
  }

  @JvmOverloads
  fun assertProjectSdk(sdk: Sdk?, isAssertSdkName: Boolean = true) {
    val projectSdk = ProjectRootManager.getInstance(importing.project).projectSdk
    assertSdk(sdk, projectSdk, isAssertSdkName)
  }

  @JvmOverloads
  fun assertModuleSdks(sdk: Sdk?, vararg moduleNames: String, isAssertSdkName: Boolean = true) {
    runAll(moduleNames.asList()) { assertModuleSdk(it, sdk, isAssertSdkName) }
  }

  private fun assertModuleSdk(moduleName: String, sdk: Sdk?, isAssertSdkName: Boolean) {
    val moduleSdk = ModuleRootManager.getInstance(importing.getModule(moduleName)).sdk
    assertSdk(sdk, moduleSdk, isAssertSdkName)
  }

  inline fun withProjectSdk(sdk: Sdk, action: () -> Unit) {
    SdkTestUtil.withProjectSdk(importing.project, sdk, action)
  }

  fun createGradleSubProject() {
    importing.createSettingsFile {
      setProjectName("project")
    }
    importing.createBuildFile {
      withJavaPlugin()
    }
  }

  fun createDaemonJvmPropertiesFile(sdk: Sdk) {
    val version = JavaVersion.tryParse(sdk.versionString!!)
    VfsTestUtil.createFile(importing.projectRoot, "gradle/gradle-daemon-jvm.properties", "toolchainVersion=$version")
  }

  companion object {
    /** The importing hooks of a project SDK resolver test: the test configures the Gradle JVM itself, see [resolveRealTestSdk]. */
    @JvmField
    val IMPORTING_OPTIONS: Consumer<GradleImportingFixtureOptions> = Consumer { options ->
      options.installGradleJvmConfigurator = false
    }
  }
}

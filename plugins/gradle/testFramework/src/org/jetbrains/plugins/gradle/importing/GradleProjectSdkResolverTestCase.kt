// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing


import com.intellij.gradle.testFramework.importing.GradleImportingTestCase
import com.intellij.gradle.testFramework.jvm.GradleJvmResolver
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.gradle.testFramework.util.createBuildFile
import com.intellij.gradle.testFramework.util.createSettingsFile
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
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import com.intellij.util.lang.JavaVersion
import org.jetbrains.plugins.gradle.service.project.open.linkAndSyncGradleProject

@Deprecated("Use gradleProjectSdkResolverFixture in a JUnit 6 test")
abstract class GradleProjectSdkResolverTestCase : GradleImportingTestCase() {

  val environment get() = Environment.getInstance() as TestEnvironment

  override fun setUp() {
    super.setUp()

    TestSdkGenerator.reset()

    val application = ApplicationManager.getApplication()
    application.replaceService(Environment::class.java, TestEnvironment(), testRootDisposable)
    application.replaceService(ExternalSystemJdkProvider::class.java, ExternalSystemTestJdkProvider(), testRootDisposable)

    setRegistryPropertyForTest("unknown.sdk.auto", "false")
    setRegistryPropertyForTest("use.jdk.vendor.in.suggested.jdk.name", "false") //we have inconsistency between SDK names in JDK

    SdkType.EP_NAME.point.registerExtension(TestSdkType, testRootDisposable)

    environment.variables(ExternalSystemJdkUtil.JAVA_HOME to null)

    ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX
  }

  override fun installGradleJvmConfigurator() {
    // The Gradle JVM is configured during the test execution by the [resolveRealTestSdk] function
  }

  suspend fun loadProject() {
    awaitProjectActivity(myProject) {
      linkAndSyncGradleProject(myProject, projectPath)
    }
  }

  suspend fun reloadProject() {
    awaitProjectActivity(myProject) {
      val importSpec = ImportSpecBuilder(myProject, externalSystemId)
      ExternalSystemUtil.refreshProject(projectPath, importSpec)
    }
  }

  fun resolveRealTestSdk(): Sdk {
    val homePath = GradleJvmResolver.resolveGradleJvmHomePath(currentGradleVersion, JavaVersionRestriction.NO)
    val sdkInfo = createSdkInfo(JavaSdk.getInstance(), homePath)
    return TestSdkGenerator.createTestSdk(sdkInfo)
  }

  private fun createSdkInfo(sdkType: SdkType, homePath: String): TestSdkGenerator.SdkInfo {
    val name = sdkType.suggestSdkName(null, homePath)
    val versionString = sdkType.getVersionString(homePath)!!
    return TestSdkGenerator.SdkInfo(name, versionString, homePath)
  }

  fun assertSdks(sdk: Sdk?, vararg moduleNames: String, isAssertSdkName: Boolean = true) {
    runAll(
      { assertProjectSdk(sdk, isAssertSdkName = isAssertSdkName) },
      { assertModuleSdks(sdk, *moduleNames, isAssertSdkName = isAssertSdkName) }
    )
  }

  fun assertProjectSdk(sdk: Sdk?, isAssertSdkName: Boolean = true) {
    val projectSdk = getSdkForProject()
    assertSdk(sdk, projectSdk, isAssertSdkName)
  }

  fun assertModuleSdks(sdk: Sdk?, vararg moduleNames: String, isAssertSdkName: Boolean = true) {
    runAll(moduleNames.asList()) { assertModuleSdk(it, sdk, isAssertSdkName) }
  }

  private fun assertModuleSdk(moduleName: String, sdk: Sdk?, isAssertSdkName: Boolean) {
    val moduleSdk = getSdkForModule(moduleName)
    assertSdk(sdk, moduleSdk, isAssertSdkName)
  }

  private fun getSdkForProject(): Sdk? {
    return ProjectRootManager.getInstance(myProject).projectSdk
  }

  private fun getSdkForModule(moduleName: String): Sdk? {
    return ModuleRootManager.getInstance(getModule(moduleName)).sdk
  }

  protected inline fun withProjectSdk(sdk: Sdk, action: () -> Unit) {
    SdkTestUtil.withProjectSdk(myProject, sdk, action)
  }

  fun createGradleSubProject() {
    createSettingsFile {
      setProjectName("project")
    }
    createBuildFile {
      withJavaPlugin()
    }
  }

  fun createDaemonJvmPropertiesFile(sdk: Sdk) {
    val version = JavaVersion.tryParse(sdk.versionString!!)
    VfsTestUtil.createFile(myProjectRoot, "gradle/gradle-daemon-jvm.properties", "toolchainVersion=$version")
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkFixture
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkNonblockingFixture
import com.intellij.openapi.externalSystem.service.execution.externalSystemJdkNonblockingFixture
import com.intellij.openapi.externalSystem.service.execution.nonblockingResolveSdkBySdkName
import com.intellij.openapi.externalSystem.service.ui.ExternalSystemJdkComboBoxFixture
import com.intellij.openapi.externalSystem.service.ui.externalSystemJdkComboBoxFixture
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ui.configuration.SdkLookupProviderImpl
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertNewlyRegisteredSdks
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertSdk
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertUnexpectedSdksRegistration
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.properties.GRADLE_JAVA_HOME_PROPERTY
import org.jetbrains.plugins.gradle.properties.GRADLE_LOCAL_JAVA_HOME_PROPERTY
import org.jetbrains.plugins.gradle.properties.GradleLocalPropertiesFile
import org.jetbrains.plugins.gradle.properties.GradlePropertiesFile
import org.jetbrains.plugins.gradle.settings.GradleLocalSettings
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants.GRADLE_CACHE_DIR_NAME
import org.jetbrains.plugins.gradle.util.GradleConstants.GRADLE_LOCAL_PROPERTIES_FILE_NAME
import org.jetbrains.plugins.gradle.util.GradleConstants.GRADLE_PROPERTIES_FILE_NAME
import org.jetbrains.plugins.gradle.util.GradleConstants.GRADLE_USER_HOME_ENV_KEY
import org.jetbrains.plugins.gradle.util.GradleConstants.USER_HOME_PROPERTY_KEY
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

/**
 * Runs [action] while [project] is not trusted. The project is trusted again after [action].
 */
@TestOnly
fun withUntrustedProject(project: Project, action: () -> Unit) {
  TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
    TrustedProjects.setProjectTrusted(project, false)
    try {
      action()
    }
    finally {
      TrustedProjects.setProjectTrusted(project, true)
    }
  }
}

/**
 * A new directory for the Gradle project of a test. It is deleted after the test.
 */
@TestOnly
fun gradleExternalProjectPathFixture(): TestFixture<String> = testFixture {
  val tempDir = tempPathFixture().init()
  initialized(GradleJdkResolutionFixture.createUniqueTempDirectory(tempDir)) {}
}

/**
 * [externalSystemJdkNonblockingFixture] that resolves the Gradle JVM references of the project in [externalProjectPathFixture].
 */
@TestOnly
fun gradleJdkNonblockingFixture(
  jdkFixture: TestFixture<ExternalSystemJdkFixture>,
  externalProjectPathFixture: TestFixture<String>,
): TestFixture<ExternalSystemJdkNonblockingFixture> = testFixture {
  val externalProjectPath = externalProjectPathFixture.init()
  val nonblocking = externalSystemJdkNonblockingFixture(jdkFixture) { project, sdkLookupProvider, jdkReference ->
    sdkLookupProvider.resolveGradleJvmInfo(project, externalProjectPath, jdkReference)
  }.init()
  initialized(nonblocking) {}
}

/**
 * [externalSystemJdkComboBoxFixture] that selects and resolves the Gradle JVM references of the project in [externalProjectPathFixture].
 */
@TestOnly
fun gradleJdkComboBoxFixture(
  projectFixture: TestFixture<Project>,
  externalProjectPathFixture: TestFixture<String>,
): TestFixture<ExternalSystemJdkComboBoxFixture> = testFixture {
  val externalProjectPath = externalProjectPathFixture.init()
  val combo = externalSystemJdkComboBoxFixture(
    projectFixture,
    setSelectedJdkReference = { comboBox, sdkLookupProvider, jdkReference ->
      comboBox.setSelectedGradleJvmReference(sdkLookupProvider, externalProjectPath, jdkReference)
    },
    getSelectedJdkReference = { comboBox, sdkLookupProvider -> comboBox.getSelectedGradleJvmReference(sdkLookupProvider) },
    resolveJdkReference = { sdkLookupProvider, item -> sdkLookupProvider.resolveGradleJvmReference(item) },
  ).init()
  initialized(combo) {}
}

/**
 * The Gradle JVM resolution checks with test SDKs and temporary Gradle and user homes.
 * It replaces `GradleJdkResolutionTestCase`.
 * Each test gets new directories and new SDKs.
 */
@TestOnly
fun gradleJdkResolutionFixture(jdkFixture: TestFixture<ExternalSystemJdkFixture>): TestFixture<GradleJdkResolutionFixture> = testFixture {
  val jdk = jdkFixture.init()
  val tempDir = tempPathFixture().init()
  val fixture = GradleJdkResolutionFixture(jdk, tempDir)
  jdk.environment.properties(USER_HOME_PROPERTY_KEY to fixture.userHome)
  jdk.environment.variables(GRADLE_USER_HOME_ENV_KEY to null)
  initialized(fixture) {}
}

/**
 * Get it from [gradleJdkResolutionFixture].
 */
@TestOnly
class GradleJdkResolutionFixture internal constructor(private val jdk: ExternalSystemJdkFixture, private val tempDir: Path) {
  private val project: Project get() = jdk.project

  val externalProjectPath: String = createUniqueTempDirectory(tempDir)
  val gradleUserHome: String = createUniqueTempDirectory(tempDir)
  val userHome: String = createUniqueTempDirectory(tempDir)
  val userCache: String = FileUtil.join(userHome, GRADLE_CACHE_DIR_NAME)

  val gradleVersion: GradleVersion = GradleVersion.version("5.0")

  val earliestSdk: Sdk = TestSdkGenerator.createNextSdk("1.8")
  val latestSdk: Sdk = TestSdkGenerator.createNextSdk("11")
  val unsupportedSdk: Sdk = TestSdkGenerator.createNextSdk("13")

  fun assertGradleJvmSuggestion(expected: Sdk, expectsSdkRegistration: Boolean = false) {
    assertGradleJvmSuggestion({ expected }, expectsSdkRegistration)
  }

  fun assertGradleJvmSuggestion(expected: () -> Sdk, expectsSdkRegistration: Boolean = false) {
    val lazyExpected by lazy { expected() }

    assertNewlyRegisteredSdks({ if (expectsSdkRegistration) lazyExpected else null }) {
      val gradleJvm = suggestGradleJvm(project, externalProjectPath, gradleVersion)
      val gradleJdk = SdkLookupProviderImpl().nonblockingResolveSdkBySdkName(gradleJvm)
      requireNotNull(gradleJdk) {
        "expected: $lazyExpected ${if (expectsSdkRegistration) "to be registered" else "to be found"} but was null, gradleJvm = $gradleJvm "
      }
      assertSdk(lazyExpected, gradleJdk)
    }
  }

  fun assertGradleJvmSuggestion(expected: String) {
    assertUnexpectedSdksRegistration {
      val gradleJvm = suggestGradleJvm(project, externalProjectPath, gradleVersion)
      assertEquals(expected, gradleJvm)
    }
  }

  private fun suggestGradleJvm(project: Project, externalProjectPath: String, gradleVersion: GradleVersion): String? {
    val projectSettings = GradleProjectSettings()
    projectSettings.externalProjectPath = externalProjectPath
    setupGradleJvm(project, projectSettings, gradleVersion)
    val provider = getGradleJvmLookupProvider(project, projectSettings)
    provider.waitForLookup()
    return projectSettings.gradleJvm
  }

  fun withGradleLinkedProject(java: Sdk?, action: () -> Unit) {
    val settings = GradleSettings.getInstance(project)
    val externalProjectPath = createUniqueTempDirectory(tempDir)
    val projectSettings = GradleProjectSettings().apply {
      this.externalProjectPath = externalProjectPath
      this.gradleJvm = java?.name
    }
    settings.linkProject(projectSettings)
    try {
      action()
    }
    finally {
      settings.unlinkExternalProject(externalProjectPath)
    }
  }

  fun assertGradleProperties(java: Sdk?) {
    val javaHome = GradlePropertiesFile.getJavaHome(project, externalProjectPath)
    assertEquals(java?.homePath, javaHome)
  }

  fun assertGradleLocalProperties(java: Sdk?) {
    val javaHome = GradleLocalPropertiesFile.getJavaHome(project, externalProjectPath)
    assertEquals(java?.homePath, javaHome)
  }

  fun withServiceGradleUserHome(action: () -> Unit) {
    val localSettings = GradleLocalSettings.getInstance(project)
    val localGradleUserHome = localSettings.gradleUserHome
    localSettings.gradleUserHome = gradleUserHome
    try {
      action()
    }
    finally {
      localSettings.gradleUserHome = localGradleUserHome
    }
  }

  companion object {
    @JvmStatic
    fun createUniqueTempDirectory(parentDirectory: Path): String {
      val path = FileUtil.join(parentDirectory.toString(), UUID.randomUUID().toString())
      FileUtil.createDirectory(File(path))
      return path
    }

    @JvmStatic
    fun withGradleProperties(parentDirectory: String, java: Sdk?, action: () -> Unit) {
      val propertiesPath = FileUtil.join(parentDirectory, GRADLE_PROPERTIES_FILE_NAME)
      createProperties(propertiesPath) {
        java?.let { setProperty(GRADLE_JAVA_HOME_PROPERTY, it.homePath) }
      }
      action()
      FileUtil.delete(File(propertiesPath))
    }

    @JvmStatic
    fun withGradleLocalProperties(parentDirectory: String, java: Sdk?, action: () -> Unit) {
      val propertiesPath = FileUtil.join(parentDirectory, GRADLE_CACHE_DIR_NAME, GRADLE_LOCAL_PROPERTIES_FILE_NAME)
      createProperties(propertiesPath) {
        java?.let { setProperty(GRADLE_LOCAL_JAVA_HOME_PROPERTY, it.homePath) }
      }
      action()
      FileUtil.delete(File(propertiesPath))
    }

    private fun createProperties(propertiesPath: String, configure: Properties.() -> Unit) {
      val propertiesFile = File(propertiesPath)
      FileUtil.createIfNotExists(propertiesFile)
      propertiesFile.outputStream().use {
        val properties = Properties()
        properties.configure()
        properties.store(it, null)
      }
    }
  }
}

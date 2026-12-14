// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service

import com.intellij.gradle.testFramework.GradleImportingTestVersions
import com.intellij.gradle.testFramework.GradleTestVersions.BASE_GRADLE_VERSION
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.TestApplication
import org.gradle.StartParameter
import org.gradle.util.GradleVersion
import org.gradle.wrapper.PathAssembler
import org.gradle.wrapper.WrapperConfiguration
import org.gradle.wrapper.WrapperExecutor
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.params.ParameterizedClass
import java.io.File
import java.net.URI
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleInstallationManagerTest(private val gradleVersion: String) {

  @BeforeEach
  fun assumeGradleVersion(testInfo: TestInfo) {
    val targetVersions = testInfo.testMethod.get().getAnnotation(TargetVersions::class.java)
    assumeTrue(GradleImportingTestVersions.isTargetVersion(gradleVersion, targetVersions)) {
      GradleImportingTestVersions.describeTargetVersions(targetVersions)
    }
  }

  @Test
  @TargetVersions(BASE_GRADLE_VERSION)
  fun testGradleVersionResolving() {
    val gradle_4_10 = GradleVersion.version("4.10")
    val gradle_6_0 = GradleVersion.version("6.0")

    doTestGradleVersion(gradle_4_10, DistributionType.LOCAL, wrapperVersionToGenerate = gradle_4_10)
    doTestGradleVersion(gradle_6_0, DistributionType.LOCAL, wrapperVersionToGenerate = gradle_6_0)
    doTestGradleVersion(GradleJvmSupportMatrix.suggestRecommendedGradleVersionByIdea(), DistributionType.BUNDLED, wrapperVersionToGenerate = null)
    doTestGradleVersion(null, DistributionType.DEFAULT_WRAPPED, wrapperVersionToGenerate = null)
    doTestGradleVersion(gradle_4_10, DistributionType.DEFAULT_WRAPPED, wrapperVersionToGenerate = gradle_4_10)
    doTestGradleVersion(gradle_6_0, DistributionType.DEFAULT_WRAPPED, wrapperVersionToGenerate = gradle_6_0)
  }

  private fun doTestGradleVersion(
    expectedVersion: GradleVersion?,
    distributionType: DistributionType,
    wrapperVersionToGenerate: GradleVersion?,
  ) {
    val settings = GradleProjectSettings().apply {
      externalProjectPath = createUniqueTempDirectory()
      this.distributionType = distributionType
      if (wrapperVersionToGenerate != null) {
        gradleHomePath = generateFakeGradleWrapper(externalProjectPath, wrapperVersionToGenerate)
      }
    }

    val actualVersion = GradleInstallationManager.guessGradleVersion(settings)
    assertEquals(expectedVersion, actualVersion)
  }

  private fun createUniqueTempDirectory(): String {
    val tempDirectory = FileUtil.join(FileUtil.getTempDirectory(), UUID.randomUUID().toString())
    FileUtil.createDirectory(File(tempDirectory))
    return tempDirectory
  }

  private fun generateFakeGradleWrapper(externalProjectPath: String, version: GradleVersion): Path {
    val wrapperConfiguration = WrapperConfiguration()
    wrapperConfiguration.distribution = URI("http://gradle-${version.version}.com")

    val wrapperHome = FileUtil.join(externalProjectPath, "gradle", "wrapper")
    val wrapperJar = FileUtil.join(wrapperHome, "gradle-wrapper.jar")
    val wrapperProperties = FileUtil.join(wrapperHome, "gradle-wrapper.properties")
    val gradleUserHome = StartParameter.DEFAULT_GRADLE_USER_HOME
    val distributionPath = getLocalDistributionDir(gradleUserHome, File(externalProjectPath), wrapperConfiguration)
    val gradleHome = FileUtil.join(distributionPath, "gradle-${version.version}")
    val gradleJarFile = FileUtil.join(gradleHome, "lib", "gradle-${version.version}.jar")

    FileUtil.createDirectory(gradleUserHome)
    FileUtil.createIfNotExists(File(wrapperJar))
    FileUtil.createIfNotExists(File(wrapperProperties))
    FileUtil.createIfNotExists(File(gradleJarFile))

    storeWrapperProperties(wrapperProperties, wrapperConfiguration)

    return Path.of(gradleHome)
  }

  private fun getLocalDistributionDir(gradleUserHome: File, projectPath: File, wrapperConfiguration: WrapperConfiguration): String {
    val pathAssembler = PathAssembler(gradleUserHome, projectPath)
    val localDistribution = pathAssembler.getDistribution(wrapperConfiguration)
    return localDistribution.distributionDir.path
  }

  private fun storeWrapperProperties(wrapperProperties: String, wrapperConfiguration: WrapperConfiguration) {
    File(wrapperProperties).outputStream().use {
      val properties = Properties()
      properties.setProperty(WrapperExecutor.DISTRIBUTION_URL_PROPERTY, wrapperConfiguration.distribution.toString())
      properties.setProperty(WrapperExecutor.DISTRIBUTION_BASE_PROPERTY, wrapperConfiguration.distributionBase)
      properties.setProperty(WrapperExecutor.DISTRIBUTION_PATH_PROPERTY, wrapperConfiguration.distributionPath)
      properties.setProperty(WrapperExecutor.ZIP_STORE_BASE_PROPERTY, wrapperConfiguration.zipBase)
      properties.setProperty(WrapperExecutor.ZIP_STORE_PATH_PROPERTY, wrapperConfiguration.zipPath)
      properties.store(it, null)
    }
  }
}
// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.projectRoots.JavaSdkVersion
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestObservation
import com.intellij.pom.java.JavaRelease
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleJavaCompilerSettingsImportingTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val java by importingFixture.gradleJavaImportingFixture()

  @Test
  fun `test project-module compatibility replacing`() {
    java.createJavaGradleSubProject(
      projectSourceCompatibility = "1.6",
      projectTargetCompatibility = "1.7"
    )

    importing.importProject()

    java.assertProjectLanguageLevel(LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_1_6)
    java.assertProjectTargetBytecodeVersion("1.7")
    java.assertModuleTargetBytecodeVersion("project", "1.7")
    java.assertModuleTargetBytecodeVersion("project.main", "1.7")
    java.assertModuleTargetBytecodeVersion("project.test", "1.7")

    java.setProjectLanguageLevel(LanguageLevel.JDK_13)
    java.setProjectTargetBytecodeVersion("13")

    java.assertProjectLanguageLevel(LanguageLevel.JDK_13)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_13)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_13)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_13)
    java.assertProjectTargetBytecodeVersion("13")
    java.assertModuleTargetBytecodeVersion("project", "13")
    java.assertModuleTargetBytecodeVersion("project.main", "13")
    java.assertModuleTargetBytecodeVersion("project.test", "13")

    importing.importProject()

    java.assertProjectLanguageLevel(LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_1_6)
    java.assertProjectTargetBytecodeVersion("1.7")
    java.assertModuleTargetBytecodeVersion("project", "1.7")
    java.assertModuleTargetBytecodeVersion("project.main", "1.7")
    java.assertModuleTargetBytecodeVersion("project.test", "1.7")
  }

  @Test
  fun `test maximum compiler settings dispersion`() {
    java.createJavaGradleSubProject(
      projectSourceCompatibility = "1.3",
      projectTargetCompatibility = "1.4",
      mainSourceCompatibility = "1.5",
      mainTargetCompatibility = "1.6",
      testSourceCompatibility = "1.7",
      testTargetCompatibility = "1.8"
    )
    java.createJavaGradleSubProject(
      "module",
      projectSourceCompatibility = "1.8",
      projectTargetCompatibility = "1.7",
      mainSourceCompatibility = "1.6",
      mainTargetCompatibility = "1.5",
      testSourceCompatibility = "1.4",
      testTargetCompatibility = "1.3"
    )
    java.createGradleSettingsFile("module")

    importing.importProject()

    java.assertProjectLanguageLevel(LanguageLevel.JDK_1_3)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_1_3)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_5)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_1_7)
    java.assertModuleLanguageLevel("project.module", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.module.main", LanguageLevel.JDK_1_6)
    java.assertModuleLanguageLevel("project.module.test", LanguageLevel.JDK_1_4)
    java.assertProjectTargetBytecodeVersion("1.4")
    java.assertModuleTargetBytecodeVersion("project", "1.4")
    java.assertModuleTargetBytecodeVersion("project.main", "1.6")
    java.assertModuleTargetBytecodeVersion("project.test", "1.8")
    java.assertModuleTargetBytecodeVersion("project.module", "1.7")
    java.assertModuleTargetBytecodeVersion("project.module.main", "1.5")
    java.assertModuleTargetBytecodeVersion("project.module.test", "1.3")
  }

  @Test
  fun `test language level approximation`() {
    val highest = JavaRelease.getHighest()
    val nonPreview = highest.getNonPreviewLevel()
    val preview = nonPreview.getPreviewLevel()

    assumeTrue(preview != null,
               "The IDE $highest Java version doesn't have preview level")
    assumeTrue(GradleJvmSupportMatrix.isSupported(importing.currentGradleVersion, nonPreview.toJavaVersion()),
               "The ${importing.currentGradleVersion} doesn't support the IDE $highest Java version")

    java.createJavaGradleSubProject(
      projectSourceCompatibility = nonPreview.shortText,
      mainSourceCompatibilityEnablePreview = true,
      testSourceCompatibilityEnablePreview = true
    )

    importing.importProject()

    java.assertProjectLanguageLevel(preview)
    java.assertModuleLanguageLevel("project", preview)
    java.assertModuleLanguageLevel("project.main", preview)
    java.assertModuleLanguageLevel("project.test", preview)

    java.createJavaGradleSubProject(
      "module",
      projectSourceCompatibility = nonPreview.shortText,
      mainSourceCompatibilityEnablePreview = true,
      testSourceCompatibilityEnablePreview = true
    )
    java.createGradleSettingsFile("module")

    importing.importProject()

    java.assertProjectLanguageLevel(preview)
    java.assertModuleLanguageLevel("project", preview)
    java.assertModuleLanguageLevel("project.main", preview)
    java.assertModuleLanguageLevel("project.test", preview)
    java.assertModuleLanguageLevel("project.module", preview)
    java.assertModuleLanguageLevel("project.module.main", preview)
    java.assertModuleLanguageLevel("project.module.test", preview)

    java.createJavaGradleSubProject(
      "module1",
      projectSourceCompatibility = nonPreview.shortText,
      mainSourceCompatibilityEnablePreview = true,
      testSourceCompatibilityEnablePreview = false
    )
    java.createJavaGradleSubProject(
      "module2",
      projectSourceCompatibility = nonPreview.shortText,
      mainSourceCompatibilityEnablePreview = false,
      testSourceCompatibilityEnablePreview = true
    )
    java.createJavaGradleSubProject(
      "module3",
      projectSourceCompatibility = nonPreview.shortText,
      mainSourceCompatibilityEnablePreview = false,
      testSourceCompatibilityEnablePreview = false
    )
    java.createGradleSettingsFile("module", "module1", "module2", "module3")

    importing.importProject()

    java.assertProjectLanguageLevel(nonPreview)
    java.assertModuleLanguageLevel("project", preview)
    java.assertModuleLanguageLevel("project.main", preview)
    java.assertModuleLanguageLevel("project.test", preview)
    java.assertModuleLanguageLevel("project.module", preview)
    java.assertModuleLanguageLevel("project.module.main", preview)
    java.assertModuleLanguageLevel("project.module.test", preview)
    java.assertModuleLanguageLevel("project.module1", nonPreview)
    java.assertModuleLanguageLevel("project.module1.main", preview)
    java.assertModuleLanguageLevel("project.module1.test", nonPreview)
    java.assertModuleLanguageLevel("project.module2", nonPreview)
    java.assertModuleLanguageLevel("project.module2.main", nonPreview)
    java.assertModuleLanguageLevel("project.module2.test", preview)
    java.assertModuleLanguageLevel("project.module3", nonPreview)
    java.assertModuleLanguageLevel("project.module3.main", nonPreview)
    java.assertModuleLanguageLevel("project.module3.test", nonPreview)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test module SDK support (simple)`() {
    val javaSdkVersion = JavaSdkVersion.fromJavaVersion(importing.gradleJvmInfo.version)!!

    java.createJavaGradleSubProject()

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(javaSdkVersion)
    java.assertModuleSdk("project", javaSdkVersion)
    java.assertModuleSdk("project.main", javaSdkVersion)
    java.assertModuleSdk("project.test", javaSdkVersion)
    java.assertProjectLanguageLevel(javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project.main", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project.test", javaSdkVersion.maxLanguageLevel)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test module SDK support (two linked projects)`() {
    val javaSdkVersion = JavaSdkVersion.fromJavaVersion(importing.gradleJvmInfo.version)!!

    java.createJavaGradleSubProject("project1")
    java.createJavaGradleSubProject("project2")

    val settings = GradleSettings.getInstance(importing.project)
    settings.linkProject(GradleProjectSettings("${importing.projectPath}/project1"))
    settings.linkProject(GradleProjectSettings("${importing.projectPath}/project2"))
    ExternalSystemTestObservation.waitForProjectActivity(importing.project) {
      ExternalSystemUtil.refreshProjects(importing.createImportSpec())
    }

    importing.assertModules("project1", "project1.main", "project1.test",
                  "project2", "project2.main", "project2.test")

    java.assertProjectSdk(null)
    java.assertModuleSdk("project1", javaSdkVersion)
    java.assertModuleSdk("project1.main", javaSdkVersion)
    java.assertModuleSdk("project1.test", javaSdkVersion)
    java.assertModuleSdk("project2", javaSdkVersion)
    java.assertModuleSdk("project2.main", javaSdkVersion)
    java.assertModuleSdk("project2.test", javaSdkVersion)
    java.assertProjectLanguageLevel(JavaRelease.getHighest())
    java.assertModuleLanguageLevel("project1", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project1.main", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project1.test", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project2", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project2.main", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project2.test", javaSdkVersion.maxLanguageLevel)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test Java toolchain support (simple)`() {
    java.createJavaGradleSubProject(
      projectToolchainLanguage = 8
    )

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.main", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.test", JavaSdkVersion.JDK_1_8)
    java.assertProjectLanguageLevel(LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_1_8)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test Java toolchain support (compiler task)`() {
    val javaSdkVersion = JavaSdkVersion.fromJavaVersion(importing.gradleJvmInfo.version)!!

    java.createJavaGradleSubProject(
      mainToolchainLanguage = 8,
      testToolchainLanguage = 11
    )

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(javaSdkVersion)
    java.assertModuleSdk("project", javaSdkVersion)
    java.assertModuleSdk("project.main", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.test", JavaSdkVersion.JDK_11)
    java.assertProjectLanguageLevel(javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project", javaSdkVersion.maxLanguageLevel)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_11)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test Java toolchain support (mixed)`() {
    java.createJavaGradleSubProject(
      projectToolchainLanguage = 17,
      mainToolchainLanguage = 8,
      testToolchainLanguage = 11
    )

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(JavaSdkVersion.JDK_17)
    java.assertModuleSdk("project", JavaSdkVersion.JDK_17)
    java.assertModuleSdk("project.main", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.test", JavaSdkVersion.JDK_11)
    java.assertProjectLanguageLevel(LanguageLevel.JDK_17)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_17)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_11)
  }

  @Test
  @TargetVersions("6.7+")
  fun `test Java toolchain support (update)`() {
    java.createJavaGradleSubProject(
      projectToolchainLanguage = 8,
    )

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.main", JavaSdkVersion.JDK_1_8)
    java.assertModuleSdk("project.test", JavaSdkVersion.JDK_1_8)
    java.assertProjectLanguageLevel(LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_1_8)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_1_8)

    java.createJavaGradleSubProject(
      projectToolchainLanguage = 11,
    )

    importing.importProject()

    importing.assertModules("project", "project.main", "project.test")

    java.assertProjectSdk(JavaSdkVersion.JDK_1_8) // Bug IDEA-258496 should be JDK_11
    java.assertModuleSdk("project", JavaSdkVersion.JDK_11)
    java.assertModuleSdk("project.main", JavaSdkVersion.JDK_11)
    java.assertModuleSdk("project.test", JavaSdkVersion.JDK_11)
    java.assertProjectLanguageLevel(LanguageLevel.JDK_11)
    java.assertModuleLanguageLevel("project", LanguageLevel.JDK_11)
    java.assertModuleLanguageLevel("project.main", LanguageLevel.JDK_11)
    java.assertModuleLanguageLevel("project.test", LanguageLevel.JDK_11)
  }
}
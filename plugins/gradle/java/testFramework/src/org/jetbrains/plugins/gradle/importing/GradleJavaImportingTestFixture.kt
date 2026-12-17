// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleJavaImportingFixtures")

package org.jetbrains.plugins.gradle.importing

import com.intellij.compiler.CompilerConfiguration
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil
import com.intellij.java.library.LibraryWithMavenCoordinatesProperties
import com.intellij.openapi.module.LanguageLevelUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkVersion
import com.intellij.openapi.projectRoots.JavaSdkVersionUtil
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.LanguageLevelProjectExtension
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.testFramework.assertion.collectionAssertion.CollectionAssertions
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Adds the helpers of a Java importing test: the language level, bytecode, compiler argument and SDK assertions.
 * The fixture has no setup of its own.
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleJavaImportingFixture(): TestFixture<GradleJavaImportingTestFixture> =
  testFixture("gradleJavaImportingFixture") {
    val importing = this@gradleJavaImportingFixture.init()
    initialized(GradleJavaImportingTestFixture(importing)) { }
  }

/**
 * The helpers of a Java importing test: the language level, bytecode, compiler argument and SDK assertions, and the Java build scripts.
 */
class GradleJavaImportingTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  private val project: Project get() = importing.project

  private fun getLanguageLevelForProjectSdk(project: Project): LanguageLevel? {
    val projectRootManager = ProjectRootManager.getInstance(project)
    val projectSdk = projectRootManager.projectSdk
    val projectSdkVersion = JavaSdkVersionUtil.getJavaSdkVersion(projectSdk) ?: return null
    return projectSdkVersion.maxLanguageLevel
  }

  private fun getLanguageLevelForProject(project: Project): LanguageLevel? {
    val languageLevelProjectExtension = LanguageLevelProjectExtension.getInstance(project)
    if (languageLevelProjectExtension.isDefault) {
      return getLanguageLevelForProjectSdk(project)
    }
    else {
      return languageLevelProjectExtension.languageLevel
    }
  }

  fun getLanguageLevelForModule(moduleName: String): LanguageLevel? {
    val module = importing.getModule(moduleName)
    val moduleLanguageLevel = LanguageLevelUtil.getCustomLanguageLevel(module)
    return moduleLanguageLevel ?: getLanguageLevelForProject(module.project)
  }

  private fun getBytecodeTargetLevelForProject(): String? {
    return CompilerConfiguration.getInstance(project).projectBytecodeTarget
  }

  fun getBytecodeTargetLevelForModule(moduleName: String): String? {
    val module = importing.getModule(moduleName)
    return CompilerConfiguration.getInstance(project).getBytecodeTargetLevel(module)
  }

  fun getSdkForModule(moduleName: String): Sdk? {
    return ModuleRootManager.getInstance(importing.getModule(moduleName)).sdk
  }

  fun setProjectLanguageLevel(languageLevel: LanguageLevel) {
    IdeaTestUtil.setProjectLanguageLevel(project, languageLevel)
  }

  fun setProjectTargetBytecodeVersion(targetBytecodeVersion: String) {
    CompilerConfiguration.getInstance(project).projectBytecodeTarget = targetBytecodeVersion
  }

  fun assertProjectLanguageLevel(languageLevel: LanguageLevel?) {
    assertEquals(languageLevel, getLanguageLevelForProject(project))
  }

  fun assertModuleLanguageLevel(moduleName: String, languageLevel: LanguageLevel?) {
    assertEquals(languageLevel, getLanguageLevelForModule(moduleName))
  }

  fun assertProjectTargetBytecodeVersion(version: String) {
    assertEquals(version, getBytecodeTargetLevelForProject())
  }

  fun assertModuleTargetBytecodeVersion(moduleName: String, version: String) {
    assertEquals(version, getBytecodeTargetLevelForModule(moduleName))
  }

  fun assertProjectCompilerArgumentsVersion(vararg expectedCompilerArguments: String) {
    val actualCompilerArguments = CompilerConfiguration.getInstance(project).getAdditionalOptions()
    CollectionAssertions.assertEqualsOrdered(expectedCompilerArguments.asList(), actualCompilerArguments)
  }

  fun assertModuleCompilerArgumentsVersion(moduleName: String, vararg expectedCompilerArguments: String) {
    val module = importing.getModule(moduleName)
    val actualCompilerArguments = CompilerConfiguration.getInstance(project).getAdditionalOptions(module)
    CollectionAssertions.assertEqualsOrdered(expectedCompilerArguments.asList(), actualCompilerArguments)
  }

  fun assertProjectLibraryCoordinates(libraryName: String, groupId: String?, artifactId: String?, version: String?) {
    val lib = LibraryTablesRegistrar.getInstance().getLibraryTable(project).getLibraryByName(libraryName)
    assertNotNull(lib, "Library [$libraryName] not found")
    val libraryProperties = (lib as? LibraryEx?)?.properties
    assertInstanceOf(LibraryWithMavenCoordinatesProperties::class.java, libraryProperties)
    val coords = (libraryProperties as LibraryWithMavenCoordinatesProperties).mavenCoordinates
    assertNotNull(coords, "Expected non-empty maven coordinates")
    coords!!
    assertEquals(groupId, coords.groupId, "Unexpected groupId")
    assertEquals(artifactId, coords.artifactId, "Unexpected artifactId")
    assertEquals(version, coords.version, "Unexpected version")
  }

  fun assertProjectSdk(expectedLevel: JavaSdkVersion?) {
    val sdk = ProjectRootManager.getInstance(project).projectSdk
    assertEquals(expectedLevel, JavaSdkVersionUtil.getJavaSdkVersion(sdk))
  }

  fun assertModuleSdk(moduleName: String, expectedLevel: JavaSdkVersion?) {
    val module = importing.getModule(moduleName)
    val sdk = ModuleRootManager.getInstance(module).sdk
    assertEquals(expectedLevel, JavaSdkVersionUtil.getJavaSdkVersion(sdk))
  }

  // Java build scripts with the toolchain and compatibility settings

  fun createGradleSettingsFile(vararg moduleNames: String) {
    importing.createSettingsFile {
      setProjectName("project")
      for (moduleName in moduleNames) {
        include(moduleName)
      }
    }
  }

  fun createJavaGradleSubProject(
    relativePath: String = ".",
    projectToolchainLanguage: Int? = null,
    projectSourceCompatibility: String? = null,
    projectTargetCompatibility: String? = null,
    mainToolchainLanguage: Int? = null,
    mainSourceCompatibility: String? = null,
    mainSourceCompatibilityEnablePreview: Boolean = false,
    mainTargetCompatibility: String? = null,
    testToolchainLanguage: Int? = null,
    testSourceCompatibility: String? = null,
    testSourceCompatibilityEnablePreview: Boolean = false,
    testTargetCompatibility: String? = null,
  ) {
    importing.createGradleWrapper(relativePath)
    importing.createProjectSubFile("gradle.properties", "org.gradle.java.installations.auto-download=false")
    importing.createProjectSubDir("$relativePath/src/main/java")
    importing.createProjectSubDir("$relativePath/src/test/java")
    importing.createBuildFile(relativePath) {
      withJavaPlugin()
      if (projectToolchainLanguage != null) {
        withJavaToolchain(projectToolchainLanguage)
      }
      withPrefix {
        // Since Gradle 7.1, the source and target compatiblity can be defined by string value
        if (GradleVersionUtil.isGradleAtLeast(importing.gradleVersion, "7.1")) {
          withJava {
            assignIfNotNull("sourceCompatibility", projectSourceCompatibility)
            assignIfNotNull("targetCompatibility", projectTargetCompatibility)
          }
        }
        else {
          assignIfNotNull("sourceCompatibility", projectSourceCompatibility)
          assignIfNotNull("targetCompatibility", projectTargetCompatibility)
        }
        compileJava {
          assignIfNotNull("sourceCompatibility", mainSourceCompatibility)
          assignIfNotNull("targetCompatibility", mainTargetCompatibility)
          if (mainSourceCompatibilityEnablePreview) {
            call("options.compilerArgs.add", "--enable-preview")
          }
          if (mainToolchainLanguage != null) {
            assign("javaCompiler", call("javaToolchains.compilerFor") {
              assign("languageVersion", call("JavaLanguageVersion.of", int(mainToolchainLanguage)))
            })
          }
        }
        compileTestJava {
          assignIfNotNull("sourceCompatibility", testSourceCompatibility)
          assignIfNotNull("targetCompatibility", testTargetCompatibility)
          if (testSourceCompatibilityEnablePreview) {
            call("options.compilerArgs.add", "--enable-preview")
          }
          if (testToolchainLanguage != null) {
            assign("javaCompiler", call("javaToolchains.compilerFor") {
              assign("languageVersion", call("JavaLanguageVersion.of", int(testToolchainLanguage)))
            })
          }
        }
      }
    }
  }
}

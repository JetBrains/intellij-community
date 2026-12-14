// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.importing.GradleAuxiliaryDependencyImportingTestFixture.TestScenario
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource

/**
 * A rerun class: [LegacyGradleAuxiliaryDependencyImportingTest] runs these tests again with one more Gradle VM option.
 */
@TestApplication
@ParameterizedClass(name = "gradleVersion={0}, settings={1}", quoteTextArguments = false)
@MethodSource("org.jetbrains.plugins.gradle.importing.GradleAuxiliaryDependencyImportingTestFixture#testParameters")
open class GradleAuxiliaryDependencyImportingTest(gradleVersion: String, private val settings: TestScenario) {

  private val importingFixture = gradleImportingFixture(
    gradleVersion,
    GradleAuxiliaryDependencyImportingTestFixture.importingOptions(settings) { configureGradleVmOptions(it) },
  )
  private val importing by importingFixture
  private val auxiliary by importingFixture.gradleAuxiliaryDependencyImportingFixture(settings)

  /**
   * Adds the Gradle VM options of a subclass. The importing fixture calls it during its setup, after the construction.
   */
  protected open fun configureGradleVmOptions(options: MutableSet<String>) {
  }

  @Test
  fun testDependencyPoliciesWorksWithGenericProjects() {
    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addTestImplementationDependency(DEPENDENCY)
      withIdeaPlugin()
      withPrefix {
        if (settings.isIdeaPluginRequired()) {
          call("idea.module") {
            assignIfNotNull("downloadSources", settings.pluginDownloadSourcesValue)
            assignIfNotNull("downloadJavadoc", settings.pluginDownloadJavadocValue)
          }
        }
      }
    }
    auxiliary.assertSingleLibraryOrderEntry("project.test", DEPENDENCY_NAME)
    auxiliary.assertDependencyInGradleCache(DEPENDENCY)
  }

  @Test
  fun testSourcesExcludedFromGradleMultiModuleProjectCacheOnDisabledFlag() {
    importing.createSettingsFile("include 'projectA', 'projectB' ")
    importing.createSettingsFile {
      include("projectA", "projectB")
    }
    importing.createBuildFile("projectA") {
      withJavaPlugin()
      withMavenCentral()
      addTestImplementationDependency(DEPENDENCY)
    }
    importing.createBuildFile("projectB") {
      withJavaPlugin()
      withMavenCentral()
      addTestImplementationDependency(DEPENDENCY)
    }
    importing.importProject {
      withIdeaPlugin()
      withPrefix {
        if (settings.isIdeaPluginRequired()) {
          call("idea.module") {
            assignIfNotNull("downloadSources", settings.pluginDownloadSourcesValue)
            assignIfNotNull("downloadJavadoc", settings.pluginDownloadJavadocValue)
          }
        }
      }
    }
    auxiliary.assertSingleLibraryOrderEntry("project.projectA.test", DEPENDENCY_NAME)
    auxiliary.assertSingleLibraryOrderEntry("project.projectB.test", DEPENDENCY_NAME)
    auxiliary.assertDependencyInGradleCache(DEPENDENCY)
  }

  companion object {
    private const val DEPENDENCY = "junit:junit:4.12"
    private const val DEPENDENCY_NAME = "Gradle: $DEPENDENCY"
  }
}
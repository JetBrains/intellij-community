// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.AbstractTreeStructure
import com.intellij.openapi.application.ReadAction
import com.intellij.projectView.TestProjectTreeStructure
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.SimpleTextAttributes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
// It's sufficient to run the test against one gradle version
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
@Suppress("GrUnresolvedAccess")
class GradleModulesInProjectViewTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }

  private lateinit var myStructure: TestProjectTreeStructure

  @BeforeEach
  fun setUp() {
    myStructure = TestProjectTreeStructure(importing.project, importing.testRootDisposable).apply {
      isShowLibraryContents = false
      hideExcludedFiles()
    }
  }

  @Test
  fun `test gradle source set modules`() {
    importing.createSettingsFile("include 'subProject'")
    importing.createProjectSubDirs("src/main", "src/test", "src/integration-test")
    importing.createProjectSubDirs("subProject")
    importing.importProject("""
      |apply plugin: 'java'
      |
      |sourceSets { 
      | integTest {
      |    java {
      |        srcDir file('src/integration-test/java')
      |    }
      |  }
      |}
      """.trimMargin())

    importing.assertModules("project", "project.main", "project.test", "project.integTest", "project.subProject")

    assertProjectViewPresentation("""
      |project
      | *project*
      |  *subProject*
      |  build.gradle
      |  gradle
      |   wrapper
      |    gradle-wrapper.jar
      |    gradle-wrapper.properties
      |  gradlew
      |  gradlew.bat
      |  settings.gradle
      |  src
      |   *main*
      |   *test*
      |   integration-test *[integTest]*
      |
      """.trimMargin(), myStructure)
  }

  @Test
  fun `test gradle modules in sibling directories`() {
    importing.createProjectSubDir("../coreProject")
    importing.createProjectSubDir("../engineProject")
    importing.createSettingsFile("""
      |include 'coreProject'
      |include 'engineProject'
      |project(':coreProject').projectDir = file('../coreProject')
      |project(':engineProject').projectDir = file('../engineProject')
      """.trimMargin())
    importing.importProject("")

    importing.assertModules("project", "project.coreProject", "project.engineProject")

    assertProjectViewPresentation("""
      |project
      | *project*
      |  build.gradle
      |  gradle
      |   wrapper
      |    gradle-wrapper.jar
      |    gradle-wrapper.properties
      |  gradlew
      |  gradlew.bat
      |  settings.gradle
      | project
      |  coreProject *[project.coreProject]*
      |  engineProject *[project.engineProject]*
      |
      """.trimMargin(), myStructure)
  }

  private fun assertProjectViewPresentation(expected: String?, structure: AbstractTreeStructure) {
    ReadAction.run<Nothing> {
      val nodePresenter = java.util.function.Function { o: Any ->
        val node = o as AbstractTreeNode<*>
        node.update()
        val presentation = node.presentation
        val fragments = presentation.coloredText
        if (fragments.isEmpty()) presentation.presentableText
        else {
          fragments.joinToString(separator = "") {
            when (it.attributes.style) {
              SimpleTextAttributes.STYLE_BOLD -> "*${it.text}*"
              else -> it.text
            }
          }
        }
      }
      val treeStructure = PlatformTestUtil.print(structure, structure.rootElement, nodePresenter)
      assertEquals(expected, treeStructure)
    }
  }

}
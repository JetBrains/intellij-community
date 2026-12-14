// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.BuildViewNodeAssertion
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.platform.testFramework.assertion.isNodeSelected
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.importing.GradleBuildViewImportingTestFixture.Companion.MAVEN_REPOSITORY
import org.jetbrains.plugins.gradle.importing.GradleBuildViewImportingTestFixture.Companion.mavenRepositoryWithArtifactMetadata
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
@Suppress("GrUnresolvedAccess")
class GradleJavaOutputParsersMessagesImportingTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val buildViewFixture by importingFixture.gradleBuildViewFixture(GradleBuildViewKind.OUTPUT_PARSERS)

  @Disabled("IDEA-387217")
  @Test
  fun `test build script errors on Build`() {
    importing.createSettingsFile("include 'api', 'impl', 'brokenProject' ")
    importing.createBuildFile("impl") {
      addImplementationDependency(project(":api"))
    }
    importing.createProjectSubFile("api/src/main/java/my/pack/Api.java",
                         "package my.pack;\n" +
                         "public interface Api {\n" +
                         "  @Deprecated" +
                         "  public int method();" +
                         "}")
    importing.createProjectSubFile("impl/src/main/java/my/pack/App.java",
                         "package my.pack;\n" +
                         "import my.pack.Api;\n" +
                         "public class App implements Api {\n" +
                         "  public int method() { return 1; }" +
                         "}")
    importing.createProjectSubFile("brokenProject/src/main/java/my/pack/App2.java",
                         "package my.pack;\n" +
                         "import my.pack.Api;\n" +
                         "public class App2 {\n" +
                         "  public int metho d() { return 1; }" +
                         "}")

    importing.importProject {
      subprojects {
        withJavaPlugin()
      }
    }
    assertBuildViewTree(buildViewFixture.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    compileModulesExpectingFailure("project.impl.main")
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("successful") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":api:compileJava")
        assertNode(":api:processResources")
        assertNode(":api:classes")
        assertNode(":api:jar")
        assertNode(":impl:compileJava") {
          assertNode("App.java") {
            assertNode("uses or overrides a deprecated API.")
          }
        }
        assertNode(":impl:processResources")
        assertNode(":impl:classes")
      }
    }

    fun BuildViewNodeAssertion.assertCompilationReportErrors() {
      when {
        importing.isGradleAtLeast("8.14") -> {
          assertNode("invalid method declaration; return type required")
          assertNode("';' expected")
        }
        importing.isGradleAtLeast("8.11") -> {
          assertNode("';' expected")
          assertNode("invalid method declaration; return type required")
        }
      }
    }

    compileModulesExpectingFailure("project.brokenProject.main")
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":brokenProject:compileJava") {
          assertNode("App2.java") {
            assertNode("';' expected")
            assertNode("invalid method declaration; return type required")
            assertCompilationReportErrors()
          }
        }
      }
    }
  }

  @Test
  fun `test compilation view tree`() {
    createProjectSources()
    importing.importProject {
      withJavaPlugin()
    }
    assertBuildViewTree(buildViewFixture.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }
    importing.compileModules("project.test")
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("successful") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":compileJava")
        assertNode(":processResources")
        assertNode(":classes")
        assertNode(":compileTestJava")
        assertNode(":processTestResources")
        assertNode(":testClasses")
      }
    }
  }

  @Test
  fun `test unresolved dependencies errors on Build without repositories`() {
    createProjectSources()
    importing.importProject {
      withJavaPlugin()
      addTestImplementationDependency("junit:junit:4.12")
    }
    compileModulesExpectingFailure("project.test")
    val projectQualifier = when {
      importing.isGradleAtLeast("9.0") -> "root project 'project'"
      importing.isGradleAtLeast("8.10") -> "root project :"
      else -> "project :"
    }
    val taskSourceSuffix = when {
      importing.isGradleAtLeast("9.5.0") -> " (registered by plugin class 'org.gradle.api.plugins.JavaBasePlugin')"
      else -> ""
    }
    val failureTitle = "Execution failed for task ':compileTestJava'$taskSourceSuffix."
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":compileJava")
        assertNode(":processResources")
        assertNode(":classes")
        assertNode(":compileTestJava")
        assertNode("FAILURE: Build failed with an exception.") {
          assertNode(failureTitle)
        }
      }
    }
    assertBuildViewNode(buildViewFixture.buildView, "FAILURE: Build failed with an exception.") {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildViewFixture.buildView, failureTitle) {
      assertEquals("""
        |Execution failed for task ':compileTestJava'$taskSourceSuffix.
        |> Could not resolve all files for configuration ':testCompileClasspath'.
        |   > Cannot resolve external dependency junit:junit:4.12 because no repositories are defined.
        |     Required by:
        |         $projectQualifier
        |
      """.trimMargin(), it.consoleText)
    }
  }

  @Test
  fun `test unresolved dependencies errors on Build in offline mode`() {
    GradleSettings.getInstance(importing.project).isOfflineWork = true
    createProjectSources()
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:99.99")
    }
    compileModulesExpectingFailure("project.test")
    val projectQualifier = when {
      importing.isGradleAtLeast("9.0") -> "root project 'project'"
      importing.isGradleAtLeast("8.10") -> "root project :"
      else -> "project :"
    }
    val taskSourceSuffix = when {
      importing.isGradleAtLeast("9.5.0") -> " (registered by plugin class 'org.gradle.api.plugins.JavaBasePlugin')"
      else -> ""
    }
    val failureTitle = "Execution failed for task ':compileTestJava'$taskSourceSuffix."
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":compileJava")
        assertNode(":processResources")
        assertNode(":classes")
        assertNode(":compileTestJava")
        assertNode("FAILURE: Build failed with an exception.") {
          assertNode(failureTitle)
        }
      }
    }
    assertBuildViewNode(buildViewFixture.buildView, "FAILURE: Build failed with an exception.") {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildViewFixture.buildView, failureTitle) {
      assertEquals("""
        |Execution failed for task ':compileTestJava'$taskSourceSuffix.
        |> Could not resolve all files for configuration ':testCompileClasspath'.
        |   > Could not resolve junit:junit:99.99.
        |     Required by:
        |         $projectQualifier
        |      > No cached version of junit:junit:99.99 available for offline mode.
        |
      """.trimMargin(), it.consoleText)
    }
  }

  @Test
  fun `test unresolved dependencies errors on Build`() {
    createProjectSources()
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:4.12")
      addTestImplementationDependency("junit:junit:99.99")
    }
    compileModulesExpectingFailure("project.test")
    val projectQualifier = when {
      importing.isGradleAtLeast("9.0") -> "root project 'project'"
      importing.isGradleAtLeast("8.10") -> "root project :"
      else -> "project :"
    }
    val taskSourceSuffix = when {
      importing.isGradleAtLeast("9.5.0") -> " (registered by plugin class 'org.gradle.api.plugins.JavaBasePlugin')"
      else -> ""
    }
    val failureTitle = "Execution failed for task ':compileTestJava'$taskSourceSuffix."
    assertBuildViewTree(buildViewFixture.buildView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":compileJava")
        assertNode(":processResources")
        assertNode(":classes")
        assertNode(":compileTestJava")
        assertNode("FAILURE: Build failed with an exception.") {
          assertNode(failureTitle)
        }
      }
    }
    assertBuildViewNode(buildViewFixture.buildView, "FAILURE: Build failed with an exception.") {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildViewFixture.buildView, failureTitle) {
      assertEquals("""
        |Execution failed for task ':compileTestJava'$taskSourceSuffix.
        |> Could not resolve all files for configuration ':testCompileClasspath'.
        |   > Could not find junit:junit:99.99.
        |     Searched in the following locations:
        |       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.pom
        |       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.jar
        |     Required by:
        |         $projectQualifier
        |   > Could not find junit:junit:99.99.
        |     Searched in the following locations:
        |       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.pom
        |       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.jar
        |     Required by:
        |         $projectQualifier
        |
      """.trimMargin(), it.consoleText)
    }
  }

  private fun createProjectSources() {
    importing.createProjectSubFile("src/main/java/my/pack/App.java",
                         "package my.pack;\n" +
                         "public class App {\n" +
                         "  public int method() { return 1; }\n" +
                         "}")
    importing.createProjectSubFile("src/test/java/my/pack/AppTest.java",
                         "package my.pack;\n" +
                         "public class AppTest {\n" +
                         "  public void testMethod() { }\n" +
                         "}")
  }

  private fun compileModulesExpectingFailure(vararg moduleNames: String) {
    try {
      importing.compileModules(*moduleNames)
      throw AssertionError("Compilation should be failing")
    } catch (_: AssertionError) { /* compilation failure expected */ }
  }
}

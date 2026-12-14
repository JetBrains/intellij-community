// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetJavaVersion
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.idea.TestFor
import com.intellij.openapi.projectRoots.JavaSdkVersion
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.platform.testFramework.assertion.isNodeSelected
import com.intellij.testFramework.junit5.TestApplication
import groovy.json.StringEscapeUtils.escapeJava
import org.assertj.core.api.Assertions.assertThat
import org.gradle.util.GradleVersion.version
import org.jetbrains.jps.model.java.JdkVersionDetector
import org.jetbrains.plugins.gradle.importing.GradleBuildViewImportingTestFixture.Companion.MAVEN_REPOSITORY
import org.jetbrains.plugins.gradle.importing.GradleBuildViewImportingTestFixture.Companion.mavenRepositoryWithArtifactMetadata
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleOutputParsersMessagesImportingTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val buildView by importingFixture.gradleBuildViewFixture(GradleBuildViewKind.OUTPUT_PARSERS)

  @Test
  fun `test build script errors on Sync`() {
    importing.createSettingsFile("include 'api', 'impl' ")
    importing.createProjectSubDir("api")
    importing.createProjectSubFile("impl/build.gradle",
                         "dependencies {\n" +
                         "   ghostConf project(':api')\n" +
                         "}")
    importing.importProject("subprojects { apply plugin: 'java' }")

    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode("build.gradle") {
            assertNode("A problem occurred evaluating project ':impl'.")
          }
        }
      }
    }
  }

  @Test
  fun `test build script plugins errors on Sync`() {
    importing.createProjectSubFile("buildSrc/src/main/java/example/SomePlugin.java",
                         """
                           package example;
                           
                           import org.gradle.api.Plugin;
                           import org.gradle.api.Project;
                           
                           public class SomePlugin implements Plugin<Project> {
                               public void apply(Project project) {
                                   throw new IllegalArgumentException("Something's wrong!");
                               }
                           }
                         """.trimIndent())
    importing.importProject("apply plugin: example.SomePlugin")

    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(":buildSrc:compileJava")
        assertNode(":buildSrc:compileGroovy")
        assertNode(":buildSrc:processResources")
        assertNode(":buildSrc:classes")
        assertNode(":buildSrc:jar")
        if (importing.isGradleOlderThan("8.0")) {
          assertNode(":buildSrc:assemble")
          assertNode(":buildSrc:compileTestJava")
          assertNode(":buildSrc:compileTestGroovy")
          assertNode(":buildSrc:processTestResources")
          assertNode(":buildSrc:testClasses")
          assertNode(":buildSrc:test")
          assertNode(":buildSrc:check")
          assertNode(":buildSrc:build")
        }
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode("build.gradle") {
            assertNode("A problem occurred evaluating root project 'project'.")
          }
        }
      }
    }

    val filePath = FileUtil.toSystemDependentName(importing.projectConfig.path)
    val className = if (importing.isGradleAtLeast("6.8")) "class 'example.SomePlugin'." else "[class 'example.SomePlugin']"

    val tryText = when {
      importing.isGradleAtLeast("9.3") ->
        """|> Run with --stacktrace option to get the stack trace.
                                 |> Run with --debug option to get more log output.
                                 |> Run with --scan to get full insights from a Build Scan (powered by Develocity).
                                 |> Get more help at https://help.gradle.org."""
      importing.isGradleAtLeast("9.2") ->
        """|> Run with --stacktrace option to get the stack trace.
                                 |> Run with --debug option to get more log output.
                                 |> Run with --scan to generate a Build Scan (powered by Develocity).
                                 |> Get more help at https://help.gradle.org."""
      importing.isGradleAtLeast("9.0") ->
        """|> Run with --stacktrace option to get the stack trace.
                                 |> Run with --debug option to get more log output.
                                 |> Run with --scan to generate a Build Scan (Powered by Develocity).
                                 |> Get more help at https://help.gradle.org."""
      importing.isGradleAtLeast("8.2") ->
        """|> Run with --stacktrace option to get the stack trace.
                                 |> Run with --debug option to get more log output.
                                 |> Run with --scan to get full insights.
                                 |> Get more help at https://help.gradle.org."""
      importing.isGradleAtLeast("7.4") ->
        """|> Run with --stacktrace option to get the stack trace.
                                 |> Run with --debug option to get more log output.
                                 |> Run with --scan to get full insights."""
      else ->
        """|Run with --stacktrace option to get the stack trace. Run with --debug option to get more log output. Run with --scan to get full insights."""
    }
    assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildView.syncView, "A problem occurred evaluating root project 'project'.") {
      assertEquals("""
        |A problem occurred evaluating root project 'project'.
        |> Failed to apply plugin $className
        |   > Something's wrong!
        |
      """.trimMargin(), it.consoleText)
    }
    assertBuildViewNode(buildView.syncView, "failed") {
      assertThat(it.consoleText).contains("""
        |Build file '$filePath' line: 1
        |
        |* What went wrong:
        |A problem occurred evaluating root project 'project'.
        |> Failed to apply plugin $className
        |   > Something's wrong!
        |
        |* Try:
        $tryText
        |
      """.trimMargin(), it.consoleText
      )
    }
  }

  @Test
  fun `test unresolved dependencies errors on Sync`() {
    // check sunny case
    importing.importProject {
      withJavaPlugin()
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    // check unresolved dependency w/o repositories
    importing.importProject {
      withJavaPlugin()
      addTestImplementationDependency("junit:junit:4.12")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode("Could not resolve next project dependencies")
      }
    }
    val projectQualifier = when {
      importing.isGradleAtLeast("9.0") -> "root project 'project'"
      importing.isGradleAtLeast("8.10") -> "root project :"
      else -> "project :"
    }
    assertBuildViewNode(buildView.syncView, "Could not resolve next project dependencies") {
      assertTrue(it.isNodeSelected)
      assertThat(it.consoleText)
        .isEqualTo("""
              - junit:junit:4.12
          project:test: Cannot resolve external dependency junit:junit:4.12 because no repositories are defined.
          Required by:
              $projectQualifier
          
          Possible solution:
           - Declare repository providing the artifact, see the documentation at https://docs.gradle.org/current/userguide/declaring_repositories.html
         
         
        """.trimIndent())
    }

    // successful import when repository is added
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:4.12")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    // check unresolved dependency for offline mode
    GradleSettings.getInstance(importing.project).isOfflineWork = true
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:4.12")
      addTestImplementationDependency("junit:junit:99.99")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode("Could not resolve next project dependencies")
      }
    }
    assertBuildViewNode(buildView.syncView, "Could not resolve next project dependencies") {
      assertTrue(it.isNodeSelected)
      assertEquals("    - junit:junit:99.99\n" +
                   "project:test: No cached version of junit:junit:99.99 available for offline mode.\n" +
                   "\n" +
                   "Possible solution:\n" +
                   " - Disable offline mode and reload the project\n" +
                   "\n", it.consoleText)
    }

    // check unresolved dependency for offline mode when merged project used
    GradleSettings.getInstance(importing.project).isOfflineWork = true
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:4.12")
      addTestImplementationDependency("junit:junit:99.99")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode("Could not resolve next project dependencies")
      }
    }
    assertBuildViewNode(buildView.syncView, "Could not resolve next project dependencies") {
      assertTrue(it.isNodeSelected)
      assertEquals("    - junit:junit:99.99\n" +
                   "project: Could not resolve junit:junit:99.99.\n" +
                   "\n" +
                   "Possible solution:\n" +
                   " - Disable offline mode and reload the project\n" +
                   "\n", it.consoleText)
    }

    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = true
    // check unresolved dependency for disabled offline mode
    GradleSettings.getInstance(importing.project).isOfflineWork = false
    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("junit:junit:4.12")
      addTestImplementationDependency("junit:junit:99.99")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode("Could not resolve next project dependencies")
      }
    }
    assertBuildViewNode(buildView.syncView, "Could not resolve next project dependencies") {
      assertTrue(it.isNodeSelected)
      assertEquals("    - junit:junit:99.99\n" +
                   "project:test: Could not find junit:junit:99.99.\n" +
                   "Searched in the following locations:\n" +
                   "  - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.pom\n" +
                   "  - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.jar\n" +
                   "Required by:\n" +
                   "    $projectQualifier\n" +
                   "\n" +
                   "Possible solution:\n" +
                   " - Declare repository providing the artifact, see the documentation at https://docs.gradle.org/current/userguide/declaring_repositories.html\n" +
                   "\n", it.consoleText)
    }
  }

  @Test
  fun `test unresolved build script dependencies errors on Sync`() {
    val artifacts = when {
      importing.currentGradleBaseVersion <= version("7.4") -> "artifacts"
      importing.currentGradleBaseVersion >= version("8.7") -> "artifacts"
      else -> "files"
    }
    val configurationName = when {
      importing.currentGradleBaseVersion >= version("8.11") -> "classpath"
      else -> ":classpath"
    }

    // check unresolved dependency w/o repositories
    importing.importProject {
      addBuildScriptDependency("classpath 'junit:junit:4.12'")
    }
    val failureTitle = "A problem occurred configuring root project 'project'."
    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode(failureTitle)
        }
      }
    }
    val projectQualifier = when {
      importing.isGradleAtLeast("9.0") -> "buildscript of root project 'project'"
      importing.isGradleAtLeast("8.10") -> "root project :"
      else -> "project :"
    }
    assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildView.syncView, failureTitle) {
      assertEquals("""
        |A problem occurred configuring root project 'project'.
        |> Could not resolve all $artifacts for configuration '$configurationName'.
        |   > Cannot resolve external dependency junit:junit:4.12 because no repositories are defined.
        |     Required by:
        |         $projectQualifier
        |
      """.trimMargin(), it.consoleText)
    }

    // successful import when repository is added
    importing.importProject {
      withBuildScriptRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addBuildScriptDependency("classpath 'junit:junit:4.12'")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    // check unresolved dependency for offline mode
    GradleSettings.getInstance(importing.project).isOfflineWork = true
    importing.importProject {
      withBuildScriptRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addBuildScriptDependency("classpath 'junit:junit:99.99'")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode(failureTitle)
        }
      }
    }
    assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildView.syncView, failureTitle) {
      assertEquals("""
        |A problem occurred configuring root project 'project'.
        |> Could not resolve all $artifacts for configuration '$configurationName'.
        |   > Could not resolve junit:junit:99.99.
        |     Required by:
        |         $projectQualifier
        |      > No cached version of junit:junit:99.99 available for offline mode.
        |
      """.trimMargin(), it.consoleText)
    }
    buildView.assertSyncViewRerunActions() // quick fix above uses Sync view 'rerun' action to restart import with changes offline mode

    // check unresolved dependency for disabled offline mode
    GradleSettings.getInstance(importing.project).isOfflineWork = false
    importing.importProject {
      withBuildScriptRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addBuildScriptDependency("classpath 'junit:junit:99.99'")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode(failureTitle)
        }
      }
    }
    assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildView.syncView, failureTitle) {
      assertEquals("A problem occurred configuring root project 'project'.\n" +
                   "> Could not resolve all $artifacts for configuration '$configurationName'.\n" +
                   "   > Could not find junit:junit:99.99.\n" +
                   "     Searched in the following locations:\n" +
                   "       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.pom\n" +
                   "       - $MAVEN_REPOSITORY/junit/junit/99.99/junit-99.99.jar\n" +
                   "     Required by:\n" +
                   "         $projectQualifier\n", it.consoleText)
    }
  }

  @Test
  fun `test startup build script errors with column info`() {
    importing.importProject {
      withJavaPlugin()
      addTestImplementationDependency(code("group: 'junit', name: 'junit', version: '4.12"))
    }

    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode("build.gradle") {
            assertNode(getScriptCompilationErrorText())
          }
        }
      }
    }
  }

  @Test
  fun `test startup build script errors without column info`() {
    importing.importProject(
      "projects {}\n" + // expected error
      "plugins { id 'java' }"
    )

    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode("build.gradle") {
            assertNode(getScriptCompilationErrorText())
          }
        }
      }
    }
  }

  @Test
  fun `test build script errors with stacktrace info`() {
    buildView.enableStackTraceImportingOption = true
    importing.importProject(
      "apply plugin: 'java'foo"  // expected syntax error
    )

    assertBuildViewTree(buildView.syncView) {
      assertNode("failed") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode(BUILD_FAILURE_TITLE) {
          assertNode("build.gradle") {
            assertNode("A problem occurred evaluating root project 'project'.")
          }
        }
      }
    }

    val filePath = FileUtil.toSystemDependentName(importing.projectConfig.path)
    assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
      assertTrue(it.isNodeSelected)
    }
    assertBuildViewNode(buildView.syncView, "failed") {
      val trySuggestion = when {
        importing.isGradleAtLeast("9.3") ->
          """|> Run with --debug option to get more log output.
             |> Run with --scan to get full insights from a Build Scan (powered by Develocity).
             |> Get more help at https://help.gradle.org."""
        importing.isGradleAtLeast("9.2") ->
          """|> Run with --debug option to get more log output.
             |> Run with --scan to generate a Build Scan (powered by Develocity).
             |> Get more help at https://help.gradle.org."""
        importing.isGradleAtLeast("9.0") ->
          """|> Run with --debug option to get more log output.
             |> Run with --scan to generate a Build Scan (Powered by Develocity).
             |> Get more help at https://help.gradle.org."""
        importing.isGradleAtLeast("8.2") ->
          """|> Run with --debug option to get more log output.
             |> Run with --scan to get full insights.
             |> Get more help at https://help.gradle.org."""
        importing.isGradleAtLeast("7.4") ->
          """|> Run with --debug option to get more log output.
             |> Run with --scan to get full insights."""
        else ->
          "|Run with --debug option to get more log output. Run with --scan to get full insights."
      }
      assertThat(it.consoleText).contains("""
        |Build file '$filePath' line: 1
        |
        |* What went wrong:
        |A problem occurred evaluating root project 'project'.
        |> Cannot get property 'foo' on null object
        |
        |* Try:
        $trySuggestion
        |
        |* Exception is:
        |org.gradle.api.GradleScriptException: A problem occurred evaluating root project 'project'.
      """.trimMargin())
    }
  }

  @Test
  fun `test build output empty lines and output without eol at the end`() {
    buildView.quietLogLevelImportingOption = true
    val scriptOutputText = "script \noutput\n\ntext\n"
    val scriptOutputTextWOEol = "text w/o eol"
    importing.importProject("""
      print "${escapeJava(scriptOutputText)}"
      print "${escapeJava(scriptOutputTextWOEol)}"
    """.trimIndent())

    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }
    assertBuildViewNode(buildView.syncView, "finished") {
      val text = it.consoleText.lineSequence()
        .dropWhile { s -> s == "Starting Gradle Daemon..."
                          || s.startsWith("Gradle Daemon started in")
                          || s == ""
                          || s.startsWith("CONFIGURE SUCCESSFUL")
                          || s.startsWith("SLF4J(W)")
                          || s.startsWith("Download ") }
        .joinToString(separator = "\n")

      assertEquals(scriptOutputText + scriptOutputTextWOEol, text)
    }
  }

  @Test
  @TargetVersions("8.8+")
  fun `test build output project using Daemon Jvm criteria`() {
    val jdkHome = importing.requireJdkHome()
    val jdkVersion = JdkVersionDetector.getInstance().detectJdkVersionInfo(jdkHome)!!.version.feature
    importing.createProjectSubFile("gradle.properties", "org.gradle.java.installations.paths=${StringUtil.escapeBackSlashes(jdkHome)}")
    importing.createProjectSubFile("gradle/gradle-daemon-jvm.properties", "toolchainVersion=$jdkVersion")

    importing.overrideGradleUserHome(".gradle")

    importing.importProject()
    assertBuildViewNode(buildView.syncView, "finished") {
      assertThat(it.consoleText)
        .containsOnlyOnce("Starting Gradle Daemon...")
        .containsOnlyOnce("Gradle Daemon started in")
    }

    importing.importProject()
    assertBuildViewNode(buildView.syncView, "finished") {
      assertThat(it.consoleText)
        .doesNotContain("Starting Gradle Daemon...")
        .doesNotContain("Gradle Daemon started in")
    }
  }

  @Test
  @TargetVersions("8.14.x")
  fun `test build output project using incompatible Daemon Jvm criteria`() {
    val jdkCandidate = importing.requireJdkHome()
    importing.createProjectSubFile("gradle.properties", "org.gradle.java.installations.paths=${StringUtil.escapeBackSlashes(jdkCandidate)}")
    importing.createProjectSubFile("gradle/gradle-daemon-jvm.properties", """
      toolchainUrl.FREE_BSD.AARCH64=https\://api.foojay.io/disco/v3.0/ids/a7054e9c10ec320eaae6cda7777b0342/redirect
      toolchainUrl.FREE_BSD.X86_64=https\://api.foojay.io/disco/v3.0/ids/c7dbcf54bacc4c888b93cc42ef334a2a/redirect
      toolchainUrl.LINUX.AARCH64=https\://api.foojay.io/disco/v3.0/ids/a7054e9c10ec320eaae6cda7777b0342/redirect
      toolchainUrl.LINUX.X86_64=https\://api.foojay.io/disco/v3.0/ids/c7dbcf54bacc4c888b93cc42ef334a2a/redirect
      toolchainUrl.MAC_OS.AARCH64=https\://api.foojay.io/disco/v3.0/ids/f2eb759b13be68e51cbe892c2e95efbe/redirect
      toolchainUrl.MAC_OS.X86_64=https\://api.foojay.io/disco/v3.0/ids/9fafe4c46611108fb1379058ea84c17b/redirect
      toolchainUrl.UNIX.AARCH64=https\://api.foojay.io/disco/v3.0/ids/a7054e9c10ec320eaae6cda7777b0342/redirect
      toolchainUrl.UNIX.X86_64=https\://api.foojay.io/disco/v3.0/ids/c7dbcf54bacc4c888b93cc42ef334a2a/redirect
      toolchainUrl.WINDOWS.AARCH64=https\://api.foojay.io/disco/v3.0/ids/832229f0f6f0be60ed817c5a5e5848eb/redirect
      toolchainUrl.WINDOWS.X86_64=https\://api.foojay.io/disco/v3.0/ids/303c95a051768711e2ec6e0c82bc7dbb/redirect
      toolchainVersion=25
    """.trimIndent())

    // need to throw an exception from the script explicitly to trigger issue checking.
    // otherwise, sync may just be successful
    importing.importProject("throw new RuntimeException(\"Test Exception\")")

    assertBuildViewNode(buildView.syncView, "Incompatible Gradle JVM") {
      assertThat(it.consoleText)
        .containsOnlyOnce("Your build is currently configured to use incompatible Java 25 and Gradle ${importing.gradleVersion}. Cannot sync the project")
        .containsOnlyOnce("The maximum compatible Gradle JVM version is 24")
    }
  }

  @Test
  fun `test log level settings in gradle_dot_properties applied`() {
    importing.createProjectSubFile("gradle.properties", "org.gradle.logging.level=debug")
    importing.importProject("""
      println("=================")
      LogLevel.values().each {
          project.logger.log(it, "Message with level ${'$'}it")
      }
      println("=================")
    """.trimIndent())

    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }

    assertBuildViewNode(buildView.syncView, "finished") {
      assertThat(it.consoleText)
        .contains("Message with level DEBUG",
                  "Message with level INFO",
                  "Message with level LIFECYCLE",
                  "Message with level WARN",
                  "Message with level QUIET")
    }
  }

  @Test
  @TargetVersions("<9.0.0")
  @TargetJavaVersion(value = "<17", reason = "JUnit 6 requires Java 17 or newer")
  @TestFor(issues = ["IDEA-380461"])
  fun `test unresolved dependencies errors on Sync due to outdated Gradle JVM`() {
    val javaSdkVersion = JavaSdkVersion.fromJavaVersion(importing.gradleJvmInfo.version)!!.description

    importing.importProject {
      withJavaPlugin()
      withRepository {
        mavenRepositoryWithArtifactMetadata(MAVEN_REPOSITORY)
      }
      addTestImplementationDependency("org.junit.jupiter:junit-jupiter:6.0.0")
    }
    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        if (importing.isGradleAtLeast("8.10")) {
          assertNode(BUILD_FAILURE_TITLE) {
            assertNode("Deprecated Gradle features were used in this build, making it incompatible with Gradle 9.0")
          }
        }
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNode("Could not resolve next project dependencies")
      }
    }

    val expectedCauseDescription = when {
      importing.isGradleAtLeast("8.8") -> "Dependency resolution is looking for a library compatible with JVM runtime version $javaSdkVersion, but 'org.junit.jupiter:junit-jupiter:6.0.0' is only compatible with JVM runtime version 17 or newer."

      importing.isGradleAtLeast("8.7") -> """
        No matching variant of org.junit.jupiter:junit-jupiter:6.0.0 was found. The consumer was configured to find a library for use during compile-time, compatible with Java $javaSdkVersion, preferably in the form of class files, preferably optimized for standard JVMs, and its dependencies declared externally but:
          - Variant 'apiElements' declares a library for use during compile-time, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component, compatible with Java 17 and the consumer needed a component, compatible with Java $javaSdkVersion
          - Variant 'javadocElements' declares a component for use during runtime, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
          - Variant 'runtimeElements' declares a library for use during runtime, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component, compatible with Java 17 and the consumer needed a component, compatible with Java $javaSdkVersion
          - Variant 'sourcesElements' declares a component for use during runtime, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
      """.trimIndent()

      importing.isGradleAtLeast("8.0") -> """
        No matching variant of org.junit.jupiter:junit-jupiter:6.0.0 was found. The consumer was configured to find a library for use during compile-time, compatible with Java $javaSdkVersion, preferably in the form of class files, preferably optimized for standard JVMs, and its dependencies declared externally but:
          - Variant 'apiElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a library for use during compile-time, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component, compatible with Java 17 and the consumer needed a component, compatible with Java $javaSdkVersion
          - Variant 'javadocElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a component for use during runtime, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
          - Variant 'runtimeElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a library for use during runtime, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component, compatible with Java 17 and the consumer needed a component, compatible with Java $javaSdkVersion
          - Variant 'sourcesElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a component for use during runtime, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
      """.trimIndent()

      importing.isGradleAtLeast("7.0") -> """
        No matching variant of org.junit.jupiter:junit-jupiter:6.0.0 was found. The consumer was configured to find an API of a library compatible with Java $javaSdkVersion, preferably in the form of class files, preferably optimized for standard JVMs, and its dependencies declared externally but:
          - Variant 'apiElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares an API of a library, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component compatible with Java 17 and the consumer needed a component compatible with Java $javaSdkVersion
          - Variant 'javadocElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a component, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
          - Variant 'runtimeElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a library, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component compatible with Java 17 and the consumer needed a component compatible with Java $javaSdkVersion
          - Variant 'sourcesElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a component, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
      """.trimIndent()

      importing.isGradleAtLeast("6.4") -> """
        No matching variant of org.junit.jupiter:junit-jupiter:6.0.0 was found. The consumer was configured to find an API of a library compatible with Java $javaSdkVersion, preferably in the form of class files, and its dependencies declared externally but:
          - Variant 'apiElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares an API of a library, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component compatible with Java 17 and the consumer needed a component compatible with Java $javaSdkVersion
          - Variant 'javadocElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a component, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
          - Variant 'runtimeElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a library, packaged as a jar, and its dependencies declared externally:
              - Incompatible because this component declares a component compatible with Java 17 and the consumer needed a component compatible with Java $javaSdkVersion
          - Variant 'sourcesElements' capability org.junit.jupiter:junit-jupiter:6.0.0 declares a runtime of a component, and its dependencies declared externally:
              - Incompatible because this component declares documentation and the consumer needed a library
      """.trimIndent()

      importing.isGradleAtLeast("6.2") -> """
        Unable to find a matching variant of org.junit.jupiter:junit-jupiter:6.0.0:
          - Variant 'apiElements' capability org.junit.jupiter:junit-jupiter:6.0.0:
              - Incompatible attribute:
                  - Required org.gradle.jvm.version '$javaSdkVersion' and found incompatible value '17'.
          - Variant 'javadocElements' capability org.junit.jupiter:junit-jupiter:6.0.0:
              - Incompatible attribute:
                  - Required org.gradle.category 'library' and found incompatible value 'documentation'.
          - Variant 'runtimeElements' capability org.junit.jupiter:junit-jupiter:6.0.0:
              - Incompatible attribute:
                  - Required org.gradle.jvm.version '$javaSdkVersion' and found incompatible value '17'.
          - Variant 'sourcesElements' capability org.junit.jupiter:junit-jupiter:6.0.0:
              - Incompatible attribute:
                  - Required org.gradle.category 'library' and found incompatible value 'documentation'.
      """.trimIndent()

      else -> "Dependency resolution is looking for a library compatible with JVM runtime version $javaSdkVersion, but JUnit 6 is only compatible with JVM runtime version 17 or newer."
    }

    if (importing.isGradleAtLeast("8.10")) {
      assertBuildViewNode(buildView.syncView, BUILD_FAILURE_TITLE) {
        assertTrue(it.isNodeSelected)
      }
    }
    assertBuildViewNode(buildView.syncView, "Could not resolve next project dependencies") {
      assertEquals(importing.isGradleOlderThan("8.10"), it.isNodeSelected)
      assertThat(it.consoleText).contains("""
      project:test: ${expectedCauseDescription.lines().joinToString("\n      ")}
      
      Possible solution:
       - Use Java 17 or newer as Gradle JVM: Open Gradle settings
      
      """.trimIndent(), it.consoleText)
    }
  }

  private fun getScriptCompilationErrorText(): String =
    when {
      importing.isGradleAtLeast("9.9") -> "Script compilation failed"
      importing.isGradleAtLeast("9.6") -> "Groovy DSL script compilation problem"
      else -> "Could not compile build file '${FileUtil.toSystemDependentName(importing.projectConfig.path)}'."
    }

  companion object {
    private const val BUILD_FAILURE_TITLE = "FAILURE: Build failed with an exception."
  }
}

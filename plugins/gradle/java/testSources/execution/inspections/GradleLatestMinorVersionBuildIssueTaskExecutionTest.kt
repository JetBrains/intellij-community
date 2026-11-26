// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.inspections

import com.intellij.gradle.codeInsight.backend.inspections.declarations.GradleLatestMinorVersionInspection
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.BuildViewNodeAssertion
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.testFramework.InspectionTestUtil
import com.intellij.testFramework.enableInspectionTool
import org.assertj.core.api.Assertions
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder.Companion.buildScript
import org.jetbrains.plugins.gradle.importing.BuildViewMessagesImportingTestCase.Companion.assertNodeWithDeprecatedGradleWarning
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.jetbrains.plugins.gradle.testFramework.GradleExecutionTestCase
import org.jetbrains.plugins.gradle.testFramework.annotations.AllGradleVersionsSource
import org.jetbrains.plugins.gradle.tooling.annotation.TargetVersions
import org.junit.jupiter.params.ParameterizedTest

class GradleLatestMinorVersionBuildIssueTaskExecutionTest : GradleExecutionTestCase() {

  @ParameterizedTest
  @AllGradleVersionsSource
  @TargetVersions("8.0.x")
  fun testTaskExecution(gradleVersion: GradleVersion) {
    testEmptyProject(gradleVersion) {
      enableGradleLatestMinorVersionInspection(project)

      writeText("build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        registerTask("task") {
          call("doLast") {
            call("println", "Task doLast")
          }
        }
      })
      executeTasks(":task")
      assertBuildViewTree(runView) {
        assertNode("successful") {
          assertNodeWithDeprecatedGradleWarning(gradleVersion)
          assertNodeWithNewMinorGradleVersionInfo(gradleVersion)
          assertNode(":task")
        }
      }
      if (shouldShowMinorGradleVersionWarning(gradleVersion)) {
        assertBuildViewNode(runView, "New Minor Gradle Version Available") {
          assertNewMinorGradleVersionNodeConsoleText(gradleVersion, it.consoleText)
        }
      }
    }
  }

  @ParameterizedTest
  @AllGradleVersionsSource
  @TargetVersions("8.0.x")
  fun testTaskExecutionDisabledInspection(gradleVersion: GradleVersion) {
    testEmptyProject(gradleVersion) {
      writeText("build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        registerTask("task") {
          call("doLast") {
            call("println", "Task doLast")
          }
        }
      })
      executeTasks(":task")
      assertBuildViewTree(runView) {
        assertNode("successful") {
          assertNodeWithDeprecatedGradleWarning(gradleVersion)
          assertNode(":task")
        }
      }
    }
  }

  companion object {
    internal fun enableGradleLatestMinorVersionInspection(project: Project) {
      val tool = InspectionTestUtil.instantiateTool(GradleLatestMinorVersionInspection::class.java)
      enableInspectionTool(project, tool, (project as ProjectEx).getEarlyDisposable())
    }

    internal fun BuildViewNodeAssertion.assertNodeWithNewMinorGradleVersionInfo(gradleVersion: GradleVersion) {
      if (shouldShowMinorGradleVersionWarning(gradleVersion)) {
        assertNode("New Minor Gradle Version Available")
      }
    }

    internal fun shouldShowMinorGradleVersionWarning(gradleVersion: GradleVersion) =
      !GradleJvmSupportMatrix.isGradleDeprecatedByIdea(gradleVersion) &&
      gradleVersion < GradleJvmSupportMatrix.suggestLatestMinorGradleVersion(gradleVersion.majorVersion)!!

    internal fun assertNewMinorGradleVersionNodeConsoleText(gradleVersion: GradleVersion, consoleText: String) {
      val oldVersion = gradleVersion.version
      val newVersion = GradleJvmSupportMatrix.suggestLatestMinorGradleVersion(gradleVersion.majorVersion)!!.version
      Assertions.assertThat(consoleText)
        .isEqualToIgnoringNewLines("""
          Gradle $oldVersion is not the latest minor version.

          We recommend upgrading to Gradle version $newVersion.
          
          Possible solutions:
           - Change Gradle wrapper version to $newVersion and re-sync
           - Edit inspection settings
          """.trimIndent()
        )
    }
  }
}


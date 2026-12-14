// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.inspections

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.execution.inspections.GradleLatestMinorVersionBuildIssueTaskExecutionTest.Companion.assertNewMinorGradleVersionNodeConsoleText
import org.jetbrains.plugins.gradle.execution.inspections.GradleLatestMinorVersionBuildIssueTaskExecutionTest.Companion.assertNodeWithNewMinorGradleVersionInfo
import org.jetbrains.plugins.gradle.execution.inspections.GradleLatestMinorVersionBuildIssueTaskExecutionTest.Companion.enableGradleLatestMinorVersionInspection
import org.jetbrains.plugins.gradle.execution.inspections.GradleLatestMinorVersionBuildIssueTaskExecutionTest.Companion.shouldShowMinorGradleVersionWarning
import org.jetbrains.plugins.gradle.importing.assertNodeWithDeprecatedGradleWarning
import org.jetbrains.plugins.gradle.importing.gradleBuildViewFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleLatestMinorVersionBuildIssueImportTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val buildView by importingFixture.gradleBuildViewFixture()

  @Test
  @TargetVersions("9.0.x")
  fun testImport() {
    enableGradleLatestMinorVersionInspection(importing.project)
    importing.createSettingsFile("")
    importing.importProject()

    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
        assertNodeWithNewMinorGradleVersionInfo(importing.currentGradleVersion)
      }
    }
    if (shouldShowMinorGradleVersionWarning(importing.currentGradleVersion)) {
      assertBuildViewNode(buildView.syncView, "New Minor Gradle Version Available") {
        assertNewMinorGradleVersionNodeConsoleText(importing.currentGradleVersion, it.consoleText)
      }
    }
  }

  @Test
  @TargetVersions("9.0.x")
  fun testImportDisabledInspection() {
    importing.createSettingsFile("")
    importing.importProject()

    assertBuildViewTree(buildView.syncView) {
      assertNode("finished") {
        assertNodeWithDeprecatedGradleWarning(importing.currentGradleVersion)
      }
    }
  }
}
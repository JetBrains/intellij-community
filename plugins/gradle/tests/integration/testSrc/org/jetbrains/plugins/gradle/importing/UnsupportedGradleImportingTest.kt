// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.GradleTestVersions.SUPPORTED_GRADLE_VERSIONS
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.util.function.Consumer

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@MethodSource("tests")
class UnsupportedGradleImportingTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = Consumer { version -> assumeGradleVersion(version) }
  }
  private val importing by importingFixture
  private val buildView by importingFixture.gradleBuildViewFixture()

  @Test
  fun testSyncMessages() {
    importing.importProject("")
    assertBuildViewTree(buildView.syncView) {
      when {
        !GradleJvmSupportMatrix.isGradleSupportedByIdea(importing.currentGradleVersion) ->
          assertNode("failed") {
            assertNode("Unsupported Gradle Version")
          }
        GradleJvmSupportMatrix.isGradleDeprecatedByIdea(importing.currentGradleVersion) ->
          assertNode("finished") {
            assertNode("Deprecated Gradle Version")
          }
        else ->
          assertNode("finished")
      }
    }
  }

  private fun assumeGradleVersion(gradleVersion: String) {
    val gradleVersionsToRunProp = System.getProperty("gradle.versions.to.run")

    val gradleVersionsToRun = if (gradleVersionsToRunProp == "FIRST_LAST") {
      setOf(OLD_GRADLE_VERSIONS.first(), SUPPORTED_GRADLE_VERSIONS.last())
    }
    else if (gradleVersionsToRunProp.startsWith("LAST:")) {
      val numberOfLastVersions = gradleVersionsToRunProp.removePrefix("LAST:").toInt()
      SUPPORTED_GRADLE_VERSIONS.takeLast(numberOfLastVersions)
    }
    else {
      return
    }

    Assumptions.assumeTrue(gradleVersion in gradleVersionsToRun)
  }

  companion object {
    private val OLD_GRADLE_VERSIONS = arrayOf(
      "0.9", /*..., */"0.9.2",
      "1.0", /*"1.1", "1.2", ..., */"1.12",
      "2.0", /*"2.1", "2.2", ..., */"2.5", "2.6", "2.14.1",
      "3.0", /*"3.1", "3.2", "3.3", "3.4",*/ "3.5",
      "4.0", /*"4.1", "4.2", "4.3", "4.4", "4.6",*/ "4.10.3",
      "5.0", /*"5.1.1", "5.2.1", "5.3.1", "5.4.1", "5.5.1",*/ "5.6.4"
    )

    /**
     * Run the test against very old not-supported Gradle versions also
     */
    @JvmStatic
    fun tests(): Iterable<Any> {
      return (OLD_GRADLE_VERSIONS + SUPPORTED_GRADLE_VERSIONS).toList()
    }
  }
}

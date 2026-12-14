// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework

import com.intellij.gradle.testFramework.GradleTestVersions.SUPPORTED_GRADLE_VERSIONS
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.util.VersionMatcher
import org.gradle.util.GradleVersion

/**
 * The Gradle versions of the Gradle importing tests, without JUnit 4.
 *
 * The functions give the same result as `VersionMatcherRule` of the JUnit 4 `GradleImportingTestCase`.
 * They read the system property [GRADLE_VERSIONS_TO_RUN_PROPERTY]:
 * - no value: all [SUPPORTED_GRADLE_VERSIONS];
 * - `LAST:n`: the last `n` of [SUPPORTED_GRADLE_VERSIONS];
 * - `FIRST_LAST`: all [SUPPORTED_GRADLE_VERSIONS]; [isTargetVersion] then accepts only the boundary versions;
 * - a comma-separated list: these versions.
 */
object GradleImportingTestVersions {

  const val GRADLE_VERSIONS_TO_RUN_PROPERTY: String = "gradle.versions.to.run"

  private const val FIRST_LAST: String = "FIRST_LAST"
  private const val LAST_PREFIX: String = "LAST:"

  /**
   * The Gradle versions that a test class runs on by default.
   * It is the same list as `VersionMatcherRule.getSupportedGradleVersions()`.
   */
  @JvmStatic
  fun supportedGradleVersions(): List<String> {
    val gradleVersionsString = System.getProperty(GRADLE_VERSIONS_TO_RUN_PROPERTY)
    if (gradleVersionsString.isNullOrEmpty()) {
      return SUPPORTED_GRADLE_VERSIONS
    }
    if (gradleVersionsString.startsWith(LAST_PREFIX)) {
      val last = gradleVersionsString.removePrefix(LAST_PREFIX).toInt()
      return SUPPORTED_GRADLE_VERSIONS.takeLast(last)
    }
    if (gradleVersionsString == FIRST_LAST) {
      // The boundary filter is in isTargetVersion.
      return SUPPORTED_GRADLE_VERSIONS
    }
    return gradleVersionsString.split(",")
  }

  /**
   * Returns true when a test with [targetVersions] runs on [gradleVersion].
   * It is the matcher of `VersionMatcherRule`: the [TargetVersions] filter and the `FIRST_LAST` boundary filter.
   */
  @JvmStatic
  fun isTargetVersion(gradleVersion: String, targetVersions: TargetVersions?): Boolean {
    val version = GradleVersion.version(gradleVersion)
    if (!VersionMatcher(version).isVersionMatch(targetVersions)) return false
    if (isOnlyFirstLast() && !isBoundarySupportedGradleVersion(version, targetVersions)) return false
    return true
  }

  /**
   * The text of the abort message when [isTargetVersion] is false.
   * It is the description of the `VersionMatcherRule` matcher.
   */
  @JvmStatic
  fun describeTargetVersions(targetVersions: TargetVersions?): String {
    val prefix = if (isOnlyFirstLast()) "Boundary " else ""
    val versions = targetVersions?.value?.contentToString()?.let { "'$it'" } ?: ""
    return "${prefix}Gradle version $versions"
  }

  private fun isOnlyFirstLast(): Boolean = System.getProperty(GRADLE_VERSIONS_TO_RUN_PROPERTY) == FIRST_LAST

  private fun isBoundarySupportedGradleVersion(gradleVersion: GradleVersion, targetVersions: TargetVersions?): Boolean {
    val allTargetedVersions = SUPPORTED_GRADLE_VERSIONS
      .filter { targetVersions == null || VersionMatcher(GradleVersion.version(it)).isVersionMatch(targetVersions) }
    return allTargetedVersions.firstOrNull() == gradleVersion.version || allTargetedVersions.lastOrNull() == gradleVersion.version
  }
}

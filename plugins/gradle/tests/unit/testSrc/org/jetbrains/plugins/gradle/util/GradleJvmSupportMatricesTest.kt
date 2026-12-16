// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.platform.testFramework.assertion.collectionAssertion.CollectionAssertions.assertNotEmpty
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.util.lang.JavaVersion
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.jvmcompat.GradleCompatibilityDataParser
import org.jetbrains.plugins.gradle.jvmcompat.GradleCompatibilitySupportUpdater
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
class GradleJvmSupportMatricesTest {

  companion object {
    private const val FUTURE_GRADLE_VERSION = "100.0.0"
    private const val LATEST_SUPPORTED_JAVA_VERSION = 27
    private const val FUTURE_JAVA_VERSION = 100
    private const val BUNDLED_GRADLE_VERSION = "9.9.0"
    private const val LATEST_GRADLE_VERSION = "9.9.4"
    private const val LATEST_GRADLE_MAJOR_VERSION = 9
    private const val FIRST_UNMATCHED_IDE_VERSION = "2027.1"

    private val IDE_VERSION_PATTERN = """"ideVersion"\s*:\s*"([^"-]+)""".toRegex()

    private val VULNERABLE_GRADLE_VERSIONS = listOf(
      // https://github.com/gradle/gradle/security/advisories/GHSA-3cfg-jpcr-gfp3
      GradleVersion.version("7.0")..GradleVersion.version("8.14.6"),
      GradleVersion.version("9.0.0")..GradleVersion.version("9.9.0"),
      // https://github.com/gradle/gradle/security/advisories/GHSA-586q-8676-p43g
      GradleVersion.version("5.3")..GradleVersion.version("8.14.8"),
      GradleVersion.version("9.0.0")..GradleVersion.version("9.9.3"),
    )
  }

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    ApplicationManager.getApplication().replaceService(GradleCompatibilitySupportUpdater::class.java,
                                                       object : GradleCompatibilitySupportUpdater() {
                                                         override fun checkForUpdates() {
                                                         }
                                                       }, disposable)
  }

  @Test
  fun `test bundled gradle version`() {
    assertEquals(BUNDLED_GRADLE_VERSION, GradleVersion.current().version)
  }

  @Test
  fun `test latest gradle version`() {
    assertEquals(LATEST_GRADLE_VERSION, GradleJvmSupportMatrix.getSuggestedGradleVersions().last().version)
  }

  @Test
  fun `test suggesting latest minor gradle version`() {
    assertEquals(LATEST_GRADLE_VERSION, GradleJvmSupportMatrix.suggestLatestMinorGradleVersion(9)?.version)
    assertNull(GradleJvmSupportMatrix.suggestLatestMinorGradleVersion(GradleVersion.version(FUTURE_GRADLE_VERSION).majorVersion))
  }

  @Test
  fun `test compatibility between gradle and java versions`() {
    assertTrue(isSupported("2.0", 6))
    assertTrue(isSupported("4.0", 6))
    assertFalse(isSupported("5.0", 6))

    assertTrue(isSupported("2.0", 7))
    assertTrue(isSupported("4.0", 7))
    assertTrue(isSupported("4.9", 7))
    assertFalse(isSupported("5.0", 7))

    assertTrue(isSupported("0.9.2", 8))
    assertTrue(isSupported("3.0", 8))
    assertTrue(isSupported("4.0", 8))
    assertTrue(isSupported("5.1", 8))
    assertTrue(isSupported("5.4.1", 8))
    assertTrue(isSupported("6.0", 8))
    assertTrue(isSupported("7.1", 8))
    assertTrue(isSupported("7.2", 8))
    assertTrue(isSupported("7.5", 8))

    assertFalse(isSupported("4.8", 11))
    assertTrue(isSupported("5.0", 11))
    assertTrue(isSupported("5.4.1", 11))
    assertTrue(isSupported("7.5", 11))

    assertFalse(isSupported("9.0.0", 16))
    assertTrue(isSupported("9.0.0", 17))

    assertFalse(isSupported("7.1", 17))
    assertTrue(isSupported("7.2", 17))
    assertTrue(isSupported("7.3", 17))
    assertTrue(isSupported("7.5", 17))

    assertFalse(isSupported("7.4", 18))
    assertTrue(isSupported("7.5", 18))
    assertTrue(isSupported("7.5.1", 18))

    assertFalse(isSupported("7.5", 19))
    assertFalse(isSupported("7.5.1", 19))
    assertTrue(isSupported("7.6", 19))
    assertTrue(isSupported("7.6.6", 19))

    assertFalse(isSupported("8.2", 20))
    assertTrue(isSupported("8.3", 20))
    assertTrue(isSupported("8.4", 20))

    assertFalse(isSupported("8.4", 21))
    assertTrue(isSupported("8.5", 21))

    assertFalse(isSupported("8.7", 22))
    assertTrue(isSupported("8.8", 22))

    assertFalse(isSupported("8.9", 23))
    assertTrue(isSupported("8.10", 23))
    assertTrue(isSupported("8.10.2", 23))

    assertTrue(isSupported("8.14", 24))
    assertTrue(isSupported("8.14.9", 24))
    assertTrue(isSupported("9.0.0", 24))

    assertFalse(isSupported("9.0.0", 25))
    assertTrue(isSupported("9.1.0", 25))
    assertTrue(isSupported("9.4.0", 26))
    assertTrue(isSupported("9.6.0", 26))

    assertFalse(isSupported("9.7.1", 27))
    assertTrue(isSupported("9.8.0", 27))
  }

  @Test
  fun `test suggesting gradle version for java version`() {
    assertEquals(null, suggestGradleVersion(7))
    assertEquals("8.14.9", suggestGradleVersion(8))
    assertEquals("8.14.9", suggestGradleVersion(11))

    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(17))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(19))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(20))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(21))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(22))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(23))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(24))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(25))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(26))
    assertEquals(LATEST_GRADLE_VERSION, suggestGradleVersion(27))

    assertEquals(null, suggestGradleVersion(FUTURE_JAVA_VERSION))
  }

  @Test
  fun `test suggesting gradle version for latest java version`() {
    assertTrue(isSupported(LATEST_GRADLE_VERSION, LATEST_SUPPORTED_JAVA_VERSION))

    assertFalse(isSupported(LATEST_GRADLE_VERSION, FUTURE_JAVA_VERSION))
    assertFalse(isSupported(FUTURE_GRADLE_VERSION, FUTURE_JAVA_VERSION))
  }

  @Test
  fun `test suggesting latest gradle version for java version`() {
    assertEquals(null, suggestLatestSupportedGradleVersion(7))
    assertEquals("8.14.9", suggestLatestSupportedGradleVersion(8))
    assertEquals("8.14.9", suggestLatestSupportedGradleVersion(11))

    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(17))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(19))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(20))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(21))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(22))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(23))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(24))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(25))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(26))
    assertEquals(LATEST_GRADLE_VERSION, suggestLatestSupportedGradleVersion(27))

    assertEquals(null, suggestLatestSupportedGradleVersion(FUTURE_JAVA_VERSION))
  }

  @Test
  fun `test suggesting no vulnerable gradle version`() {
    val compatibilityJson = javaClass.classLoader.getResource("compatibility/compatibility.json")!!.readText()
    val ideVersions = IDE_VERSION_PATTERN.findAll(compatibilityJson).map { it.groupValues[1] }.toList()
    assertNotEmpty(ideVersions)

    runAll(ideVersions) { ideVersion ->
      val testDisposable = Disposer.newDisposable()
      try {
        val state = GradleCompatibilityDataParser.parseVersionedJson(compatibilityJson, ideVersion)!!.also {
          // The matrix replaces a state of another IDE version with the bundled one.
          it.ideVersion = ApplicationInfo.getInstance().fullVersion
        }
        val matrix = GradleJvmSupportMatrix().also {
          it.loadState(state)
        }
        ApplicationManager.getApplication().replaceService(GradleJvmSupportMatrix::class.java, matrix, testDisposable)

        assertNoVulnerableGradleVersionSuggestions(ideVersion)
      }
      finally {
        Disposer.dispose(testDisposable)
      }
    }
  }

  /**
   * Android Studio puts a code name before the version in [ApplicationInfo.getFullVersion], for example `Narwhal | 2025.1.1 Patch 1`.
   * Android Studio versions should not match any block of compatibility info and are expected to fallback to built-in data.
   */
  @ParameterizedTest
  @ValueSource(strings = [
    "Meerkat | 2024.3.1 Canary 9",
    "Otter 2 Feature Drop | 2025.2.2",
    "Rabbit 2 | 2026.2.2",
  ])
  fun `test compatibility info does not apply to an Android Studio versions`(ideVersion: String) {
    val compatibilityJson = javaClass.classLoader.getResource("compatibility/compatibility.json")!!.readText()
    val state = GradleCompatibilityDataParser.parseVersionedJson(compatibilityJson, ideVersion)
    assertNull(state) {
      "The Android Studio \"$ideVersion\" selects $state. It should fallback to built-in data."
    }
  }

  private fun assertNonVulnerable(gradleVersion: GradleVersion?, ideVersion: String, source: () -> String) {
    if (gradleVersion == null) return

    assertFalse(VULNERABLE_GRADLE_VERSIONS.any { gradleVersion.baseVersion in it }) {
      "Vulnerable $gradleVersion is suggested by ${source()} for IDE $ideVersion"
    }
  }

  private fun assertNoVulnerableGradleVersionSuggestions(ideVersion: String) {
    for (gradleVersion in GradleJvmSupportMatrix.getSuggestedGradleVersions()) {
      assertNonVulnerable(gradleVersion, ideVersion) {
        "getSuggestedGradleVersions()"
      }
    }
    assertNonVulnerable(GradleJvmSupportMatrix.suggestOldestSupportedGradleVersionByIdea(), ideVersion) {
      "suggestOldestSupportedGradleVersionByIdea()"
    }
    assertNonVulnerable(GradleJvmSupportMatrix.suggestLatestSupportedGradleVersionByIdea(), ideVersion) {
      "suggestLatestSupportedGradleVersionByIdea()"
    }
    assertNonVulnerable(GradleJvmSupportMatrix.suggestOldestNonDeprecatedGradleVersionByIdea(), ideVersion) {
      "suggestOldestNonDeprecatedGradleVersionByIdea()"
    }
    assertNonVulnerable(GradleJvmSupportMatrix.suggestRecommendedGradleVersionByIdea(), ideVersion) {
      "suggestRecommendedGradleVersionByIdea()"
    }
    for (major in 0..LATEST_GRADLE_MAJOR_VERSION) {
      assertNonVulnerable(GradleJvmSupportMatrix.suggestLatestMinorGradleVersion(major), ideVersion) {
        "suggestLatestMinorGradleVersion($major)"
      }
    }
    for (javaVersion in GradleJvmSupportMatrix.getAllSupportedJavaVersionsByIdea()) {
      for (gradleVersion in GradleJvmSupportMatrix.getSupportedGradleVersions(javaVersion)) {
        assertNonVulnerable(gradleVersion, ideVersion) {
          "getSupportedGradleVersions($javaVersion)"
        }
      }
      assertNonVulnerable(GradleJvmSupportMatrix.suggestOldestSupportedGradleVersion(javaVersion), ideVersion) {
        "suggestOldestSupportedGradleVersion($javaVersion)"
      }
      assertNonVulnerable(GradleJvmSupportMatrix.suggestLatestSupportedGradleVersion(javaVersion), ideVersion) {
        "suggestLatestSupportedGradleVersion($javaVersion)"
      }
      assertNonVulnerable(suggestGradleVersion { withJavaVersionFilter(javaVersion) }, ideVersion) {
        "suggestGradleVersion { withJavaVersionFilter($javaVersion) }"
      }
    }
  }

  @Test
  fun `test suggesting java version for gradle version`() {
    assertEquals(8, suggestLatestSupportedJavaVersion("0.9.2"))
    assertEquals(8, suggestLatestSupportedJavaVersion("2.0"))
    assertEquals(8, suggestLatestSupportedJavaVersion("3.0"))
    assertEquals(9, suggestLatestSupportedJavaVersion("4.3"))
    assertEquals(10, suggestLatestSupportedJavaVersion("4.7"))
    assertEquals(11, suggestLatestSupportedJavaVersion("5.0"))
    assertEquals(11, suggestLatestSupportedJavaVersion("5.1"))
    assertEquals(12, suggestLatestSupportedJavaVersion("5.4"))
    assertEquals(13, suggestLatestSupportedJavaVersion("6.0"))
    assertEquals(14, suggestLatestSupportedJavaVersion("6.3"))
    assertEquals(15, suggestLatestSupportedJavaVersion("6.7"))
    assertEquals(15, suggestLatestSupportedJavaVersion("6.7.1"))
    assertEquals(16, suggestLatestSupportedJavaVersion("7.1"))
    assertEquals(17, suggestLatestSupportedJavaVersion("7.2"))
    assertEquals(17, suggestLatestSupportedJavaVersion("7.4"))
    assertEquals(18, suggestLatestSupportedJavaVersion("7.5"))
    assertEquals(18, suggestLatestSupportedJavaVersion("7.5.1"))
    assertEquals(19, suggestLatestSupportedJavaVersion("7.6"))
    assertEquals(19, suggestLatestSupportedJavaVersion("7.6.6"))
    assertEquals(19, suggestLatestSupportedJavaVersion("8.2"))
    assertEquals(20, suggestLatestSupportedJavaVersion("8.3"))
    assertEquals(20, suggestLatestSupportedJavaVersion("8.4"))
    assertEquals(21, suggestLatestSupportedJavaVersion("8.5"))
    assertEquals(21, suggestLatestSupportedJavaVersion("8.6"))
    assertEquals(21, suggestLatestSupportedJavaVersion("8.7"))
    assertEquals(22, suggestLatestSupportedJavaVersion("8.8"))
    assertEquals(23, suggestLatestSupportedJavaVersion("8.10"))
    assertEquals(24, suggestLatestSupportedJavaVersion("8.14"))
    assertEquals(24, suggestLatestSupportedJavaVersion("8.14.9"))
    assertEquals(24, suggestLatestSupportedJavaVersion("9.0.0"))
    assertEquals(25, suggestLatestSupportedJavaVersion("9.1.0"))
    assertEquals(26, suggestLatestSupportedJavaVersion("9.4.0"))
    assertEquals(26, suggestLatestSupportedJavaVersion("9.6.1"))
    assertEquals(27, suggestLatestSupportedJavaVersion("9.8.2"))

    assertEquals(27, suggestLatestSupportedJavaVersion(FUTURE_GRADLE_VERSION))
  }

  @Test
  fun `test suggesting oldest compatible gradle version for java version`() {
    assertEquals(null, suggestOldestSupportedGradleVersion(7))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(8))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(9))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(10))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(11))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(12))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(13))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(14))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(15))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(16))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(17))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(18))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(19))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(20))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(21))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(22))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(23))
    assertEquals("8.14.9", suggestOldestSupportedGradleVersion(24))
    assertEquals("9.9.4", suggestOldestSupportedGradleVersion(25))
    assertEquals("9.9.4", suggestOldestSupportedGradleVersion(26))

    assertEquals(null, suggestOldestSupportedGradleVersion(FUTURE_JAVA_VERSION))
  }

  @Test
  fun `test suggesting oldest compatible java version for gradle version`() {
    assertEquals(8, suggestOldestSupportedJavaVersion("2.0"))
    assertEquals(8, suggestOldestSupportedJavaVersion("3.0"))
    assertEquals(8, suggestOldestSupportedJavaVersion("5.0"))
    assertEquals(8, suggestOldestSupportedJavaVersion("5.1"))
    assertEquals(8, suggestOldestSupportedJavaVersion("7.1"))
    assertEquals(8, suggestOldestSupportedJavaVersion("7.2"))
    assertEquals(8, suggestOldestSupportedJavaVersion("7.5"))
    assertEquals(8, suggestOldestSupportedJavaVersion("7.6"))
    assertEquals(8, suggestOldestSupportedJavaVersion("7.6.6"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.0"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.0.2"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.8"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.10"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.14"))
    assertEquals(8, suggestOldestSupportedJavaVersion("8.14.9"))
    assertEquals(17, suggestOldestSupportedJavaVersion("9.0.0"))

    assertEquals(17, suggestOldestSupportedJavaVersion(FUTURE_GRADLE_VERSION))
  }

  @Test
  fun `test Gradle versions match Gradle release names`() {
    for (gradleVersion in GradleJvmSupportMatrix.getInstance().state!!.supportedGradleVersions) {
      val components = gradleVersion.split('.')
      if (GradleVersion.version(gradleVersion).majorVersion >= 9) {
        assertEquals(3, components.size)
      }
      else {
        assertTrue(components.size in 2..3)
        assertNotEquals("0", components.getOrNull(2))
      }
    }
  }
}

private fun isSupported(gradleVersion: String, javaVersion: Int) =
  GradleJvmSupportMatrix.isSupported(GradleVersion.version(gradleVersion), JavaVersion.compose(javaVersion))

private fun suggestGradleVersion(javaVersion: Int): String? =
  suggestGradleVersion {
    withJavaVersionFilter(JavaVersion.compose(javaVersion))
  }?.version

private fun suggestLatestSupportedGradleVersion(javaVersion: Int): String? =
  GradleJvmSupportMatrix.suggestLatestSupportedGradleVersion(JavaVersion.compose(javaVersion))?.version

private fun suggestLatestSupportedJavaVersion(gradleVersion: String): Int? =
  GradleJvmSupportMatrix.suggestLatestSupportedJavaVersion(GradleVersion.version(gradleVersion))?.feature

private fun suggestOldestSupportedGradleVersion(javaVersion: Int): String? =
  GradleJvmSupportMatrix.suggestOldestSupportedGradleVersion(JavaVersion.compose(javaVersion))?.version

private fun suggestOldestSupportedJavaVersion(gradleVersion: String): Int? =
  GradleJvmSupportMatrix.suggestOldestSupportedJavaVersion(GradleVersion.version(gradleVersion))?.feature
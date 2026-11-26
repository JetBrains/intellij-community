// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.codeInsight.suggestions

import com.intellij.compose.ide.plugin.shared.TARGET_GRADLE_VERSION
import com.intellij.gradle.testFramework.GradleProjectTestCase
import com.intellij.gradle.testFramework.GradleTestFixtureBuilder
import com.intellij.gradle.testFramework.fixtures.application.GradleProjectTestApplication
import com.intellij.gradle.testFramework.util.withBuildFile
import com.intellij.gradle.testFramework.util.withSettingsFile
import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.idea.base.facet.isMultiPlatformProject
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@GradleProjectTestApplication
internal class GradleKmpPluginSuggestionProviderTest : GradleProjectTestCase() {
  private val provider = KmpPluginSuggestionProvider()
  private val targetGradleVersion = GradleVersion.version(TARGET_GRADLE_VERSION)

  @Test
  fun `plain gradle java project is not multiplatform and does not suggest kmp plugin`() {
    test(targetGradleVersion, GRADLE_JAVA_FIXTURE) {
      assertFalse(project.isMultiPlatformProject)
      assertNull(provider.getSuggestion(project, getFile("src/main/java/Main.java")))
    }
  }

  @Test
  fun `plain gradle kotlin jvm project is not multiplatform and does not suggest kmp plugin`() {
    test(targetGradleVersion, GRADLE_KOTLIN_JVM_FIXTURE) {
      assertFalse(project.isMultiPlatformProject)
      assertNull(provider.getSuggestion(project, getFile("src/main/kotlin/Main.kt")))
    }
  }

  @Test
  fun `single-target gradle kmp project is multiplatform and suggests kmp plugin`() {
    test(targetGradleVersion, GRADLE_KMP_SINGLE_TARGET_FIXTURE) {
      assertTrue(project.isMultiPlatformProject)
      val suggestion = provider.getSuggestion(project, getFile("src/commonMain/kotlin/Main.kt"))
      assertNotNull(suggestion)
      assertEquals(listOf("com.jetbrains.kmm"), suggestion!!.pluginIds)
    }
  }

  @Test
  fun `multi-target gradle kmp project is multiplatform and suggests kmp plugin`() {
    test(targetGradleVersion, GRADLE_KMP_MULTI_TARGET_FIXTURE) {
      assertTrue(project.isMultiPlatformProject)
      val suggestion = provider.getSuggestion(project, getFile("src/commonMain/kotlin/Main.kt"))
      assertNotNull(suggestion)
      assertEquals(listOf("com.jetbrains.kmm"), suggestion!!.pluginIds)
    }
  }

  companion object {
    @JvmStatic
    @AfterAll
    fun removeKotlinSdk() {
      KotlinSdkType.removeKotlinSdkInTests()
    }

    private val GRADLE_JAVA_FIXTURE = GradleTestFixtureBuilder.create("kmp-suggestion-gradle-java") { gradleVersion ->
      withSettingsFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        setProjectName("kmp-suggestion-gradle-java")
      }
      withBuildFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        withJavaPlugin()
      }
      withFile("src/main/java/Main.java", "public class Main {}")
    }

    private val GRADLE_KOTLIN_JVM_FIXTURE = GradleTestFixtureBuilder.create("kmp-suggestion-gradle-kotlin-jvm") { gradleVersion ->
      withSettingsFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        setProjectName("kmp-suggestion-gradle-kotlin-jvm")
      }
      withBuildFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        withKotlinJvmPlugin()
        withMavenCentral()
      }
      withFile("src/main/kotlin/Main.kt", "fun main() {}")
    }

    private val GRADLE_KMP_SINGLE_TARGET_FIXTURE = GradleTestFixtureBuilder.create("kmp-suggestion-gradle-kmp-single") { gradleVersion ->
      withSettingsFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        setProjectName("kmp-suggestion-gradle-kmp-single")
      }
      withBuildFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        withKotlinMultiplatformPlugin()
        withMavenCentral()
        withPostfix {
          code(
            """
            kotlin {
              jvm()
            }
            """.trimIndent()
          )
        }
      }
      withFile("src/commonMain/kotlin/Main.kt", "fun greet() = \"hello\"")
    }

    private val GRADLE_KMP_MULTI_TARGET_FIXTURE = GradleTestFixtureBuilder.create("kmp-suggestion-gradle-kmp-multi") { gradleVersion ->
      withSettingsFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        setProjectName("kmp-suggestion-gradle-kmp-multi")
      }
      withBuildFile(gradleVersion, gradleDsl = GradleDsl.KOTLIN) {
        withKotlinMultiplatformPlugin()
        withMavenCentral()
        withPostfix {
          code(
            """
            kotlin {
              jvm()
              js {
                browser()
              }
            }
            """.trimIndent()
          )
        }
      }
      withFile("src/commonMain/kotlin/Main.kt", "fun greet() = \"hello\"")
    }
  }
}

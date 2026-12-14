// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleDCLImportingTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  @TargetVersions("8.9+")
  // TODO: This test uses Internet repositories and is slow in CI environment.
  // references should be updated as soon as syntax is available in DCL
  fun `import basic java app project`() {
    val jvmEcosystemPluginVersion = when {
      GradleVersionUtil.isGradleAtLeast(importing.currentGradleVersion, "9.6.0") -> "0.1.62"
      GradleVersionUtil.isGradleAtLeast(importing.currentGradleVersion, "9.5.0") -> "0.1.54"
      GradleVersionUtil.isGradleAtLeast(importing.currentGradleVersion, "9.4.0") -> "0.1.50"
      else -> "0.1.21"
    }
    importing.createProjectSubFile("gradle.properties", "org.gradle.kotlin.dsl.dcl=true")
    importing.createProjectSubFile("settings.gradle.dcl", """
      pluginManagement {
          repositories {
              google()
              gradlePluginPortal()
          }
      }
      
      plugins {
          id("org.gradle.experimental.jvm-ecosystem").version("$jvmEcosystemPluginVersion")
      }
      
      rootProject.name = "test-dcl"
      """)
    importing.createProjectSubFile("build.gradle.dcl", """
      javaApplication {
          javaVersion = 17
          mainClass = "com.example.App"

          dependencies {
              implementation("com.google.guava:guava:32.1.3-jre")
          }

          testing {
              // test on 21
              testJavaVersion = 21

              dependencies {
                  implementation("org.junit.jupiter:junit-jupiter:5.12.2")
              }
          }
      }
    """.trimIndent())
    importing.createProjectSubFile("src/main/java/org/example/MyClass.java",
    """
      package com.example;
      class MyClass {}
    """.trimIndent())

    importing.createProjectSubFile("src/test/java/org/example/Test.java",
                         """
                           package com.example;
                           import org.junit.Test;
                           public class Test {}
                         """.trimIndent())
    importing.importProject()

    importing.assertModules("test-dcl", "test-dcl.main", "test-dcl.test")
    importing.assertModuleModuleDeps("test-dcl.test", "test-dcl.main")
    importing.assertModuleLibDep("test-dcl.main", "Gradle: com.google.guava:guava:32.1.3-jre")
    importing.assertModuleLibDep("test-dcl.test", "Gradle: org.junit.jupiter:junit-jupiter:5.12.2")
  }
}
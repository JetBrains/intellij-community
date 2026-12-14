// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.plugins.gradle.execution.test.runner.GradleTestRunConfigurationProducer.findAllTestsTaskToRun
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class ExternalTestsModelCompatibilityTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test simple tests finding`() {
    val buildScript = importing.createBuildScriptBuilder()
      .withJavaPlugin()
      .withJUnit4()
    importing.importProject(buildScript.generate())
    assertTestTasks(importing.createProjectSubFile("src/test/java/package/TestCase.java", "class TestCase"),
                    listOf(":test"))
  }

  @Test
  fun `test intellij tests finding new interface`() {
    val buildScript = importing.createBuildScriptBuilder()
      .withJavaPlugin()
      .withJUnit4()
      .addPrefix("""
        sourceSets {
          foo.java.srcDirs = ["foo-src", "foo-other-src"]
          foo.compileClasspath += sourceSets.test.runtimeClasspath
        }
      """.trimIndent())
      .addPrefix(
        if (importing.isGradleOlderThan("8.2")) {
          """
        task 'foo test task'(type: Test) {
          testClassesDirs = sourceSets.foo.output.classesDirs
          classpath += sourceSets.foo.runtimeClasspath
        }
        task 'super foo test task'(type: Test) {
          testClassesDirs = sourceSets.foo.output.classesDirs
          classpath += sourceSets.foo.runtimeClasspath
        }
      """.trimIndent()
        } else { """
        task 'foo test task'(type: Test) {
          testClassesDirs = sourceSets.foo.output.classesDirs
          classpath = testing.suites.test.sources.runtimeClasspath + sourceSets.foo.runtimeClasspath
        }
        task 'super foo test task'(type: Test) {
          testClassesDirs = sourceSets.foo.output.classesDirs
          classpath = testing.suites.test.sources.runtimeClasspath + sourceSets.foo.runtimeClasspath
        }
      """.trimIndent()
        })
    importing.importProject(buildScript.generate())
    assertTestTasks(importing.createProjectSubFile("foo-src/package/TestCase.java", "class TestCase"),
                    listOf(":foo test task"),
                    listOf(":super foo test task"))
    assertTestTasks(importing.createProjectSubFile("foo-other-src/package/TestCase.java", "class TestCase"),
                    listOf(":foo test task"),
                    listOf(":super foo test task"))
  }

  private fun assertTestTasks(source: VirtualFile, vararg expected: List<String>) {
    val tasks = runInEdtAndGet { findAllTestsTaskToRun(source, importing.project) }
    Assertions.assertEquals(expected.toList(), tasks)
  }
}
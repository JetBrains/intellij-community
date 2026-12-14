// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiManager
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.execution.test.runner.applyTestConfiguration
import org.jetbrains.plugins.gradle.util.createTestFilterFrom
import org.jetbrains.plugins.gradle.util.findChildByType
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
// It's sufficient to run the test against one gradle version
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class TestGradleConfigurationProducerUtilTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }

  @Test
  fun `test generation of gradle test settings`() {
    importing.createProjectSubFile("module/src/test/java/AbstractSuite.java", """
      import org.junit.Assert;
      import org.junit.Test;

      public abstract class AbstractSuite {
          protected abstract int x();

          @Test
          public void testX() {
              Assert.assertEquals(3, x());
          }
      }
    """.trimIndent())
    val aSimpleTestCaseFile = importing.createProjectSubFile("module/src/test/java/SimpleTestCase.java", """
      import org.junit.Assert;
      import org.junit.Test;

      public class SimpleTestCase extends AbstractSuite {
          @Override
          protected int x() {
              return 1;
          }
      }
    """.trimIndent())
    val aDepSimpleTestCaseFile = importing.createProjectSubFile("dep-module/src/test/java/DepSimpleTestCase.java", """
      import org.junit.Assert;
      import org.junit.Test;

      public class DepSimpleTestCase extends AbstractSuite {
          @Override
          protected int x() {
              return 1;
          }

          @Test
          public void test() {
              Assert.fail();
          }
      }
    """.trimIndent())
    val archivesBaseName = if (importing.isGradleAtLeast("9.0")) {
      "project.base.archivesName"
    } else {
      "project.archivesBaseName"
    }
    importing.createBuildFile("module") {
      withJavaPlugin()
      withJUnit4()
      addPostfix("""
        task myTestsJar(type: Jar, dependsOn: testClasses) {
            archiveBaseName = "test-${'$'}{$archivesBaseName}"
            from sourceSets.test.output
        }

        configurations {
            testArtifacts
        }

        artifacts {
            testArtifacts  myTestsJar
        }
      """.trimIndent())
    }
    importing.createBuildFile("dep-module") {
      withJavaPlugin()
      withJUnit4()
      addImplementationDependency(project(":module"))
      addImplementationDependency(project(":module", "testArtifacts"))
    }
    importing.createSettingsFile("""
      rootProject.name = 'project'
      include 'module'
      include 'dep-module'
    """.trimIndent())
    importing.importProject()
    importing.assertModules("project",
                  "project.module", "project.module.test", "project.module.main",
                  "project.dep-module", "project.dep-module.test", "project.dep-module.main")

    runReadActionAndWait {
      val psiManager = PsiManager.getInstance(importing.project)
      val aSimpleTestCasePsiFile = psiManager.findFile(aSimpleTestCaseFile)!!
      val aDepSimpleTestCasePsiFile = psiManager.findFile(aDepSimpleTestCaseFile)!!
      val aSimpleTestCase = aSimpleTestCasePsiFile.findChildByType<PsiClass>()
      val aDepSimpleTestCase = aDepSimpleTestCasePsiFile.findChildByType<PsiClass>()

      assertClassRunConfigurationSettings(
        ":module:test --tests \"SimpleTestCase\"", aSimpleTestCase)
      assertClassRunConfigurationSettings(
        ":dep-module:test --tests \"DepSimpleTestCase\"", aDepSimpleTestCase)
      assertClassRunConfigurationSettings(
        ":module:test --tests \"SimpleTestCase\" " +
        ":dep-module:test --tests \"DepSimpleTestCase\" " +
        "--continue", aSimpleTestCase, aDepSimpleTestCase)
      assertClassRunConfigurationSettings(
        ":module:test --tests \"SimpleTestCase\" " +
        ":dep-module:test --tests \"DepSimpleTestCase\" " +
        "--continue", aSimpleTestCase, aDepSimpleTestCase, aDepSimpleTestCase, aSimpleTestCase, aSimpleTestCase)
    }
  }

  private fun assertClassRunConfigurationSettings(expectedSettings: String, vararg classes: PsiClass) {
    val settings = ExternalSystemTaskExecutionSettings()
    val isApplied = settings.applyTestConfiguration(importing.getModule("project"), *classes) { createTestFilterFrom(it) }
    assertTrue(isApplied)
    assertEquals(expectedSettings, settings.toString().trim())
  }

}
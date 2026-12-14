// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.producer

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.settings.TestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class TestMethodGradleConfigurationProducerTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }
  private val importing by importingFixture
  private val producerFixture by importingFixture.gradleTestRunConfigurationProducerFixture()

  @Test
  fun `test junit parameterized tests`() {
    importing.createProjectSubFile("src/test/java/package1/T1Test.java", """
      package package1;
      import org.junit.Test;
      import org.junit.runner.RunWith;
      import org.junit.runners.Parameterized;

      import java.util.Arrays;
      import java.util.Collection;

      @RunWith(Parameterized.class)
      public class T1Test {
          @org.junit.runners.Parameterized.Parameter()
          public String param;

          @Parameterized.Parameters(name = "{0}")
          public static Collection<Object[]> data() {
              return Arrays.asList(new Object[][]{{"param1"}, {"param2"}});
          }

          @Test
          public void testFoo() {
          }
      }
    """.trimIndent())
    importing.createProjectSubFile("src/test/java/package1/T2Test.java", """
      package package1;
      import org.junit.Test;

      public class T2Test extends T1Test {
          @Test
          public void testFoo2() {
          }
      }
    """.trimIndent())

    importing.createProjectSubFile("settings.gradle", "")
    importing.importProject {
      withJavaPlugin()
      withJUnit4()
    }
    importing.assertModules("project", "project.main", "project.test")

    importing.currentExternalProjectSettings.testRunner = TestRunner.GRADLE
    producerFixture.assertTestFilter("package1.T1Test", null, ":test --tests \"package1.T1Test\"")
    producerFixture.assertTestFilter("package1.T1Test", "testFoo", ":test --tests \"package1.T1Test.testFoo[*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T1Test", "testFoo", "param1", ":test --tests \"package1.T1Test.testFoo[*param1*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T1Test", "testFoo", "param2", ":test --tests \"package1.T1Test.testFoo[*param2*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T1Test", "testFoo", "[1]", ":test --tests \"package1.T1Test.testFoo[1]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T1Test", "testFoo", "[2]", ":test --tests \"package1.T1Test.testFoo[2]\"")
    producerFixture.assertTestFilter("package1.T2Test", null, ":test --tests \"package1.T2Test\"")
    producerFixture.assertTestFilter("package1.T2Test", "testFoo2", ":test --tests \"package1.T2Test.testFoo2[*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T2Test", "testFoo2", "param1", ":test --tests \"package1.T2Test.testFoo2[*param1*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T2Test", "testFoo2", "param2", ":test --tests \"package1.T2Test.testFoo2[*param2*]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T2Test", "testFoo2", "[1]", ":test --tests \"package1.T2Test.testFoo2[1]\"")
    producerFixture.assertParameterizedLocationTestFilter("package1.T2Test", "testFoo2", "[2]", ":test --tests \"package1.T2Test.testFoo2[2]\"")
  }
}
// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.producer

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.junit2.PsiMemberParameterizedLocation
import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.execution.test.runner.AllInDirectoryGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.AllInPackageGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.PatternGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.TestClassGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.TestMethodGradleConfigurationProducer
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.settings.TestRunner
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class GradleTestRunConfigurationProducerTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }
  private val importing by importingFixture
  private val producerFixture by importingFixture.gradleTestRunConfigurationProducerFixture()

  @Test
  fun `test simple configuration`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
      """:test --tests "TestCase.test1"""",
      projectData["project"]["TestCase"]["test1"].element
    )
    producerFixture.assertConfigurationFromContext<TestClassGradleConfigurationProducer>(
      """:test --tests "TestCase"""",
      projectData["project"]["TestCase"].element
    )
    producerFixture.assertConfigurationFromContext<AllInPackageGradleConfigurationProducer>(
      """:test --tests "pkg.*"""",
      runReadActionAndWait { projectData["project"]["pkg.TestCase"].element.containingFile.containingDirectory }
    )
  }

  @Test
  fun `test pattern configuration`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """:test --tests "TestCase.test1" --tests "pkg.TestCase.test1" """ +
      """:module:test --tests "ModuleTestCase.test1" --continue""",
      projectData["project"]["TestCase"]["test1"].element,
      projectData["project"]["pkg.TestCase"]["test1"].element,
      projectData["module"]["ModuleTestCase"]["test1"].element
    )
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """:test --tests "TestCase" --tests "pkg.TestCase" """ +
      """:module:test --tests "ModuleTestCase" --continue""",
      projectData["project"]["TestCase"].element,
      projectData["project"]["pkg.TestCase"].element,
      projectData["module"]["ModuleTestCase"].element
    )
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """:test --tests "TestCase.test1" --tests "pkg.TestCase.test1" """ +
      """:module:test --tests "ModuleTestCase" --continue""",
      projectData["project"]["TestCase"]["test1"].element,
      projectData["project"]["pkg.TestCase"]["test1"].element,
      projectData["module"]["ModuleTestCase"].element
    )
  }

  @Test
  fun `test configuration producer properly matches configuration with context`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    runReadActionAndWait {
      val locations = listOf(projectData["project"]["TestCase"]["test1"].element,
                             projectData["project"]["TestCase"].element,
                             projectData["project"]["pkg.TestCase"].element.containingFile.containingDirectory,
                             projectData["project"]["TestCase"]["test2"].element)

      val contexts = locations.map { producerFixture.getContextByLocation(it) } // with duplicate locations
      val cfgFromCtx = contexts.map { producerFixture.getConfigurationFromContext(it) }
      val configurations = cfgFromCtx.map { it.configuration as GradleRunConfiguration }
      val methodProd = producerFixture.getConfigurationProducer<TestMethodGradleConfigurationProducer>()
      val classProd = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
      val packageProd = producerFixture.getConfigurationProducer<AllInPackageGradleConfigurationProducer>()
      val directoryProd = producerFixture.getConfigurationProducer<AllInDirectoryGradleConfigurationProducer>()

      for ((j, configuration) in configurations.withIndex()) {
        for ((k, context) in contexts.withIndex()) {
          val cfgMatchesContext = j == k
          when (context.psiLocation) {
            is PsiMethod -> assertEquals(cfgMatchesContext, methodProd.isConfigurationFromContext(configuration, context))
            is PsiClass -> assertEquals(cfgMatchesContext, classProd.isConfigurationFromContext(configuration, context))
            is PsiDirectory -> assertEquals(cfgMatchesContext, packageProd.isConfigurationFromContext(configuration, context))
          }
        }
      }

      val context = producerFixture.getContextByLocation(*locations.toTypedArray<PsiElement>())
      assertFalse(packageProd.isConfigurationFromContext(configurations[2], context))
      assertFalse(directoryProd.isConfigurationFromContext(configurations[2], context))
    }
  }

  @Test
  fun `test configuration escaping`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
      """':my module:test' --tests "MyModuleTestCase.test1"""",
      projectData["my module"]["MyModuleTestCase"]["test1"].element
    )
    producerFixture.assertConfigurationFromContext<TestClassGradleConfigurationProducer>(
      """':my module:test' --tests "MyModuleTestCase"""",
      projectData["my module"]["MyModuleTestCase"].element
    )
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """':my module:test' --tests "MyModuleTestCase.test1" --tests "MyModuleTestCase.test2"""",
      projectData["my module"]["MyModuleTestCase"]["test1"].element,
      projectData["my module"]["MyModuleTestCase"]["test2"].element
    )
    producerFixture.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
      """:test --tests "GroovyTestCase.Don\'t use single quo\*tes"""",
      projectData["project"]["GroovyTestCase"]["""Don\'t use single quo\"tes"""].element
    )
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """:test --tests "GroovyTestCase.Don\'t use single quo\*tes" --tests "GroovyTestCase.test2"""",
      projectData["project"]["GroovyTestCase"]["""Don\'t use single quo\"tes"""].element,
      projectData["project"]["GroovyTestCase"]["test2"].element
    )
  }

  @Test
  fun `test configuration different tasks in single module`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
      """:test --tests "TestCase" :autoTest --tests "AutomationTestCase" --continue""",
      projectData["project"]["TestCase"].element,
      projectData["project"]["AutomationTestCase"].element,
      testTasksFilter = { it in setOf("test", "autoTest") }
    )
  }

  @Test
  fun `test configuration tests for directory`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:autoTest :automationTest :test --continue""",
      projectData["project"].root
    )
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:test""",
      with(producerFixture) { projectData["project"].root.subDirectory("src") }
    )
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:test""",
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test") }
    )
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:test""",
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test", "java") }
    )
    producerFixture.assertConfigurationFromContext<AllInPackageGradleConfigurationProducer>(
      """:test --tests "pkg.*"""",
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test", "java", "pkg") }
    )
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:autoTest :automationTest --continue""",
      with(producerFixture) { projectData["project"].root.subDirectory("automation") }
    )
    producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
      """:module:test""",
      projectData["module"].root
    )
  }

  @Test
  fun `test existing configuration lookup for a module-less directory context does not fail`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    runReadActionAndWait {
      val directory = projectData["project"].root
      // Reproduces IDEA-384446: producers such as the JS/Node test-run producers build a
      // ConfigurationContext from a project and a directory location, but without a module in the
      // data context (see JsTestsRunConfigurationProducerTest). The existing-configuration lookup
      // must tolerate the missing module instead of throwing a NullPointerException.
      val dataContext = SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, importing.project)
        .add(Location.DATA_KEY, PsiLocation.fromPsiElement<PsiElement>(directory))
        .build()
      val context = ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN)
      assertNull(context.module, "The reproduction requires a context without a module")
      // The base producer is instantiated directly on purpose: the registry may return a Kotlin-MPP
      // subclass that guards against a null module itself, which would hide the regression in the
      // base producer named by the IDEA-384446 stack trace.
      val producer = AllInDirectoryGradleConfigurationProducer()
      assertNull(producer.findExistingConfiguration(context))
    }
  }

  @Test
  fun `test producer choosing per run`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    importing.currentExternalProjectSettings.testRunner = TestRunner.CHOOSE_PER_TEST
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertProducersFromContext(
      projectData["project"].root,
      "AllInPackageConfigurationProducer",
      "AllInDirectoryGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      with(producerFixture) { projectData["project"].root.subDirectory("src") },
      "AllInDirectoryGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test") },
      "AllInDirectoryGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test", "java") },
      "AbstractAllInDirectoryConfigurationProducer",
      "AllInDirectoryGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      with(producerFixture) { projectData["project"].root.subDirectory("src", "test", "java", "pkg") },
      "AbstractAllInDirectoryConfigurationProducer",
      "AllInPackageGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      with(producerFixture) { projectData["project"].root.subDirectory("automation") },
      "AbstractAllInDirectoryConfigurationProducer",
      "AllInDirectoryGradleConfigurationProducer"
    )
    producerFixture.assertProducersFromContext(
      projectData["module"].root,
      "AllInPackageConfigurationProducer",
      "AllInDirectoryGradleConfigurationProducer"
    )
  }

  @Test
  fun `test execution action children`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertGutterRunActionsSize(projectData["project"]["TestCase"].element, 0)
    producerFixture.assertGutterRunActionsSize(projectData["project"]["TestCase"]["test1"].element, 0)
    producerFixture.assertGutterRunActionsSize(projectData["project"]["org.example.TestCaseWithMain"].element, 0)
    producerFixture.assertGutterRunActionsSize(projectData["project"]["org.example.TestCaseWithMain"]["test2"].element, 0)
  }

  @Test
  fun `test execution action children in choose per test mode`() {
    importing.currentExternalProjectSettings.testRunner = TestRunner.CHOOSE_PER_TEST
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertGutterRunActionsSize(projectData["project"]["TestCase"].element, 2)
    producerFixture.assertGutterRunActionsSize(projectData["project"]["TestCase"]["test1"].element, 2)
    //producerFixture.assertGutterRunActionsSize(projectData["project"]["org.example.TestCaseWithMain"].element, 2)
    producerFixture.assertGutterRunActionsSize(projectData["project"]["org.example.TestCaseWithMain"]["test2"].element, 2)
  }

  @Test
  fun `test configuration with one of multiple test tasks reuses edited configuration`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    val testClass = projectData["project"]["AutomationTestCase"].element
    val existingTaskConfiguration = producerFixture.createAndAddRunConfiguration(""":automationTest --tests "AutomationTestCase"""")
    existingTaskConfiguration.name = "Custom automation tests"
    existingTaskConfiguration.settings.scriptParameters = "-Dfoo=bar"

    runReadActionAndWait {
      val context = producerFixture.getContextByLocation(testClass)
      val producer = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
      with(producerFixture) { producer.setTestTasksChooser { it == "automationTest" } }
      assertNull(producer.findExistingConfiguration(context))

      val configurationFromContext = producerFixture.getConfigurationFromContext(context)
      val configuration = configurationFromContext.configuration as GradleRunConfiguration
      assertNotSame(existingTaskConfiguration, configuration)
      assertEquals("AutomationTestCase", configuration.name)
      producer.onFirstRun(configurationFromContext, context) {}
      assertSame(existingTaskConfiguration, configurationFromContext.configuration)
      assertEquals("Custom automation tests", configurationFromContext.configuration.name)
      assertEquals("-Dfoo=bar", existingTaskConfiguration.settings.scriptParameters)
    }
  }

  @Test
  fun `test configuration uses selected task first`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()

    runReadActionAndWait {
      val nonDefaultContext = producerFixture.getContextByLocation(with(producerFixture) { projectData["project"].root.subDirectory("automation") })
      val nonDefaultConfiguration = producerFixture.getConfigurationFromContext(nonDefaultContext)
      val producer = nonDefaultConfiguration.configurationProducer as AllInDirectoryGradleConfigurationProducer
      assertEquals("Tests in 'project'", nonDefaultConfiguration.configuration.name)
      with(producerFixture) { producer.setTestTasksChooser { it == "automationTest" } }
      producer.onFirstRun(nonDefaultConfiguration, nonDefaultContext) {}
      assertEquals("automationTest in [:]", nonDefaultConfiguration.configuration.name)

      val testClass = projectData["project"]["AutomationTestCase"]
      val classContext = producerFixture.getContextByLocation(testClass.element)
      val classConfiguration = producerFixture.getConfigurationFromContext(classContext)
      val classProducer = classConfiguration.configurationProducer as TestClassGradleConfigurationProducer
      with(producerFixture) { classProducer.setTestTasksChooser { it == "automationTest" } }
      classProducer.onFirstRun(classConfiguration, classContext) {}
      assertEquals("automationTest for AutomationTestCase", classConfiguration.configuration.name)

      val methodContext = producerFixture.getContextByLocation(testClass["test1"].element)
      val methodConfiguration = producerFixture.getConfigurationFromContext(methodContext)
      val methodProducer = methodConfiguration.configurationProducer as TestMethodGradleConfigurationProducer
      with(producerFixture) { methodProducer.setTestTasksChooser { it == "automationTest" } }
      methodProducer.onFirstRun(methodConfiguration, methodContext) {}
      assertEquals("automationTest for AutomationTestCase.test1", methodConfiguration.configuration.name)

      val patternContext = producerFixture.getContextByLocation(testClass["test1"].element, testClass["test2"].element)
      val patternConfiguration = producerFixture.getConfigurationFromContext(patternContext)
      val patternProducer = patternConfiguration.configurationProducer as PatternGradleConfigurationProducer
      with(producerFixture) { patternProducer.setTestTasksChooser { it == "automationTest" } }
      patternProducer.onFirstRun(patternConfiguration, patternContext) {}
      assertEquals("automationTest for AutomationTestCase.test1 and 1 more", patternConfiguration.configuration.name)

      val defaultContext = producerFixture.getContextByLocation(with(producerFixture) { projectData["project"].root.subDirectory("src", "test") })
      val defaultConfiguration = producerFixture.getConfigurationFromContext(defaultContext)
      val defaultProducer = defaultConfiguration.configurationProducer as AllInDirectoryGradleConfigurationProducer
      with(producerFixture) { defaultProducer.setTestTasksChooser { it == "test" } }
      defaultProducer.onFirstRun(defaultConfiguration, defaultContext) {}
      assertEquals("Tests in 'project'", defaultConfiguration.configuration.name)
    }
  }

  @Test
  fun `test pattern configuration reuses edited configuration after task selection`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    val testClass = projectData["project"]["AutomationTestCase"]
    val existingTaskConfiguration = producerFixture.createAndAddRunConfiguration(
      """:automationTest --tests "AutomationTestCase.test1" --tests "AutomationTestCase.test2""""
    )
    existingTaskConfiguration.name = "Custom automation tests"
    existingTaskConfiguration.settings.scriptParameters = "-Dfoo=bar"

    runReadActionAndWait {
      val context = producerFixture.getContextByLocation(testClass["test1"].element, testClass["test2"].element)
      val producer = producerFixture.getConfigurationProducer<PatternGradleConfigurationProducer>()
      with(producerFixture) { producer.setTestTasksChooser { it == "automationTest" } }

      val configurationFromContext = producerFixture.getConfigurationFromContext(context)
      assertNotSame(existingTaskConfiguration, configurationFromContext.configuration)
      producer.onFirstRun(configurationFromContext, context) {}

      assertSame(existingTaskConfiguration, configurationFromContext.configuration)
      assertEquals("Custom automation tests", configurationFromContext.configuration.name)
      assertEquals("-Dfoo=bar", existingTaskConfiguration.settings.scriptParameters)
    }
  }

  @Test
  fun `test configuration with multiple selected test tasks does not reuse a partial configuration`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    val testClass = projectData["project"]["AutomationTestCase"].element
    val partialConfiguration = producerFixture.createAndAddRunConfiguration(""":automationTest --tests "AutomationTestCase"""")

    runReadActionAndWait {
      val context = producerFixture.getContextByLocation(testClass)
      val producer = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
      with(producerFixture) { producer.setTestTasksChooser { true } }

      val configurationFromContext = producerFixture.getConfigurationFromContext(context)
      producer.onFirstRun(configurationFromContext, context) {}

      assertNotSame(partialConfiguration, configurationFromContext.configuration)
      val configuration = configurationFromContext.configuration as GradleRunConfiguration
      assertThat(configuration.settings.taskNames).contains(":autoTest", ":automationTest")
      assertEquals("--continue", configuration.settings.scriptParameters)
      assertEquals("autoTest and 1 more for AutomationTestCase", configuration.name)
    }
  }


  @Test
  fun `test existing configuration is not renamed by a producer that selects test tasks itself`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    val testClass = projectData["project"]["AutomationTestCase"].element
    val existingConfiguration = producerFixture.createAndAddRunConfiguration(""":automationTest --tests "AutomationTestCase"""")
    existingConfiguration.name = "Custom automation tests"

    runReadActionAndWait {
      val context = producerFixture.getContextByLocation(testClass)
      val producer = SelfManagedTestTasksClassGradleConfigurationProducer()

      // This is what the gutter and the Run action do on every update, without running anything.
      val configurationFromContext = requireNotNull(producer.findOrCreateConfigurationFromContext(context))

      assertSame(existingConfiguration, configurationFromContext.configuration)
      assertEquals("Custom automation tests", existingConfiguration.name)
    }
  }

  @Test
  fun `test producer does not reuse a configuration it does not recognize`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
    val projectData = producerFixture.generateAndImportTemplateProject()
    val testClass = projectData["project"]["TestCase"].element
    // The same tasks and arguments the producer generates, but without the producer's own marker.
    val foreignConfiguration = producerFixture.createAndAddRunConfiguration(""":test --tests "TestCase"""")

    runReadActionAndWait {
      val context = producerFixture.getContextByLocation(testClass)
      val producer = MarkedTestClassGradleConfigurationProducer()
      // A single test task, so nothing is deferred and the plain existing configuration lookup applies.
      // It rejects the foreign configuration, because the producer does not recognize it.
      assertNull(producer.findExistingConfiguration(context))

      val configurationFromContext = requireNotNull(producer.createConfigurationFromContext(context))
      val createdConfiguration = configurationFromContext.configuration as GradleRunConfiguration
      assertTrue(createdConfiguration.getUserData<Boolean>(MarkedTestClassGradleConfigurationProducer.MARKER) == true)

      producer.onFirstRun(configurationFromContext, context) {}

      // Matching task tokens alone must not be enough to substitute the foreign configuration,
      // otherwise the run silently loses the producer's own configuration data.
      assertNotSame(foreignConfiguration, configurationFromContext.configuration)
      val runConfiguration = configurationFromContext.configuration as GradleRunConfiguration
      assertTrue(runConfiguration.getUserData<Boolean>(MarkedTestClassGradleConfigurationProducer.MARKER) == true)
    }
  }

  @Test
  fun `test multiple selected abstract tests`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    runReadActionAndWait {
      val producer = producerFixture.getConfigurationProducer<PatternGradleConfigurationProducer>()
      val testClass = projectData["project"]["TestCase"].element
      val abstractTestClass = projectData["project"]["org.example.AbstractTestCase"].element
      val abstractTestMethod = projectData["project"]["org.example.AbstractTestCase"]["test"].element
      val templateConfiguration = with(producerFixture) { producer.createTemplateConfiguration() }
      producerFixture.getContextByLocation(testClass, abstractTestClass).let {
        assertTrue(producer.setupConfigurationFromContext(templateConfiguration, it, Ref(it.psiLocation)))
      }
      producerFixture.getContextByLocation(abstractTestClass, abstractTestMethod).let {
        assertFalse(producer.setupConfigurationFromContext(templateConfiguration, it, Ref(it.psiLocation)))
      }
      producerFixture.getContextByLocation(abstractTestClass, abstractTestClass).let {
        assertFalse(producer.setupConfigurationFromContext(templateConfiguration, it, Ref(it.psiLocation)))
      }
      producerFixture.getContextByLocation(abstractTestMethod, abstractTestMethod).let {
        assertFalse(producer.setupConfigurationFromContext(templateConfiguration, it, Ref(it.psiLocation)))
      }
    }
  }

  @Test
  fun `test template-defined arguments are kept`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.withTemplateScriptParameters("-DmyKey=myVal --debug") {
      producerFixture.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
        """:test --tests "TestCase.test1" -DmyKey=myVal --debug""",
        projectData["project"]["TestCase"]["test1"].element
      )
      producerFixture.assertConfigurationFromContext<TestClassGradleConfigurationProducer>(
        """:test --tests "TestCase" -DmyKey=myVal --debug""",
        projectData["project"]["TestCase"].element
      )
      producerFixture.assertConfigurationFromContext<AllInPackageGradleConfigurationProducer>(
        """:test --tests "pkg.*" -DmyKey=myVal --debug""",
        runReadActionAndWait { projectData["project"]["pkg.TestCase"].element.containingFile.containingDirectory }
      )
    }
  }

  @Test
  fun `test template-defined arguments are kept when several test tasks are executed`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.withTemplateScriptParameters("-DmyKey=myVal --debug") {
      producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
        """:autoTest :automationTest :test -DmyKey=myVal --debug --continue""",
        projectData["project"].root
      )
      producerFixture.assertConfigurationFromContext<PatternGradleConfigurationProducer>(
        """:test --tests "TestCase.test1" --tests "pkg.TestCase.test1" """ +
        """:module:test --tests "ModuleTestCase.test1" -DmyKey=myVal --debug --continue""",
        projectData["project"]["TestCase"]["test1"].element,
        projectData["project"]["pkg.TestCase"]["test1"].element,
        projectData["module"]["ModuleTestCase"]["test1"].element
      )
    }
  }

  @Test
  fun `test template-defined continue argument is not duplicated`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.withTemplateScriptParameters("--continue") {
      producerFixture.assertConfigurationFromContext<AllInDirectoryGradleConfigurationProducer>(
        """:autoTest :automationTest :test --continue""",
        projectData["project"].root
      )
      producerFixture.assertConfigurationFromContext<TestClassGradleConfigurationProducer>(
        """:test --tests "TestCase" --continue""",
        projectData["project"]["TestCase"].element
      )
    }
  }

  @Test
  fun `test configuration from concrete class with inherited test`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
      """:test --tests "TestCase.test"""", {ConfigurationContext.createEmptyContextForLocation(
      PsiMemberParameterizedLocation(importing.project, projectData["project"]["org.example.AbstractTestCase"]["test"].element,
                                     projectData["project"]["TestCase"].element, "")
      )}
    )
  }

  @Test
  fun `test run configuration command line partition`() {
    producerFixture.createAndAddRunConfiguration("task1 task2").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("task1", "task2")
      assertThat(settings.scriptParameters).isNullOrEmpty()
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("task1 task2 --debug").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("task1", "task2")
      assertEquals(settings.scriptParameters, "--debug")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("task1 task2 --info").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("task1", "task2")
      assertEquals(settings.scriptParameters, "--info")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("--info -PmyKey=myVal -DmyKey=myVal").apply {
      assertThat(settings.taskNames).isEmpty()
      assertEquals(settings.scriptParameters, "--info -PmyKey=myVal -DmyKey=myVal")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("my-Doc -DmyKey=myVal", vmOptions = "-ea -lorem").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("my-Doc")
      assertEquals(settings.scriptParameters, "-DmyKey=myVal")
      assertEquals(settings.vmOptions, "-ea -lorem")
    }
    producerFixture.createAndAddRunConfiguration("""test1 --tests Test test2 --tests="My test --debug" --continue --info""").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("test1", "--tests", "Test", "test2", """--tests="My test --debug"""")
      assertEquals(settings.scriptParameters, "--continue --info")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("--info task --ipsum --stacktrace --'dolor sit amet'").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("task", "--ipsum", "--'dolor sit amet'")
      assertEquals(settings.scriptParameters, "--info --stacktrace")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
    producerFixture.createAndAddRunConfiguration("build -x test").apply {
      assertThat(settings.taskNames).containsExactlyInAnyOrder("build")
      assertEquals(settings.scriptParameters, "-x test")
      assertThat(settings.vmOptions).isNullOrEmpty()
    }
  }

  @Test
  fun `test reusing configuration with options`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    val projectElement = projectData["project"].root
    producerFixture.createAndAddRunConfiguration("build test --info -PmyKey=myVal -DmyKey=myVal")
    producerFixture.createAndAddRunConfiguration("build --info -PmyKey=myVal -DmyKey=myVal")
    producerFixture.createAndAddRunConfiguration("test --debug -PmyKey=myVal -DmyKey=myVal")
    producerFixture.assertConfigurationForTask("build --info -PmyKey=myVal -DmyKey=myVal", "build", projectElement)
    producerFixture.assertConfigurationForTask("test --debug -PmyKey=myVal -DmyKey=myVal", "test", projectElement)
  }

  @Test
  fun `test configurations are not from context`() {
    val projectData = producerFixture.generateAndImportTemplateProject()
    producerFixture.createAndAddRunConfiguration("""build :test --tests "TestCase"""").let { configuration ->
      runReadActionAndWait {
        val context = producerFixture.getContextByLocation(projectData["project"]["TestCase"].element)
        val producer = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
        assertFalse(producer.isConfigurationFromContext(configuration, context))
      }
    }
    producerFixture.createAndAddRunConfiguration("""a b c d e f :test --tests "TestCase"""").let { configuration ->
      runReadActionAndWait {
        val context = producerFixture.getContextByLocation(projectData["project"]["TestCase"].element)
        val producer = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
        assertFalse(producer.isConfigurationFromContext(configuration, context))
      }
    }
    producerFixture.createAndAddRunConfiguration("""build :test --tests "TestCase.test1"""").let { configuration ->
      runReadActionAndWait {
        val context = producerFixture.getContextByLocation(projectData["project"]["TestCase"]["test1"].element)
        val producer = producerFixture.getConfigurationProducer<TestMethodGradleConfigurationProducer>()
        assertFalse(producer.isConfigurationFromContext(configuration, context))
      }
    }
    producerFixture.createAndAddRunConfiguration("""a b c d e f :test --tests "TestCase.test1"""").let { configuration ->
      runReadActionAndWait {
        val context = producerFixture.getContextByLocation(projectData["project"]["TestCase"]["test1"].element)
        val producer = producerFixture.getConfigurationProducer<TestMethodGradleConfigurationProducer>()
        assertFalse(producer.isConfigurationFromContext(configuration, context))
      }
    }
  }

  @Test
  fun `test configurations not from context do not force test run`() {
    producerFixture.generateAndImportTemplateProject()
    producerFixture.createAndAddRunConfiguration("test verify").let { configuration ->
      assertFalse(configuration.isRunAsTest)
    }
  }

  @Test
  fun `test cannot create configurationFromContext when no test sources are available`() {
    val projectData = producerFixture.generateAndImportTemplateProject()

    importing.createProjectSubFile("src/java/org/example/application/ExampleMain.java", """
      package org.example.application;
      public class ExampleMain {
        public static void main(String[] args) {}
      }
    """.trimIndent())

    runReadActionAndWait {
      val contextFromMain = producerFixture.getContextByLocation(with(producerFixture) { projectData["project"].root.subDirectory("src", "java") })
      // Verify that there is no configurationFromContext available when checking from /src/java/ directory and this is because
      // there are no test sources under /src/java.
      val fromMainContext = contextFromMain.configurationsFromContext?.firstOrNull()
      assertTrue(fromMainContext == null)

      val contextFromTest = producerFixture.getContextByLocation(with(producerFixture) { projectData["project"].root.subDirectory("src", "test") })
      // Verify that there is a configurationFromContext available when checking from /src/test/ as it contains test sources.
      val fromTestContext = contextFromTest.configurationsFromContext?.firstOrNull()
      assertTrue(fromTestContext != null)
    }
  }

  @Test
  fun `test class and method producers require different contexts`() {
    val projectData = producerFixture.generateAndImportTemplateProject()

    runReadActionAndWait {
      val classContext = producerFixture.getContextByLocation(projectData["project"]["TestCase"].element)
      val methodContext = producerFixture.getContextByLocation(projectData["project"]["TestCase"]["test1"].element)

      val classConfigProducer = producerFixture.getConfigurationProducer<TestClassGradleConfigurationProducer>()
      val methodConfigProducer = producerFixture.getConfigurationProducer<TestMethodGradleConfigurationProducer>()

      val classConfiguration = classConfigProducer.createConfigurationFromContext(classContext)?.configuration as GradleRunConfiguration
      val methodConfiguration = methodConfigProducer.createConfigurationFromContext(methodContext)?.configuration as GradleRunConfiguration

      assertTrue(classConfigProducer.isConfigurationFromContext(classConfiguration, classContext))
      assertTrue(methodConfigProducer.isConfigurationFromContext(methodConfiguration, methodContext))

      assertNull(classConfigProducer.createConfigurationFromContext(methodContext))
      assertNull(methodConfigProducer.createConfigurationFromContext(classContext))

      assertFalse(classConfigProducer.isConfigurationFromContext(classConfiguration, methodContext))
      assertFalse(methodConfigProducer.isConfigurationFromContext(methodConfiguration, classContext))
    }
  }


  /**
   * Mimics the Kotlin multiplatform producers, which run their own test task chooser in [onFirstRun]
   * and therefore keep the base existing-configuration lookup enabled.
   */
  private class SelfManagedTestTasksClassGradleConfigurationProducer : TestClassGradleConfigurationProducer() {
    override fun usesBaseTestTasksChooser(): Boolean = false
  }

  /**
   * Mimics the Android screenshot test producers, whose configurations are identified by their own
   * transient data rather than by the task tokens alone.
   */
  private class MarkedTestClassGradleConfigurationProducer : TestClassGradleConfigurationProducer() {

    override fun doSetupConfigurationFromContext(
      configuration: GradleRunConfiguration,
      context: ConfigurationContext,
      sourceElement: Ref<PsiElement>,
    ): Boolean {
      val configured = super.doSetupConfigurationFromContext(configuration, context, sourceElement)
      if (configured) {
        configuration.putUserData<Boolean>(MARKER, true)
      }
      return configured
    }

    override fun doIsConfigurationFromContext(
      configuration: GradleRunConfiguration,
      context: ConfigurationContext,
    ): Boolean = configuration.getUserData<Boolean>(MARKER) == true && super.doIsConfigurationFromContext(configuration, context)

    companion object {
      val MARKER: Key<Boolean> = Key.create("GradleTestRunConfigurationProducerTest.marker")
    }
  }
}

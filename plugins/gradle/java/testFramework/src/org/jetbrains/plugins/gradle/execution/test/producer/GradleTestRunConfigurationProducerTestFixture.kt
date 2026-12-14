// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleTestRunConfigurationProducerFixtures")

package org.jetbrains.plugins.gradle.execution.test.producer

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.ConfigurationFromContextImpl
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.junit2.PsiMemberParameterizedLocation
import com.intellij.execution.lineMarker.ExecutorAction
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.action.ExternalSystemActionUtil
import com.intellij.openapi.externalSystem.model.task.TaskData
import com.intellij.openapi.externalSystem.service.execution.AbstractExternalSystemRunConfigurationProducer
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemTaskLocation
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.impl.PsiClassImplUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.MapDataContext
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testIntegration.TestRunLineMarkerProvider
import com.intellij.util.LocalTimeCounter
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.execution.GradleRunConfigurationProducerTestFixture
import org.jetbrains.plugins.gradle.execution.test.runner.GradleTestRunConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.TestName
import org.jetbrains.plugins.gradle.execution.test.runner.TestTasksChooser
import org.jetbrains.plugins.gradle.service.execution.GradleExternalTaskConfigurationType
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.findChildByType
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.util.function.Function

/**
 * Adds the helpers of the JUnit 4 `GradleTestRunConfigurationProducerTestCase` and `TestMethodGradleConfigurationProducerTestCase`.
 * These bases had no setup of their own.
 * They ran on [GradleImportingTestFixture.BASE_GRADLE_VERSION] only, without the version check:
 * `@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)` and
 * [com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions.NO_VERSION_CHECK].
 */
@TestOnly
@JvmOverloads
fun TestFixture<GradleImportingTestFixture>.gradleTestRunConfigurationProducerFixture(
  testClassFinder: Function<PsiFile, PsiClass> = Function { it.findChildByType<PsiClass>() },
): TestFixture<GradleTestRunConfigurationProducerTestFixture> =
  testFixture("gradleTestRunConfigurationProducerFixture") {
    val importing = this@gradleTestRunConfigurationProducerFixture.init()
    initialized(GradleTestRunConfigurationProducerTestFixture(importing, testClassFinder)) { }
  }

/**
 * Replaces the members of `GradleTestRunConfigurationProducerTestCase` and `TestMethodGradleConfigurationProducerTestCase`.
 * It also has the members of `GradleRunConfigurationProducerTestCase`.
 *
 * [testClassFinder] finds the test class in a file for [extractClassData].
 * It replaces an override of `extractClassData`, for example a Kotlin light class.
 */
class GradleTestRunConfigurationProducerTestFixture internal constructor(
  importing: GradleImportingTestFixture,
  private val testClassFinder: Function<PsiFile, PsiClass>,
) : GradleRunConfigurationProducerTestFixture(importing) {

  private val project: Project get() = importing.project

  private fun getGutterTestRunActionsByLocation(element: PsiNameIdentifierOwner): Array<AnAction> = runReadActionAndWait {
    val identifier = element.identifyingElement!!
    val info = TestRunLineMarkerProvider().getInfo(identifier)!!
    val runAction = info.actions.first() as ExecutorAction
    val context = getContextByLocation(element)
    runAction.getChildren(TestActionEvent.createTestEvent(context.dataContext))
  }

  fun assertGutterRunActionsSize(element: PsiNameIdentifierOwner, expectedSize: Int) {
    val actions = getGutterTestRunActionsByLocation(element)
    assertEquals(expectedSize, actions.size)
  }

  inline fun <reified P : GradleTestRunConfigurationProducer> getConfigurationProducer(): P {
    return RunConfigurationProducer.getInstance(P::class.java)
  }

  fun assertProducersFromContext(element: PsiElement, vararg expectedProducerTypes: String): Unit = runReadActionAndWait {
    val context = getContextByLocation(element)
    val actualProducerTypes = context.configurationsFromContext!!
      .map { it as ConfigurationFromContextImpl }
      .map { it.configurationProducer }
      .map { it::class.java.simpleName }
    // The check of UsefulTestCase.assertContainsElements
    val missing = expectedProducerTypes.filter { it !in actualProducerTypes }
    assertTrue(missing.isEmpty()) { "Expected $missing in $actualProducerTypes" }
  }

  inline fun <reified P : GradleTestRunConfigurationProducer> assertConfigurationFromContext(
    expectedSettings: String,
    vararg elements: PsiElement,
    noinline testTasksFilter: (TestName) -> Boolean = { true },
  ) {
    verifyRunConfigurationProducer<P>(expectedSettings, *elements) {
      setTestTasksChooser(testTasksFilter)
    }
  }

  inline fun <reified P : GradleTestRunConfigurationProducer> assertConfigurationFromContext(
    expectedSettings: String,
    noinline context: () -> ConfigurationContext,
    noinline testTasksFilter: (TestName) -> Boolean = { true },
  ) {
    verifyRunConfigurationProducer<P>(expectedSettings, context) {
      setTestTasksChooser(testTasksFilter)
    }
  }

  fun assertConfigurationForTask(expectedSettings: String, taskName: String, element: PsiElement): Unit = runReadActionAndWait {
    val taskData = TaskData(GradleConstants.SYSTEM_ID, taskName, importing.projectPath, null)
    val taskInfo = ExternalSystemActionUtil.buildTaskInfo(taskData)
    val taskLocation = ExternalSystemTaskLocation(project, element, taskInfo)
    val context = ConfigurationContext.createEmptyContextForLocation(taskLocation)
    val configurationFromContext = getConfigurationFromContext(context)
    assertInstanceOf(AbstractExternalSystemRunConfigurationProducer::class.java, configurationFromContext.configurationProducer)
    val runConfiguration = configurationFromContext.configuration as GradleRunConfiguration
    assertEquals(expectedSettings, runConfiguration.settings.toString())
  }

  fun GradleTestRunConfigurationProducer.setTestTasksChooser(testTasksFilter: (TestName) -> Boolean) {
    setTestTasksChooser(object : TestTasksChooser() {
      override fun <T> chooseTestTasks(
        project: Project,
        context: DataContext,
        testTasks: Map<TestName, T>,
        consumer: (List<T>) -> Unit,
      ) {
        consumer(testTasks.filterKeys(testTasksFilter).values.toList())
      }
    })
  }

  fun GradleTestRunConfigurationProducer.createTemplateConfiguration(): GradleRunConfiguration {
    return configurationFactory.createTemplateConfiguration(project) as GradleRunConfiguration
  }

  /**
   * Runs [action] with [scriptParameters] defined in the Gradle run configuration template.
   */
  fun <R> withTemplateScriptParameters(scriptParameters: String, action: () -> R): R {
    val factory = GradleExternalTaskConfigurationType.getInstance().factory
    val template = RunManager.getInstance(project).getConfigurationTemplate(factory).configuration as GradleRunConfiguration
    val originalScriptParameters = template.settings.scriptParameters
    template.settings.scriptParameters = scriptParameters
    try {
      return action()
    }
    finally {
      template.settings.scriptParameters = originalScriptParameters
    }
  }

  @JvmOverloads
  fun createAndAddRunConfiguration(commandLine: String, vmOptions: String? = null): GradleRunConfiguration {
    val runManager = RunManager.getInstance(project)
    val name = "configuration (${LocalTimeCounter.currentTime()})"
    val configuration = runManager.createConfiguration(name, GradleExternalTaskConfigurationType::class.java)
    val runConfiguration = configuration.configuration as GradleRunConfiguration
    runConfiguration.settings.externalProjectPath = importing.projectPath
    runConfiguration.rawCommandLine = commandLine
    if (vmOptions != null) {
      runConfiguration.settings.vmOptions = vmOptions
    }
    runManager.addConfiguration(configuration)
    runManager.selectedConfiguration = configuration
    return runConfiguration
  }

  fun generateAndImportTemplateProject(): ProjectData {
    val testCaseFile = importing.createProjectSubFile("src/test/java/TestCase.java", """
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class TestCase extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    val testCaseWithMainFile = importing.createProjectSubFile("src/test/java/org/example/TestCaseWithMain.java", """
      package org.example;
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class TestCaseWithMain extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
        public static void main(String[] args) {}
      }
    """.trimIndent())
    val packageTestCaseFile = importing.createProjectSubFile("src/test/java/pkg/TestCase.java", """
      package pkg;
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class TestCase extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    val automationTestCaseFile = importing.createProjectSubFile("automation/AutomationTestCase.java", """
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class AutomationTestCase extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    val abstractTestCaseFile = importing.createProjectSubFile("src/test/java/org/example/AbstractTestCase.java", """
      package org.example;
      import org.junit.Test;
      public abstract class AbstractTestCase {
        @Test public void test() {}
      }
    """.trimIndent())
    val moduleTestCaseFile = importing.createProjectSubFile("module/src/test/java/ModuleTestCase.java", """
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class ModuleTestCase extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    val groovyTestCaseFile = importing.createProjectSubFile("src/test/groovy/GroovyTestCase.groovy", """
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class GroovyTestCase extends AbstractTestCase {
        @Test public void 'Don\\\'t use single quo\\"tes'() {}
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    val myModuleTestCaseFile = importing.createProjectSubFile("my module/src/test/groovy/MyModuleTestCase.groovy", """
      import org.junit.Test;
      import org.example.AbstractTestCase;
      public class MyModuleTestCase extends AbstractTestCase {
        @Test public void test1() {}
        @Test public void test2() {}
        @Test public void test3() {}
      }
    """.trimIndent())
    importing.createSettingsFile {
      setProjectName("project")
      include("module")
      include("my module")
    }
    importing.createBuildFile {
      withJavaPlugin()
      withIdeaPlugin()
      withJUnit4()
      withGroovyPlugin()
      withPrefix {
        call("sourceSets") {
          code("automation.java.srcDirs += 'automation'")
          code("automation.runtimeClasspath += sourceSets.test.runtimeClasspath")
          code("automation.compileClasspath += sourceSets.test.compileClasspath")
        }
      }
      addImplementationDependency(project(":", "tests"), "automation")
      withTask("autoTest", "Test") {
        code("classpath = sourceSets.automation.runtimeClasspath")
        code("testClassesDirs = sourceSets.automation.output.classesDirs")
      }
      withTask("automationTest", "Test") {
        code("classpath = sourceSets.automation.runtimeClasspath")
        code("testClassesDirs = sourceSets.automation.output.classesDirs")
      }
      withTask("testJar", "Jar") {
        code("dependsOn testClasses")
        when {
          importing.isGradleAtLeast("9.0") -> assign("archiveBaseName", "test-${'$'}{project.base.archivesName}")
          importing.isGradleAtLeast("8.0") -> assign("archiveBaseName", "test-${'$'}{project.archivesBaseName}")
          else -> assign("baseName", "test-${'$'}{project.archivesBaseName}")
        }
        code("from sourceSets.test.output")
      }
      withPostfix {
        call("configurations") {
          code("tests")
        }
        call("artifacts") {
          code("tests testJar")
        }
        call("idea.module") {
          if (importing.isGradleAtLeast("9.0")) {
            code("testSources.from(files('automation'))")
          }
          else {
            code("testSourceDirs += file('automation')")
          }
        }
      }
    }
    importing.createBuildFile("module") {
      withJavaPlugin()
      withJUnit4()
      addTestImplementationDependency(project(":", "tests"))
    }
    importing.createBuildFile("my module") {
      withJavaPlugin()
      withJUnit4()
      withGroovyPlugin()
      addTestImplementationDependency(project(":", "tests"))
    }
    importing.importProject()
    importing.assertModulesContains("project", "project.module", "project.my_module")
    val automationTestCase = extractClassData(automationTestCaseFile)
    val testCase = extractClassData(testCaseFile)
    val testCaseWithMain = extractClassData(testCaseWithMainFile)
    val abstractTestCase = extractClassData(abstractTestCaseFile)
    val moduleTestCase = extractClassData(moduleTestCaseFile)
    val packageTestCase = extractClassData(packageTestCaseFile)
    val groovyTestCase = extractClassData(groovyTestCaseFile)
    val myModuleTestCase = extractClassData(myModuleTestCaseFile)
    val projectDir = findPsiDirectory(".")
    val moduleDir = findPsiDirectory("module")
    val myModuleDir = findPsiDirectory("my module")
    return ProjectData(
      ModuleData("project", projectDir, testCase, testCaseWithMain, packageTestCase, automationTestCase, abstractTestCase, groovyTestCase),
      ModuleData("module", moduleDir, moduleTestCase),
      ModuleData("my module", myModuleDir, myModuleTestCase)
    )
  }

  fun findPsiDirectory(relativePath: String): PsiDirectory = runReadActionAndWait {
    val virtualFile = VfsUtil.findFileByIoFile(File(importing.projectPath, relativePath), false)!!
    val psiManager = PsiManager.getInstance(project)
    psiManager.findDirectory(virtualFile)!!
  }

  fun extractClassData(file: VirtualFile): ClassData = runReadActionAndWait {
    val psiManager = PsiManager.getInstance(project)
    val psiFile = psiManager.findFile(file)!!
    val psiClass = testClassFinder.apply(psiFile)
    val psiMethods = psiClass.methods
    val methods = psiMethods.map { MethodData(it.name, it) }
    ClassData(psiClass.qualifiedName!!, psiClass, methods)
  }

  open class Mapping<D>(val data: Map<String, D>) {
    operator fun get(key: String): D = data.getValue(key)
  }

  class ProjectData(vararg modules: ModuleData) : Mapping<ModuleData>(modules.associateBy { it.name })

  class ModuleData(
    val name: String,
    val root: PsiDirectory,
    vararg classes: ClassData,
  ) : Mapping<ClassData>(classes.associateBy { it.name })

  class ClassData(
    val name: String,
    val element: PsiClass,
    methods: List<MethodData>,
  ) : Mapping<MethodData>(methods.associateBy { it.name })

  class MethodData(
    val name: String,
    val element: PsiMethod,
  )

  fun PsiDirectory.subDirectory(vararg names: String): PsiDirectory = runReadActionAndWait {
    var directory = this
    for (name in names) {
      directory = directory.findSubdirectory(name)!!
    }
    directory
  }

  // TestMethodGradleConfigurationProducerTestCase

  fun assertTestFilter(className: String, methodName: String?, testFilter: String) {
    val locationProvider = { c: PsiClass?, m: PsiMethod? -> PsiLocation.fromPsiElement((m ?: c) as PsiElement?) }
    val configurations = getConfigurations(className, methodName, locationProvider)
    assertEquals(1, configurations.size) { configurations.toString() }
    val executionSettings = configurations.first().settings
    assertEquals(testFilter, executionSettings.toString())
  }

  fun assertParameterizedLocationTestFilter(className: String, methodName: String?, paramSetName: String, testFilter: String) {
    val locationProvider = { c: PsiClass?, m: PsiMethod? -> PsiMemberParameterizedLocation(project, m!!, c, paramSetName) }
    val configurations = getConfigurations(className, methodName, locationProvider)
    assertEquals(1, configurations.size) { configurations.toString() }
    val executionSettings = configurations.first().settings
    assertEquals(testFilter, executionSettings.toString())
  }

  private fun getConfigurations(
    className: String,
    methodName: String?,
    locationProvider: (PsiClass?, PsiMethod?) -> Location<*>,
  ): List<GradleRunConfiguration> {
    return ApplicationManager.getApplication().runReadAction(Computable {
      val clazz = JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))
      val method = if (methodName != null) PsiClassImplUtil.findMethodsByName(clazz!!, methodName, false).first() else null
      val dataContext = MapDataContext().apply {
        put(LangDataKeys.PROJECT, project)
        put(PlatformCoreDataKeys.MODULE, ModuleUtilCore.findModuleForPsiElement(clazz!!))
        put(Location.DATA_KEY, locationProvider(clazz, method))
      }
      ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN).configurationsFromContext
        ?.filter { it.configuration is GradleRunConfiguration }
        ?.map { configurationFromContext -> configurationFromContext.configuration as GradleRunConfiguration }
      ?: emptyList()
    })
  }
}

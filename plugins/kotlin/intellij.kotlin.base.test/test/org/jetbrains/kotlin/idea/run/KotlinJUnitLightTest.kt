// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.run

import com.intellij.codeInspection.deadCode.UnusedDeclarationInspection
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.configurations.JavaRunConfigurationModule
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.junit.JUnitConfiguration
import com.intellij.execution.junit2.info.MethodLocation
import com.intellij.execution.junit2.ui.properties.JUnitConsoleProperties
import com.intellij.execution.lineMarker.RunLineMarkerProvider
import com.intellij.execution.testframework.JavaTestLocator
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ThreeState
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.idea.junit.JunitKotlinTestFrameworkProvider
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.psi.KtFunction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The tests of the JUnit run configurations and the run line markers of Kotlin tests.
 * A subclass runs them with its version of the Kotlin plugin.
 */
abstract class KotlinJUnitLightTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project
    private val tempSettings: MutableSet<RunnerAndConfigurationSettings> = HashSet()

    @AfterEach
    fun removeTempSettings() {
        val runManager = RunManager.getInstance(project)
        for (setting in tempSettings) {
            runManager.removeConfiguration(setting)
        }
    }

    @BeforeEach
    fun setUp() {
        ConfigLibraryUtil.configureKotlinRuntime(myFixture.module)
        myFixture.addClass("package junit.framework; public class TestCase {}")
        myFixture.addClass("package org.junit; public @interface Test {}")
        myFixture.addClass("package org.junit.platform.commons.annotation; public @interface Testable{}")
        myFixture.addClass("package org.junit.jupiter.api; import org.junit.platform.commons.annotation.Testable; @Testable public @interface Test {}")
        myFixture.addClass("package org.junit.jupiter.api; public @interface Nested {}")
        myFixture.addClass("package org.junit.jupiter.api; public @interface BeforeEach {}")
    }

    @Test
    fun testAvailableInsideAnonymous() {
        doTestMethodConfiguration(
            """
                      import org.junit.Test
                      class tests {
                          @Test
                          fun foo() {
                              val c  = object {
                                  fun bar() = sequence<Int> {
                                     <caret>
                                  }
                              }
                          }
                      }
                    """
        )
    }

    @Test
    fun testNoAvailableInsideObject() {
        myFixture.configureByText(
            "tests.kt",
            """
                      import org.junit.Test
                      object tests {
                          @Test
                          fun foo() {
                              <caret>
                          }
                      }
                    """.trimIndent()
        )
        assertEquals(ThreeState.UNSURE, RunLineMarkerProvider.hadAnythingRunnable(myFixture.file.virtualFile))
        assertEquals(0, myFixture.findGuttersAtCaret().size)
        val gutters = myFixture.findAllGutters()
        assertEquals(0, gutters.size)
        assertEquals(ThreeState.NO, RunLineMarkerProvider.hadAnythingRunnable(myFixture.file.virtualFile))
    }

    @Test
    fun testBackticksInNames() {
        doTestMethodConfiguration(
            """
            import org.junit.jupiter.api.Test
            import org.junit.jupiter.api.Nested
            class `tests with spaces` {
                  class `nested with spaces` {
                      @Test
                      fun `with spaces`() {
                          <caret>
                      }
                  }
            }
            """
        )
    }

    private fun doTestMethodConfiguration(fileText: String, checkConfiguration: Boolean = true) {
        val file = myFixture.configureByText(
            "tests.kt", fileText.trimIndent()
        )!!

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!

            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext
            assertEquals(1, contexts?.size ?: 0)
            val fromContext = contexts?.get(0)
            assert(fromContext?.configuration is JUnitConfiguration)
            val configuration = fromContext?.configuration as JUnitConfiguration
            val testObject = configuration.persistentData.TEST_OBJECT
            assert(testObject == JUnitConfiguration.TEST_METHOD) {
                "method should be suggested to run, but $testObject was used instead"
            }

            assertNotNull(JunitKotlinTestFrameworkProvider.getInstance().getJavaTestEntity(element, checkMethod = true))
            if (checkConfiguration) {
                configuration.workingDirectory = FileUtil.getTempDirectory()
                configuration.checkConfiguration()
            }
        }
    }


    @Test
    fun testPatternConfiguration() {
        doTestMethodConfiguration(
            """
            import junit.framework.TestCase
            abstract class Test : TestCase() {
              fun te<caret>st1() {}
              fun test2() {}
            
              class TestX : Test()
              class TestY : Test()
            }
        """, false
        )
    }

    @Test
    fun testIsConfiguredPattern() {
        val file = myFixture.configureByText(
            "tests.kt", """
                import org.junit.Test
                class TestOne {
                <caret>
                    @Test fun testOneA() {}
                    @Test fun testOneB() {}
                }
                
                class TestTwo {
                    @Test fun testTwo() {}
                }
        """)
        val manager = RunManager.getInstance(project)
        val test = JUnitConfiguration("patterns", project)
        runReadAction { test.bePatternConfiguration(((file as PsiClassOwner).classes).toList(), null) }
        val settings = RunnerAndConfigurationSettingsImpl(manager as RunManagerImpl, test)
        manager.addConfiguration(settings)
        tempSettings.add(settings)

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!

            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext
            assertEquals(1, contexts!!.size)
            val fromContext = contexts[0]
            assert(fromContext.configuration is JUnitConfiguration)
            val testObject = (fromContext.configuration as JUnitConfiguration).persistentData.TEST_OBJECT
            assert(testObject == JUnitConfiguration.TEST_CLASS) {
                "method should be suggested to run, but $testObject was used instead"
            }
        }
    }

    @Test
    fun testTestClassWithMain() {
        doTestClassWithMain(null)
    }

    @Test
    fun testTestClassWithMainTestConfigurationExists() {
        doTestClassWithMain {
            val manager = RunManager.getInstance(project)
            val test = KotlinRunConfiguration("ATestKt", JavaRunConfigurationModule(project, true), KotlinRunConfigurationType.instance)
            test.mainClassName = "ATestKt"
            val settings = RunnerAndConfigurationSettingsImpl((manager as RunManagerImpl), test)
            manager.addConfiguration(settings)
            tempSettings.add(settings)
        }
    }

    private fun doTestClassWithMain(setupExisting: Runnable?) {
        myFixture.configureByText(
            "ATest.kt", """import org.junit.Test
class AT<caret>est {
    @Test fun t(){}
}
fun main(args: Array<String>) {}
"""
        )
        setupExisting?.run()
        val marks = myFixture.findGuttersAtCaret()
        assertEquals(1, marks.size)
        val mark = marks[0] as GutterIconRenderer
        val group = mark.popupMenuActions as ActionGroup
        assertNotNull(group)
        runInEdtAndWait {
            val presentations = PresentationFactory()
            val dataContext = TestActionEvent.createTestEvent().dataContext
            val children = Utils.expandActionGroup(
                group, presentations, dataContext, ActionPlaces.EDITOR_GUTTER_POPUP, ActionUiKind.POPUP)
            val list = children.filter {
                presentations.getPresentation(it).text.run {
                    startsWith("Run '") && endsWith("'")
                }
            }
            assertEquals(1, list.size, list.toString())
            assertEquals("Run 'ATest'", presentations.getPresentation(list[0]).text)
            myFixture.testAction(list[0])
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }
        val selectedConfiguration = RunManager.getInstance(project).selectedConfiguration
        tempSettings.add(selectedConfiguration!!)
        assertEquals("ATest", selectedConfiguration.name)
    }


    @Test
    fun testStackTraceParserAcceptsJavaStacktrace() {
        myFixture.configureByText("tests.kt",
                                  """class tests : junit.framework.TestCase() {
  fun testMe() {
    doTest {
      assertTrue(false)
    }
  }

  private inline fun doTest(crossinline test: () -> Unit) {
    doTestInner {
      test()
    }
  }

  fun doTestInner(test: () -> Unit): Unit {
    test()
  }
}"""
        )
        val testProxy = SMTestProxy("testMe", false, "java:test://tests/testMe")
        testProxy.setTestFailed(
            "failure", """junit.framework.AssertionFailedError
	at junit.framework.Assert.fail(Assert.java:55)
	at junit.framework.Assert.assertTrue(Assert.java:22)
	at junit.framework.Assert.assertTrue(Assert.java:31)
	at junit.framework.TestCase.assertTrue(TestCase.java:200)
	at tests'$'testMe'$''$'inlined'$'doTest'$'1.invoke(tests.kt:19)
	at tests'$'testMe'$''$'inlined'$'doTest'$'1.invoke(tests.kt:1)
	at tests.doTestInner(tests.kt:16)
	at tests.testMe(tests.kt:19)""", true
        )
        val project = project
        val searchScope = GlobalSearchScope.projectScope(project)
        testProxy.locator = JavaTestLocator.INSTANCE
        runReadAction {
            val location = testProxy.getLocation(project, searchScope)
            assertInstanceOf(MethodLocation::class.java, location)
            val descriptor =
                testProxy.getDescriptor(location,
                    JUnitConsoleProperties(JUnitConfiguration("p", project), DefaultRunExecutor.getRunExecutorInstance())
                )
            assertInstanceOf(OpenFileDescriptor::class.java, descriptor)
            val fileDescriptor = descriptor as OpenFileDescriptor
            assertNotNull(fileDescriptor.file)
            assertEquals(49, fileDescriptor.offset)
        }
    }

    @Test
    fun `test unused beforeAll`() {
        myFixture.addClass("package org.junit.jupiter.api; public @interface BeforeAll{}")
        myFixture.addClass("package kotlin.jvm; public @interface JvmStatic{}")
        myFixture.configureByText("Demo.kt", """
import org.junit.jupiter.api.BeforeAll

class DemoTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun setUpMock<caret>Server() {
            println("Before")
        }
    }
}""")
        runReadAction {
            val ktFunction = PsiTreeUtil.getParentOfType(myFixture.elementAtCaret, KtFunction::class.java, false)
            assertTrue(UnusedDeclarationInspection().isEntryPoint(ktFunction!!.toLightMethods()[0]))
        }
    }

    @Test
    fun testMethodWithTestAnnotation() {
        val file = myFixture.configureByText(
            "MyTest.kt", """
            class MyTest {
                @org.junit.jupiter.api.Test
                @Retention(AnnotationRetention.RUNTIME)
                annotation class TestAnnotation

                @TestAnnotation
                fun `dispatch <caret>thread`() {}
            }
            """.trimIndent()
        )

        val gutters = myFixture.findGuttersAtCaret()
        assertTrue(gutters.isNotEmpty(), "Test method with meta-annotation should have a gutter icon")

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!
            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext

            assertEquals(1, contexts?.size ?: 0)
            val fromContext = contexts?.get(0)
            assertTrue(fromContext?.configuration is JUnitConfiguration)
            val configuration = fromContext?.configuration as JUnitConfiguration

            assertEquals("MyTest.dispatch thread", configuration.name)

            val testObject = configuration.persistentData.TEST_OBJECT
            assertEquals(
                JUnitConfiguration.TEST_METHOD,
                testObject,
                "Method should be suggested to run, but $testObject was used instead"
            )

            assertNotNull(JunitKotlinTestFrameworkProvider.getInstance().getJavaTestEntity(element, checkMethod = true))
        }
    }

    @Test
    fun testMethodWithTestAnnotationAndBeforeEach() {
        myFixture.addClass("""
            package c;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            
            @org.junit.jupiter.api.Test
            @Retention(RetentionPolicy.RUNTIME)
            public @interface TestAnnotation {
            }
        """)

        val file = myFixture.configureByText(
            "MyTest.kt", """
            import c.*
            import org.junit.jupiter.api.BeforeEach

            class MyTest {
                @BeforeEach
                fun cleanEDTQueue() {}

                @TestAnnotation
                fun `dispatch <caret>thread`() {}
            }
            """.trimIndent()
        )

        val gutters = myFixture.findGuttersAtCaret()
        assertTrue(gutters.isNotEmpty(), "Test method with meta-annotation should have a gutter icon")

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!
            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext

            assertEquals(1, contexts?.size ?: 0)
            val fromContext = contexts?.get(0)
            assertTrue(fromContext?.configuration is JUnitConfiguration)
            val configuration = fromContext?.configuration as JUnitConfiguration

            assertEquals("MyTest.dispatch thread", configuration.name)

            val testObject = configuration.persistentData.TEST_OBJECT
            assertEquals(
                JUnitConfiguration.TEST_METHOD,
                testObject,
                "Method should be suggested to run, but $testObject was used instead"
            )
            assertNotNull(JunitKotlinTestFrameworkProvider.getInstance().getJavaTestEntity(element, checkMethod = true))
        }
    }

    @Test
    fun testExtensionMethodWithTestAnnotation() {
        val file = myFixture.configureByText(
            "MyTest.kt", """
            import org.junit.jupiter.api.Test

            class MyTest {
                @Test
                fun String.extension<caret>Test() {}
            }
            """.trimIndent()
        )

        assertTrue(myFixture.findGuttersAtCaret().isNotEmpty(), "Extension test method should have a gutter icon")

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!
            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext

            assertEquals(1, contexts?.size ?: 0)
            val fromContext = contexts?.get(0)
            assertTrue(fromContext?.configuration is JUnitConfiguration)
            val configuration = fromContext?.configuration as JUnitConfiguration

            assertEquals("MyTest.extensionTest", configuration.name)
            assertEquals(JUnitConfiguration.TEST_METHOD, configuration.persistentData.TEST_OBJECT)
            assertNotNull(JunitKotlinTestFrameworkProvider.getInstance().getJavaTestEntity(element, checkMethod = true))
        }
    }

    @Test
    fun testMethodWithInnerTestAnnotationAndBeforeEach() {
        val file = myFixture.configureByText(
            "MyTest.kt", """
            import org.junit.jupiter.api.Test
            import org.junit.jupiter.api.BeforeEach

            class MyTest {
                @BeforeEach
                fun cleanEDTQueue() {}

                @Inner.Additional.TestAnnotation
                fun `dispatch <caret>thread`() {}
                
                class Inner {
                 class Additional {
                    @Test
                    @kotlin.annotation.Retention(kotlin.annotation.AnnotationRetention.RUNTIME)
                    annotation class TestAnnotation
                 }
                }
            }
            """.trimIndent()
        )

        val gutters = myFixture.findGuttersAtCaret()
        assertTrue(gutters.isNotEmpty(), "Test method with meta-annotation should have a gutter icon")

        runReadAction {
            val element = file.findElementAt(myFixture.caretOffset)!!
            val location = PsiLocation(element)
            val context = ConfigurationContext.createEmptyContextForLocation(location)
            val contexts = context.configurationsFromContext

            assertEquals(1, contexts?.size ?: 0)
            val fromContext = contexts?.get(0)
            assertTrue(fromContext?.configuration is JUnitConfiguration)
            val configuration = fromContext?.configuration as JUnitConfiguration

            assertEquals("MyTest.dispatch thread", configuration.name)

            val testObject = configuration.persistentData.TEST_OBJECT
            assertEquals(
                JUnitConfiguration.TEST_METHOD,
                testObject,
                "Method should be suggested to run, but $testObject was used instead"
            )
            assertNotNull(JunitKotlinTestFrameworkProvider.getInstance().getJavaTestEntity(element, checkMethod = true))
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture()
    }
}
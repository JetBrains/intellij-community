// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.run

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.MultipleRunLocationsProvider
import com.intellij.execution.lineMarker.LineMarkerActionWrapper
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.idea.run.KotlinRunConfiguration
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Test that "run class" is calculated correctly and is available in Dumb Mode.
 */
@TestApplication
class KotlinRunClassDumbModeTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testTopLevelMain(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            code = """
            fun <caret>main(args: Array<String>) {
              // yes
            }""".trimIndent(),
            mainClassName = "MainKt",
            runClassName = "MainKt",
        )
    }

    @Test
    fun testNestedMain(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            code = """
            class Main {
              class Nested {
                companion object {
                  @JvmStatic
                  fun <caret>main(args: Array<String>) {
                    println("hi")
                  }
                }
              }
            }""".trimIndent(),
            mainClassName = "Main.Nested",
            runClassName = $$"Main$Nested",
        )
    }

    private suspend fun doTest(@Language("kotlin") code: String, mainClassName: String, runClassName: String) {
        myFixture.configureByText("main.kt", code)

        val gutterMarks = myFixture.findGuttersAtCaret()
        assertEquals(1, gutterMarks.size)
        val actions = withContext(Dispatchers.EDT) {
            val renderer = gutterMarks.first() as GutterIconRenderer
            val group = renderer.popupMenuActions!!

            val factory = PresentationFactory()
            Utils.expandActionGroup(group, factory, DataContext.EMPTY_CONTEXT, ActionPlaces.UNKNOWN, ActionUiKind.NONE)
                .filter { action ->
                    val text = factory.getPresentation(action).text ?: return@filter false
                    text.startsWith("Run '") && text.endsWith("'")
                }
        }

        assertEquals(1, actions.size, actions.toString())

        val project = myFixture.project
        // Run the configuration while in Dumb Mode.
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                myFixture.testAction(actions[0])
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            }
        }

        val selected: RunnerAndConfigurationSettings = RunManager.getInstance(project).selectedConfiguration!!
        val runConfiguration = selected.configuration
        assertInstanceOf(KotlinRunConfiguration::class.java, runConfiguration)

        val kotlinConf = runConfiguration as KotlinRunConfiguration

        assertEquals(mainClassName, kotlinConf.mainClassName)

        // Verify that we can resolve the runClass while in Dumb Mode.
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            assertEquals(runClassName, runReadAction { kotlinConf.runClass })
        }
    }

    @Test
    fun testAllowsAlternativeLocations(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = myFixture.configureByText(
            "main.kt", """
            class Main1 {
              companion object {
                @JvmStatic
                fun <caret>main(args: Array<String>) {}
              }
            }
            
            class Main2 {
              companion object {
                @JvmStatic
                fun main(args: Array<String>) {}
              }
            }""".trimIndent()
        )
        val offset = myFixture.getDocument(file).text.lastIndexOf("main")
        val secondMain = file.findElementAt(offset)

        MultipleRunLocationsProvider.EP_NAME.point.registerExtension(object : MultipleRunLocationsProvider() {
            override fun getAlternativeLocations(originalLocation: Location<*>): List<Location<*>> =
                listOf(originalLocation, PsiLocation(secondMain))

            override fun getLocationDisplayName(locationCreatedFrom: Location<*>, originalLocation: Location<*>): String? = null
        }, myFixture.testRootDisposable)
        val marks = myFixture.findGuttersAtCaret()
        assertEquals(1, marks.size)
        withContext(Dispatchers.EDT) {
            val mark = marks[0] as GutterIconRenderer
            val group = mark.popupMenuActions!!
            val event = TestActionEvent.createTestEvent()
            val factory = PresentationFactory()
            val children = Utils.expandActionGroup(group, factory, DataContext.EMPTY_CONTEXT, ActionPlaces.UNKNOWN, ActionUiKind.NONE)
            val runAction = (children.first() as LineMarkerActionWrapper).getChildren(event)
            val runActionNames = runAction.map { action -> factory.getPresentation(action).text }
            assertEquals(listOf("Main1", "Main2", "Run All"), runActionNames)
        }
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}

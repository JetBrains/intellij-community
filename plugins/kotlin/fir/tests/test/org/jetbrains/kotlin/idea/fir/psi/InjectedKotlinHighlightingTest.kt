// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.psi

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl.waitForAsyncTaskCompletion
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class InjectedKotlinHighlightingTest {
    // Kotlin disables several diagnostics inside injected fragments, e.g. inside Markdown fence blocks

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private val injectionTestFixture: InjectionTestFixture get() = InjectionTestFixture(myFixture)
    private val tripleQuote = "\"\"\""

    @Test
    fun testNoUnresolvedCode(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            "Unresolved.kt", """
                // language=kotlin
                val x = $tripleQuote
                    val data = application.run()
                    <caret>
                    class Demo: Parent { }

                    val x: Int = "error"
                $tripleQuote
            """.trimIndent()
        )
    }

    @Test
    fun testNoOverrideErrors(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            "Overrides.kt", """
                // language=kotlin
                val x = $tripleQuote
                    class Demo: Parent {
                        override val data: Int = 100
                        <caret>
                    }
                $tripleQuote
            """.trimIndent()
        )
    }

    private suspend fun doTest(fileName: String, text: String) {
        myFixture.configureByText(fileName, text)

        withContext(Dispatchers.EDT) {
            dispatchAllInvocationEventsInIdeEventQueue()
            waitForAsyncTaskCompletion()
        }

        readAction {
            injectionTestFixture.assertInjectedLangAtCaret("kotlin")
        }

        myFixture.checkHighlighting()
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithScriptRuntime()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.searcheverywhere

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.searcheverywhere.KotlinSearchEverywhereTestUtil
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class K2SuperSymbolTests {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun `test super class`(): Unit = doTest(
        text = """
            open class A
            class B<caret> : A()
        """.trimIndent(),
        action = "Super Class",
    )

    @Test
    fun `test super interface`(): Unit = doTest(
        text = """
            interface A
            class B<caret> : A
        """.trimIndent(),
        action = "Super Class",
    )

    @Test
    fun `test super several interfaces`(): Unit = doTest(
        text = """
            interface A
            interface C
            class B<caret> : A, C
        """.trimIndent(),
        action = "Super Class",
    )

    @Test
    fun `test super class and interface `(): Unit = doTest(
        text = """
            interface A
            class C
            class B<caret> : A, C()
        """.trimIndent(),
        action = "Super Class",
    )

    @Test
    fun `test super method`(): Unit = doTest(
        text = """
            abstract class A {
              abstract fun foo()
            }
            class B : A() {
              override fun f<caret>oo() = Unit
            }
        """.trimIndent(),
        action = "Super Method",
    )

    @Test
    fun `test super property`(): Unit = doTest(
        text = """
            abstract class A {
              abstract val a: Int
            }
            class B : A() {
              override val a<caret>: Int = 5
            }
        """.trimIndent(),
        action = "Super Property",
    )

    @Test
    fun `test super property from getter`(): Unit = doTest(
        text = """
            abstract class A {
              abstract val a: Int
            }
            class B : A() {
              override val a: Int 
                g<caret>et() = 5
            }
        """.trimIndent(),
        action = "Super Property",
    )

    private fun doTest(text: String, action: String): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        KotlinSearchEverywhereTestUtil.configureAndCheckActions(
            fixture = myFixture,
            text = text,
            expected = listOf(action),
            pattern = "go to super",
        )
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}

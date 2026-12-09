// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.test

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class SmartEnterCompletionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = JavaLightProjectDescriptors.JAVA_LATEST)

    @Test
    fun testBasic(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            """
            fun foo(p:String) {}

            fun test() {
                val s = ""
                fo<caret>s
            }
            """, """
            fun foo(p:String) {}

            fun test() {
                val s = ""
                foo(s)<caret>
            }
            """
        )
    }

    @Test
    fun testEncloseCall(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            """
            fun foo(p:String) {}
            fun bar(p:String): String = p

            fun test() {
                val s = ""
                fo<caret>bar(s)
            }
            """, """
            fun foo(p:String) {}
            fun bar(p:String): String = p

            fun test() {
                val s = ""
                foo(bar(s))<caret>
            }
            """
        )
    }

    @Test
    fun testFinishOuterCall(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            """
            fun foo(p:String) {}
            fun bar(p:String): String = p

            fun test() {
                val s = ""
                foo(ba<caret>s)
            }
            """, """
            fun foo(p:String) {}
            fun bar(p:String): String = p

            fun test() {
                val s = ""
                foo(bar(s))<caret>
            }
            """
        )
    }

    @Test
    fun testIf(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            """
            fun foo(p:String): Boolean = false

            fun test() {
                val s = ""
                if (fo<caret>s
            }
            """, """
            fun foo(p:String): Boolean = false

            fun test() {
                val s = ""
                if (foo(s)) {
                    <caret>
                }
            }
            """
        )
    }

    @Test
    fun testTwoLineBinaryExpr(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            """
            fun foo(p:Int) {}

            fun test() {
                fo<caret>1 +
                        2
            }
            """, """
            fun foo(p:Int) {}

            fun test() {
                foo(
                    1 +
                            2
                )<caret>
            }
            """
        )
    }

    suspend fun doTest(before: String, after: String) {
        with(myFixture) {
            configureByText(KotlinFileType.INSTANCE, before)
            withContext(Dispatchers.EDT) {
                completeBasic()
                type(Lookup.COMPLETE_STATEMENT_SELECT_CHAR)
            }
            checkResult(after)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}

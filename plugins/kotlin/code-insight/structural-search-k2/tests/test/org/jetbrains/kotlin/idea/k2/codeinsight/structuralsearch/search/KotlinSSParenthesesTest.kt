// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSParenthesesTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testPostIncr() { ssr.doTest("++(('_))", """
        fun postIncrement(a: Int): Int {
            var b = a
            ++b
            ++<warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(b)</warning>
            <warning descr="SSR">++<warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">((b))</warning></warning>
            ++<warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(((b)))</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testStringLiteral() { ssr.doTest("(((\"Hello World!\")))", """
        val a = "Hello World!"
        val b = ("Hello World!")
        val c = (("Hello World!"))
        val d = <warning descr="SSR">((("Hello World!")))</warning>
    """.trimIndent()) }

    @Test
    fun testVariableRef() { ssr.doTest("(('_))", """
        val a = 3
        val b = (a)
        val c = <warning descr="SSR">((a))</warning>
    """.trimIndent()) }

    @Test
    fun testBinaryExpr() { ssr.doTest("1 + 2 + 3", """
        val a = <warning descr="SSR">1 + 2 + 3</warning>
        val b = <warning descr="SSR">(1 + 2) + 3</warning>
        val c = 1 + (2 + 3)
        val d = <warning descr="SSR">(<warning descr="SSR">1 + 2 + 3</warning>)</warning>
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

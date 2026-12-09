// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSUnaryExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testUnaryPlus() { ssr.doTest("+3", """
        val a = <warning descr="SSR">+3</warning>+3
        val b = <warning descr="SSR">3.unaryPlus()</warning>
        val c = -3
        val d = 3.unaryMinus()
        val e = 3 +3
    """.trimIndent()) }

    @Test
    fun testUnaryMinus() { ssr.doTest("-3", """
        val a = <warning descr="SSR">-3</warning>+3
        val b = <warning descr="SSR">3.unaryMinus()</warning>
        val c = +3
        val d = 3.unaryPlus()
        val e = 3 -3
    """.trimIndent()) }

    @Test
    fun testNot() { ssr.doTest("!'_", """
        val a = true
        val b = <warning descr="SSR">!a</warning>
        val c = <warning descr="SSR">a.not()</warning>
    """.trimIndent()) }

    @Test
    fun testPreIncrement() { ssr.doTest("++'_ ", """
        fun postIncrement(a: Int): Int {
            var b = a
            <warning descr="SSR">++b</warning>
            <warning descr="SSR">++<warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(b)</warning></warning>
            <warning descr="SSR">++<warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(((b)))</warning></warning>
            <warning descr="SSR">b.inc()</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testPostIncrement() { ssr.doTest("'_ ++", """
        fun postIncrement(a: Int): Int {
            var b = a
            <warning descr="SSR">b++</warning>
            <warning descr="SSR"><warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(b)</warning>++</warning>
            <warning descr="SSR"><warning descr="[WRAPPED_LHS_IN_ASSIGNMENT_WARNING]">(((b)))</warning>++</warning>
            <warning descr="SSR">b.inc()</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testPreDecrement() { ssr.doTest("--'_", """
        fun postDecrement(a: Int): Int {
            var b = a
            <warning descr="SSR">--b</warning>
            <warning descr="SSR">b.dec()</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testPostDecrement() { ssr.doTest("'_--", """
        fun postDecrement(a: Int): Int {
            var b = a
            <warning descr="SSR">b--</warning>
            <warning descr="SSR">b.dec()</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testAssertNotNull() { ssr.doTest("'_!!", """
        fun main() {
            val a: Int? = 1
            print(<warning descr="SSR">a!!</warning>)
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSExpressionWithLabelTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testBreak() { ssr.doTest("break", """
        fun main() {
            for (i in 0..1) {
                <warning descr="SSR">break</warning>
            }
        }
    """.trimIndent()) }

    @Test
    fun testBreakLabel() { ssr.doTest("break@loop", """
        fun main() {
            loop@ for (i in 1..100) {
                for (j in 1..100) {
                    <warning descr="SSR">break@loop</warning>
                }
            }
        }
    """.trimIndent()) }

    @Test
    fun testContinue() { ssr.doTest("continue", """
        fun main() {
            for (i in 0..1) {
                <warning descr="SSR">continue</warning>
            }
        }
    """.trimIndent()) }

    @Test
    fun testContinueLabel() { ssr.doTest("continue@loop", """
        fun main() {
            loop@ for (i in 1..100) {
                for (j in 1..100) {
                    <warning descr="SSR">continue@loop</warning>
                }
            }
        }
    """.trimIndent()) }

    @Test
    fun testContinueLabelRegex() { ssr.doTest("continue@'_foo:[regex( foo.* )]", """
        fun main() {
            foo@ for (i in 1..100) {
                for (j in 1..100) {
                    <warning descr="SSR">continue@foo</warning>
                }
            }
            foo1@ for (i in 1..100) {
                for (j in 1..100) {
                    <warning descr="SSR">continue@foo1</warning>
                }
            }
            bar@ for (i in 1..100) {
                for (j in 1..100) {
                    continue@bar
                }
            }
        }
    """.trimIndent()) }

    @Test
    fun testReturn() { ssr.doTest("return 1", """
        fun main(): Int {
            <warning descr="SSR">return 1</warning>
        }
    """.trimIndent()) }

    @Test
    fun testReturnLabel() { ssr.doTest("return@lit", """
        fun foo() {
            listOf(1, 2, 3, 4, 5).forEach lit@{
                if (it == 3) <warning descr="SSR">return@lit</warning>
            }
        }
    """.trimIndent()) }

    @Test
    fun testSuper() { ssr.doTest("super", """
        class A {
            val a = <warning descr="SSR">super</warning>.hashCode()
        }
    """.trimIndent()) }

    @Test
    fun testSuperTypeQualifier() { ssr.doTest("super<B>", """
        interface B {
            fun foo() {}
        }

        interface C {
            fun foo() {}
        }

        class A : B, C {
            override fun foo() {
                <warning descr="SSR">super<B></warning>.foo()
                super<C>.foo()
            }
        }

        fun main() { A().foo() }
    """.trimIndent()) }

    @Test
    fun testThis() { ssr.doTest("this", """
        class A {
            val a = <warning descr="SSR">this</warning>
        }
    """.trimIndent()) }

    @Test
    fun testThisLabel() { ssr.doTest("this@A", """
        class A {
            inner class B {
                fun foo() {
                    println(<warning descr="SSR">this@A</warning>)
                    println(this@B)
                }
            }
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

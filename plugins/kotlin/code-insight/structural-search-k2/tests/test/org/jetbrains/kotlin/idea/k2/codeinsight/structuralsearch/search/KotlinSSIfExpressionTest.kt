// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSIfExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testIf() { ssr.doTest("if(true) b = true", """
        fun a(): Boolean {
            var b = false
            <warning descr="SSR">if(true) b = true</warning>
            <warning descr="SSR">if(true) {
                b = true
            }</warning>
            return b
        }
    """.trimIndent()) }

    @Test
    fun testIfElse() { ssr.doTest("if(true) 1 else 2", """
        fun a(): Int {
            return <warning descr="SSR">if(true) 1 else 2</warning>
        }
    """.trimIndent()) }

    @Test
    fun testIfBlock() {
        ssr.doTest(
            """
            if(true) {
|               a = 1
|           }""".trimMargin()
        , """
            fun foo() {
                var a = 0
                var b = 0
                <warning descr="SSR">if (true) {
                    a = 1
                }</warning>

                if (true) {
                    b = 2
                }
                <warning descr="SSR">if (true) a = 1</warning>
                println(a + b)
            }
        """.trimIndent())
    }

    @Test
    fun testIfElseBlock() {
        ssr.doTest(
            """
            if (a == 1) {
                a = 2
            } else {
                a = 3
            }""".trimMargin()
        , """
            fun a(): Int {
                var a = 1
                <warning descr="SSR">if (a == 1) {
                    a = 2
                } else {
                    a = 3
                }</warning>

                if (a == 1) {
                    a = 2
                } else {
                    a = 4
                }

                <warning descr="SSR">if (a == 1) a = 2 else a = 3</warning>
                return a
            }
        """.trimIndent())
    }

    @Test
    fun testIfElseCondition() {
        ssr.doTest(
            """
            if (a == 1) {
                a = 2
            } else {
                a = 3
            }""".trimMargin()
        , """
            fun a(): Int {
                var a = 1
                <warning descr="SSR">if (a == 1) {
                    a = 2
                } else {
                    a = 3
                }</warning>

                if (a == 0) {
                    a = 2
                } else {
                    a = 3
                }
                return a
            }
        """.trimIndent())
    }

    @Test
    fun testIfThen1Expr() {
        ssr.doTest("if ('_) { '_{1,1} }", """
            fun a() {
                var b = false
                <warning descr="SSR">if (true) b = true</warning>
                <warning descr="SSR">if (true) {
                    b = true
                }</warning>
                if (true) {
                    b = true
                    print(b)
                }
                print(b)
            }
        """.trimIndent())
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

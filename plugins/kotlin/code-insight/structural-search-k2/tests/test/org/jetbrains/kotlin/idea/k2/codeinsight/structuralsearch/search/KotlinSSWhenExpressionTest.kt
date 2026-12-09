// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSWhenExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testWhenVariableSubject() {
        ssr.doTest(
            """
            when(b) {
                true -> b = false
                false -> b = true
            }
            """, """
            fun a(): Boolean {
                var b = false
                <warning descr="SSR">when(b) {
                    true -> b = false
                    false -> b = true
                }</warning>
                return b
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenExpressionSubject() {
        ssr.doTest(
            """
            when(val b = false) {
                true -> println(b)
                false ->  println(b)
            }
            """, """
            fun a() {
                <warning descr="SSR">when(val b = false) {
                    true -> println(b)
                    false -> println(b)
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenRangeEntry() {
        ssr.doTest(
            """
            when(10) {
                in 3..10 -> '_
                else -> '_
            }
            """, """
            fun a() {
                <warning descr="SSR">when(10) {
                    in 3..10 -> Unit
                    else -> Unit
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenExpressionEntry() {
        ssr.doTest(
            """
            when {
                a == b -> return true
                else ->  return false
            }
            """, """
            fun a(): Boolean {
                val a = 3
                val b = 4
                <warning descr="SSR">when {
                    a == b -> return true
                    else ->  return false
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenIsPatternEntry() {
        ssr.doTest(
            """
            when(a) {
                is Int -> return true
                is String -> return true
                else ->  return false
            }
            """, """
            fun a(): Boolean {
                val a: Any = 3
                <warning descr="SSR">when(a) {
                    is Int -> return true
                    is String -> return true
                    else ->  return false
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenVarRefEntry() {
        ssr.doTest(
            """
            when (i) {
                '_ -> '_
             }
            """.trimIndent(), """
            fun a() {
                val i = 0
                <warning descr="SSR">when (i) {
                    1 -> Unit
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenAnyEntry() {
        ssr.doTest(
            """
            when ('_) {
                '_ -> '_
             }
            """.trimIndent(), """
            fun foo(x: Any): Any = x.hashCode()

            fun a() {
                val i = 0
                <warning descr="SSR">when (foo(i)) {
                    is Int -> Unit
                    else -> Unit
                }</warning>
                <warning descr="SSR">when (i) {
                    1 -> Unit
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhenElseEntry() {
        ssr.doTest(
            """
            when ('_?) {
                else -> println()
            }
            """, """
                fun main() {
                    val a = 2
                    val b = 3

                    when (b) {
                        a -> println()
                        in 1..4 -> println()
                    }

                    <warning descr="SSR">when (b) {
                        a -> println()
                        else -> println()
                    }</warning>
                }
            """.trimIndent()
        )
    }

    @Test
    fun testWhenNoMatch() {
        ssr.doTest(
            """
            when('_a) {
                '_a -> '_b
            }
            """.trimIndent(), """
            fun x() {
                val x = 1
                when(x) {
                    4 -> println()
                }
            }
        """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

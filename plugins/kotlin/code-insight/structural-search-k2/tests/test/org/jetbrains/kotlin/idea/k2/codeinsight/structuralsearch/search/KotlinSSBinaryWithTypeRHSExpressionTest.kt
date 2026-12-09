// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSBinaryWithTypeRHSExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testAs() { ssr.doTest("'_ as '_", """
        fun foo(x: Int): Any = when(x) {
            0 -> 1
            else -> "1"
        }

        val foo1 = <warning descr="SSR">foo(0) as Int</warning>
        val foo2 = <warning descr="SSR">foo(1) as String</warning>
        val bar1 = foo(1) as? String
        val bar2 = foo(1) is String
    """.trimIndent()) }

    @Test
    fun testAsSafe() { ssr.doTest("'_ as? '_", """
        fun foo(x: Int): Any = when(x) {
            0 -> 1
            else -> "1"
        }

        val foo1 = foo(0) as Int
        val foo2 = foo(1) as String
        val bar1 = <warning descr="SSR">foo(1) as? String</warning>
        val bar2 = foo(1) is String
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSIsExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testIs() { ssr.doTest("'_ is '_", """
        fun foo(arg: Int): Any = when(arg) {
            0 -> 1
            else -> "a"
        }

        val bar1 = <warning descr="SSR">foo(0) is Int</warning>
        val bar2 = foo(1) !is String
    """.trimIndent()) }

    @Test
    fun testNegatedIs() { ssr.doTest("'_ !is '_", """
        fun foo(arg: Int): Any = when(arg) {
            0 -> 1
            else -> "a"
        }

        val bar1 = foo(0) is Int
        val bar2 = <warning descr="SSR">foo(1) !is String</warning>
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSCallableReferenceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testCallableReference() { ssr.doTest("::'_", """
        fun isOdd(x: Int) = x % 2 != 0

        fun a() {
            val numbers = listOf(1, 2, 3)
            println(numbers.filter(<warning descr="SSR">::isOdd</warning>))
        }
    """.trimIndent()) }

    @Test
    fun testExtensionFun() { ssr.doTest("List<Int>::'_", """
        val isEmptyStringList: List<String>.() -> Boolean = List<String>::isEmpty

        val isEmptyIntList: List<Int>.() -> Boolean = <warning descr="SSR">List<Int>::isEmpty</warning>
    """.trimIndent()) }

    @Test
    fun testPropertyReference() { ssr.doTest("::'_.name", """
        val x = 1

        fun main() {
            println(::x.get())
            println(<warning descr="SSR">::x.name</warning>)
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

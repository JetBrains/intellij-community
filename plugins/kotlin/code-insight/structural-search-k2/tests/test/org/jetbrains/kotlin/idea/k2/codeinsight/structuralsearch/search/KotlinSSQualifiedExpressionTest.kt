// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSQualifiedExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testDotRegular() { ssr.doTest("'_.'_", """
        class A {
            companion object {
                const val FOO = 3.14
            }
        }

        fun main() {
            val a = <warning descr="SSR">A.FOO</warning>
            print(<warning descr="SSR">Int.hashCode()</warning>)
            print(a)
        }
    """.trimIndent()) }

    @Test
    fun testSafeAccess() { ssr.doTest("\$e1\$?.'_", """
        fun main() {
            val a: List<Int>? = null
            print(<warning descr="SSR">a?.size</warning>)
            val b = listOf(1, 2, 3)
            print(b.size)
        }
    """.trimIndent()) }

    @Test
    fun testDotNoReceiver() { ssr.doTest("'_{0,0}.'_()", """
        class MyClass {
            fun foo() {}

            fun secondClassTestFun() {
                <warning descr="SSR">foo()</warning>
                this.foo()
                MyClass().foo()
                val myClass = <warning descr="SSR">MyClass()</warning>
                myClass.foo()
            }
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

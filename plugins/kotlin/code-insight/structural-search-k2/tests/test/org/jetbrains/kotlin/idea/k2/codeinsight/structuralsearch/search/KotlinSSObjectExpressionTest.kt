// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSObjectExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testObject() {
        ssr.doTest(pattern = """
            fun '_() = object {
                val c = 1
            }
        """.trimIndent(), highlighting = """
            <warning descr="SSR">fun a() = object {
                val c = 1
            }</warning>
            class A() {
                <warning descr="SSR">private fun b() = object {
                    val c = 1
                }</warning>
                <warning descr="SSR">fun c() = object {
                    val c = 1
                }</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testObjectAnonymous() {
        ssr.doTest(pattern = """
            private fun '_() = object {
                val c = 1
            }
        """, highlighting = """
            fun a() = object {
                val c = 1
            }
            class A() {
                <warning descr="SSR">private fun b() = object {
                    val c = 1
                }</warning>
                fun c() = object {
                    val c = 1
                }
            }
        """.trimIndent()
        )
    }

    @Test
    fun testObjectSuperType() {
        ssr.doTest(pattern = """
            fun '_() = object : '_() { }
        """, highlighting = """
            open class X
            <warning descr="SSR">fun a() = object : X() { }</warning>
            fun b() = object { }
        """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

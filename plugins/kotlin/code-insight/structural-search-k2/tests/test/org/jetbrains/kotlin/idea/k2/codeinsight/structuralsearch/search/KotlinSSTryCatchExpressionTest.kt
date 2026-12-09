// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSTryCatchExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testTryCatch() {
        ssr.doTest(
            """
            try {
                println(0)
            } catch (e: Exception) {
                println(1)
            }
            """, """
            fun a() {
                <warning descr="SSR">try {
                    println(0)
                } catch (e: Exception) {
                    println(1)
                }</warning>

                try {
                    println(0)
                } catch (e: Exception) {
                    println(2)
                }

                try {
                    println(1)
                } catch (e: Exception) {
                    println(1)
                }

                try {
                    println(0)
                } catch (e: IllegalStateException) {
                    println(1)
                }
            }
        """.trimIndent()
        )
    }

    @Test
    fun testTryFinally() {
        ssr.doTest(
            """
            try {
                println(0)
            } finally {
                println(1)
            }
            """, """
                fun a() {
                    <warning descr="SSR">try {
                        println(0)
                    } finally {
                        println(1)
                    }</warning>

                    try {
                        println(0)
                    } finally {
                        println(2)
                    }

                    try {
                        println(1)
                    } finally {
                        println(1)
                    }
                }
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

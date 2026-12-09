// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSLoopStatementTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testForLoop() {
        ssr.doTest(
            """
            for(i in 0..10) {
                println(i)
            }
            """, """
            fun a() {
                <warning descr="SSR">for(i in 0..10) {
                    println(i)
                }</warning>

                for(i in 0..9) {
                    println(i)
                }

                for(j in 0..10) {
                    println(j)
                }

                <warning descr="SSR">for(i in 0..10) println(i)</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhileLoop() {
        ssr.doTest(
            """
            while(true) {
                println(0)
            }
            """, """
            fun a() {
                <warning descr="SSR">while(true) {
                    println(0)
                }</warning>
            }

            fun b() {
                while(false) {
                    println(0)
                }
            }

            fun c() {
                while(true) {
                    println(1)
                }
            }

            fun d() {
                <warning descr="SSR">while(true) println(0)</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testDoWhileLoop() {
        ssr.doTest(
            """
            do {
                println(0)
            } while(true)
            """, """
            fun a() {
                <warning descr="SSR">do {
                    println(0)
                } while(true)</warning>
            }

            fun b() {
                 do {
                    println(0)
                } while(false)
            }

            fun c() {
                do {
                    println(1)
                } while(true)
            }

            fun d() {
                <warning descr="SSR">do println(0) while(true)</warning>
            }
        """.trimIndent()
        )
    }

    @Test
    fun testWhileTwoStatements() {
        ssr.doTest(
            "while ('_) { '_{2,2} }", """
        fun foo() {
            var x = true

            while (x)
                println()

            while (x) {
                println()
            }

            <warning descr="SSR">while (x) {
                println()
                println()
            }</warning>

        }
    """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

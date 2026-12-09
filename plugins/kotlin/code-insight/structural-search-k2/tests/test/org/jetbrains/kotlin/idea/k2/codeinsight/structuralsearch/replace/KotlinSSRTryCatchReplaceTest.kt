// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRTryCatchReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun `test try catch replacement empty before after multi line`() {
        ssr.doTest(searchPattern = """
            try {
                '_TRYBLOCK*
            } finally {
                '_FINALLYBEFORE*
                println("bar")
                '_FINALLYAFTER*
            }
        """.trimIndent(), replacePattern = """
            try {
                '_TRYBLOCK
            } catch (e: Throwable) {
                foo()
            } finally {
                '_FINALLYBEFORE
                println("bar")
                '_FINALLYAFTER
            }
        """.trimIndent(), match = """
            fun main() {
                try {
                    println("foo")
                } finally {
                    println("bar")
                }
            }
        """.trimIndent(), result = """
            fun main() {
                try {
                    println("foo")
                } catch (e: Throwable) {
                    foo()
                } finally {
                    println("bar")
                }
            }
        """.trimIndent(), reformat = true)
    }

    @Test
    fun `test try catch replacement empty before after same line`() {
        ssr.doTest(searchPattern = """
            try {
                '_TRYBLOCK*
            } finally {
                '_FINALLYBEFORE*
                println("bar")
                '_FINALLYAFTER*
            }
        """.trimIndent(), replacePattern = """
            try {
                '_TRYBLOCK
            } catch (e: Throwable) {
                foo()
            } finally {
                '_FINALLYBEFORE println("bar") '_FINALLYAFTER
            }
        """.trimIndent(), match = """
            fun main() {
                try {
                    println("foo")
                } finally {
                    println("bar")
                }
            }
        """.trimIndent(), result = """
            fun main() {
                try {
                    println("foo")
                } catch (e: Throwable) {
                    foo()
                } finally {
                    println("bar")
                }
            }
        """.trimIndent(), reformat = true)
    }

    @Test
    fun `test try catch replacement filled before after`() {
        ssr.doTest(searchPattern = """
            try {
                '_TRYBLOCK*
            } finally {
                '_FINALLYBEFORE*
                println("bar")
                '_FINALLYAFTER*
            }
        """.trimIndent(), replacePattern = """
            try {
                '_TRYBLOCK
            } catch (e: Throwable) {
                foo()
            } finally {
                '_FINALLYBEFORE
                println("bar")
                '_FINALLYAFTER
            }
        """.trimIndent(), match = """
            fun main() {
                try {
                    println("foo")
                } finally {
                    println("fooBar")
                    println("bar")
                    println("barFoo")
                }
            }
        """.trimIndent(), result = """
            fun main() {
                try {
                    println("foo")
                } catch (e: Throwable) {
                    foo()
                } finally {
                    println("fooBar")
                    println("bar")
                    println("barFoo")
                }
            }
        """.trimIndent(), reformat = true)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

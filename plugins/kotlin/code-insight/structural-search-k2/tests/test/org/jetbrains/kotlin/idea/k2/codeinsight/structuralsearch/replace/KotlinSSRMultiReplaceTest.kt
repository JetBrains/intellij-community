// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRMultiReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testMultiReplaceRemoveFirst() {
        ssr.doTest(
            searchPattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
            """.trimIndent(),
            replacePattern = """
                val '_ID2 = '_VALUE2
            """.trimIndent(),
            match = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                }
            """.trimIndent(),
            result = """
                fun main() {
                    val bar = "bar"
                }
            """.trimIndent(),
        )
    }

    @Test
    fun testMultiReplaceRemoveSecond() {
        ssr.doTest(
            searchPattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
            """.trimIndent(),
            replacePattern = """
                val '_ID1 = '_VALUE1
            """.trimIndent(),
            match = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                }
            """.trimIndent(),
            result = """
                fun main() {
                    val foo = "foo"
                }
            """.trimIndent(),
        )
    }

    @Test
    fun testMultiReplaceDoubleSecond() {
        ssr.doTest(
            searchPattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
            """.trimIndent(),
            replacePattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
                val x = '_VALUE2
            """.trimIndent(),
            match = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                }
            """.trimIndent(),
            result = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                    val x = "bar"
                }
            """.trimIndent(),
        )
    }

    @Test
    fun testMultiReplaceDoubleCopy() {
        ssr.doTest(
            searchPattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
            """.trimIndent(),
            replacePattern = """
                val '_ID1 = '_VALUE1
                val '_ID2 = '_VALUE2
                val x = '_VALUE1
                val y = '_VALUE2
            """.trimIndent(),
            match = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                }
            """.trimIndent(),
            result = """
                fun main() {
                    val foo = "foo"
                    val bar = "bar"
                    val x = "foo"
                    val y = "bar"
                }
            """.trimIndent(),
        )
    }

    @Test
    fun testRemoveAll() {
        ssr.doTest(
            searchPattern = """
                val '_ID1 = '_VALUE1
            """.trimIndent(),
            replacePattern = "",
            match = """
                fun main() {
                    val foo = "foo"
                }
            """.trimIndent(),
            result = """
                fun main() {
                }
            """.trimIndent(),
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

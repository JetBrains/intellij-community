// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRTargetedReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testTargetedField() {
        ssr.doTest(
            searchPattern = """
                class '_Class {  
                    val 'Field+ = '_Init?
                }
            """.trimIndent(),
            replacePattern = """
                val '_Field = 1
            """.trimIndent(),
            match = """
                class Foo {  
                    val bar = 0
                }
            """.trimIndent(),
            result = """
                class Foo {  
                    val bar = 1
                }
            """.trimIndent()
        )
    }

    @Test
    fun testTargetedFunction() {
        ssr.doTest(
            searchPattern = """
                class '_Class {  
                    fun 'Fun()
                }
            """.trimIndent(),
            replacePattern = "fun '_Fun()",
            match = """
                class Foo {  
                    fun bar(): Int = 0
                }
            """.trimIndent(),
            result = """
                class Foo {  
                    fun bar(): Int = 0
                }
            """.trimIndent()
        )
    }

    @Test
    fun testNestedFunction() {
        ssr.doTest(
            searchPattern = "'Fun('_Arg)",
            replacePattern = "'_Fun(\"foo\")",
            match = """
                fun foo(bar: String) {}

                fun main() {
                    foo("bar")
                }
            """.trimIndent(),
            result = """
                fun foo(bar: String) {}

                fun main() {
                    foo("foo")
                }
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRLambdaReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testLambdaCountFilterParam() {
        ssr.doTest(
            searchPattern = "{ '_PARAM* -> '_EXPR* }",
            replacePattern = "{ '_PARAM -> '_EXPR }",
            match = """
                fun foo(bar: () -> Unit)
                
                fun main() {
                    foo { }
                }
            """.trimIndent(),
            """
                fun foo(bar: () -> Unit)
                
                fun main() {
                    foo {  }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testLambdaFullTemplate() {
        ssr.doTest(
            searchPattern = "{ '_LAMBDA }",
            replacePattern = "{ '_LAMBDA }",
            match = """
                fun foo(bar: (Int) -> Unit)
                
                fun main() {
                    foo { i -> println(i) }
                }
            """.trimIndent(),
            """
                fun foo(bar: (Int) -> Unit)
                
                fun main() {
                    foo { i -> println(i) }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testLambdaFullTemplateMultipleParameters() {
        ssr.doTest(
            searchPattern = "{ '_LAMBDA }",
            replacePattern = "{ '_LAMBDA }",
            match = """
                fun foo(bar: (Int, String, Int) -> Unit)
                
                fun main() {
                    foo { i,  s  ,  i -> println(i) }
                }
            """.trimIndent(),
            """
                fun foo(bar: (Int, String, Int) -> Unit)
                
                fun main() {
                    foo { i,  s  ,  i -> println(i) }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testLambdaFullTypedTemplate() {
        ssr.doTest(
            searchPattern = "{ '_LAMBDA }",
            replacePattern = "{ '_LAMBDA }",
            match = """
                fun foo(bar: (Int) -> Unit)
                
                fun main() {
                    foo { i: Int -> println(i) }
                }
            """.trimIndent(),
            """
                fun foo(bar: (Int) -> Unit)
                
                fun main() {
                    foo { i: Int -> println(i) }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testLambdaCallArgument() {
        ssr.doTest(
            searchPattern = "'_FUNCTION.map { '_LAMBDA }",
            replacePattern = "'_FUNCTION.map { '_LAMBDA }",
            match = """
                fun main() {
                    listOf().map { i -> 4*i }
                }
            """.trimIndent(),
            """
                fun main() {
                    listOf().map { i -> 4*i }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testLambdaTypedArgument() {
        ssr.doTest(
            searchPattern = "{ '_PARAM -> '_BODY }",
            replacePattern = "{ '_PARAM -> '_BODY }",
            match = """
                fun main() {
                    val f = { one: Int -> one.toShort() }
                }
            """.trimIndent(),
            """
                fun main() {
                    val f = { one: Int -> one.toShort() }
                }
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSLambdaExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testEmpty() { ssr.doTest("{}", """
        var foo = 2.also <warning descr="SSR">{}</warning>
        val bar1 = 1.also { it.inc() }
        val bar2 = 1.also { it -> it.inc() }
    """.trimIndent()) }

    @Test
    fun testBody() { ssr.doTest("{ '_Expr+ }", """
        var foo = 2.also{}
        val bar1 = 1.also <warning descr="SSR">{ it.inc() }</warning>
        val bar2 = 1.also <warning descr="SSR">{ it -> it.inc() }</warning>
    """.trimIndent()) }

    @Test
    fun testExplicitIt() { ssr.doTest("{ it -> '_Expr+ }", """
        var foo = 2.also {}
        val bar1 = 1.also { it.inc() }
        val bar2 = 1.also <warning descr="SSR">{ it -> it.inc() }</warning>
    """.trimIndent()) }

    @Test
    fun testIdentity() { ssr.doTest("{ '_x -> '_x }", """
        val foo: (Int) -> Int = <warning descr="SSR">{ it -> it }</warning>
        val foo2: (Int) -> Int = { 1 }
        var bar1: (Int) -> Unit = {}
        val bar2: () -> Int = { 1 }
        val bar3: (Int) -> Int = { it -> 1 }
    """.trimIndent()) }

    @Test
    fun testAnnotated() { ssr.doTest("@Ann { println() }", """
        @Target(AnnotationTarget.FUNCTION)
        annotation class Ann

        fun annotatedLambda() = <warning descr="SSR"><warning descr="[RUNTIME_ANNOTATION_ON_LAMBDA_IS_NOT_RETAINED]">@Ann</warning> { println() }</warning>
        fun notAnnotatedLambda() = { println() }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

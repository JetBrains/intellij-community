// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSStringTemplateEntryTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testLiteral() { ssr.doTest(""" "foo" """, """
        val foo = <warning descr="SSR">"foo"</warning>
        val bar = "bar"
    """.trimIndent()) }

    @Test
    fun testLiteralRegex() { ssr.doTest(""" "'_:[regex( . )] + '_:[regex( . )]" """, """
        val foo1 = <warning descr="SSR">"1 + 1"</warning>
        val foo2 = <warning descr="SSR">"2 + 8"</warning>
        val bar1 = "1 - 1"
        val bar2 = "1 + 99"
    """.trimIndent()) }

    @Test
    fun testSimpleName() { ssr.doTest(""" "${"$"}foo" """, """
        val foo = 1
        val foo2 = 1
        val bar = <warning descr="SSR">"${'$'}foo"</warning>
        val bar2 = "foo"
        val bar3 = " ${'$'}foo"
    """.trimIndent()) }

    @Test
    fun testLongTemplate() { ssr.doTest(""" "${"$"}{1 + 1}" """, """
        val foo = <warning descr="SSR">"${'$'}{1 + 1}"</warning>
        val bar1 = "2"
        val bar2 = "1 + 1"
        val bar3 = "${'$'}{2 + 0}"
    """.trimIndent()) }

    @Test
    fun testEscape() { ssr.doTest(""" "foo\\n" """, """
        val foo = <warning descr="SSR">"foo\n"</warning>
        val bar = ""${'"'}foo\n""${'"'}
    """.trimIndent()) }

    @Test
    fun testNested() { ssr.doTest(""" "${"$"}foo + 1 = ${"$"}{"${"$"}{foo + 1}"}" """, """
        val foo = 2
        val bar = <warning descr="SSR">"${'$'}foo + 1 = ${'$'}{"${'$'}{foo + 1}"}"</warning>
        val bar2 = "${'$'}foo + 1 = ${'$'}{foo + 1}"
    """.trimIndent()) }

    @Test
    fun testSingleVariable() { ssr.doTest(""" "'_" """, """
        val foo = <warning descr="SSR">"foo"</warning>
        val bar = "ba${'$'}{'r'}"
        val bar2 = "${'$'}foo"
        val bar3 = "\n"
        val bar4 = "${'$'}{'.'}"
    """.trimIndent()) }

    @Test
    fun testAllStrings() { ssr.doTest(""" "$$'_*" """, """
        val bar = 20
        val foo1 = <warning descr="SSR">"foo"</warning>
        val foo2 = <warning descr="SSR">"bar: bar"</warning>
        val foo3 = <warning descr="SSR">""</warning>
        val foo4 = <warning descr="SSR">"bar: ${'$'}{ bar + 1 }"</warning>
        val foo5 = <warning descr="SSR">"bar: ${'$'}{ <warning descr="SSR">"${'$'}bar"</warning> }"</warning>
        val foo6 = <warning descr="SSR">"bar: ${'$'}bar, bar - 1: ${'$'}{ bar - 1 }\n"</warning>
        val foo7 = <warning descr="SSR">(<warning descr="SSR">"foo"</warning>)</warning>
        val foo8 = <warning descr="SSR">(<warning descr="SSR">(<warning descr="SSR">"foo"</warning>)</warning>)</warning>
    """.trimIndent()) }

    @Test
    fun testStringsContainingLongTemplate() { ssr.doTest(""" "$$'_*${'$'}{ '_ }$$'_*" """, """
        val bar = 20
        val foo1 = "foo"
        val foo2 = "bar: bar"
        val foo3 = ""
        val foo4 = <warning descr="SSR">"bar: ${'$'}{ bar + 1 }"</warning>
        val foo5 = <warning descr="SSR">"bar: ${'$'}{ <warning descr="SSR">"${'$'}{ bar }"</warning> }"</warning>
        val foo6 = <warning descr="SSR">"bar: ${'$'}bar, bar - 1: ${'$'}{ bar - 1 }"</warning>
    """.trimIndent()) }

    @Test
    fun testStringWithBinaryExpression() { ssr.doTest(""" "${"$"}{3 * 2 + 1}" """, """
        val a = <warning descr="SSR">"${'$'}{3 * 2 + 1}"</warning>

        val b = "${'$'}{3 * (2 + 1)}"
    """.trimIndent()) }

    @Test
    fun testStringBracesTemplate() { ssr.doTest(""" "Hello world! ${"$"}a" """, """
        val a = 0

        val b = <warning descr="SSR">"Hello world! ${'$'}a"</warning>

        val c = <warning descr="SSR">"Hello world! ${'$'}{a}"</warning>
    """.trimIndent()) }

    @Test
    fun testStringBracesTemplateQuery() { ssr.doTest(""" "Hello world! ${"$"}{a}" """, """
        val a = 0

        val b = "Hello world! ${'$'}a"

        val c = <warning descr="SSR">"Hello world! ${'$'}{a}"</warning>
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

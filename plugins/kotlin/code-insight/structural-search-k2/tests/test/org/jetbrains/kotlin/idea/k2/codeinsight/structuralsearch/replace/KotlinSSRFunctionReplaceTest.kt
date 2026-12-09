// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRFunctionReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testVisibilityModifierCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM*)",
            replacePattern = "fun '_ID('_PARAM)",
            match = "public fun foo() {}",
            result = "public fun foo() {}"
        )
    }

    @Test
    fun testVisibilityModifierRemoval() {
        ssr.doTest(
            searchPattern = "public fun '_ID('_PARAM*)",
            replacePattern = "fun '_ID('_PARAM)",
            match = "public fun foo() {}",
            result = "fun foo() {}"
        )
    }

    @Test
    fun testVisibilityModifierReplace() {
        ssr.doTest(
            searchPattern = "public fun '_ID('_PARAM*)",
            replacePattern = "private fun '_ID('_PARAM)",
            match = "public fun foo() {}",
            result = "private fun foo() {}"
        )
    }

    @Test
    fun testVisibilityModifierFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM*)",
            replacePattern = "fun '_ID('_PARAM)",
            match = "public  fun foo() {}",
            result = "public  fun foo() {}"
        )
    }
    
    @Test
    fun testFunctionParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM)",
            replacePattern = "fun '_ID('_PARAM)",
            match = "public fun foo(bar  :  Int  =  0)  {}",
            result = "public fun foo(bar  :  Int  =  0)  {}"
        )
    }

    @Test
    fun testFunctionTypedParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM : '_TYPE)",
            replacePattern = "fun '_ID('_PARAM : '_TYPE)",
            match = "public fun foo(bar : Int  =  0)  {}",
            result = "public fun foo(bar : Int  =  0)  {}"
        )
    }

    @Test
    fun testFunctionMultipleTypedParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM* : '_TYPE)",
            replacePattern = "fun '_ID('_PARAM : '_TYPE)",
            match = "public fun foo(bar : Int  =  0, baz : Boolean = true)  {}",
            result = "public fun foo(bar : Int  =  0, baz : Boolean = true)  {}"
        )
    }

    @Test
    fun testFunctionDefaultParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM : '_TYPE = '_INIT)",
            replacePattern = "fun '_ID('_PARAM : '_TYPE = '_INIT)",
            match = "public fun foo(bar : Int = 0)  {}",
            result = "public fun foo(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testFunctionMultipleDefaultParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM* : '_TYPE = '_INIT)",
            replacePattern = "fun '_ID('_PARAM : '_TYPE = '_INIT)",
            match = "public fun foo(bar : Int = 0, baz : Boolean = true)  {}",
            result = "public fun foo(bar : Int = 0, baz : Boolean = true)  {}"
        )
    }

    @Test
    fun testFunctionMultiParamCountFilter() {
        ssr.doTest(
            searchPattern = "fun '_ID('_PARAM*)",
            replacePattern = "fun '_ID('_PARAM)",
            match = "fun foo(one: Int, two: Double) {}",
            result = "fun foo(one: Int, two: Double) {}"
        )
    }

    @Test
    fun testFunctionInitializer() {
        ssr.doTest(
            searchPattern = "'_ID()",
            replacePattern = "'_ID()",
            match = """
                    class Foo
                    fun foo() = Foo()
                """.trimIndent(),
            result = """
                    class Foo
                    fun foo() = Foo()
                """.trimIndent()
        )
    }

    @Test
    fun testExtensionSearchPattern() {
        ssr.doTest(
            searchPattern = "fun '_RECEIVER{0,1}.'_COLLECTOR()",
            replacePattern = "fun '_RECEIVER.'_COLLECTOR()",
            match = """
                    fun foo() { }
                """.trimIndent(),
            result = """
                    fun foo() { }
                """.trimIndent()
        )
    }

    @Test
    fun testExtensionFunction() {
        ssr.doTest(
            searchPattern = "fun '_RECEIVER{0,1}.'_COLLECTOR(): Int",
            replacePattern = "fun '_RECEIVER.'_COLLECTOR(): Int",
            match = """
                    fun Number.foo(): Int { return 0 }
                """.trimIndent(),
            result = """
                    fun Number.foo(): Int { return 0 }
                """.trimIndent()
        )
    }

    @Test
    fun testTrailingComment() {
        ssr.doTest(
            searchPattern = "fun '_ID()",
            replacePattern = "fun '_ID()",
            match = "public fun foo() = Unit // comment",
            result = "public fun foo() = Unit // comment"
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

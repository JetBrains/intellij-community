// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRClassReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testClassModifierReplacement() {
        ssr.doTest(
            searchPattern = "public class '_ID('_PARAM : '_TYPE)",
            replacePattern = "internal class '_ID('_PARAM : '_TYPE)",
            match = "public class Foo(bar : Int = 0)  {}",
            result = "internal class Foo(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testConstructorFormatCopy() {
        ssr.doTest(
            searchPattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            replacePattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            match = "class Foo(bar : Int = 0)  {}",
            result = "class Foo(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testConstructorModifier() {
        ssr.doTest(
            searchPattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            replacePattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            match = "class Foo private constructor(bar : Int = 0)  {}",
            result = "class Foo private constructor(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testConstructorModifierReplace() {
        ssr.doTest(
            searchPattern = "class '_ID private constructor('_PARAM : '_TYPE = '_INIT)",
            replacePattern = "class '_ID public constructor('_PARAM : '_TYPE = '_INIT)",
            match = "class Foo private constructor(bar : Int = 0)  {}",
            result = "class Foo public constructor(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testConstructorNamedParameter() {
        ssr.doTest(
            searchPattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            replacePattern = "class '_ID('_PARAM : '_TYPE = '_INIT)",
            match = "class Foo(bar : Int = 0)  {}",
            result = "class Foo(bar : Int = 0)  {}"
        )
    }

    @Test
    fun testConstructorParameterFormatCopy() {
        ssr.doTest(
            searchPattern = "class '_ID('_PARAM : '_TYPE)",
            replacePattern = "class '_ID('_PARAM : '_TYPE)",
            match = "class Foo(bar : Int  =  0)  {}",
            result = "class Foo(bar : Int  =  0)  {}"
        )
    }

    @Test
    fun testClassSuperTypesFormatCopy() {
        ssr.doTest(
            searchPattern = "class '_ID()",
            replacePattern = "class '_ID()",
            match = "class Foo()  :  Cloneable  ,  Any()  {}",
            result = "class Foo()  :  Cloneable  ,  Any()  {}"
        )
    }

    @Test
    fun testClassSuperTypesFormatNoBodyCopy() {
        ssr.doTest(
            searchPattern = "class '_ID",
            replacePattern = "class '_ID",
            match = """
                interface Foo
                interface Bar

                class FooBar  :  Foo  ,  Bar
            """.trimIndent(),
            result = """
                interface Foo
                interface Bar

                class FooBar  :  Foo  ,  Bar
            """.trimIndent()
        )
    }

    @Test
    fun testAnnotatedClassCountFilter() {
        ssr.doTest(
            searchPattern = "@'_ANN* class '_ID('_PARAM : '_TYPE)",
            replacePattern = "@'_ANN class '_ID('_PARAM : '_TYPE)",
            match = "class Foo(bar : Int) {}",
            result = "class Foo(bar : Int) {}"
        )
    }

    @Test
    fun testClassExtensionCountFilter() {
        ssr.doTest(
            searchPattern = "class '_ID() : '_INTFACE*",
            replacePattern = "class '_ID() : '_INTFACE",
            match = "class Foo() {}",
            result = "class Foo() {}"
        )
    }

    @Test
    fun testClassTypeParamCountFilter() {
        ssr.doTest(
            searchPattern = "class '_ID<'_TYPE*>()",
            replacePattern = "class '_ID<'_TYPE>()",
            match = "class Foo() {}",
            result = "class Foo() {}"
        )
    }

    @Test
    fun testSimpleClassReplacement() {
        ssr.doTest(
            searchPattern = "class '_ID",
            replacePattern = "class '_ID",
            match = """
                class Foo(bar: Int) {
                    val a = "prop"
                }
            """.trimIndent(),
            result = """
                class Foo(bar: Int) {
                    val a = "prop"
                }
            """.trimIndent()
        )
    }

    @Test
    fun testSimpleClassConstructorReplacement() {
        ssr.doTest(
            searchPattern = "class '_ID('_PAR : '_TYPE)",
            replacePattern = "class '_ID('_PAR : '_TYPE)",
            match = """
                class Foo(val bar : Int)
            """.trimIndent(),
            result = """
                class Foo(val bar : Int)
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

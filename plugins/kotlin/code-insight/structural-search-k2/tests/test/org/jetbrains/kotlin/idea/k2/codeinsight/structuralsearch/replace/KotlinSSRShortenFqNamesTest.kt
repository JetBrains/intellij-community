// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.application.options.CodeStyle
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRShortenFqNamesTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val myFixture by codeInsightFixture
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testPropertyTypeShortenFQReplacement() {
        ssr.doTest(
            searchPattern = "var '_ID : '_TYPE",
            replacePattern = "var '_ID : java.io.File)",
            match = "fun main() { var foo: String }",
            result = """
                import java.io.File
                
                fun main() { var foo : File }
            """.trimIndent(),
            shortenFqNames = true
        )
    }

    @Test
    fun testPropertyTypeNoShortenFQReplacement() {
        ssr.doTest(
            searchPattern = "var '_ID : '_TYPE",
            replacePattern = "var '_ID : java.io.File)",
            match = "fun main() { var foo: String }",
            result = "fun main() { var foo : java.io.File }",
            shortenFqNames = false
        )
    }

    @Test
    fun testReformattingAfterShorten() {
        assert(CodeStyle.getSettings(myFixture.project).defaultRightMargin == 120) // make sure the right margin default hasn't changed
        ssr.doTest(
            searchPattern = "tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(Collections.singletonList(Foo(\"B\")))",
            replacePattern = "tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(java.util.Collections.singletonList(Bar(\"B\")))",
            match = """
                import java.util.*
                
                fun tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(x: List<String>) {
                    TODO()
                    tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(Collections.singletonList(Foo("B")))
                }
            """.trimIndent(),
            result ="""
                import java.util.*
                
                fun tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(x: List<String>) {
                    TODO()
                    tttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttttt(
                        Collections.singletonList(
                            Bar("B")
                        )
                    )
                }
            """.trimIndent(),
            shortenFqNames = true,
            reformat = true
        )
    }

    // Resulting replacement is not valid Kotlin code but it makes more sense to do this replacement
    @Test
    fun testExtensionFunctionNoFqReplacement() {
        myFixture.addFileToProject("Utils.kt", """
            package foo.bar
            
            fun Int.searchCall() { }
            fun Int.replaceCall() { }
        """.trimIndent())
        ssr.doTest(
            searchPattern = "'_REC.searchCall()",
            replacePattern = "'_REC.foo.bar.replaceCall()",
            match = """
                package test
                
                import foo.bar.searchCall
                
                fun main() {               
                  0.searchCall()
                }
            """.trimIndent(),
            result = """
                package test
                
                import foo.bar.searchCall
                
                fun main() {               
                  0.foo.bar.replaceCall()
                }
            """.trimIndent(),
            shortenFqNames = false
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

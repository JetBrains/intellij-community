// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRIfReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testIfThenMultiLineFormat() {
        ssr.doTest(
            searchPattern = "if('_VAR) { '_STATEMENT }",
            replacePattern = """
                if ('_VAR) {
                    '_STATEMENT
                }
            """.trimIndent(),
            match = """
                fun main() {
                    var x = 0
                    if (x == 0) {
                        println()
                    }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    var x = 0
                    if (x == 0) {
                        println()
                    }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testIfThenSingleLineFormat() {
        ssr.doTest(
            searchPattern = "if('_VAR) { '_STATEMENT }",
            replacePattern = """
                if ('_VAR) { '_STATEMENT }
            """.trimIndent(),
            match = """
                fun main() {
                    var x = 0
                    if (x == 0) {
                        println()
                    }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    var x = 0
                    if (x == 0) { println() }
                }
            """.trimIndent()
        )
    }

    @Test
    fun testIfThenNoBracketsFormat() {
        ssr.doTest(
            searchPattern = "if('_VAR) { '_STATEMENT }",
            replacePattern = """
                if ('_VAR) '_STATEMENT
            """.trimIndent(),
            match = """
                fun main() {
                    var x = 0
                    if (x == 0) {
                        println()
                    }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    var x = 0
                    if (x == 0) println()
                }
            """.trimIndent()
        )
    }


    @Test
    fun testIfElseNoBracketsFormat() {
        ssr.doTest(
            searchPattern = "if('_VAR) { '_STATEMENT }",
            replacePattern = """
                if ('_VAR) '_STATEMENT else '_STATEMENT
            """.trimIndent(),
            match = """
                fun main() {
                    var x = 0
                    if (x == 0) {
                        println()
                    }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    var x = 0
                    if (x == 0) println() else println()
                }
            """.trimIndent()
        )
    }

    @Test
    fun testIfElseSpacing() {
        ssr.doTest(
            searchPattern = "if('_VAR) { '_STATEMENTS* }",
            replacePattern = """
                if ('_VAR) {
                
                } else {
                    '_STATEMENTS
                }
            """.trimIndent(),
            match = """
                fun main() {
                    if (true) {
                      val a = 5
                      
                      val b = true
                    }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    if (true) {
                
                    } else {
                        val a = 5
                
                        val b = true
                    }
                }
            """.trimIndent(),
            reformat = true
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

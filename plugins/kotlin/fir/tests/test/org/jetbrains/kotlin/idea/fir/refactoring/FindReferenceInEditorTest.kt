// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.refactoring

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.refactoring.inline.codeInliner.findSimpleNameReference
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
class FindReferenceInEditorTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test function, caret at start`(): Unit = doTest(
        """
            fun test() {}
            fun println(any: Any) {}
            fun usage() {
                println(<caret>test())
            }
        """.trimIndent()
    )

    @Test
    fun `test function, caret at end`(): Unit = doTest(
        """
            fun test() {}
            fun println(any: Any) {}
            fun usage() {
                println(test<caret>())
            }
        """.trimIndent()
    )

    @Test
    fun `test function, caret at middle`(): Unit = doTest(
        """
            fun test() {}
            fun println(any: Any) {}
            fun usage() {
                println(te<caret>st())
            }
        """.trimIndent()
    )

    @Test
    fun `test short function, caret at start`(): Unit = doTest(
        """
            fun t() {}
            fun println(any: Any) {}
            fun usage() {
                println(<caret>t())
            }
        """.trimIndent()
    )

    @Test
    fun `test short function, caret at end`(): Unit = doTest(
        """
            fun t() {}
            fun println(any: Any) {}
            fun usage() {
                println(t<caret>())
            }
        """.trimIndent()
    )

    @Test
    fun `test println function`(): Unit = doTest(
        """
            fun println(any: Any) {}
            fun test() {}
            fun usage() {
                println<caret>(test())
            }
        """.trimIndent()
    )

    @Test
    fun `test property, caret at start`(): Unit = doTest(
        """
            val name = "name"
            fun println(any: Any) {}
            fun usage() {
                println(<caret>name)
            }
        """.trimIndent()
    )

    @Test
    fun `test property, caret at end`(): Unit = doTest(
        """
            val name = "name"
            fun println(any: Any) {}
            fun usage() {
                println(name<caret>)
            }
        """.trimIndent()
    )

    @Test
    fun `test property, caret at middle`(): Unit = doTest(
        """
            val name = "name"
            fun println(any: Any) {}
            fun usage() {
                println(na<caret>me)
            }
        """.trimIndent()
    )

    @Test
    fun `test short property, caret at start`(): Unit = doTest(
        """
            val v = "name"
            fun println(any: Any) {}
            fun usage() {
                println(<caret>v)
            }
        """.trimIndent()
    )

    @Test
    fun `test short property, caret at end`(): Unit = doTest(
        """
            val v = "name"
            fun println(any: Any) {}
            fun usage() {
                println(v<caret>)
            }
        """.trimIndent()
    )

    private fun doTest(text: String) {
        val file = myFixture.configureByText("dummy.kt", text) as KtFile
        runReadAction {
            val reference = myFixture.editor.findSimpleNameReference()
            assertInstanceOf(KtSimpleNameReference::class.java, reference)
            assertEquals(file.declarations.first(), reference?.resolve())
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.formatter

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Tests for stripping trailing whitespaces in KDoc comments, and for leaving every other kind of
 * comment untouched.
 * This is intentionally not using testdata because trailing whitespaces are stripped when comparing the files.
 */
@TestApplication
class K2CommentTrailingWhitespaceFormatterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testTrailingWhitespaceRemovedOnEveryKDocLine(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**\n" +
            " * Summary line.   \n" +
            " *   \n" +
            " * Detailed text.\t\n" +
            " *\n" +
            " * @param value the value \n" +
            " * @return the result \n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        val expected =
            "/**\n" +
            " * Summary line.\n" +
            " *\n" +
            " * Detailed text.\n" +
            " *\n" +
            " * @param value the value\n" +
            " * @return the result\n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        doReformatTest(before, expected)
    }

    @Test
    fun testTrailingWhitespaceIsKeptWhenKDocFormattingIsDisabled(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/**\n" +
            " * Summary line.   \n" +
            " *   \n" +
            " * @param value the value \n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        configureCodeStyleAndRun(
            myFixture.project,
            configurator = { it.kotlinCustomSettings.ENABLE_KDOC_FORMATTING = false },
        ) {
            timeoutRunBlocking(timeout = 1.minutes) { doReformatTest(text, text) }
        }
    }

    @Test
    fun testTrailingWhitespaceAfterMarkdownLinks(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**\n" +
            " * See [Foo]  \n" +
            " * [com.example.Bar]  \n" +
            " * Use [Foo] and [Bar]  \n" +
            " * Ref [foo][bar]  \n" +
            " */\n" +
            "fun foo() {}"

        val expected =
            "/**\n" +
            " * See [Foo]\n" +
            " * [com.example.Bar]\n" +
            " * Use [Foo] and [Bar]\n" +
            " * Ref [foo][bar]\n" +
            " */\n" +
            "fun foo() {}"

        doReformatTest(before, expected)
    }

    @Test
    fun testTrailingWhitespaceInBlockTagsWithLinks(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**\n" +
            " * Summary \n" +
            " *\n" +
            " * @param[value] the value \n" +
            " * @return [Foo] \n" +
            " * @see [Bar] \n" +
            " * @throws IllegalStateException on error \n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        val expected =
            "/**\n" +
            " * Summary\n" +
            " *\n" +
            " * @param[value] the value\n" +
            " * @return [Foo]\n" +
            " * @see [Bar]\n" +
            " * @throws IllegalStateException on error\n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        doReformatTest(before, expected)
    }

    @Test
    fun testTrailingWhitespaceInIndentedCodeBlock(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**\n" +
            " * Example:\n" +
            " *\n" +
            " *     val a = 1  \n" +
            " *     println(a)  \n" +
            " */\n" +
            "fun foo() {}"

        val expected =
            "/**\n" +
            " * Example:\n" +
            " *\n" +
            " *     val a = 1\n" +
            " *     println(a)\n" +
            " */\n" +
            "fun foo() {}"

        doReformatTest(before, expected)
    }

    @Test
    fun testTrailingWhitespaceInFencedCodeBlock(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**\n" +
            " * ```  \n" +
            " * val a = 1  \n" +
            " * ```  \n" +
            " */\n" +
            "fun foo() {}"

        val expected =
            "/**\n" +
            " * ```\n" +
            " * val a = 1\n" +
            " * ```\n" +
            " */\n" +
            "fun foo() {}"

        doReformatTest(before, expected)
    }

    @Test
    fun testInteriorWhitespaceAndOpeningLinePreserved(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val before =
            "/**  \n" +
            " * a  b  \n" +
            " * [Foo]bar  \n" +
            " */\n" +
            "fun foo() {}"

        val expected =
            "/**\n" +
            " * a  b\n" +
            " * [Foo]bar\n" +
            " */\n" +
            "fun foo() {}"

        doReformatTest(before, expected)
    }

    @Test
    fun testCleanKDocWithLinksIsUnchanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/**\n" +
            " * Summary with [Foo].\n" +
            " *\n" +
            " * @param value see [Bar]\n" +
            " * @return [Baz]\n" +
            " */\n" +
            "fun foo(value: Int): Int = value"

        doReformatTest(text, text)
    }

    @Test
    fun testSingleLineKDocWithLinkIsUnchanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/** [Foo] */\n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testMultilineBlockCommentIsNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/*\n" +
            " * Block comment summary  \n" +
            " * second line\t\n" +
            " *  \n" +
            " * last line  \n" +
            " */\n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testMultilineBlockCommentWithoutAsterisksIsNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/*\n" +
            "   first  \n" +
            "   second\t\n" +
            "*/\n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testSingleLineLineCommentIsNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // A trailing whitespace in a single-line `//` comment is part of the comment token and must be left as-is.
        val text =
            "// a single-line comment  \n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testConsecutiveSingleLineCommentsAreNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "// first line  \n" +
            "// second line  \n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testSingleLineBlockCommentIsNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "/* a single-line block comment */\n" +
            "fun foo() {}"

        doReformatTest(text, text)
    }

    @Test
    fun testBlockCommentInsideFunctionBodyIsNotChanged(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val text =
            "fun foo() {\n" +
            "    /*\n" +
            "     * inside body  \n" +
            "     * second line\t\n" +
            "     */\n" +
            "    println()\n" +
            "}"

        doReformatTest(text, text)
    }

    private suspend fun doReformatTest(before: String, expected: String) {
        val file = myFixture.configureByText("A.kt", before)
        val project = myFixture.project
        withContext(Dispatchers.EDT) {
            project.executeWriteCommand("Reformat") {
                CodeStyleManager.getInstance(project).reformat(file)
            }
        }

        assertEquals(expected, readAction { file.text })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

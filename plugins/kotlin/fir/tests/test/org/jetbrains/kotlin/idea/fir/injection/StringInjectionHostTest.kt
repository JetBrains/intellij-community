// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.injection

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class StringInjectionHostTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testRegular(): Unit = runReadAction {
        with(quoted("")) {
            checkInjection("", mapOf(0 to 1))
            assertOneLine()
        }
        with(quoted("a")) {
            checkInjection("a", mapOf(0 to 1, 1 to 2))
            assertOneLine()
        }
        with(quoted("ab")) {
            checkInjection("ab", mapOf(0 to 1, 1 to 2, 2 to 3))
            checkInjection("a", mapOf(0 to 1, 1 to 2), rangeInHost = TextRange(1, 2))
            checkInjection("b", mapOf(0 to 2, 1 to 3), rangeInHost = TextRange(2, 3))
            assertOneLine()
        }
    }

    @Test
    fun testInterpolation1(): Unit = checkAllRanges("a \$b c")
    @Test
    fun testInterpolation2(): Unit = checkAllRanges("a \${b} c")
    @Test
    fun testInterpolation3(): Unit = checkAllRanges("a\${b}c")
    @Test
    fun testInterpolation4(): Unit = checkAllRanges("a \${b.foo()} c")

    @Test
    fun testUnclosedSimpleLiteral(): Unit = runReadAction {
        assertFalse(stringExpression("\"").isValidHost)
        assertFalse(stringExpression("\"a").isValidHost)
    }

    @Test
    fun testEscapeSequences(): Unit = runReadAction {
        with(quoted("\\t")) {
            checkInjection("\t", mapOf(0 to 1, 1 to 3))
            assertNoInjection(TextRange(1, 2))
            assertNoInjection(TextRange(2, 3))
            assertOneLine()
        }

        with(quoted("a\\tb")) {
            checkInjection("a\tb", mapOf(0 to 1, 1 to 2, 2 to 4, 3 to 5))
            checkInjection("a", mapOf(0 to 1, 1 to 2), rangeInHost = TextRange(1, 2))
            assertNoInjection(TextRange(1, 3))
            checkInjection("a\t", mapOf(0 to 1, 1 to 2, 2 to 4), rangeInHost = TextRange(1, 4))
            checkInjection("\t", mapOf(0 to 2, 1 to 4), rangeInHost = TextRange(2, 4))
            checkInjection("\tb", mapOf(0 to 2, 1 to 4, 2 to 5), rangeInHost = TextRange(2, 5))
            assertOneLine()
        }
    }

    @Test
    fun testTripleQuotes(): Unit = runReadAction {
        with(tripleQuoted("")) {
            checkInjection("", mapOf(0 to 3))
            assertMultiLine()
        }
        with(tripleQuoted("a")) {
            checkInjection("a", mapOf(0 to 3, 1 to 4))
            assertMultiLine()
        }
        with(tripleQuoted("ab")) {
            checkInjection("ab", mapOf(0 to 3, 1 to 4, 2 to 5))
            checkInjection("a", mapOf(0 to 3, 1 to 4), rangeInHost = TextRange(3, 4))
            checkInjection("b", mapOf(0 to 4, 1 to 5), rangeInHost = TextRange(4, 5))
            assertMultiLine()
        }
    }

    @Test
    fun testEscapeSequenceInTripleQuotes(): Unit = runReadAction {
        with(tripleQuoted("\\t")) {
            checkInjection("\\t", mapOf(0 to 3, 1 to 4, 2 to 5))
            checkInjection("\\", mapOf(0 to 3, 1 to 4), rangeInHost = TextRange(3, 4))
            checkInjection("t", mapOf(0 to 4, 1 to 5), rangeInHost = TextRange(4, 5))
            assertMultiLine()
        }
    }

    @Test
    fun testMultiLine(): Unit = runReadAction {
        with(tripleQuoted("a\nb")) {
            checkInjection("a\nb", mapOf(0 to 3, 1 to 4, 2 to 5, 3 to 6))
            assertMultiLine()
        }
    }

    @Test
    fun testProvideOffsetsForDecodablePartOfUndecodableString(): Unit = runReadAction {
        val undecodable = stringExpression(""""{\\d\}"""")
        val escaper = undecodable.createLiteralTextEscaper()
        val undecodableRange = undecodable.text.rangeOf("""\\d\""")

        val decoded = StringBuilder()
        assertFalse(escaper.decode(undecodableRange, decoded))
        assertEquals("""\d""", decoded.toString())

        val mapping = (0..undecodableRange.length).associateWith { escaper.getOffsetInHost(it, undecodableRange) }
        assertEquals(
            mapOf(
                0 to 2,
                1 to 4,
                2 to 5,
                3 to -1,
                4 to -1
            ),
            mapping
        )
    }

    private fun quoted(s: String): KtStringTemplateExpression {
        return stringExpression("\"$s\"")
    }

    private fun tripleQuoted(s: String): KtStringTemplateExpression {
        return stringExpression("\"\"\"$s\"\"\"")
    }

    private fun stringExpression(s: String): KtStringTemplateExpression {
        return KtPsiFactory(myFixture.project).createExpression(s) as KtStringTemplateExpression
    }

    private fun KtStringTemplateExpression.assertNoInjection(range: TextRange): KtStringTemplateExpression {
        assertTrue(isValidHost)
        assertFalse(createLiteralTextEscaper().decode(range, StringBuilder()))
        return this
    }

    private fun KtStringTemplateExpression.assertOneLine() {
        assertTrue(createLiteralTextEscaper().isOneLine)
    }

    private fun KtStringTemplateExpression.assertMultiLine() {
        assertFalse(createLiteralTextEscaper().isOneLine)
    }

    private fun checkAllRanges(str: String): Unit = runReadAction {
        with(quoted(str)) {
            checkInjection(str, (0..str.length).associateWith { it + 1 })
            assertOneLine()
        }
    }

    private fun KtStringTemplateExpression.checkInjection(
        decoded: String, targetToSourceOffsets: Map<Int, Int>, rangeInHost: TextRange? = null
    ) {
        assertTrue(isValidHost)
        for (prefix in listOf("", "prefix")) {
            val escaper = createLiteralTextEscaper()
            val chars = StringBuilder(prefix)
            val range = rangeInHost ?: escaper.relevantTextRange

            assertTrue(escaper.decode(range, chars))
            assertEquals(decoded, chars.substring(prefix.length))

            val extendedOffsets = HashMap(targetToSourceOffsets)
            val beforeStart = targetToSourceOffsets.keys.minOrNull()!! - 1
            if (beforeStart >= 0) {
                extendedOffsets[beforeStart] = -1
            }
            extendedOffsets[targetToSourceOffsets.keys.maxOrNull()!! + 1] = -1
            for ((target, source) in extendedOffsets) {
                assertEquals(source, escaper.getOffsetInHost(target, range), "Wrong source offset for $target")
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

private fun String.rangeOf(inner: String): TextRange = indexOf(inner).let { TextRange.from(it, inner.length) }

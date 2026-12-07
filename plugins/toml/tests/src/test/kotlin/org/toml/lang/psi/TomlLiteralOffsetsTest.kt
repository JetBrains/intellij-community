/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.lang.psi

import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.tree.IElementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import org.toml.lang.psi.TomlElementTypes.BASIC_STRING
import org.toml.lang.psi.TomlElementTypes.LITERAL_STRING
import org.toml.lang.psi.TomlElementTypes.MULTILINE_BASIC_STRING
import org.toml.lang.psi.TomlElementTypes.MULTILINE_LITERAL_STRING
import org.toml.lang.psi.ext.offsetsForTomlText

@ParameterizedClass(name = "{index}: {1}")
@MethodSource("data")
class TomlLiteralOffsetsTest(private val type: IElementType, private val text: String) {

    @Test
    fun test(): Unit = doTest()

    companion object {
        @JvmStatic
        fun data(): Collection<Array<Any>> = listOf(
            arrayOf(BASIC_STRING, """|"|foo|"|"""),
            arrayOf(BASIC_STRING, """|"|\nfo\u0020o|"|"""),
            arrayOf(BASIC_STRING, """|"|\"|"|"""),
            arrayOf(BASIC_STRING, """|"|bar||"""),

            arrayOf(LITERAL_STRING, """|'|foo|'|"""),
            arrayOf(LITERAL_STRING, """|'|\nfo\u0020o|'|"""),
            arrayOf(LITERAL_STRING, """|'|"|'|"""),
            arrayOf(LITERAL_STRING, """|'|bar||"""),

            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|foo|\"\"\"|"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|\\nfo\\u0020\n|\"\"\"|"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|\\\"|\"\"\"|"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|bar||"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|bar\"\"||"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|say \"hi\"|\"\"\"|"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"|\"\"|\"\"\"|"),
            arrayOf(MULTILINE_BASIC_STRING, "|\"\"\"||\"\"\"|"),

            arrayOf(MULTILINE_LITERAL_STRING, """|'''|foo|'''|"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|\n
                fo\u0020o|'''|""".trimIndent()
            ),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|don't|'''|"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|bar||"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|bar''||"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|say 'hi'|'''|"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''|''|'''|"""),
            arrayOf(MULTILINE_LITERAL_STRING, """|'''||'''|""")
        )
    }

    private fun doTest() {
        val offsets = offsetsForTomlText(
            LeafPsiElement(
                type,
                text.replace("|", "")
            )
        )
        val expected = makeOffsets(text)
        assertEquals(expected, offsets)
    }

    private fun makeOffsets(text: String): LiteralOffsets {
        val parts = text.split('|')
        assert(parts.size == 5)
        val prefixEnd = parts[0].length
        val openDelimEnd = prefixEnd + parts[1].length
        val valueEnd = openDelimEnd + parts[2].length
        val closeDelimEnd = valueEnd + parts[3].length
        val suffixEnd = closeDelimEnd + parts[4].length
        return LiteralOffsets.fromEndOffsets(
            prefixEnd,
            openDelimEnd,
            valueEnd,
            closeDelimEnd,
            suffixEnd
        )
    }
}

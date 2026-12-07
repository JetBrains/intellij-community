/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.formatter

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test
import org.toml.checkByText

@TestApplication
class TomlAutoIndentTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test new array element`(): Unit = doTestByText("""
        [key]
        foo = [
            "text",<caret>
        ]
    """, """
        [key]
        foo = [
            "text",
            <caret>
        ]
    """)

    @Test
    fun `test array brackets`(): Unit = doTestByText("""
        [key]
        foo = [<caret>]
    """, """
        [key]
        foo = [
            <caret>
        ]
    """)

    @Test
    fun `test new table element`(): Unit = doTestByText("""
        [key]
        foo = {
            text = "text",<caret>
        }
    """, """
        [key]
        foo = {
            text = "text",
            <caret>
        }
    """)

    @Test
    fun `test table brackets`(): Unit = doTestByText("""
        [key]
        foo = {<caret>}
    """, """
        [key]
        foo = {
            <caret>
        }
    """)
    private fun doTestByText(@Language("TOML") before: String, @Language("TOML") after: String, c: Char = '\n') =
        myFixture.checkByText(before.trimIndent(), after.trimIndent()) {
            myFixture.type(c)
        }
}

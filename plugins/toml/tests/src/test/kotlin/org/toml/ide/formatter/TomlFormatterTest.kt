/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.formatter

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test
import org.toml.checkByText

@TestApplication
class TomlFormatterTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test spacing`(): Unit = doTest("""
        [  config . subconfig ]
            list  =   [  1,2,     3   ]
        key1 . key2='value'
        object={a=1,b=2}
    """, """
        [config.subconfig]
        list = [1, 2, 3]
        key1.key2 = 'value'
        object = { a = 1, b = 2 }
    """)

    @Test
    fun `test indent array`(): Unit = doTest("""
        [workspace]
        members = [
        "a.rs",
                "b.rs",
                    "c.rs"
        ]
    """, """
        [workspace]
        members = [
            "a.rs",
            "b.rs",
            "c.rs"
        ]
    """)

    @Test
    fun `test indent tables`(): Unit = doTest("""
        [workspace]
        members = {
        a = 1,
                b = 2,
                    c = 3
        }
    """, """
        [workspace]
        members = {
            a = 1,
            b = 2,
            c = 3
        }
    """)
    private fun doTest(@Language("TOML") before: String, @Language("TOML") after: String) {
        myFixture.checkByText(before.trimIndent(), after.trimIndent()) {
            val project = myFixture.project
            WriteCommandAction.runWriteCommandAction(project) {
                val file = myFixture.file
                CodeStyleManager.getInstance(project)
                    .reformatText(file, file.textRange.startOffset, file.textRange.endOffset)
            }
        }
    }
}

/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.wordSelection

import com.intellij.codeInsight.editorActions.SelectWordHandler
import com.intellij.ide.DataManager
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test
import org.toml.InlineFile

@TestApplication
class TomlStringLiteralSelectionHandlerTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test select whole string literal value`(): Unit = doTest("""
        serde = "1<caret>.0.104"
    """, """
        serde = "<selection>1</selection>.0.104"
    """, """
        serde = "<selection>1.0.104</selection>"
    """, """
        serde = <selection>"1.0.104"</selection>
    """)

    @Test
    fun `test select string literal escape symbols`(): Unit = doTest("""
        key = "foo <caret>\u002D bar"
    """, """
        key = "foo <selection><caret>\u002D</selection> bar"
    """)
    private fun doTest(@Language("TOML") before: String, @Language("TOML") vararg after: String) {
        myFixture.InlineFile(before)

        val action = SelectWordHandler(null)
        for (text in after) {
            // The editor action needs the EDT.
            timeoutRunBlocking {
                withContext(Dispatchers.EDT) {
                    val dataContext = DataManager.getInstance().getDataContext(myFixture.editor.component)
                    action.execute(myFixture.editor, null, dataContext)
                }
            }
            myFixture.checkResult(text.trimIndent(), false)
        }
    }
}

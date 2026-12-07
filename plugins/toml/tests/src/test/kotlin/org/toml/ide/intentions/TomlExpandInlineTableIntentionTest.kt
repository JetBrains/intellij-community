/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.intentions

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionDelegate
import com.intellij.codeInsight.intention.impl.preview.IntentionPreviewPopupUpdateProcessor
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.toml.InlineFile
import kotlin.reflect.KClass

@TestApplication
class TomlExpandInlineTableIntentionTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)
    private val intentionClass: KClass<out IntentionAction> = TomlExpandInlineTableIntention::class

    @Test
    fun `test availability range`(): Unit = checkAvailableInSelectionOnly("""
        [dependencies]
        <selection>foo = { version = "0.1.0", features = ["bar"] }</selection>
    """)

    @Test
    fun `test unavailable in keyvalue with literal`(): Unit = doUnavailableTest("""
        [dependencies]
        foo = "0.1.0"<caret>
    """)

    @Test
    fun `test unavailable in keyvalue with inline array`(): Unit = doUnavailableTest("""
        [dependencies]
        foo = []<caret>
    """)

    @Test
    fun `test bare keyvalue`(): Unit = doAvailableTest("""
        foo = { bar = 42 }<caret>
    """,
    """
        [foo]
        bar = 42<caret>
    """)

    @Test
    fun `test replace simple`(): Unit = doAvailableTest("""
        [dependencies]
        foo = { version = "0.1.0" }<caret>
    """, """
        [dependencies]

        [dependencies.foo]
        version = "0.1.0"<caret>
    """)

    @Test
    fun `test replace from name`(): Unit = doAvailableTest("""
        [dependencies]
        <caret>foo = { version = "0.1.0", features = ["bar"] }
    """, """
        [dependencies]

        [dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>
    """)

    @Test
    fun `test replace from value`(): Unit = doAvailableTest("""
        [dependencies]
        foo = { version = "0.1.0", features = ["bar"] }<caret>
    """, """
        [dependencies]

        [dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>
    """)

    @Test
    fun `test replace from inside keyvalue`(): Unit = doAvailableTest("""
        [dependencies]
        foo = { version = "0.1.0", features = ["bar"<caret>] }
    """, """
        [dependencies]

        [dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>
    """)

    @Test
    fun `test replace with platform-specific table`(): Unit = doAvailableTest("""
        [target.'cfg(unix)'.dependencies]
        foo = { version = "0.1.0", features = ["bar"] }<caret>
    """, """
        [target.'cfg(unix)'.dependencies]

        [target.'cfg(unix)'.dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>
    """)

    @Test
    fun `test replace in the middle`(): Unit = doAvailableTest("""
        [dependencies]
        baz = "0.1.0"
        foo = { version = "0.1.0", features = ["bar"] }<caret>
        bar = { version = "0.2.0" }
    """, """
        [dependencies]
        baz = "0.1.0"
        bar = { version = "0.2.0" }

        [dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>
    """)

    @Test
    fun `test replace with another block`(): Unit = doAvailableTest("""
        [dependencies]
        foo = { version = "0.1.0", features = ["bar"] }<caret>

        [features]
        something = []
    """, """
        [dependencies]

        [dependencies.foo]
        version = "0.1.0"
        features = ["bar"]<caret>

        [features]
        something = []
    """)

    @Test
    fun `test replace in the middle with another block`(): Unit = doAvailableTest("""
        [dependencies]
        foo = { version = "0.0.1" }
        bar = { version = "0.0.2" }<caret>
        baz = { version = "0.0.3" }

        [dependencies.quux]
        version = "0.0.4"
    """, """
        [dependencies]
        foo = { version = "0.0.1" }
        baz = { version = "0.0.3" }

        [dependencies.bar]
        version = "0.0.2"<caret>

        [dependencies.quux]
        version = "0.0.4"
    """)

    @Test
    fun `test with array table`(): Unit = doAvailableTest("""
        [[foo]]
        bar = { baz = 42 }<caret>
    """, """
        [[foo]]

        [foo.bar]
        baz = 42
    """)

    @Test
    fun `test with key segment in table`(): Unit = doAvailableTest("""
        [foo.bar]
        baz = { qux = 42 }<caret>
    """, """
        [foo.bar]

        [foo.bar.baz]
        qux = 42
    """)

    @Test
    fun `test with key segment in key`(): Unit = doAvailableTest("""
        [foo]
        bar.baz = { qux = 42 }<caret>
    """, """
        [foo]

        [foo.bar.baz]
        qux = 42
    """)

    @Test
    fun `test nested inline tables`(): Unit = doAvailableTest("""
        [foo]
        bar = { baz = { qux = 42 } }<caret>
    """, """
        [foo]

        [foo.bar]
        baz = { qux = 42 }<caret>
    """)

    private val previewExpected: Boolean get() = findIntention()?.startInWriteAction() == true

    private fun findIntention(): IntentionAction? = myFixture.availableIntentions.firstOrNull {
        val originalIntention = IntentionActionDelegate.unwrap(it)
        intentionClass == originalIntention::class
    }

    private fun doAvailableTest(
        @Language("TOML") before: String,
        @Language("TOML") after: String,
        filename: String = "example.toml"
    ) {
        myFixture.InlineFile(before.trimIndent(), filename)
        launchAction()
        myFixture.checkResult(after.trimIndent())
    }

    private fun doUnavailableTest(
        @Language("TOML") before: String,
        filename: String = "example.toml"
    ) {
        myFixture.InlineFile(before.trimIndent(), filename)

        val intention = findIntention()
        check(intention == null) {
            "\"${intentionClass.simpleName}\" should not be available"
        }
    }

    // The intention, its preview and the event pump need the EDT.
    private fun launchAction(): Unit = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            UIUtil.dispatchAllInvocationEvents()

            val intention = findIntention() ?: error("Failed to find ${intentionClass.simpleName} intention")
            val tomlIntention = intention is TomlElementBaseIntentionAction<*>
            if (tomlIntention) {
                if (previewExpected) {
                    myFixture.checkPreviewAndLaunchAction(intention)
                } else {
                    val previewInfo = IntentionPreviewPopupUpdateProcessor.getPreviewInfo(
                        myFixture.project, intention, myFixture.file, myFixture.editor
                    )
                    assertEquals(IntentionPreviewInfo.EMPTY, previewInfo)
                    myFixture.launchAction(intention)
                }
            } else {
                myFixture.launchAction(intention)
            }
        }
    }

    private fun checkAvailableInSelectionOnly(@Language("TOML") code: String, filename: String = "example.toml") {
        myFixture.InlineFile(code.replace("<selection>", "<selection><caret>"), filename)

        // The caret moves and the availability checks need the EDT.
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                val selections = myFixture.editor.selectionModel.let { model ->
                    model.blockSelectionStarts.zip(model.blockSelectionEnds)
                        .map { TextRange(it.first, it.second + 1) }
                }

                val intention = findIntention() ?: error("Failed to find ${intentionClass.simpleName} intention")
                for (pos in myFixture.file.text.indices) {
                    myFixture.editor.caretModel.moveToOffset(pos)

                    val expectAvailable = selections.any { it.contains(pos) }
                    val isAvailable = intention.isAvailable(myFixture.project, myFixture.editor, myFixture.file)

                    check(isAvailable == expectAvailable) {
                        "Expect ${if (expectAvailable) "available" else "unavailable"}, " +
                            "actually ${if (isAvailable) "available" else "unavailable"} " +
                            "at `${StringBuilder(myFixture.file.text).insert(pos, "<caret>")}`"
                    }
                }
            }
        }
    }
}

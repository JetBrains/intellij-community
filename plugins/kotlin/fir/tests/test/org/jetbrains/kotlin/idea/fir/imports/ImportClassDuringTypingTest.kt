// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.imports

import com.intellij.codeInsight.daemon.impl.HighlightInfo.IntentionActionDescriptor
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.function.BiFunction
import kotlin.time.Duration.Companion.minutes

/**
 * Test how "Import class" quick fix behaves in presence of typing around/moving caret
 */
@TestApplication
class ImportClassDuringTypingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testImportHintMustStillBeAvailableAfterTypingBeforeTheReference(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("Foo.kt", "class Foo(val ok: <caret>FileInputStream)")
        val editor = myFixture.editor
        assertHasImportHintAllOverUnresolvedReference()
        val offset = readAction { editor.getDocument().getText().indexOf("FileInputStream") }
        for (i in 0..9) {
            withContext(Dispatchers.EDT) { myFixture.editor.getCaretModel().moveToOffset(offset + i) }
            myFixture.type(" ")
            assertHasImportHintAllOverUnresolvedReference()
        }
        for (i in 0..9) {
            withContext(Dispatchers.EDT) { myFixture.editor.getCaretModel().moveToOffset(offset + 10 + i) }
            myFixture.type("\n")
            assertHasImportHintAllOverUnresolvedReference()
        }
    }

    private suspend fun assertHasImportHintAllOverUnresolvedReference() {
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR).sortedWith(Segment.BY_START_OFFSET_THEN_END_OFFSET)
        assertThat(errors).isNotEmpty()
        val error = errors.get(0)
        assertEquals("[UNRESOLVED_REFERENCE]", error.getDescription())
        assertTrue(error.hasHint())
        val errDesc =
            error.findRegisteredQuickFix(BiFunction { descriptor: IntentionActionDescriptor?, range: TextRange? ->
                if (descriptor!!.getAction().getText().startsWith("Import class")) descriptor else null
            })
        assertNotNull(errDesc)
        assertTrue(readAction { errDesc!!.getAction().isAvailable(myFixture.project, myFixture.editor, myFixture.file) })
        for (i in error.getActualStartOffset()..<error.getActualEndOffset()) {
            withContext(Dispatchers.EDT) { myFixture.editor.getCaretModel().moveToOffset(i) }
            val errDescriptors = ReadAction.nonBlocking(Callable {
                ShowIntentionsPass.getActionsToShow(myFixture.editor, myFixture.file).errorFixesToShow
            }).submit(AppExecutorUtil.getAppExecutorService()).get()
            val importDesc = errDescriptors.find{ descriptor ->
                descriptor!!.getAction().getText().startsWith("Import class")
            }
            assertNotNull(importDesc, i.toString())
            assertTrue(readAction { importDesc!!.getAction().isAvailable(myFixture.project, myFixture.editor, myFixture.file) })
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

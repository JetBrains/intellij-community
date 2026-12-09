// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("CompletionIncrementalResolveTestUtil")

package org.jetbrains.kotlin.idea.completion.test

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

private const val BEFORE_MARKER = "<before>" // position to invoke completion before
private const val CHANGE_MARKER = "<change>" // position to insert text specified by "TYPE" directive
private const val TYPE_DIRECTIVE_PREFIX = "// TYPE:"
private const val BACKSPACES_DIRECTIVE_PREFIX = "// BACKSPACES:"

/**
 * Runs the completion test of [testFile] on [fixture] twice, with a change of the file between the two completions.
 * It checks that the completion behaves correctly with the incremental resolve.
 *
 * The test completes at the `<before>` marker. Then it removes the `// BACKSPACES:` characters before the `<change>` marker,
 * and types the `// TYPE:` text at the marker.
 * Then it completes again at the `<caret>`, or after the change without a caret, and checks the lookup with [testCompletion].
 *
 * The configuration runs on the calling thread.
 * The changes and the completions run in one EDT block, because the lookup of the first completion stays open on the EDT.
 */
@TestOnly
suspend fun doCompletionIncrementalResolveTest(fixture: JavaCodeInsightTestFixture, testFile: File) {
    val hasCaretMarker = testFile.readText().contains("<caret>")
    fixture.configureByFile(testFile.name)

    withContext(Dispatchers.EDT) {
        val project = fixture.project
        val editor = fixture.editor
        val document = editor.document
        val beforeMarkerOffset = document.text.indexOf(BEFORE_MARKER)
        assertTrue(beforeMarkerOffset >= 0, "\"$BEFORE_MARKER\" is missing in file \"$testFile\"")

        val changeMarkerOffset = document.text.indexOf(CHANGE_MARKER)
        assertTrue(changeMarkerOffset >= 0, "\"$CHANGE_MARKER\" is missing in file \"$testFile\"")

        val textToType = InTextDirectivesUtils.findArrayWithPrefixes(document.text, TYPE_DIRECTIVE_PREFIX).singleOrNull()
            ?.let { StringUtil.unquoteString(it) }
        val backspaceCount = InTextDirectivesUtils.getPrefixedInt(document.text, BACKSPACES_DIRECTIVE_PREFIX)
        assertTrue(
            textToType != null || backspaceCount != null,
            "At least one of \"$TYPE_DIRECTIVE_PREFIX\" and \"$BACKSPACES_DIRECTIVE_PREFIX\" should be defined",
        )

        val beforeMarker = document.createRangeMarker(beforeMarkerOffset, beforeMarkerOffset + BEFORE_MARKER.length)
        val changeMarker = document.createRangeMarker(changeMarkerOffset, changeMarkerOffset + CHANGE_MARKER.length)
        changeMarker.isGreedyToRight = true

        project.executeWriteCommand("") {
            document.deleteString(beforeMarker.startOffset, beforeMarker.endOffset)
            document.deleteString(changeMarker.startOffset, changeMarker.endOffset)
        }

        val caretMarker = if (hasCaretMarker)
            document.createRangeMarker(editor.caretModel.offset, editor.caretModel.offset)
        else
            null
        editor.caretModel.moveToOffset(beforeMarker.startOffset)

        fixture.complete(CompletionType.BASIC)

        project.executeWriteCommand("") {
            if (backspaceCount != null) {
                document.deleteString(changeMarker.startOffset - backspaceCount, changeMarker.startOffset)
            }
            if (textToType != null) {
                document.insertString(changeMarker.startOffset, textToType)
            }
        }

        if (caretMarker != null) {
            editor.caretModel.moveToOffset(caretMarker.startOffset)
        } else {
            editor.caretModel.moveToOffset(changeMarker.endOffset)
        }

        testCompletion(
            testFile.readText(),
            JvmPlatforms.unspecifiedJvmPlatform,
            { completionType, count -> fixture.complete(completionType, count) },
            additionalValidDirectives = listOf(TYPE_DIRECTIVE_PREFIX, BACKSPACES_DIRECTIVE_PREFIX)
        )
    }
}

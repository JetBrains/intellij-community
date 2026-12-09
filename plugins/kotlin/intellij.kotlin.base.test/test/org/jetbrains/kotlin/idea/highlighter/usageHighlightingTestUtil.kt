// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.highlighting.HighlightUsagesHandler
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import java.io.File
import kotlin.time.Duration.Companion.minutes

// Not standard <caret> to leave it in text after configureByFile and remove manually after collecting highlighting information
private const val CARET_TAG = "~"

/**
 * Runs the usage highlighting test of [path] on [fixture].
 *
 * The `~` marker in the file is the caret. The test highlights the usages of the element at the caret,
 * and compares the highlighted ranges with the `<info>` markers of the file.
 * A test with the `IGNORE_K2` directive in the last line must fail.
 *
 * Call it off the EDT.
 */
@TestOnly
fun doUsageHighlightingTest(fixture: CodeInsightTestFixture, path: String) {
    val dataFile = File(path)
    fixture.configureByFile(dataFile.toRelativeString(File(fixture.testDataPath)))
    val project = fixture.project

    val (data, caret, infos) = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            val editor = fixture.editor
            val document = editor.document
            val data = ExpectedHighlightingData(document, false, false, true, false)
            data.init()

            val caret = document.extractMarkerOffset(project, CARET_TAG)
            assert(caret != -1) { "Caret marker '$CARET_TAG' expected" }
            editor.caretModel.moveToOffset(caret)

            HighlightUsagesHandler.invoke(project, editor, fixture.file)

            val ranges = editor.markupModel.allHighlighters.filter { isUsageHighlighting(it) }.mapNotNull { it.asTextRange }

            val infos = ranges.toHashSet()
                .map {
                    var startOffset = it.startOffset
                    var endOffset = it.endOffset

                    if (startOffset > caret) startOffset += CARET_TAG.length
                    if (endOffset > caret) endOffset += CARET_TAG.length

                    HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION)
                        .range(startOffset, endOffset)
                        .create()
                }
            Triple(data, caret, infos)
        }
    }
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        dataFile.toPath(),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        val file = fixture.file
        val fileText = runReadAction { file.text }
        withCustomCompilerOptions(fileText, project, fixture.module) {
            runReadAction {
                data.checkResult(file, infos, StringBuilder(fixture.editor.document.text).insert(caret, CARET_TAG).toString())
            }
        }
    }
}

private fun isUsageHighlighting(info: RangeHighlighter): Boolean {
    val globalScheme = EditorColorsManager.getInstance().globalScheme

    val readAttributes: TextAttributes =
        globalScheme.getAttributes(EditorColors.SEARCH_RESULT_ATTRIBUTES)
    val writeAttributes: TextAttributes =
        globalScheme.getAttributes(EditorColors.WRITE_SEARCH_RESULT_ATTRIBUTES)

    return info.textAttributes == readAttributes || info.textAttributes == writeAttributes
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.openapi.util.text.Strings
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import java.nio.charset.Charset
import java.nio.file.Path
import kotlin.io.path.readText

/** Reads the input for an inspection warning check in either host. */
@TestOnly
class InspectionWarningTestData(file: Path) {
    private val markedText = Strings.convertLineSeparators(file.readText(Charset.defaultCharset()))
    val caretOffset: Int = markedText.indexOf("<caret>")

    init {
        require(caretOffset >= 0 && markedText.indexOf("<caret>", caretOffset + 1) < 0) {
            "The test needs one caret: $file"
        }
    }

    /** Returns the source text without the caret marker. */
    val text: String
        get() = markedText.removeRange(caretOffset, caretOffset + "<caret>".length)

    val directiveNames: Sequence<String>
        get() = markedText.lineSequence()
            .mapNotNull { DIRECTIVE_PATTERN.find(it.trim())?.groupValues?.get(1) }

    val hasSelection: Boolean
        get() = "<selection>" in markedText

    val useHostEditor: Boolean
        get() = "HOST_EDITOR" in directiveNames

    val stdlibVersion: String?
        get() = InTextDirectivesUtils.findStringWithPrefixes(markedText, "WITH_STDLIB:", "WITH_STDLIB")?.takeIf { it.isNotBlank() }

    val expectedProblem: String?
        get() = InTextDirectivesUtils.findStringWithPrefixes(markedText, "// PROBLEM: ")

    val expectedHighlightType: String?
        get() = InTextDirectivesUtils.findStringWithPrefixes(markedText, "// HIGHLIGHT: ")

    private companion object {
        val DIRECTIVE_PATTERN = Regex("^//\\s*([A-Z][A-Z_0-9]+)(?::|\\s|$)")
    }
}

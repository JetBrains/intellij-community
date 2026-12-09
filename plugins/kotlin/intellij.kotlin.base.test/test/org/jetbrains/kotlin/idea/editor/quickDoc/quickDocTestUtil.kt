// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.editor.quickDoc

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.completion.test.configureByFilesWithSuffixes
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File
import java.nio.file.Paths

/**
 * Runs the quick documentation test of [path] on [fixture].
 *
 * The test configures the file of [path] and its `_Data` files, and compares the documentation at the caret with the
 * expected lines of the file. [directives] returns the expected lines of the file text, by default the `// INFO:` lines.
 * When the expected lines end with `...`, the documentation must start with them.
 * [doc] returns the documentation at the caret of the editor of [fixture].
 * A test with the `IGNORE_K2` directive in the first line must fail.
 *
 * Call it off the EDT.
 */
@TestOnly
fun doQuickDocTest(
    fixture: CodeInsightTestFixture,
    path: String,
    doc: () -> String?,
    directives: (textData: String) -> List<String> = ::quickDocInfoDirectives,
) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Paths.get(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.FIRST_LINE_IN_FILE,
    ) {
        doActualTest(fixture, path, doc, directives)
    }
}

/**
 * Returns the `// INFO:` lines of [textData] without the prefix.
 */
@TestOnly
fun quickDocInfoDirectives(textData: String): List<String> =
    InTextDirectivesUtils.findLinesWithPrefixesRemoved(textData, false, true, "INFO:")

private fun doActualTest(
    fixture: CodeInsightTestFixture,
    path: String,
    doc: () -> String?,
    directives: (textData: String) -> List<String>,
) {
    fixture.configureByFilesWithSuffixes(File(path), File(fixture.testDataPath), "_Data")

    val element = runReadAction { fixture.file.findElementAt(fixture.editor.caretModel.offset) }
    assertNotNull(element, "Can't find element at caret in file: $path")

    var info = doc()
    if (info != null) {
        info = StringUtil.convertLineSeparators(info)
    }
    if (info != null && !info.endsWith("\n")) {
        info += "\n"
    }

    val testDataFile = File(path)
    val textData = FileUtil.loadFile(testDataFile, true)
    val expectedLines = directives(textData)

    if (expectedLines.isEmpty()) {
        throw FileComparisonFailedError(
            "'// INFO:' directive was expected",
            textData,
            "$textData\n\n//INFO: $info",
            testDataFile.absolutePath
        )
    } else {
        val expectedInfoBuilder = StringBuilder()
        for (directive in expectedLines) {
            expectedInfoBuilder.append(directive).append("\n")
        }
        val expectedInfo = expectedInfoBuilder.toString()

        val cleanedInfo = if (info == null) "null\n" else StringUtil.join(
            StringUtil.split(info, "\n", false).map { if (StringUtil.isEmptyOrSpaces(it)) "\n" else it },
            ""
        )

        if (expectedInfo.endsWith("...\n")) {
            if (!cleanedInfo.startsWith(StringUtil.trimEnd(expectedInfo, "...\n"))) {
                wrapToFileComparisonFailure(cleanedInfo, path, textData)
            }
        } else if (expectedInfo != cleanedInfo) {
            wrapToFileComparisonFailure(cleanedInfo, path, textData)
        }
    }
}

/**
 * Throws a [FileComparisonFailedError] for the test data file [filePath] with the text [fileData].
 * The actual text is [fileData] with its `// INFO:` lines replaced by the lines of [info].
 */
@TestOnly
fun wrapToFileComparisonFailure(info: String?, filePath: String, fileData: String): Nothing {
    val infoLines = StringUtil.split(requireNotNull(info), "\n", false)
    val infoBuilder = StringBuilder()
    for (line in infoLines) {
        infoBuilder.append("//INFO: ").append(line)
    }

    val correctedFileText = fileData.replace("//\\s?INFO:\\s?.*\n?".toRegex(), "") + infoBuilder.toString()
    throw FileComparisonFailedError("Unexpected info", fileData, correctedFileText, File(filePath).absolutePath)
}

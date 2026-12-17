// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.uast.test.env.kotlin

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.fail
import java.io.File

private fun String.trimTrailingWhitespacesAndAddNewlineAtEOF(): String = this.split('\n')
    .joinToString(separator = "\n", transform = String::trimEnd).let { result ->
        if (result.endsWith("\n")) result else result + "\n"
    }


fun assertEqualsToFile(description: String, expected: File, actual: String) {
    if (!expected.exists()) {
        expected.writeText(actual)
        fail("File didn't exist. New file was created (${expected.canonicalPath}).")
    }

    val expectedText = StringUtil.convertLineSeparators(expected.readText().trim()).trimTrailingWhitespacesAndAddNewlineAtEOF()
    val actualText = StringUtil.convertLineSeparators(actual.trim()).trimTrailingWhitespacesAndAddNewlineAtEOF()
    if (expectedText != actualText) {
        throw FileComparisonFailedError(description, expectedText, actualText, expected.absolutePath)
    }
}

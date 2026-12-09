// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.test.handlers

import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.k2FileName
import java.io.File

/**
 * Returns the test file of [testDataFilePath] in the test data path of [fixture].
 * It is the `.fir` file of the test when that file exists and the original file has no `FIR_COMPARISON` directive,
 * with the `.after` file as an additional file of the check.
 */
internal fun k2CompletionHandlerTestFile(fixture: JavaCodeInsightTestFixture, testDataFilePath: String): File {
    val testDataDirectory = File(fixture.testDataPath)
    return File(testDataDirectory, k2FileName(File(testDataFilePath).name, testDataDirectory, IgnoreTests.FileExtension.FIR, ".after"))
}

/**
 * Types [s] into the editor of [fixture], and allows the analysis on the EDT and from a write action for the typing.
 * The typing can start the completion, which then runs on the EDT in a write action, only in the unit tests.
 */
@OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
internal fun typeWithAnalysisAllowed(fixture: JavaCodeInsightTestFixture, s: String) {
    allowAnalysisOnEdt {
        allowAnalysisFromWriteAction {
            fixture.type(s)
        }
    }
}

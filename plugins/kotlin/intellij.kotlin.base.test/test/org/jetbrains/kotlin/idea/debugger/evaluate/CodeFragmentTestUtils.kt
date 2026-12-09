// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.evaluate

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.test.utils.withExtension
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.time.Duration.Companion.minutes

fun KtCodeFragment.checkImports(testFile: File) {
    val importList = importsAsImportList()
    val importsText = StringUtil.convertLineSeparators(importList?.text ?: "")

    val importsAfterFile = testFile.withExtension(".kt.after.imports")
    if (importsAfterFile.exists()) {
        KotlinTestUtils.assertEqualsToFile(importsAfterFile, importsText)
    } else {
        assertTrue(importsText.isEmpty(), "Unexpected imports found: $importsText")
    }
}

/**
 * Runs the code fragment auto-import test of [testPath] on [fixture]. [configure] configures the code fragment of the test file.
 * The test invokes the single "Import" fix, and compares the fragment with the `.after` file and its imports with the `.after.imports` file.
 * After the fix, no "Import" fix must be available.
 */
@TestOnly
fun doCodeFragmentAutoImportTest(fixture: CodeInsightTestFixture, testPath: String, configure: suspend (String) -> Unit) {
    timeoutRunBlocking(timeout = 1.minutes) {
        configure(testPath)
    }
    fixture.doHighlighting()

    val importFix = fixture.availableIntentions.singleOrNull { it.familyName == "Import" }
        ?: error("No import fix available")
    timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            importFix.invoke(fixture.project, fixture.editor, fixture.file)
        }
    }

    val testFile = File(testPath)
    fixture.checkResultByFile("${testFile.name}.after")

    val fragment = fixture.file as KtCodeFragment
    runReadAction { fragment.checkImports(testFile) }

    val fixAfter = fixture.availableIntentions.firstOrNull { it.familyName == "Import" }
    kotlin.test.assertNull(fixAfter, "No import fix should be available after")
}

/**
 * Runs the code fragment highlighting test of [testPath] on [fixture]. [configure] configures the code fragment of the test file.
 * The test checks the warnings of the fragment, not the infos and the weak warnings.
 */
@TestOnly
fun doCodeFragmentHighlightingTest(fixture: CodeInsightTestFixture, testPath: String, configure: suspend (String) -> Unit) {
    timeoutRunBlocking(timeout = 1.minutes) {
        configure(testPath)
    }
    fixture.checkHighlighting(true, false, false)
}

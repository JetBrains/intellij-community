// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("CompletionWeigherTestUtil")

package org.jetbrains.kotlin.idea.completion.test.weighers

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.completion.test.configureByFilesWithSuffixes
import org.jetbrains.kotlin.idea.completion.test.testWithAutoCompleteSetting
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

private val FILE_SUFFIXES = arrayOf(".Data", ".Data1", ".Data2", ".Data3", ".Data4", ".Data5", ".Data6")

/**
 * Runs the completion weigher test of [testFile] on [fixture].
 *
 * The test configures [testFile] and its `.Data`, `.Data1` to `.Data6` files from the test data path of [fixture].
 * It completes with [completionType] and the `// INVOCATION_COUNT:` of the file, 1 by default.
 * Then it checks that the lookup starts with the items of the `// ORDER:` directives,
 * and that the item of `// SELECTED:` is selected, 0 by default.
 * A test file with `IGNORE_K2` must fail, see [IgnoreTests.runTestIfNotDisabledByFileDirective].
 *
 * The configuration runs on the calling thread. The completion and the check of its lookup run in one EDT block.
 */
@TestOnly
suspend fun doCompletionWeigherTest(fixture: JavaCodeInsightTestFixture, completionType: CompletionType, testFile: File) {
    fixture.configureByFilesWithSuffixes(testFile, File(fixture.testDataPath), *FILE_SUFFIXES)

    val text = readAction { fixture.editor.document.text }

    val items = InTextDirectivesUtils.findArrayWithPrefixes(text, "// ORDER:")
    assertTrue(items.isNotEmpty(), """Some items should be defined with "// ORDER:" directive""")

    withContext(Dispatchers.EDT) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2, ".after") {
            testWithAutoCompleteSetting(text) {
                withCustomCompilerOptions(text, fixture.project, fixture.module) {
                    fixture.complete(completionType, InTextDirectivesUtils.getPrefixedInt(text, "// INVOCATION_COUNT:") ?: 1)
                    fixture.assertPreferredCompletionItems(InTextDirectivesUtils.getPrefixedInt(text, "// SELECTED:") ?: 0, *items)
                }
            }
        }
    }
}

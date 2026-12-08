// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.KotlinPairMatcher
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs a [KotlinPairMatcher] test on [fixture].
 *
 * The test file holds the `<start>` and `<brace>` markers.
 * The tester checks that the code construct of the brace at `<brace>` starts at `<start>`.
 */
@TestOnly
class KotlinPairMatcherTester(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs the test of the file [path].
     */
    fun doTest(path: String) {
        var docText = FileUtil.loadFile(File(path))
        val startPos = docText.indexOf("<start>")
        if (startPos == -1) {
            throw IllegalArgumentException("<start> marker not found in testdata")
        }
        docText = docText.replace("<start>", "")
        val bracePos = docText.indexOf("<brace>")
        if (bracePos == -1) {
            throw IllegalArgumentException("<brace> marker not found in testdata")
        }
        docText = docText.replace("<brace>", "")
        fixture.configureByText(KotlinFileType.INSTANCE, docText)
        val pos = runReadAction { KotlinPairMatcher().getCodeConstructStart(fixture.file, bracePos) }
        assertEquals(startPos, pos)
    }
}

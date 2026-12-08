// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import java.io.File

/**
 * Runs a [KotlinBreadcrumbsInfoProvider] test on [fixture].
 *
 * The test file holds `<caret>`. The tester renders the breadcrumbs and their tooltips at the caret,
 * and compares them with the `.txt` file of the same name.
 */
@TestOnly
class KotlinBreadcrumbsTester(private val fixture: CodeInsightTestFixture) {
    /**
     * Runs the test of the `.kt` or `.kts` file [path].
     */
    fun doTest(path: String) {
        val testFile = File(path)
        val fileName = testFile.name
        assert(fileName.endsWith(".kt") || fileName.endsWith(".kts")) { fileName }
        fixture.testDataPath = testFile.parent
        fixture.configureByFile(fileName)

        val resultText = runReadAction {
            val element = fixture.file.findElementAt(fixture.caretOffset)!!
            val provider = KotlinBreadcrumbsInfoProvider()
            val elements = generateSequence(element) { provider.getParent(it) }
                .filter { provider.acceptElement(it) }
                .toList()
                .asReversed()
            val crumbs = elements.joinToString(separator = "\n") { "  " + provider.getElementInfo(it) }
            val tooltips = elements.joinToString(separator = "\n") { "  " + provider.getElementTooltip(it) }
            "Crumbs:\n$crumbs\nTooltips:\n$tooltips"
        }
        KotlinTestUtils.assertEqualsToFile(File(testFile.parentFile, testFile.nameWithoutExtension + ".txt"), resultText)
    }
}

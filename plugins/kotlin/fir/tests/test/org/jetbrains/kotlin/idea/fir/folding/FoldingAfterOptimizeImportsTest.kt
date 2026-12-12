// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.folding

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.FoldRegion
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.folding.doFoldingTestWithSettings
import org.jetbrains.kotlin.idea.imports.KotlinFirImportOptimizer
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/folding/afterOptimizeImports")
class FoldingAfterOptimizeImportsTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testFoldingAfterOptimizeImports(testInfo: TestInfo): Unit = doTest(testInfo)

    @Test
    fun testFoldingAfterOptimizeImportsRemoveFirst(testInfo: TestInfo): Unit = doTest(testInfo)

    private fun doTest(testInfo: TestInfo) {
        myFixture.configureByFile(testInfo.testMethod.get().name.removePrefix("test") + ".kt")

        val fileText = timeoutRunBlocking(timeout = 1.minutes) { readAction { myFixture.file.text } }
        doFoldingTestWithSettings(fileText) {
            timeoutRunBlocking(timeout = 1.minutes) {
                // The folding model of the editor changes on the EDT, so the whole sequence runs there.
                withContext(Dispatchers.EDT) {
                    EditorTestUtil.buildInitialFoldingsInBackground(myFixture.editor)
                    getFoldingRegion(0).checkRegion(false, findStringWithPrefixes(fileText, "// REGION BEFORE: "))

                    myFixture.project.executeWriteCommand(
                        "Optimize import in tests"
                    ) { KotlinFirImportOptimizer().processFile(myFixture.file).run() }

                    getFoldingRegion(0).checkRegion(false, findStringWithPrefixes(myFixture.file.text, "// REGION AFTER: "))
                }
            }
        }
    }

    private suspend fun getFoldingRegion(@Suppress("SameParameterValue") number: Int): FoldRegion {
        withContext(Dispatchers.Default) { myFixture.doHighlighting() }
        val model = myFixture.editor.foldingModel
        val foldingRegions = model.allFoldRegions
        assert(foldingRegions.size >= number) {
            "There is no enough folding regions in file: in file - ${foldingRegions.size} , expected = $number"
        }
        return foldingRegions[number]
    }

    private fun findStringWithPrefixes(fileText: String, prefix: String) =
        InTextDirectivesUtils.findStringWithPrefixes(fileText, prefix)
            ?: throw AssertionError("Couldn't find line with prefix $prefix")

    private fun FoldRegion.getPosition() = "$startOffset:$endOffset"

    private fun FoldRegion.checkRegion(isExpanded: Boolean, position: String) {
        assert(isValid) { "Region should be valid: $this" }
        assert(isExpanded == isExpanded()) { "isExpanded should be $isExpanded. Actual = ${isExpanded()}" }
        assert(position == getPosition()) { "Region position is wrong: expected = $position, actual = ${getPosition()}" }
    }

    private companion object {
        val projectFixture = kotlinProjectFixture()
    }
}

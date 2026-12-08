// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.structureView

import com.intellij.openapi.ui.Queryable
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.FileStructureTestFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.tree.TreeUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import java.io.File

/**
 * Creates a [KotlinFileStructureTester] on the code-insight fixture of [codeInsightFixture]. Declare it as an instance field.
 * After the test, the fixture disposes the popup of the test.
 */
@TestOnly
fun kotlinFileStructureFixture(codeInsightFixture: TestFixture<out CodeInsightTestFixture>): TestFixture<KotlinFileStructureTester> =
    testFixture("kotlinFileStructureFixture") {
        val tester = KotlinFileStructureTester(codeInsightFixture.init())
        initialized(tester) {
            runInEdtAndWait { Disposer.dispose(tester.popupFixture) }
        }
    }

/**
 * Checks the tree of the "File Structure" popup for the current file of [fixture].
 * Call each member on the EDT. Create the tester with [kotlinFileStructureFixture].
 */
@TestOnly
class KotlinFileStructureTester internal constructor(private val fixture: CodeInsightTestFixture) {
    /**
     * The popup of the current file. The fixture creates a new popup when the current file changes.
     */
    val popupFixture: FileStructureTestFixture = FileStructureTestFixture(fixture)

    /**
     * Updates the popup, selects the element at the caret, and compares the tree with [treeFile], as [checkResult] does.
     */
    fun checkTree(treeFile: File) {
        popupFixture.updateAndSelectCurrent()
        checkResult(treeFile)
    }

    /**
     * Expands the tree of the popup and compares its text with [treeFile].
     * The text shows the `location` of each node and the keys of the `// EXTRA_INFO_KEYS:` directive of the current file.
     */
    fun checkResult(treeFile: File) {
        val extraInfoKeys = InTextDirectivesUtils.findListWithPrefixes(fixture.file.text, "// EXTRA_INFO_KEYS:")
        val printInfo = Queryable.PrintInfo(arrayOf("text"), (listOf("location") + extraInfoKeys).toTypedArray())
        PlatformTestUtil.waitForPromise(TreeUtil.promiseExpandAll(popupFixture.tree))
        PlatformTestUtil.waitWhileBusy(popupFixture.tree)
        val popupText = StructureViewUtil.print(popupFixture.tree, false, printInfo, null).trim { it <= ' ' }
        PlatformTestUtil.assertSameLinesWithFile(treeFile.path, popupText)
    }
}
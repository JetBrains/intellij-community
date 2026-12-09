// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigation

import com.intellij.ide.util.gotoByName.GotoClassModel2
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import java.nio.file.Path

/**
 * Returns the expected file of the "Go to Class" or "Go to Symbol" test [testPath]: the test file with `.result.txt` in place of `.kt`.
 */
@TestOnly
fun gotoByNameExpectedFile(testPath: Path): Path =
    testPath.parent.resolve(testPath.fileName.toString().replace(".kt", ".result.txt"))

/**
 * Runs the "Go to Symbol" test of [testPath] on [fixture], and compares the result with [expectedFile], see [GotoCheck.checkGotoResult].
 * When the test file has the [ignoreDirective], the test only opens the file.
 */
@TestOnly
fun doGotoSymbolTest(fixture: CodeInsightTestFixture, testPath: String, expectedFile: Path, ignoreDirective: String? = null) {
    fixture.configureByFile(testPath)
    if (ignoreDirective != null && InTextDirectivesUtils.isDirectiveDefined(runReadAction { fixture.editor.document.text }, ignoreDirective)) {
        return
    }
    GotoCheck.checkGotoResult(GotoSymbolModel2(fixture.project, fixture.testRootDisposable), fixture.editor, expectedFile)
}

/**
 * Runs the "Go to Class" test of [testPath] on [fixture], and compares the result with [expectedFile], see [GotoCheck.checkGotoResult].
 */
@TestOnly
fun doGotoClassTest(fixture: CodeInsightTestFixture, testPath: String, expectedFile: Path) {
    fixture.configureByFile(testPath)
    GotoCheck.checkGotoResult(GotoClassModel2(fixture.project), fixture.editor, expectedFile)
}

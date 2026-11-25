// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.k2.refactoring.doK2MultifileRefactoringTest
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.BoundMoveModelSetting
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveModel
import org.jetbrains.kotlin.idea.refactoring.RefactoringAction
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest

/**
 * Runs the move test of the JSON configuration file [path] with [action] and [runRefactoringTest].
 * The test does nothing unless the `enabledInK2` value of the configuration is `true`.
 */
internal fun doK2MoveTest(fixture: JavaCodeInsightTestFixture, path: String, action: RefactoringAction) {
    doK2MultifileRefactoringTest(fixture, path, { it.get("enabledInK2")?.asBoolean == true }) { testPath, config, rootDir ->
        runRefactoringTest(testPath, config, rootDir, fixture.project, action)
    }
}

@OptIn(KaAllowAnalysisOnEdt::class)
internal fun runMoveProcessor(model: K2MoveModel) {
    val processor = allowAnalysisOnEdt { model.toDescriptor().refactoringProcessor() }
    allowAnalysisOnEdt { processor.run() }
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
}

internal fun setMoveModelSetting(setting: BoundMoveModelSetting, newValue: Boolean, disposable: Disposable) {
    val oldValue = setting.state
    setting.state = newValue
    disposable.whenDisposed { setting.state = oldValue }
}

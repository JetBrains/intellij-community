// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.copy

import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.k2.refactoring.doK2MultifileRefactoringTest
import org.jetbrains.kotlin.idea.refactoring.copy.runCopyRefactoring

/**
 * Runs the copy test of [path] with [copyElements]. The test sets the `refactoring.copyClass.modPlan` registry key to `false`,
 * and does nothing when the `enabledInK2` value of the configuration is `false`.
 */
internal fun doK2CopyTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    copyElements: (Array<PsiElement>, PsiDirectory?) -> Unit,
) {
    // checks the legacy copy
    Registry.get("refactoring.copyClass.modPlan").setValue(false, fixture.testRootDisposable)
    doK2MultifileRefactoringTest(fixture, path, { it.get("enabledInK2")?.asBoolean != false }) { testPath, config, rootDir ->
        runCopyRefactoring(testPath, config, rootDir, fixture.project, copyElements)
    }
}

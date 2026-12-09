// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.refactoring

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.testFramework.ModPlanRenameTestSupport
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.refactoring.rename.ModPlanKotlinRenameOptions
import org.jetbrains.kotlin.test.TestMetadata

/** The tests of [SimpleNameReferenceRenameTest], run on the ModPlan engine. */
@TestRoot("refactorings/rename.k2")
@TestMetadata("testData/rename/simpleNameReference")
class SimpleNameReferenceRenameOnModPlanTest : SimpleNameReferenceRenameTest() {
    override fun rename(project: Project, element: PsiElement, newName: String) {
        renameOnModPlanAsRenameProcessor(project, element, newName)
    }
}

/**
 * Renames [element] on the ModPlan engine, as `RenameProcessor(project, element, newName, true, true).run()` renames it: with the search in
 * comments and in text occurrences, with no renamer, and with no question about a base declaration.
 */
internal fun renameOnModPlanAsRenameProcessor(project: Project, element: PsiElement, newName: String) {
    val options = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, true)
        .with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, true)
        .with(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION, false)
    ModPlanRenameTestSupport.renameOnModPlan(project, element, newName, options)
}

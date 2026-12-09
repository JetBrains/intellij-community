// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.kdoc

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.fir.refactoring.renameOnModPlanAsRenameProcessor
import org.jetbrains.kotlin.test.TestMetadata

/** The tests of [KdocRenameTest], run on the ModPlan engine. */
@TestRoot("idea/tests")
@TestMetadata("testData/kdoc/rename")
class KdocRenameOnModPlanTest : KdocRenameTest() {
    override fun rename(project: Project, element: PsiElement, newName: String) {
        renameOnModPlanAsRenameProcessor(project, element, newName)
    }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.refactoring

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.psi.PsiElement
import com.intellij.refactoring.rename.RenameProcessor
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.test.TestMetadata

@TestRoot("refactorings/rename.k2")
@TestMetadata("testData/rename/simpleNameReference")
open class SimpleNameReferenceRenameTest : KotlinLightCodeInsightFixtureTestCase() {

    fun testRenameLabel() {
        doTest("foo")
    }

    fun testRenameLabel2() {
        doTest("anotherFoo")
    }

    fun testRenameField() {
        doTest("renamed")
    }

    fun testRenameFieldIdentifier() {
        doTest("anotherRenamed")
    }

    fun testMemberOfLocalObject() {
        doTest("bar")
    }

    fun testLocalFunction() {
        doTest("xyzzy")
    }

    fun testParameterOfCopyMethod() {
        doTest("y")
    }

    private fun doTest(newName: String) {
        myFixture.configureByFile(getTestName(true) + ".kt")
        val element = TargetElementUtil
            .findTargetElement(
                editor,
                TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
            )
        assertNotNull(element)
        rename(element!!, newName)
        myFixture.checkResultByFile(getTestName(true) + ".kt.after")
    }

    /** Renames [element] to [newName], with the search in comments and in text occurrences; a subclass renames with another engine. */
    protected open fun rename(element: PsiElement, newName: String) {
        RenameProcessor(project, element, newName, true, true).run()
    }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.intentions.tests

import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiFile
import com.intellij.testIntegration.GotoTestOrCodeHandler
import org.jetbrains.kotlin.idea.actions.KotlinNavigationTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the "Go to Test or Code" tests of [KotlinNavigationTester] with [GotoTestOrCodeHandler].
 */
abstract class AbstractK2GotoTestOrCodeActionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    private object Handler : GotoTestOrCodeHandler() {
        public override fun getSourceAndTargetElements(editor: Editor?, file: PsiFile?): GotoTargetHandler.GotoData? =
            super.getSourceAndTargetElements(editor, file)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinNavigationTester(fixture, Handler::getSourceAndTargetElements)
        KotlinTestUtils.runTest({ tester.doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}

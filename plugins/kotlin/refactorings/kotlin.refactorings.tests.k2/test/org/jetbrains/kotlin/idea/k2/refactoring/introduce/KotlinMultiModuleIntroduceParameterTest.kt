// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceParameterHandler
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.ModPlanKotlinIntroduceParameterFlow
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinIntroduceParameterHelper
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * Introduces a parameter for the selection in an actual declaration, without a default value: the legacy refactoring and the ModPlan
 * engine change the expect declaration, every actual declaration and the calls of all of them. The two variants of a test share the data
 * directory `introduceParameterMultiModule/<name>`, whose `before` has the selection.
 */
@TestApplication
class KotlinMultiModuleIntroduceParameterTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    private val project: Project
        get() = fixture.project

    @Test
    fun testExpectActualFunction(): Unit = doTest("expectActualFunction", onModPlan = false)

    @Test
    fun testExpectActualFunctionOnModPlan(): Unit = doTest("expectActualFunction", onModPlan = true)

    @Test
    fun testExpectActualClass(): Unit = doTest("expectActualClass", onModPlan = false)

    @Test
    fun testExpectActualClassOnModPlan(): Unit = doTest("expectActualClass", onModPlan = true)

    @Test
    fun testExpectActualClassWithoutConstructor(): Unit = doTest("expectActualClassWithoutConstructor", onModPlan = false)

    @Test
    fun testExpectActualClassWithoutConstructorOnModPlan(): Unit = doTest("expectActualClassWithoutConstructor", onModPlan = true)

    /** @param onModPlan whether the engine runs; the test fails if the legacy refactoring runs instead */
    private fun doTest(directoryName: String, onModPlan: Boolean) {
        val disposable = fixture.heavyFixture.testRootDisposable
        Registry.get("refactoring.introduceParameter.modPlan").setValue(onModPlan, disposable)
        val legacyRuns = ModPlanKotlinIntroduceParameterFlow.watchLegacyInTests(disposable)
        val testDirectory = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/introduceParameterMultiModule")
            .resolve(directoryName).path
        fixture.doTest(testDirectory) { rootDir, _ ->
            val file = runReadActionBlocking { rootDir.findFileByRelativePath("JVM/src/test/test.kt")!!.toPsiFile(project)!! }
            runInEdtAndWait {
                val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
                val selection = EditorTestUtil.extractCaretAndSelectionMarkers(document).carets().single().selection!!
                PsiDocumentManager.getInstance(project).commitDocument(document)
                val editor = EditorFactory.getInstance().createEditor(document, project)
                try {
                    editor.selectionModel.setSelection(selection.startOffset, selection.endOffset)
                    KotlinFirIntroduceParameterHandler(WithoutDefaultValue).invoke(project, editor, file, null)
                    // The handler finds the selected expression in a non-blocking read action and goes on on the EDT.
                    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                }
                finally {
                    EditorFactory.getInstance().releaseEditor(editor)
                }
            }
        }
        if (onModPlan) assertFalse(legacyRuns.get(), "The legacy refactoring runs instead of the ModPlan engine")
    }

    private object WithoutDefaultValue : KotlinIntroduceParameterHelper<KtNamedDeclaration> {
        override fun configure(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>): IntroduceParameterDescriptor<KtNamedDeclaration> =
            descriptor.copy(withDefaultValue = false)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}

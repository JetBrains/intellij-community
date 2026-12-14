// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.hierarchy

import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx
import com.intellij.ide.hierarchy.HierarchyProvider
import com.intellij.ide.hierarchy.HierarchyTreeStructure
import com.intellij.ide.hierarchy.LanguageCallHierarchy
import com.intellij.ide.hierarchy.LanguageMethodHierarchy
import com.intellij.ide.hierarchy.LanguageTypeHierarchy
import com.intellij.ide.hierarchy.actions.BrowseHierarchyActionBase
import com.intellij.ide.hierarchy.call.CalleeMethodsTreeStructure
import com.intellij.ide.hierarchy.call.CallerMethodsTreeStructure
import com.intellij.ide.hierarchy.type.TypeHierarchyTreeStructure
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.refactoring.util.CommonRefactoringUtil.RefactoringErrorHintException
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.kotlin.idea.KotlinHierarchyViewTester
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.calls.KotlinCalleeTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.calls.KotlinCallerTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.overrides.KotlinOverrideTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinSubtypesHierarchyTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinSupertypesHierarchyTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinTypeHierarchyTreeStructure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.createTextEditorBasedDataContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.io.File

/**
 * Runs the call, type and override hierarchy tests of [KotlinHierarchyViewTester] for the element at the caret.
 * The test data directory of a test holds the files of the test.
 */
abstract class AbstractFirHierarchyTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    /**
     * Runs [test] for the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `do*HierarchyTest` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    private fun doHierarchyTest(folderName: String, structure: () -> HierarchyTreeStructure) {
        KotlinHierarchyViewTester(fixture).doHierarchyTest(File(folderName), testName, structure)
    }

    protected fun doCallerHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        KotlinCallerTreeStructure(
            (getElementAtCaret(LanguageCallHierarchy.INSTANCE) as KtElement),
            HierarchyBrowserBaseEx.SCOPE_PROJECT
        )
    }

    protected fun doCallerJavaHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        CallerMethodsTreeStructure(
            fixture.project,
            getElementAtCaret(LanguageCallHierarchy.INSTANCE) as PsiMember,
            HierarchyBrowserBaseEx.SCOPE_PROJECT,
            true
        )
    }

    protected fun doCalleeJavaHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        CalleeMethodsTreeStructure(
            fixture.project,
            getElementAtCaret(LanguageCallHierarchy.INSTANCE) as PsiMember,
            HierarchyBrowserBaseEx.SCOPE_PROJECT
        )
    }

    protected fun doCalleeHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        KotlinCalleeTreeStructure(
            (getElementAtCaret(LanguageCallHierarchy.INSTANCE) as KtElement),
            HierarchyBrowserBaseEx.SCOPE_PROJECT
        )
    }

    protected fun doTypeClassHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        val element = getElementAtCaret(LanguageTypeHierarchy.INSTANCE)

        when (element) {
            is KtClassOrObject ->
                KotlinTypeHierarchyTreeStructure(
                    fixture.project,
                    element,
                    HierarchyBrowserBaseEx.SCOPE_PROJECT
                )
            else ->
                TypeHierarchyTreeStructure(fixture.project, element as PsiClass, HierarchyBrowserBaseEx.SCOPE_PROJECT)
        }
    }

    protected fun doSuperClassHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        KotlinSupertypesHierarchyTreeStructure(
            fixture.project,
            getElementAtCaret(LanguageTypeHierarchy.INSTANCE) as KtClassOrObject
        )
    }

    protected fun doSubClassHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        KotlinSubtypesHierarchyTreeStructure(
            fixture.project,
            getElementAtCaret(LanguageTypeHierarchy.INSTANCE) as KtClassOrObject,
            HierarchyBrowserBaseEx.SCOPE_PROJECT
        )
    }

    protected fun doOverrideHierarchyTest(folderName: String) = doHierarchyTest(folderName) {
        KotlinOverrideTreeStructure(
            fixture.project,
            (getElementAtCaret(LanguageMethodHierarchy.INSTANCE) as KtCallableDeclaration)
        )
    }

    private fun getElementAtCaret(extension: LanguageExtension<HierarchyProvider>): PsiElement {
        val project = fixture.project
        val editor = fixture.editor
        val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
        val dataContext = createTextEditorBasedDataContext(project, editor, editor.caretModel.currentCaret)
        val element = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
        return BrowseHierarchyActionBase.findProvider(extension, element, file, dataContext)?.getTarget(dataContext)
            ?: throw RefactoringErrorHintException("Cannot apply action for element at caret")
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

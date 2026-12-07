// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.copy

import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.refactoring.copy.copyNewName
import org.jetbrains.kotlin.idea.refactoring.copy.getCopyableElement
import org.jetbrains.kotlin.idea.refactoring.copy.doMultiModuleCopyTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertNotEquals

/**
 * The cases of [AbstractK2CopyTest] on the ModPlan engine: the same data and the same expected result, but the copy is made by
 * [ModPlanCopyRefactoring]. A case where the engine falls back to the legacy copy fails.
 * Only the copy flow runs on the EDT.
 */
abstract class AbstractK2CopyOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2CopyTest(fixture, it, ::copyOnModPlan) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Runs the copy test data in several modules with the ModPlan copy. See [doMultiModuleCopyTest].
 * The registry key of the ModPlan copy is off, as in [AbstractK2MultiModuleCopyTest]. The request starts the ModPlan flow directly.
 */
abstract class AbstractK2MultiModuleCopyOnModPlanTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            turnOffModPlanCopy(fixture)
            doMultiModuleCopyTest(fixture, path, ::copyOnModPlan)
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}

/**
 * Copies [elements] into [targetDirectory] as the legacy test does. The legacy copy takes the new name of one file or declaration from
 * [copyNewName], else the name of the subject, so does the request. In tests, the legacy copy appends declarations to an existing Kotlin
 * file, so the request chooses the append for each Kotlin file of [targetDirectory].
 */
private fun copyOnModPlan(elements: Array<PsiElement>, targetDirectory: PsiDirectory?) {
    val request = runReadAction {
        val project = elements.first().project
        val subjects = PsiTreeUtil.filterAncestors(elements)
        val singleSubject = subjects.singleOrNull()
        val kotlinFilePaths = targetDirectory!!.files.filterIsInstance<KtFile>().map { it.virtualFile.path }
        val optionValues = ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, targetDirectory.virtualFile.url)
            .withChosenKeys(ModPlanCopyOptions.APPENDED_FILES, kotlinFilePaths, kotlinFilePaths)
        // A Java subject has no copyable Kotlin element, but the legacy dialog of Java takes copyNewName too.
        val newName = project.copyNewName ?: (singleSubject?.getCopyableElement() as? PsiNamedElement)?.name
        val namedOptionValues = if (singleSubject != null && newName != null) {
            optionValues.with(ModPlanCopyOptions.NEW_NAME, newName)
        }
        else {
            optionValues
        }
        ModPlanRequest(project, subjects.map { SymbolPointer.of(it) }, namedOptionValues)
    }
    val result = runInEdtAndGet { ModPlanCopyFlow.createCopyFlow().run(request, false) {} }
    assertNotEquals(ModPlanFlow.Result.LEGACY, result, "The legacy copy ran, not the ModPlan one")
}

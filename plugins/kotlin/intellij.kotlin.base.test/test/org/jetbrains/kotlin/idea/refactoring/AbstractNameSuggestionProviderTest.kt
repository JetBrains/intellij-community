// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.rename.NameSuggestionProvider
import com.intellij.refactoring.rename.PreferrableNameSuggestionProvider
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

abstract class AbstractNameSuggestionProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private fun getSuggestNames(project: Project, element: PsiElement): List<String> {
        val names = HashSet<String>()
        ActionUtil.underModalProgress(project, "") {
            for (provider in NameSuggestionProvider.EP_NAME.extensions) {
                val info = provider.getSuggestedNames(element, null, names)
                if (info != null) {
                    if (provider is PreferrableNameSuggestionProvider && !provider.shouldCheckOthers()) break
                }
            }
        }
        return names.sorted()
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val file = myFixture.configureByFile(File(path).name)
        val targetElement = runReadAction {
            TargetElementUtil.findTargetElement(
                myFixture.editor,
                TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
            )!!
        }
        val suffix = "_K2"
        val expectedNames = runReadAction { InTextDirectivesUtils.findListWithPrefixes(file.text, "// SUGGESTED_NAMES$suffix: ") }
        val actualNames = getSuggestNames(myFixture.project, targetElement)
        assertEquals(expectedNames, actualNames)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
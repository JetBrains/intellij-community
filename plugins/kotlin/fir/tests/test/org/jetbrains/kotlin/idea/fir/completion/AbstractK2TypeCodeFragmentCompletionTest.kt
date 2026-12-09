// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.io.FileUtil.loadFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.completion.test.KotlinJdkAndLibraryProjectDescriptorOnJdk18
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtPsiFactory
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the basic completion tests of [KotlinCompletionTester] in a type code fragment.
 * The `<test file>.fragment` file holds the text of the fragment. Its context is the element at the caret of the test file.
 */
abstract class AbstractK2TypeCodeFragmentCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJdkAndLibraryProjectDescriptorOnJdk18)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testFile: File) {
        val tester = KotlinCompletionTester(myFixture, JvmPlatforms.jvm8, CompletionType.BASIC)
        tester.doTest(testFile, configure = {
            myFixture.configureByFile(testFile.name)
            val codeFragmentText = loadFile(File("${testFile.path}.fragment"), true).trim()
            val file = readAction {
                val elementAt = PsiTreeUtil.getParentOfType(myFixture.file.findElementAt(myFixture.caretOffset), KtElement::class.java, false)!!
                KtPsiFactory(myFixture.project).createTypeCodeFragment(codeFragmentText, elementAt)
            }
            myFixture.configureFromExistingVirtualFile(file.virtualFile!!)
        })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinJdkAndLibraryProjectDescriptorOnJdk18)
    }
}

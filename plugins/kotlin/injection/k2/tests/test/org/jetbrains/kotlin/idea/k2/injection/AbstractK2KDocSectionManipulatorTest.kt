// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.kdoc.psi.impl.KDocSection
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertSame
import java.io.File

abstract class AbstractK2KDocSectionManipulatorTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest(test, javaClass, testDataFilePath)
    }

    protected fun doTestContentChange(testDataFilePath: String): Unit = timeoutRunBlocking {
        val testDataFile = File(testDataFilePath)
        myFixture.testDataPath = testDataFile.parent
        myFixture.configureByFile(testDataFile.name)
        val newContent = File(testDataFilePath + ".replacement").readText()
        withContext(Dispatchers.EDT) {
            runWriteCommandAction(myFixture.project) {
                val selection = myFixture.editor.selectionModel
                val section = PsiTreeUtil.getParentOfType(
                    myFixture.file.findElementAt(selection.selectionStart), KDocSection::class.java, false
                )!!
                val range = TextRange(selection.selectionStart, selection.selectionEnd).shiftLeft(section.textRange.startOffset)
                val result = ElementManipulators.handleContentChange(section, range, newContent)
                assertSame(myFixture.file, result.containingFile)
            }
        }
        val result = readAction { myFixture.file.text }
        KotlinTestUtils.assertEqualsToFile(File(testDataFilePath + ".after"), result)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

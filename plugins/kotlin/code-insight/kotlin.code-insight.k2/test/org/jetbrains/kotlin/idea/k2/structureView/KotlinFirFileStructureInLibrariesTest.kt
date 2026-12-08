// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.structureView

import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.structureView.kotlinFileStructureFixture
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

@TestApplication
class KotlinFirFileStructureInLibrariesTest {
    private val fixtureDelegate = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val myFixture by fixtureDelegate
    private val fileStructure by kotlinFileStructureFixture(fixtureDelegate)

    private lateinit var testName: String

    private val testDataDirectory: File
        get() = IDEA_TEST_DATA_DIR.resolve("structureView/onLibrary")

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        testName = testInfo.testMethod.get().name.removePrefix("test")
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    @Test
    fun testPairOutput() {
        doTestForClass("kotlin.Pair")
    }

    @Test
    fun testAbstractListOutput() {
        doTestForClass("kotlin.collections.AbstractList")
    }

    @Test
    fun testSimpleDataClassOutput() {
        doTest {
            myFixture.configureByText("SimpleDataClass.kt", "data class SimpleDataClass(val key: Int, val value: String)")
        }
    }

    private fun doTestForClass(className: String) {
        doTest {
            ReadAction.computeBlocking<PsiFile, RuntimeException> {
                val libraryElement = myFixture.findClass(className).navigationElement
                libraryElement.containingFile
            }
        }
    }

    private fun doTest(configure: () -> PsiFile) {
        val psiFile = configure()
        runInEdtAndWait {
            myFixture.openFileInEditor(psiFile.virtualFile)
            fileStructure.popupFixture.update()
            fileStructure.checkResult(File(testDataDirectory, "$testName.tree"))
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
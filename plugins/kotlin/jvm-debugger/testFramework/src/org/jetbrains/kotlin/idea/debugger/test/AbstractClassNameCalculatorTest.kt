// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION_ERROR") // ClassNameCalculator will become an implementation detail of ClassNameProvider
package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.openapi.application.EDT
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiRecursiveElementVisitor
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.debugger.base.util.ClassNameCalculator
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

abstract class AbstractClassNameCalculatorTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    @BeforeEach
    fun allowTestDataRootAccess() {
        VfsRootAccess.allowRootAccess(myFixture.testRootDisposable, myFixture.testDataPath)
    }

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    protected fun doTest(unused: String): Unit = timeoutRunBlocking(1.minutes) {
        val testFileName = File(unused).name
        myFixture.configureByFile(testFileName)

        val project = myFixture.project
        withContext(Dispatchers.EDT) {
            project.executeWriteCommand("Add class name information") {
                val file = myFixture.file
                deleteExistingComments(file)

                val ktFile = file as KtFile
                val allNames = ClassNameCalculator.getClassNames(ktFile)

                val ktPsiFactory = KtPsiFactory(project)

                for ((element, name) in allNames) {
                    val comment = ktPsiFactory.createComment("/* $name */")
                    element.addBefore(comment, element.firstChild)
                }
            }
        }

        myFixture.checkResultByFile(testFileName)
    }

    private fun deleteExistingComments(file: PsiFile) {
        val comments = mutableListOf<PsiComment>()

        file.accept(object : PsiRecursiveElementVisitor() {
            override fun visitComment(comment: PsiComment) {
                comments += comment
            }
        })

        comments.forEach { it.delete() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}

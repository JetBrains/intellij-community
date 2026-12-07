// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.move.moveClassesOrPackages.MoveClassToInnerProcessor
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType

/**
 * Runs the move test data with [K2MoveTopLevelToInnerRefactoringAction]. See [doK2MoveTest] for the configuration.
 */
abstract class AbstractK2MoveTopLevelToInnerTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2MoveTest(fixture, it, K2MoveTopLevelToInnerRefactoringAction) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

internal object K2MoveTopLevelToInnerRefactoringAction : KotlinMoveRefactoringAction {
    override fun runRefactoring(rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject) {
        val project = mainFile.project
        if (mainFile.name.endsWith(".java")) {
            val targetClassName = config.getString("targetClass")
            val (classesToMove, targetClass) = runReadAction {
                elementsAtCaret.map { it.getNonStrictParentOfType<PsiClass>()!! } to
                        JavaPsiFacade.getInstance(project).findClass(targetClassName, project.allScope())!!
            }
            runInEdtAndWait {
                MoveClassToInnerProcessor(
                    project,
                    classesToMove.toTypedArray(),
                    targetClass,
                    /* searchInComments = */ false,
                    /* searchInNonJavaFiles = */ true,
                    /* moveCallback = */ null
                ).run()
            }
        }
    }
}
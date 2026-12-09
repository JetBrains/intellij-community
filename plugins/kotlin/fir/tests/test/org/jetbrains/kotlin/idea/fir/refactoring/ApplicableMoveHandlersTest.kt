// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.refactoring

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.refactoring.move.MoveHandlerDelegate
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.core.getPackage
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class ApplicableMoveHandlersTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testOrder() {
        val kotlinHandlers = MoveHandlerDelegate.EP_NAME.extensionList.filter { it.supportsLanguage(KotlinLanguage.INSTANCE) }
        assertThat(kotlinHandlers.map { it::class.simpleName }).containsSubsequence(
            listOf(
                "K2MoveHandler",
                "MoveRelatedFilesHandler",
                "JavaMoveClassesOrPackagesHandler",
                "JavaMoveFilesOrDirectoriesHandler",
                "MoveFilesOrDirectoriesHandler",
            ),
        )
    }

    @Test
    fun testFile() {
        val kotlinFile = myFixture.addFileToProject(
            "a/kotlinFile.kt",
            """
                package a
                class One
                class Two
            """.trimIndent(),
        )

        val anotherFile = myFixture.addFileToProject("b/anotherFile.kt", "package b")
        val targetDirectory = runReadAction { anotherFile.containingDirectory }
        val kotlinFileAsElements: Array<PsiElement> = arrayOf(kotlinFile)
        val expectedHandlers = listOf(
            "K2MoveHandler" to null,
            "JavaMoveClassesOrPackagesHandler" to "Move Classes…",
            "JavaMoveFilesOrDirectoriesHandler" to "Move File…",
            "MoveFilesOrDirectoriesHandler" to "Move File…",
        )

        assertApplicableHandlers(
            sourceElements = kotlinFileAsElements,
            targetElement = targetDirectory,
            expectedHandlers = expectedHandlers,
        )

        assertApplicableHandlers(
            sourceElements = kotlinFileAsElements,
            targetElement = null,
            expectedHandlers = expectedHandlers,
        )
    }

    @Test
    fun testClass() {
        val kotlinFile = myFixture.addFileToProject(
            "a/kotlinFile.kt",
            """
                package a
                class One
                class Two
            """.trimIndent(),
        ) as KtFile

        val anotherFile = myFixture.addFileToProject("b/anotherFile.kt", "package b")
        val targetDirectory = runReadAction { anotherFile.containingDirectory }
        val kotlinClassAsElements: Array<PsiElement> = runReadAction { arrayOf<PsiElement>(kotlinFile.declarations.first() as KtClass) }
        val declarationAndFilesHandlers = listOf(
            "K2MoveHandler" to null,
        )

        // without context
        assertApplicableHandlers(
            sourceElements = kotlinClassAsElements,
            targetElement = null,
            expectedHandlers = declarationAndFilesHandlers,
        )

        // to directory
        assertApplicableHandlers(
            sourceElements = kotlinClassAsElements,
            targetElement = targetDirectory,
            expectedHandlers = declarationAndFilesHandlers,
        )

        // to file
        assertApplicableHandlers(
            sourceElements = kotlinClassAsElements,
            targetElement = anotherFile,
            expectedHandlers = listOf("K2MoveHandler" to null),
        )

        // to package
        assertApplicableHandlers(
            sourceElements = kotlinClassAsElements,
            targetElement = runReadAction { anotherFile.containingDirectory.getPackage()!! },
            expectedHandlers = declarationAndFilesHandlers,
        )
    }

    @Test
    fun testFunction() {
        val kotlinFile = myFixture.addFileToProject(
            "a/kotlinFile.kt",
            """
                package a
                class One
                class Two
                fun check() = Unit
            """.trimIndent(),
        ) as KtFile

        val anotherFile = myFixture.addFileToProject("b/anotherFile.kt", "package b")
        val targetDirectory = runReadAction { anotherFile.containingDirectory }
        val kotlinFunctionAsElements: Array<PsiElement> = runReadAction { arrayOf<PsiElement>(kotlinFile.declarations.last() as KtNamedFunction) }
        val declarationAndFilesHandlers = listOf(
            "K2MoveHandler" to null,
        )

        // without context
        assertApplicableHandlers(
            sourceElements = kotlinFunctionAsElements,
            targetElement = null,
            expectedHandlers = declarationAndFilesHandlers,
        )

        // to directory
        assertApplicableHandlers(
            sourceElements = kotlinFunctionAsElements,
            targetElement = targetDirectory,
            expectedHandlers = declarationAndFilesHandlers,
        )

        // to file
        assertApplicableHandlers(
            sourceElements = kotlinFunctionAsElements,
            targetElement = anotherFile,
            expectedHandlers = listOf("K2MoveHandler" to null),
        )

        // to package
        assertApplicableHandlers(
            sourceElements = kotlinFunctionAsElements,
            targetElement = runReadAction { anotherFile.containingDirectory.getPackage()!! },
            expectedHandlers = declarationAndFilesHandlers,
        )
    }

    private fun assertApplicableHandlers(
        sourceElements: Array<PsiElement>,
        targetElement: PsiElement?,
        expectedHandlers: List<Pair<String, String?>>,
    ) {
        runReadAction {
            val availableHandlers = MoveHandlerDelegate.EP_NAME.extensionList.filter {
                it.canMove(sourceElements, targetElement, null)
            }

            assertEquals(expectedHandlers.map { it.first }, availableHandlers.map { it::class.simpleName })
            assertEquals(expectedHandlers.map { it.second }, availableHandlers.map { it.getActionName(sourceElements) })
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

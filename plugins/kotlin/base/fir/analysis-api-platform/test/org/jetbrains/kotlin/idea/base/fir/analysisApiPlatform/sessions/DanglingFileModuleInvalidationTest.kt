// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.psi.PsiManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.analysis.low.level.api.fir.LLFirInternals
import org.jetbrains.kotlin.analysis.low.level.api.fir.LLResolutionFacadeService
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.LLFirSession
import org.jetbrains.kotlin.idea.base.psi.appendTypeArgument
import org.jetbrains.kotlin.idea.base.test.ensureFilesResolved
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Almost all dangling file session invalidation tests can be found in `AbstractSessionInvalidationTest` on the Analysis API side.
 * [DanglingFileModuleInvalidationTest] tests fake dangling file session invalidation because the Analysis API test infrastructure doesn't
 * support fake files yet.
 */
@OptIn(KaImplementationDetail::class)
@TestApplication
class DanglingFileModuleInvalidationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val project get() = fixture.project

    @Test
    fun testCodeFragmentChangeInsideFakeFile(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val srcModule = fixture.createModuleInTmpDir("src") {
            val srcFile = FileWithText(
                "test.kt",
                """
                    fun foo() {
                        <caret>bar()
                    }
                    
                    fun <T> bar() {}
                """.trimIndent()
            )

            listOf(srcFile)
        }

        val srcFile = srcModule.findSourceKtFile("test.kt")

        val ktPsiFactory = KtPsiFactory.contextual(srcFile, markGenerated = true, eventSystemEnabled = true)
        val (fakeFile, fakeBarCall, codeFragment) = readActionBlocking {
            val fakeFile = ktPsiFactory.createFile("fake.txt", srcFile.text)

            val fakeBarCall = fakeFile.findDescendantOfType<KtCallExpression> { it.text == "bar()" }!!

            val codeFragment = KtBlockCodeFragment(project, "fragment.kt", "bar<Int>()", "", fakeBarCall)
            Triple(fakeFile, fakeBarCall, codeFragment)
        }
        ensureFilesResolved(codeFragment, fakeFile)

        val (sessionBefore, sessionAfter) = performModification(codeFragment) {
            fakeBarCall.appendTypeArgument(ktPsiFactory.createTypeArgument("Any"))
        }

        assert(!sessionBefore.isValid)
        assert(sessionAfter.isValid)
    }

    @Test
    fun testCodeFragmentChangeInsideUnrelatedFakeFile(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val srcModule = fixture.createModuleInTmpDir("src") {
            val srcFile = FileWithText(
                "test.kt",
                """
                    fun foo() {
                        <caret>bar()
                    }
                    
                    fun <T> bar() {}
                """.trimIndent()
            )

            listOf(srcFile)
        }

        val srcFile = srcModule.findSourceKtFile("test.kt")

        val ktPsiFactory = KtPsiFactory.contextual(srcFile, markGenerated = true, eventSystemEnabled = true)
        val (fakeFile, codeFragment) = readActionBlocking {
            val fakeFile = ktPsiFactory.createFile("fake.txt", srcFile.text)

            val barCall = srcFile.findDescendantOfType<KtCallExpression> { it.text == "bar()" }!!

            val codeFragment = KtBlockCodeFragment(project, "fragment.kt", "bar<Int>()", "", barCall)
            fakeFile to codeFragment
        }
        ensureFilesResolved(codeFragment, fakeFile)

        val (sessionBefore, sessionAfter) = performModification(codeFragment) {
            val fakeBarCall = fakeFile.findDescendantOfType<KtCallExpression> { it.text == "bar()" }!!
            fakeBarCall.appendTypeArgument(ktPsiFactory.createTypeArgument("Any"))
        }

        assertEquals(sessionBefore, sessionAfter)
        assert(sessionAfter.isValid)
    }

    @Test
    fun testNonPhysicalFakeFile(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val srcModule = fixture.createModuleInTmpDir("src") {
            val srcFile = FileWithText(
                "test.kt",
                """
                    fun foo() {
                        <caret>bar()
                    }
                    
                    fun <T> bar() {}
                """.trimIndent()
            )

            listOf(srcFile)
        }

        val srcFile = srcModule.findSourceKtFile("test.kt")

        val ktPsiFactory = KtPsiFactory.contextual(srcFile, markGenerated = true, eventSystemEnabled = false)
        val fakeFile = readActionBlocking { ktPsiFactory.createFile("fake.txt", srcFile.text) }

        val (sessionBefore, sessionAfter) = performModification(fakeFile) {
            // Do nothing
        }

        assert(sessionBefore.isValid)
        assertTrue(sessionBefore === sessionAfter)

        val (sessionBeforeWithPsiModification, sessionAfterWithPsiModification) = performModification(fakeFile) {
            PsiManager.getInstance(project).dropPsiCaches()
        }

        assert(!sessionBeforeWithPsiModification.isValid)
        assert(sessionAfterWithPsiModification.isValid)
    }

    private suspend fun performModification(element: KtElement, modificationBlock: () -> Unit): Pair<LLFirSession, LLFirSession> {
        val sessionBefore = getSession(element)
        withContext(Dispatchers.EDT) {
            project.executeWriteCommand("Context modification") {
                modificationBlock()
            }
        }
        val sessionAfter = getSession(element)
        return Pair(sessionBefore, sessionAfter)
    }

    @OptIn(LLFirInternals::class)
    private suspend fun getSession(element: KtElement): LLFirSession = readAction {
        val module = KotlinProjectStructureProvider.getModule(project, element, useSiteModule = null)
        val resolutionFacade = LLResolutionFacadeService.getInstance(project).getResolutionFacade(module)
        resolutionFacade.getSessionFor(module)
    }
}

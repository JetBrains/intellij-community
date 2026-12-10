// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.move
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction
import com.intellij.psi.PsiComment
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.evaluation.evaluate
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.jetbrains.kotlin.kdoc.psi.impl.KDocSection
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinGlobalSourceOutOfBlockModificationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(fixture, KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION)

    private val project get() = fixture.project

    @Test
    fun `test KDoc section replacement invalidates injected FIR`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testKDocInjectionReplacement { section, replacement ->
            section.replace(PsiTreeUtil.findChildOfType(replacement, KDocSection::class.java)!!)
        }
    }

    @Test
    fun `test KDoc replacement invalidates injected FIR`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testKDocInjectionReplacement { section, replacement ->
            section.parent.replace(replacement)
        }
    }

    private suspend fun testKDocInjectionReplacement(replace: (KDocSection, PsiComment) -> Unit) {
        val commentText = """
            /**
             * ```kotlin
             * fun sample(value: Int) = 42
             * ```
             */
        """.trimIndent()
        val file = tester.createNotUnderContentRootFile("injection", "$commentText\nfun usage() {}")
        assertInjectedConstant(file, 42)
        val (section, replacement) = readAction {
            val section = PsiTreeUtil.findChildOfType(file, KDocSection::class.java)!!
            val replacement = KtPsiFactory(project).createComment(commentText.replace("Int", "String").replace("42", "43"))
            section to replacement
        }
        val tracker = tester.createTracker(
            "the project after a KDoc injection is replaced",
            additionalAllowedEventKind = KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION
        )

        withContext(Dispatchers.EDT) {
            runWriteCommandAction(project) {
                replace(section, replacement)
            }
        }

        tracker.assertModified()
        assertInjectedConstant(file, 43)
    }

    private suspend fun assertInjectedConstant(file: KtFile, expectedValue: Int) {
        readAction {
            val section = PsiTreeUtil.findChildOfType(file, KDocSection::class.java)!!
            val injectedFile = InjectedLanguageManager.getInstance(project).getInjectedPsiFiles(section)!!.single().first
            val constant = PsiTreeUtil.findChildOfType(injectedFile, KtConstantExpression::class.java)!!
            analyze(constant) {
                assertEquals(expectedValue, constant.evaluate()?.value)
            }
        }
    }

    @Test
    fun `test that global source out-of-block modification occurs after a file is added to a module content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a")
            fixture.createModuleInTmpDir("b")
            fixture.createModuleInTmpDir("c")

            val tracker = tester.createTracker("the project after a file is added to the content root of module A")

            withContext(Dispatchers.EDT) {
                runWriteAction {
                    moduleA.sourceRoots.first().createChildData(/* requestor = */ null, "file.kt")
                }
            }

            tracker.assertModifiedOnce()
        }

    @Test
    fun `test that global source out-of-block modification occurs after a file is moved to another module content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText("main.kt", "fun main() {}")
                )
            }
            val moduleB = fixture.createModuleInTmpDir("b")
            fixture.createModuleInTmpDir("c")

            val tracker = tester.createTracker("the project after a file from module A is moved to the content root of module B")

            val file = moduleA.sourceRoots.first().findChild("main.kt")!!
            val destination = moduleB.sourceRoots.first()
            move(file, destination)

            tracker.assertModifiedOnce()
        }

    @Test
    fun `test that global source out-of-block modification occurs after moving a script file to a non-source module content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val scriptA = tester.createScript("a")
            val moduleB = fixture.createModuleInTmpDir("b")

            val destination = fixture.createTempVirtualDir()
            PsiTestUtil.addContentRoot(moduleB, destination)

            val tracker = tester.createTracker(
                "the project after a script file is moved to a non-source content root of module B",

                // Moving the file constitutes removal of the single-file module.
                additionalAllowedEventKind = KotlinModificationEventKind.MODULE_STATE_MODIFICATION
            )

            move(scriptA.virtualFile, destination)

            tracker.assertModifiedOnce()
        }

    @Test
    fun `test that global source out-of-block modification occurs after moving a script file outside the project content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val scriptA = tester.createScript("a")
            val destination = fixture.createTempVirtualDir()

            val tracker = tester.createTracker(
                "the project after a script file is moved outside the project content root",

                // Moving the file constitutes removal of the single-file module.
                additionalAllowedEventKind = KotlinModificationEventKind.MODULE_STATE_MODIFICATION
            )

            move(scriptA.virtualFile, destination)

            tracker.assertModifiedOnce()
        }

    // TODO (marco): This test can be enabled once IDEA-324516 is fixed.
    //fun `test that global source out-of-block modification occurs after deleting a script file`() {
    //    val scriptA = createScript("a")
    //
    //    val tracker = createTracker()
    //
    //    delete(scriptA.virtualFile)
    //
    //    tracker.assertModified("the project after a script file is deleted")
    //}

    @Test
    fun `test that global source out-of-block modification occurs after moving a not-under-content-root file to a non-source module content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a")
            val moduleB = fixture.createModuleInTmpDir("b")

            val destination = fixture.createTempVirtualDir()
            PsiTestUtil.addContentRoot(moduleB, destination)

            val tracker = tester.createTracker(
                "the project after a not-under-content-root file is moved to a non-source content root of module B",

                // Moving the file constitutes removal of the single-file module.
                additionalAllowedEventKind = KotlinModificationEventKind.MODULE_STATE_MODIFICATION
            )

            move(fileA.virtualFile, destination)

            tracker.assertModifiedOnce()
        }

    @Test
    fun `test that global source out-of-block modification occurs after moving a not-under-content-root file outside the project content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a")
            val destination = fixture.createTempVirtualDir()

            val tracker = tester.createTracker(
                "the project after a not-under-content-root file is moved outside the project content root",

                // Moving the file constitutes removal of the single-file module.
                additionalAllowedEventKind = KotlinModificationEventKind.MODULE_STATE_MODIFICATION
            )

            // Note that the "not-under-content-root" file is under the content root of the project, and so moving it outside the content root
            // of the project does have an effect.
            move(fileA.virtualFile, destination)

            tracker.assertModifiedOnce()
        }

    @Test
    fun `test that global source out-of-block modification occurs after deleting a not-under-content-root file`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a")

            val tracker = tester.createTracker(
                "the project after a not-under-content-root file is deleted",

                // Deleting the file constitutes removal of the single-file module.
                additionalAllowedEventKind = KotlinModificationEventKind.MODULE_STATE_MODIFICATION
            )

            tester.delete(fileA.virtualFile)

            tracker.assertModified()
        }
}

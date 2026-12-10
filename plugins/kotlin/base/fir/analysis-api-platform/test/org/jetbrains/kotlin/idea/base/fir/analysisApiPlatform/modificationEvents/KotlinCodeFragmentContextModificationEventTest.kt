// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.idea.base.psi.appendTypeArgument
import org.jetbrains.kotlin.idea.base.test.ensureFilesResolved
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtVariableDeclaration
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinCodeFragmentContextModificationEventTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(fixture, KotlinModificationEventKind.CODE_FRAGMENT_CONTEXT_MODIFICATION)

    private val project get() = fixture.project

    @Test
    fun `test code fragment context modification does not occur after no changes`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") { }
            }

            contextModuleTracker.assertNotModified()
            unrelatedModuleTracker.assertNotModified()
            codeFragmentTracker.assertNotModified()
            nestedCodeFragmentTracker.assertNotModified()
            unrelatedCodeFragmentTracker.assertNotModified()
        }
    }

    @Test
    fun `test code fragment context modification in the root code fragment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") {
                    val barCall = codeFragment.findDescendantOfType<KtCallExpression> { it.text == "bar<Int>()" }!!
                    barCall.typeArguments[0].delete()
                }
            }

            contextModuleTracker.assertNotModified()
            unrelatedModuleTracker.assertNotModified()
            codeFragmentTracker.assertModified()
            nestedCodeFragmentTracker.assertNotModified()
            unrelatedCodeFragmentTracker.assertNotModified()
        }
    }

    @Test
    fun `test code fragment context modification in the nested code fragment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") {
                    val barCall = nestedCodeFragment.findDescendantOfType<KtCallExpression> { it.text == "bar<String>()" }!!
                    barCall.typeArguments[0].delete()
                }
            }

            contextModuleTracker.assertNotModified()
            unrelatedModuleTracker.assertNotModified()
            codeFragmentTracker.assertNotModified()
            nestedCodeFragmentTracker.assertModified()
            unrelatedCodeFragmentTracker.assertNotModified()
        }
    }

    @Test
    fun `test code fragment context modification in the unrelated code fragment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") {
                    val barCall = unrelatedCodeFragment.findDescendantOfType<KtCallExpression> { it.text == "bar<Double>()" }!!
                    barCall.typeArguments[0].delete()
                }
            }

            contextModuleTracker.assertNotModified()
            unrelatedModuleTracker.assertNotModified()
            codeFragmentTracker.assertNotModified()
            nestedCodeFragmentTracker.assertNotModified()
            unrelatedCodeFragmentTracker.assertModified()
        }
    }

    @Test
    fun `test code fragment context modification in the context module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") {
                    val ktPsiFactory = KtPsiFactory(project, markGenerated = false)
                    val barCall = contextModuleSourceFile.findDescendantOfType<KtCallExpression> { it.text == "bar()" }!!
                    barCall.appendTypeArgument(ktPsiFactory.createTypeArgument("Any"))
                }
            }

            contextModuleTracker.assertModified()
            unrelatedModuleTracker.assertNotModified()
            codeFragmentTracker.assertNotModified()
            nestedCodeFragmentTracker.assertNotModified()
            unrelatedCodeFragmentTracker.assertNotModified()
        }
    }

    @Test
    fun `test code fragment context modification in the unrelated module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        with(createModuleStructure()) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("Code fragment modification") {
                    val variableDeclaration = unrelatedModuleSourceFile.findDescendantOfType<KtVariableDeclaration> { it.name == "y" }!!
                    variableDeclaration.setName("z")
                }
            }

            contextModuleTracker.assertNotModified()
            unrelatedModuleTracker.assertModified()
            codeFragmentTracker.assertNotModified()
            nestedCodeFragmentTracker.assertNotModified()
            unrelatedCodeFragmentTracker.assertNotModified()
        }
    }

    private class SharedCodeFragmentModuleStructure(
        val contextModuleSourceFile: KtFile,
        val unrelatedModuleSourceFile: KtFile,
        val codeFragment: KtBlockCodeFragment,
        val nestedCodeFragment: KtBlockCodeFragment,
        val unrelatedCodeFragment: KtBlockCodeFragment,

        val contextModuleTracker: ModuleModificationEventTracker,
        val unrelatedModuleTracker: ModuleModificationEventTracker,
        val codeFragmentTracker: ModuleModificationEventTracker,
        val nestedCodeFragmentTracker: ModuleModificationEventTracker,
        val unrelatedCodeFragmentTracker: ModuleModificationEventTracker,
    )

    private suspend fun createModuleStructure(): SharedCodeFragmentModuleStructure {
        val contextModule = fixture.createModuleInTmpDir("contextModule") {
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
        val contextModuleSourceFile = contextModule.findSourceKtFile("test.kt")

        val unrelatedModule = fixture.createModuleInTmpDir("unrelatedModule") {
            val srcFile = FileWithText(
                "unrelated.kt",
                """
                    fun unrelated() {
                        val y = 1
                    }
                """.trimIndent()
            )

            listOf(srcFile)
        }
        val unrelatedModuleSourceFile = unrelatedModule.findSourceKtFile("unrelated.kt")

        val (codeFragment, nestedCodeFragment, unrelatedCodeFragment) = readAction {
            val barCall = contextModuleSourceFile.findDescendantOfType<KtCallExpression> { it.text == "bar()" }!!

            val codeFragment = KtBlockCodeFragment(project, "codeFragment.kt", "bar<Int>()", "", barCall)

            val codeFragmentBarCall = codeFragment.findDescendantOfType<KtCallExpression> { it.text == "bar<Int>()" }
            val nestedCodeFragment = KtBlockCodeFragment(project, "nestedCodeFragment.kt", "bar<String>()", "", codeFragmentBarCall)

            val unrelatedCodeFragment = KtBlockCodeFragment(project, "unrelatedCodeFragment.kt", "bar<Double>()", "", barCall)

            Triple(codeFragment, nestedCodeFragment, unrelatedCodeFragment)
        }

        // If a file is unresolved, in-block modification events such as `CODE_FRAGMENT_CONTEXT_MODIFICATION` won't trigger because we won't
        // have any caches for it that would need to be invalidated.
        ensureFilesResolved(contextModuleSourceFile, unrelatedModuleSourceFile, codeFragment, nestedCodeFragment, unrelatedCodeFragment)

        return SharedCodeFragmentModuleStructure(
            contextModuleSourceFile,
            unrelatedModuleSourceFile,
            codeFragment,
            nestedCodeFragment,
            unrelatedCodeFragment,

            tester.createTracker(contextModule, "context module"),
            tester.createTracker(unrelatedModule, "unrelated module"),
            tester.createTracker(codeFragment, "code fragment"),
            tester.createTracker(nestedCodeFragment, "nested code fragment"),
            tester.createTracker(unrelatedCodeFragment, "unrelated code fragment"),
        )
    }
}

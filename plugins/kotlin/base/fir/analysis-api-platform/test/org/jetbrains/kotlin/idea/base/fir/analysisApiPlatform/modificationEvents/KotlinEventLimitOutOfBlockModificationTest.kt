// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.codeInsight.multiverse.CodeInsightContextManager
import com.intellij.codeInsight.multiverse.CodeInsightContextProvider
import com.intellij.codeInsight.multiverse.CodeInsightContextProvider.Answer
import com.intellij.codeInsight.multiverse.ProjectModelContextBridge
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.expressions.returnType
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.FirIdeOutOfBlockModificationService
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * The [tree change preprocessor][org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.FirIdeOutOfBlockModificationService] is
 * limited in the number of tree change events it should process and the number of modification events it should publish. This class
 * contains tests which verify these limitations.
 *
 * See [FirIdeOutOfBlockModificationService][org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.FirIdeOutOfBlockModificationService]
 * for more information.
 */
@TestApplication
class KotlinEventLimitOutOfBlockModificationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(fixture)

    private val project get() = fixture.project

    @BeforeEach
    fun setUp() {
        // To avoid having to edit too many files in each test to trigger a global modification event, we set the processing limit to a low
        // value. In particular, 2 allows us to test single-file and multi-file behavior, without having to repeat steps for multi-file
        // behavior.
        Registry.get(FirIdeOutOfBlockModificationService.FILE_PROCESSING_LIMIT_KEY).setValue(2, fixture.testRootDisposable)
    }

    @Test
    fun `test that modification events are limited when modifying multiple files`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a") {
            listOf(
                FileWithText("a.kt", """
                    fun foo(): Int { 
                        println("Hello!")
                        return 10
                    }
                """.trimIndent()),
                FileWithText("b.kt", "fun bar(): Int = 20"),
                FileWithText("c.kt", "fun baz(): Int = 30"),
                FileWithText("d.kt", "fun qux(): Int = 40"),
                FileWithText("e.kt", "fun qax(): Int = 50"),
            )
        }

        val globalTracker = tester.createGlobalTracker(
            "the project after modifying multiple files",
            expectedEventKind = KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION,
            additionalAllowedEventKinds = setOf(
                KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION
            )
        )

        val moduleTracker = tester.createModuleTracker(
            readAction { moduleA.toKaSourceModuleForProduction()!! },
            "module A after modifying multiple files",
            expectedEventKind = KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION,
            additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION),
        )

        val fileA = moduleA.findSourceKtFile("a.kt")
        val fileB = moduleA.findSourceKtFile("b.kt")
        val fileC = moduleA.findSourceKtFile("c.kt")
        val fileD = moduleA.findSourceKtFile("d.kt")
        val fileE = moduleA.findSourceKtFile("e.kt")

        fun deleteTypeReference(file: KtFile) {
            file.firstTopLevelFunction.typeReference!!.delete()
        }

        withContext(Dispatchers.EDT) {
            runUndoTransparentWriteAction {
                // First, no OOBM event should be published on in-block modification. While we test in-block modification separately, the
                // intent here is to check that OOBM publishing limits still apply even after processing an in-block event.
                fileA.firstTopLevelFunction.bodyBlockExpression!!.firstStatement!!.delete()

                moduleTracker.assertNotModified()
                globalTracker.assertNotModified()

                // Then, a single module OOBM event should be published after editing `fileA`.
                deleteTypeReference(fileA)

                moduleTracker.assertModifiedOnce()
                globalTracker.assertNotModified()

                // A second out-of-block modification in `fileA` should not lead to another modification event, since we've already
                // published an event for the file's module.
                fileA.firstTopLevelFunction.delete()

                moduleTracker.assertModifiedOnce()
                globalTracker.assertNotModified()

                // An out-of-block change in `fileB` is still within the processing limit of two files, so another out-of-block modification
                // event should be published.
                deleteTypeReference(fileB)

                moduleTracker.assertModifiedExactly(times = 2)
                globalTracker.assertNotModified()

                // When changes in `fileC` are encountered, a single global OOBM event should be published, as we're now dealing with more
                // than two files.
                deleteTypeReference(fileC)

                moduleTracker.assertModifiedExactly(times = 2)
                globalTracker.assertModifiedOnce()

                // Finally, changes in `fileD` should not lead to any further modification events.
                deleteTypeReference(fileD)

                moduleTracker.assertModifiedExactly(times = 2)
                globalTracker.assertModifiedOnce()
            }
        }

        // Ensure that event limits are reset in a new write action.
        withContext(Dispatchers.EDT) {
            runUndoTransparentWriteAction {
                deleteTypeReference(fileE)

                moduleTracker.assertModifiedExactly(times = 3)
                globalTracker.assertModifiedOnce()
            }
        }
    }

    @Test
    fun `test that a global modification event is published after in-block modifications in multiple files`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText("a.kt", """
                        fun foo(): Int { 
                            println("foo")
                            println("foo2")
                            return 10
                        }
                    """.trimIndent()),
                    FileWithText("b.kt", """
                        fun bar(): Int { 
                            println("bar")
                            return 20
                        }
                    """.trimIndent()),
                    FileWithText("c.kt", """
                        fun baz(): Int { 
                            println("baz")
                            return 30
                        }
                    """.trimIndent()),
                    FileWithText("d.kt", """
                        fun qux(): Int { 
                            println("qux")
                            return 40
                        }
                    """.trimIndent()),
                )
            }

            val globalTracker = tester.createGlobalTracker(
                "the project after multi-file in-block modification",
                expectedEventKind = KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(
                    KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION
                )
            )

            val moduleTracker = tester.createModuleTracker(
                readAction { moduleA.toKaSourceModuleForProduction()!! },
                "module A after multi-file in-block modification",
                expectedEventKind = KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION),
            )

            val fileA = moduleA.findSourceKtFile("a.kt")
            val fileB = moduleA.findSourceKtFile("b.kt")
            val fileC = moduleA.findSourceKtFile("c.kt")
            val fileD = moduleA.findSourceKtFile("d.kt")

            fun deleteFirstLineInFunction(file: KtFile) {
                file.firstTopLevelFunction.bodyBlockExpression!!.firstStatement!!.delete()
            }

            withContext(Dispatchers.EDT) {
                runUndoTransparentWriteAction {
                    // First in-block modification: There should be no modification events.
                    deleteFirstLineInFunction(fileA)

                    moduleTracker.assertNotModified()
                    globalTracker.assertNotModified()

                    // Another in-block modification in the same file: No modification events either.
                    deleteFirstLineInFunction(fileA)

                    moduleTracker.assertNotModified()
                    globalTracker.assertNotModified()

                    // An in-block modification in `fileB`: The file is within the processing limit, so no global event should be published.
                    deleteFirstLineInFunction(fileB)

                    moduleTracker.assertNotModified()
                    globalTracker.assertNotModified()

                    // An in-block modification in `fileC`: Since we're processing a third file, a global event should be published.
                    deleteFirstLineInFunction(fileC)

                    moduleTracker.assertNotModified()
                    globalTracker.assertModifiedOnce()

                    // An in-block modification in `fileD`: As we've already published a global event, no further events should be
                    // published.
                    deleteFirstLineInFunction(fileD)

                    moduleTracker.assertNotModified()
                    globalTracker.assertModifiedOnce()
                }
            }
        }

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
    @Test
    fun `test that modification event limits are reset after analysis in the same write action`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText("a.kt", """
                        fun foo() = run {
                            println("Hello1!")
                            println("Hello2!")
                            10
                        }

                        // The test doesn't have access to the `run` function out of the box.
                        inline fun <T, R> run(block: () -> R): R = block()
                    """.trimIndent()),
                    FileWithText("b.kt", "fun bar(): Int = 20"),
                    FileWithText("c.kt", "fun baz(): Int = 30"),
                    FileWithText("d.kt", "fun qux(): Int = 40"),
                )
            }

            val globalTracker = tester.createGlobalTracker(
                "the project after modifying multiple files",
                expectedEventKind = KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(
                    KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION
                )
            )

            val moduleTracker = tester.createModuleTracker(
                readAction { moduleA.toKaSourceModuleForProduction()!! },
                "module A after modifying multiple files",
                expectedEventKind = KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION),
            )

            val fileA = moduleA.findSourceKtFile("a.kt")
            val fileB = moduleA.findSourceKtFile("b.kt")
            val fileC = moduleA.findSourceKtFile("c.kt")
            val fileD = moduleA.findSourceKtFile("d.kt")

            fun deleteTypeReference(file: KtFile) {
                file.firstTopLevelFunction.typeReference!!.delete()
            }

            fun deleteFirstLineInRunFunction(file: KtFile) {
                val callExpression = file.firstTopLevelFunction.bodyExpression as KtCallExpression
                val lambdaBody = callExpression.lambdaArguments.single().getLambdaExpression()!!.bodyExpression!!
                lambdaBody.firstStatement!!.delete()
            }

            withContext(Dispatchers.EDT) {
                runUndoTransparentWriteAction {
                    // The function in `fileA` has an implicit type, so deleting the first line should cause an OOBM.
                    deleteFirstLineInRunFunction(fileA)

                    moduleTracker.assertModifiedOnce()
                    globalTracker.assertNotModified()

                    // An out-of-block change in `fileB` is still within the processing limit of two files, so another out-of-block
                    // modification event should be published.
                    deleteTypeReference(fileB)

                    moduleTracker.assertModifiedExactly(times = 2)
                    globalTracker.assertNotModified()

                    // When changes in `fileC` are encountered, a single global OOBM event should be published, as we're now dealing with
                    // more than two files.
                    deleteTypeReference(fileC)

                    moduleTracker.assertModifiedExactly(times = 2)
                    globalTracker.assertModifiedOnce()

                    // Changes in `fileD` should not lead to any further modification events.
                    deleteTypeReference(fileD)

                    moduleTracker.assertModifiedExactly(times = 2)
                    globalTracker.assertModifiedOnce()

                    // `analyze` should reset the processing limits as it might populate caches.
                    allowAnalysisOnEdt {
                        allowAnalysisFromWriteAction {
                            analyze(fileA) {
                                assertEquals(builtinTypes.int, fileA.firstTopLevelFunction.returnType)
                            }
                        }
                    }

                    // Deleting another line in the function of `fileA` should then cause another OOBM.
                    deleteFirstLineInRunFunction(fileA)

                    moduleTracker.assertModifiedExactly(times = 3)
                    globalTracker.assertModifiedOnce()
                }
            }
        }

    /**
     * Every multiverse [CodeInsightContext][com.intellij.codeInsight.multiverse.CodeInsightContext] represents its own little universe.
     * When we encounter multiple [KtFile]s with the same underlying virtual file, they can very well belong to different modules. This test
     * checks that the tree change preprocessor treats such files separately.
     */
    @Test
    fun `test that modification in a file with two multiverse contexts causes multiple module modification events`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText("a.kt", "fun foo(): Int<caret> = 10"),
                )
            }

            val moduleContextA = ProjectModelContextBridge.getInstance(project).getContext(moduleA)
                ?: error("Expected a module context to be available for module A.")

            val mockContext = object : CodeInsightContext {}

            // A file has a single owning provider, and a test-only provider is registered first, so it owns every file it
            // claims. To give `a.kt` two contexts this provider must supply both itself: the mock one and module A's.
            // Other files stay unclaimed (null), so the platform provider owns them.
            CodeInsightContextManager.getInstance(project).registerTestOnlyCodeInsightContextProvider(object : CodeInsightContextProvider {
                override fun isOwnerOf(context: CodeInsightContext): Boolean = context === mockContext

                override fun getContexts(file: VirtualFile, project: Project): Answer =
                    if (file.name == "a.kt") Answer.Contexts(listOf(mockContext, moduleContextA)) else Answer.NotOwned

                override fun subscribeToChanges(project: Project, invalidator: CodeInsightContextProvider.Invalidator) {}
            }, fixture.testRootDisposable)

            val defaultFileA = moduleA.findSourceKtFile("a.kt", mockContext)
            val moduleFileA = moduleA.findSourceKtFile("a.kt", moduleContextA)

            assertNotEquals(
                defaultFileA,
                moduleFileA,
                "`${KtFile::class.simpleName}`s of different code insight contexts must be different.",
            )

            fixture.configureByExistingFile(defaultFileA.virtualFile)

            val globalTracker = tester.createGlobalTracker(
                "the project after modifying multiverse files",
                expectedEventKind = KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(
                    KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION
                )
            )

            val moduleTracker = tester.createModuleTracker(
                readAction { moduleA.toKaSourceModuleForProduction()!! },
                "module A after modifying multiverse files",
                expectedEventKind = KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION,
                additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION),
            )

            // As we modify the document of the underlying virtual file, all multiverse `KtFile`s are changed at once. Since there are two
            // separate `KtFile`s, we expect two modification events.
            tester.modify(defaultFileA, textAfterModification = "fun foo() = 10") {
                // Delete `: Int` in `fun foo(): Int = 10`.
                repeat(5) { fixture.backspace() }
            }

            moduleTracker.assertModifiedExactly(times = 2)
            globalTracker.assertNotModified()
        }

    private val KtFile.firstTopLevelFunction: KtNamedFunction
        get() = declarations.first() as KtNamedFunction
}

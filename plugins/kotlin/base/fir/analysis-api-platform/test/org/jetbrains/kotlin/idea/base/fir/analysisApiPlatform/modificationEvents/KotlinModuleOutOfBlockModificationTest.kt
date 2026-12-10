// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.executeCommand
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.impl.ModuleRootEventImpl
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionCodeFragment
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtScript
import org.jetbrains.kotlin.psi.KtVariableDeclaration
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinModuleOutOfBlockModificationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(fixture, KotlinModificationEventKind.MODULE_OUT_OF_BLOCK_MODIFICATION)

    private val project get() = fixture.project

    @Test
    fun `test that source module out-of-block modification affects a single module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a") {
            listOf(
                FileWithText("main.kt", "fun main() = 10")
            )
        }
        val moduleB = fixture.createModuleInTmpDir("b")
        val moduleC = fixture.createModuleInTmpDir("c")

        val trackerA = tester.createTracker(moduleA, "module A after an out-of-block modification")
        val trackerB = tester.createTracker(moduleB, "module B")
        val trackerC = tester.createTracker(moduleC, "module C")

        val file = moduleA.configureEditorForFile("main.kt")
        tester.modify(file, textAfterModification = "fun main() = hello10", readAction { file.getSingleFunctionBodyOffset() }) {
            fixture.type("hello")
        }

        trackerA.assertModified()
        trackerB.assertNotModified()
        trackerC.assertNotModified()
    }

    @Test
    fun `test that source module out-of-block modification does not occur after deleting a symbol in a function body`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        "fun main() {\n" +
                                "val v = <caret>\n" +
                                "}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after an in-block modification")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification = "fun main() {\n" + "val v =\n" + "}") {
                fixture.backspace()
            }

            trackerA.assertNotModified()
        }

    @Test
    fun `test module invalidation in code fragments`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a") {
            listOf(
                FileWithText(
                    "main.kt",
                    """fun main() {
                        val a = 0
                        <caret>a
                    }""".trimIndent()
                )
            )
        }

        val file = moduleA.configureEditorForFile("main.kt")
        val referenceExpression = readAction {
            file.findElementAt(fixture.editor!!.caretModel.offset)!!.parentOfType<KtNameReferenceExpression>()!!
        }

        val factory = readAction { KtPsiFactory.contextual(referenceExpression) }
        val contentElement = readAction {
            factory.createExpressionCodeFragment("2", referenceExpression).getContentElement() as KtExpression
        }

        readAction {
            // build fir for context and code fragment
            analyze(referenceExpression) {
                referenceExpression.expressionType
            }
            analyze(contentElement) {
                contentElement.expressionType
            }
        }

        withContext(Dispatchers.EDT) {
            //invalidate code fragment context
            project.executeWriteCommand("replace", null) {
                referenceExpression.parentOfType<KtFunction>()!!.replace(factory.createFunction("fun foo() {}"))
            }

            //ensure to drop all cached values,
            //especially for [org.jetbrains.kotlin.idea.base.projectStructure.ProjectStructureProviderIdeImplKt.cachedKtModule]
            project.executeWriteCommand("roots changed", null) {
                val publisher = project.messageBus.syncPublisher(ModuleRootListener.TOPIC)
                val rootChangedEvent = ModuleRootEventImpl(project, false)
                publisher.beforeRootsChange(rootChangedEvent)
                publisher.rootsChanged(rootChangedEvent)
            }

            //on finish writeAction `FirIdeOutOfBlockModificationService.OutOfBlockTreeChangePreprocessor.treeChanged` will collect data
            project.executeWriteCommand("doc change", null) {
                contentElement.replace(factory.createExpression("42"))
            }
            //as listener on finish of write action, LLFirDeclarationModificationService.processQueue will proceed with fragment with invalid context
        }

        assertFalse(readAction { contentElement.isValid })
    }

    @Test
    fun `test module invalidation in code fragments, first fragment modification`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a") {
            listOf(
                FileWithText(
                    "main.kt",
                    """fun main() {
                        val a = 0
                        <caret>a
                    }""".trimIndent()
                )
            )
        }

        val file = moduleA.configureEditorForFile("main.kt")
        val referenceExpression = readAction {
            file.findElementAt(fixture.editor!!.caretModel.offset)!!.parentOfType<KtNameReferenceExpression>()!!
        }

        val factory = readAction { KtPsiFactory.contextual(referenceExpression) }
        val contentElement = readAction {
            factory.createExpressionCodeFragment("2", referenceExpression).getContentElement() as KtExpression
        }

        readAction {
            // build fir for context and code fragment
            analyze(referenceExpression) {
                referenceExpression.expressionType
            }
            analyze(contentElement) {
                contentElement.expressionType
            }
        }

        withContext(Dispatchers.EDT) {
            project.executeWriteCommand("replace", null) {
                // ensure special module is not cached
                val publisher = project.messageBus.syncPublisher(ModuleRootListener.TOPIC)
                val rootChangedEvent = ModuleRootEventImpl(project, false)
                publisher.beforeRootsChange(rootChangedEvent)
                publisher.rootsChanged(rootChangedEvent)

                //perform in block modification in code fragment, sync treeChanged stores owner in the queue
                contentElement.replace(factory.createExpression("42"))
                //invalidate context
                referenceExpression.parentOfType<KtFunction>()!!.replace(factory.createFunction("fun foo() {}"))
            }
        }
        //as listener on finish of write action, LLFirDeclarationModificationService.processQueue will proceed with fragment with invalid context

        assertFalse(readAction { contentElement.isValid })
    }

    @Test
    fun `test that source module out-of-block modification does not occur after deleting whitespace`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        "class Main {    fun main() {}\n}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after deleting whitespace")

            val file = moduleA.configureEditorForFile("main.kt")
            val offset = readAction { file.getSingleMemberInClassOffset() }
            tester.modify(file, textAfterModification = "class Main {   fun main() {}\n}", offset) {
                fixture.backspace()
            }

            trackerA.assertNotModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after adding a space in an identifier`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        "class Main {    fun main() {}\n}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after adding a space in an identifier")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(
                file,
                textAfterModification = "class Main {    fun m ain() {}\n}",
                readAction { file.getSingleMemberInClassOffset() } + "fun m".length,
            ) {
                fixture.type(" ")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after commenting out a function`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt", "class Main {    fun main() {}\n}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after commenting out a function")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, "class Main {    //fun main() {}\n}", readAction { file.getSingleMemberInClassOffset() }) {
                fixture.type("//")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification does not occur after commenting out a type inside a function body`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        "class Main {\n" +
                                "    fun main() {\n" +
                                "      class Local {}\n" +
                                "    }\n" +
                                "}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after commenting out a type inside a function body")

            val file = moduleA.configureEditorForFile("main.kt")
            val textAfterModification =
                "class Main {\n" +
                    "    fun main() {\n" +
                    "//      class Local {}\n" +
                    "    }\n" +
                    "}"

            val offset = readAction {
                val singleFunction = (file.declarations[0] as KtClass).declarations.single() as KtFunction
                singleFunction.bodyBlockExpression?.lBrace?.textOffset!! + 2
            }

            tester.modify(file, textAfterModification, offset) {
                fixture.type("//")
            }

            trackerA.assertNotModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after commenting out a type`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt", "class Main {}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after commenting out a type")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification = "//class Main {}", 0) {
                fixture.type("//")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after adding a modifier to a function`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt", "<caret>inline fun main() {}"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after adding a modifier to a function")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, "private inline fun main() {}") {
                fixture.type("private ")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after adding a return type to a function`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt", "fun foo()<caret> = 10"
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after adding a return type to a function")

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, "fun foo(): Byte = 10") {
                fixture.type(": Byte")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after adding a contract to a function body`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        """
                            inline fun foo(block: () -> Unit) {
                                <caret>block()
                            }
                        """.trimIndent()
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after adding a contract to a function body")

            val textAfterModification =
                """
                    inline fun foo(block: () -> Unit) {
                        kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                        block()
                    }
                """.trimIndent()

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification) {
                fixture.type("kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }\n")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after deleting a contract inside a function body`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        """
                            inline fun foo(block: () -> Unit) {
                                <caret>kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                                block()
                            }
                        """.trimIndent()
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after deleting a contract inside a function body")

            val textAfterModification =
                """
                    inline fun foo(block: () -> Unit) {
                        block()
                    }
                """.trimIndent()

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification) {
                fixture.deleteLine()
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after wrapping a contract statement in an if-expression`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        """
                            inline fun foo(block: () -> Unit) {
                                <caret>kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                                block()
                            }
                        """.trimIndent()
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after wrapping a contract statement in an if-expression")

            val textAfterModification =
                """
                    inline fun foo(block: () -> Unit) {
                        if (1 == 2) kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                        block()
                    }
                """.trimIndent()

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification) {
                fixture.type("if (1 == 2) ")
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification occurs after unwrapping an illegally nested contract statement`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText(
                        "main.kt",
                        """
                            inline fun foo(block: () -> Unit) {
                                <caret>if (1 == 2)
                                kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                                block()
                            }
                        """.trimIndent()
                    )
                )
            }

            val trackerA = tester.createTracker(moduleA, "module A after unwrapping an illegally nested contract statement")

            val textAfterModification =
                """
                    inline fun foo(block: () -> Unit) {
                        kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                        block()
                    }
                """.trimIndent()

            val file = moduleA.configureEditorForFile("main.kt")
            tester.modify(file, textAfterModification) {
                fixture.deleteLine()
            }

            trackerA.assertModified()
        }

    @Test
    fun `test that source module out-of-block modification does not occur after changing a non-physical file`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(
                    FileWithText("main.kt", "fun main() {}")
                )
            }
            val moduleB = fixture.createModuleInTmpDir("b")

            val trackerA = tester.createTracker(moduleA, "module A")
            val trackerB = tester.createTracker(moduleB, "module B")

            withContext(Dispatchers.EDT) {
                runWriteAction {
                    val nonPhysicalPsi = KtPsiFactory(moduleA.project).createFile("nonPhysical", "val a = c")
                    nonPhysicalPsi.add(KtPsiFactory(moduleA.project).createFunction("fun x(){}"))
                }
            }

            trackerA.assertNotModified()
            trackerB.assertNotModified()
        }

    @Test
    fun `test that script module out-of-block modification affects a single script module`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val scriptA = tester.createScript("a", "fun foo() = 10")
            val scriptB = tester.createScript("b", "fun bar() = 10")
            val moduleC = fixture.createModuleInTmpDir("c")
            val fileD = tester.createNotUnderContentRootFile("d", "fun baz() = 10")

            val allowedEventKinds = setOf(
                // `FirIdeDumbModeInvalidationListener` may publish a `GLOBAL_MODULE_STATE_MODIFICATION` after exiting dumb mode.
                KotlinModificationEventKind.GLOBAL_MODULE_STATE_MODIFICATION,

                // `KotlinScriptEditorListener` may run during editor configuration and publish a `GLOBAL_SCRIPT_MODULE_STATE_MODIFICATION`.
                KotlinModificationEventKind.GLOBAL_SCRIPT_MODULE_STATE_MODIFICATION,
            )

            val trackerA = tester.createTracker(scriptA, "script A after an out-of-block modification", allowedEventKinds)
            val trackerB = tester.createTracker(scriptB, "script B", allowedEventKinds)
            val trackerC = tester.createTracker(moduleC, "module C", allowedEventKinds)
            val trackerD = tester.createTracker(fileD, "not-under-content-root file D", allowedEventKinds)

            scriptA.configureEditor()
            val offset = readAction {
                val singleFunction = (scriptA.declarations.single() as KtScript).declarations.single() as KtNamedFunction
                singleFunction.bodyExpression!!.startOffset
            }
            tester.modify(scriptA, textAfterModification = "fun foo() = hello10", offset) {
                fixture.type("hello")
            }

            trackerA.assertModified()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()
        }

    @Test
    fun `test that not-under-content-root module out-of-block modification affects a single not-under-content-root module`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a", "fun foo() = 10")
            val fileB = tester.createNotUnderContentRootFile("b", "fun bar() = 10")
            val moduleC = fixture.createModuleInTmpDir("c")
            val scriptD = tester.createScript("d", "fun baz() = 10")

            // `FirIdeDumbModeInvalidationListener` may publish a `GLOBAL_MODULE_STATE_MODIFICATION` after exiting dumb mode.
            val allowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_MODULE_STATE_MODIFICATION)

            val trackerA = tester.createTracker(
                fileA,
                "not-under-content-root file A after an out-of-block modification",
                allowedEventKinds,
            )
            val trackerB = tester.createTracker(fileB, "not-under-content-root file B", allowedEventKinds)
            val trackerC = tester.createTracker(moduleC, "module C", allowedEventKinds)
            val trackerD = tester.createTracker(scriptD, "module D", allowedEventKinds)

            fileA.configureEditor()
            tester.modify(fileA, textAfterModification = "fun foo() = hello10", readAction { fileA.getSingleFunctionBodyOffset() }) {
                fixture.type("hello")
            }

            trackerA.assertModified()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()
        }

    @OptIn(KaExperimentalApi::class)
    @Test
    fun `test code fragment out-of-block modification does not happen after body modification`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val contextModule = fixture.createModuleInTmpDir("ctx") {
                val contextFile = FileWithText(
                    "context.kt",
                    """
                        fun main() {
                            val x = 0
                        }
                    """.trimIndent()
                )

                listOf(contextFile)
            }

            val contextTracker = tester.createTracker(contextModule, "unmodified context module")

            val contextFile = contextModule.configureEditorForFile("context.kt")
            val codeFragment = readAction {
                val contextCall = contextFile.findDescendantOfType<KtVariableDeclaration> { it.name == "x" }

                KtExpressionCodeFragment(project, "fragment.kt", "secondary()", imports = null, contextCall).also {
                    assert(it.viewProvider.supportsSendingPsiEvents())
                }
            }

            val codeFragmentModule = readAction { KotlinProjectStructureProvider.getModule(project, codeFragment, useSiteModule = null) }
            val codeFragmentTracker = tester.createTracker(
                codeFragmentModule,
                "code fragment",

                // Any in-block modification may cause a code fragment context modification event for the modified module. This is expected
                // for a dangling file module as well, because it may be a context module of another dangling file module. Hence, we need to
                // allow `CODE_FRAGMENT_CONTEXT_MODIFICATION`.
                //
                // Note that we don't allow a code fragment context modification event for the context module, which would indeed be wrong.
                additionalAllowedEventKinds = setOf(KotlinModificationEventKind.CODE_FRAGMENT_CONTEXT_MODIFICATION),
            )

            readAction {
                analyze(codeFragment) {
                    val callExpression = codeFragment.findDescendantOfType<KtCallExpression>() ?: error("Replaced call is not found")
                    val resolvedCall = callExpression.resolveSuccessfulCall()
                    assert(resolvedCall == null)
                }
            }

            withContext(Dispatchers.EDT) {
                runWriteAction {
                    executeCommand(project) {
                        val newContentElement = KtPsiFactory(project).createExpression("main()")
                        codeFragment.getContentElement()!!.replace(newContentElement)
                    }
                }
            }

            codeFragmentTracker.assertNotModified()

            readAction {
                analyze(codeFragment) {
                    val callExpression = codeFragment.findDescendantOfType<KtCallExpression>() ?: error("Replaced call is not found")
                    val resolvedCall = callExpression.resolveSuccessfulCall()
                    val resolvedFunction = resolvedCall?.symbol as? KaNamedFunctionSymbol
                    assert(resolvedFunction != null && resolvedFunction.name.asString() == "main" )
                }
            }

            contextTracker.assertNotModified()
        }

    @Test
    fun `test code fragment out-of-block modification happens after import insertion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val contextModule = fixture.createModuleInTmpDir("ctx") {
            val contextFile = FileWithText(
                "context.kt",
                """
                    fun main() {
                        val x = 0
                    }
                """.trimIndent()
            )

            listOf(contextFile)
        }

        val contextTracker = tester.createTracker(contextModule, "unmodified context module")

        val contextFile = contextModule.configureEditorForFile("context.kt")
        val codeFragment = readAction {
            val contextCall = contextFile.findDescendantOfType<KtVariableDeclaration> { it.name == "x" }

            KtExpressionCodeFragment(project, "fragment.kt", "File(\"\")", imports = null, contextCall).also {
                assert(it.viewProvider.supportsSendingPsiEvents())
            }
        }

        val codeFragmentTracker = tester.createTracker(codeFragment, "code fragment")

        withContext(Dispatchers.EDT) {
            runWriteAction {
                executeCommand(project) {
                    codeFragment.addImportsFromString("java.io.File")
                }
            }
        }

        codeFragmentTracker.assertModifiedOnce()

        contextTracker.assertNotModified()
    }

    private fun KtFile.configureEditor() {
        fixture.configureByExistingFile(virtualFile)
    }

    private fun Module.configureEditorForFile(fileName: String): KtFile = findSourceKtFile(fileName).apply { configureEditor() }

    private fun KtFile.getSingleFunctionBodyOffset(): Int {
        val singleFunction = declarations.single() as KtNamedFunction
        return singleFunction.bodyExpression!!.textOffset
    }

    private fun KtFile.getSingleMemberInClassOffset(): Int {
        val singleMember = (declarations[0] as KtClass).declarations.single()
        return singleMember.startOffset
    }
}

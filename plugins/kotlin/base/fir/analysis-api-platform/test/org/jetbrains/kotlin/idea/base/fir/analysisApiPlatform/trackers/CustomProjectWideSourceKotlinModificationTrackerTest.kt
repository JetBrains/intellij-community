// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.trackers

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.createProjectWideSourceModificationTracker
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isContractDescriptionCallPsiCheck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class CustomProjectWideSourceKotlinModificationTrackerTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    private val project get() = fixture.project

    @Test
    fun `test remove block from getter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int get(){}")
        val getter = readAction { (file.declarations.first() as KtProperty).getter!! }
        doBodyRemoveTest(getter)
    }

    @Test
    fun `test remove expression body from getter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int get()=4")
        val getter = readAction { (file.declarations.first() as KtProperty).getter!! }
        doBodyRemoveTest(getter)
    }

    @Test
    fun `test remove block from setter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "var i: Int set(value){}")
        val setter = readAction { (file.declarations.first() as KtProperty).setter!! }
        doBodyRemoveTest(setter)
    }

    @Test
    fun `test remove expression body from setter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "var i: Int set(value)=Unit")
        val setter = readAction { (file.declarations.first() as KtProperty).setter!! }
        doBodyRemoveTest(setter)
    }

    @Test
    fun `test remove block from function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo(): Int {}")
        val function = readAction { file.declarations.first() as KtNamedFunction }
        doBodyRemoveTest(function)
    }

    @Test
    fun `test remove expression body from function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo():Int =4")
        val function = readAction { file.declarations.first() as KtNamedFunction }
        doBodyRemoveTest(function)
    }

    @Test
    fun `test remove block from local function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo() { fun ba<caret>r(){} }")
        val function = readAction {
            (file.declarations.first() as KtNamedFunction).bodyBlockExpression!!.statements.first() as KtNamedFunction
        }
        assertEquals("bar", readAction { function.name })

        doBodyRemoveTest(
            declaration = function,
            assertionAfterTransformation = { before, after ->
                assertEquals(before, after)
            }
        )
    }

    @Test
    fun `test add block to function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo():Int")
        val function = readAction { file.declarations.first() as KtNamedFunction }
        doBlockAddTest(function)
    }

    @Test
    fun `test expression body to function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo():Int=")
        val function = readAction { file.declarations.first() as KtNamedFunction }
        doBodyExpressionAddTest(function)
    }

    // The following contract test cases are also covered by `AbstractProjectWideSourceKotlinModificationTrackerTest`. However, it turns
    // out that editing file text and editing a file via its PSI structure may cause different PSI tree change events. While
    // `AbstractProjectWideSourceKotlinModificationTrackerTest` types and deletes lines, this test edits the PSI directly, covering both
    // areas.

    @Test
    fun `test add contract to function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
                inline fun foo(block: () -> Unit) {
                    block()
                }
            """.trimIndent(),
        )

        val function = readAction { file.declarations.first() as KtNamedFunction }

        doPrependExpressionToBodyTest(
            function,
            "kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }",
        ) { blockExpression, before, after ->
            assertTrue(blockExpression.statements.first().isContractDescriptionCallPsiCheck())
            assertNotEquals(before, after)
        }
    }

    @Test
    fun `test remove contract from function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
                inline fun foo(block: () -> Unit) {
                    kotlin.contracts.contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                    block()
                }
            """.trimIndent(),
        )

        val function = readAction { file.declarations.first() as KtNamedFunction }

        doRemoveExpressionFromBodyTest(function, expressionIndex = 0) { blockExpression, before, after ->
            assertNotEquals(before, after)
        }
    }

    @Test
    fun `test add non-contract statement to function body`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo() { }")
        val function = readAction { file.declarations.first() as KtNamedFunction }

        doPrependExpressionToBodyTest(function, "println()") { blockExpression, before, after ->
            assertEquals(before, after)
        }
    }

    @Test
    fun `test remove non-contract statement from function body`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo() { println() }")
        val function = readAction { file.declarations.first() as KtNamedFunction }

        doRemoveExpressionFromBodyTest(function, expressionIndex = 0) { blockExpression, before, after ->
            assertEquals(before, after)
        }
    }

    @Test
    fun `test add block to getter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int get()")
        val getter = readAction { (file.declarations.first() as KtProperty).getter!! }
        doBlockAddTest(getter)
    }

    @Test
    fun `test expression body to getter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int get()=")
        val getter = readAction { (file.declarations.first() as KtProperty).getter!! }
        doBodyExpressionAddTest(getter)
    }

    @Test
    fun `test add block to setter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "var i: Int set(value)")
        val setter = readAction { (file.declarations.first() as KtProperty).setter!! }
        doBlockAddTest(setter)
    }

    @Test
    fun `test expression body to setter`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "var i: Int set(value)=")
        val setter = readAction { (file.declarations.first() as KtProperty).setter!! }
        doBodyExpressionAddTest(setter)
    }

    @Test
    fun `test add block to local function`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "fun foo():Int { fun ba<caret>r() }")
        val function = readAction {
            (file.declarations.first() as KtNamedFunction).bodyBlockExpression!!.statements.first() as KtNamedFunction
        }
        assertEquals("bar", readAction { function.name })

        doBlockAddTest(
            declaration = function,
            assertionAfterTransformation = { before, after ->
                assertEquals(before, after)
            }
        )
    }

    @Test
    fun `test add initializer to property`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int =")
        val property = readAction { file.declarations.first() as KtProperty }
        doTest(
            actionUnderWriteAction = { property.add(buildPsi { createExpression("4") }) },
            assertion = { before, after ->
                assertNotNull(property.initializer)
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove initializer from property`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int = 4")
        val property = readAction { file.declarations.first() as KtProperty }
        doTest(
            actionUnderWriteAction = { property.initializer!!.delete() },
            assertion = { before, after ->
                assertNull(property.initializer)
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test add delegate to property`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int ")
        val property = readAction { file.declarations.first() as KtProperty }
        doTest(
            actionUnderWriteAction = { property.add(buildPsi { createPropertyDelegate(buildPsi { createExpression("l") }) }) },
            assertion = { before, after ->
                assertNotNull(property.delegate)
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove delegate from property`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText("usage.kt", "val i: Int by l")
        val property = readAction { file.declarations.first() as KtProperty }
        doTest(
            actionUnderWriteAction = { property.delegate!!.delete() },
            assertion = { before, after ->
                assertNull(property.delegate)
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove big block without backing field`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
            val prop: Int
                get() {
                    <caret>run { class Foo { fun bar() = run { (fun() { return Unit })() } } }
                    field
                    return 0
                }
        """.trimIndent()
        )

        val caretOffset = withContext(Dispatchers.EDT) { fixture.caretOffset }
        val callExpression = readAction { file.findElementAt(caretOffset)?.getNonStrictParentOfType<KtCallExpression>()!! }
        doTest(
            actionUnderWriteAction = { callExpression.delete() },
            assertion = { before, after ->
                // They should be the same, but the platform decides to recreate the entire body
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove big block with backing field`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
            val prop: Int
                get() {
                    <caret>run { class Foo { fun bar() = run { (fun(): Int { return field })() } } }
                    return 0
                }
        """.trimIndent()
        )

        val caretOffset = withContext(Dispatchers.EDT) { fixture.caretOffset }
        val callExpression = readAction { file.findElementAt(caretOffset)?.getNonStrictParentOfType<KtCallExpression>()!! }
        doTest(
            actionUnderWriteAction = { callExpression.delete() },
            assertion = { before, after ->
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove big nested block with backing field`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
            val prop: Int
                get() {
                    run { 
                        <caret>class Foo { fun bar() = run { (fun(): Int { return field })() } } 
                    }
                    
                    return 0
                }
        """.trimIndent()
        )

        val caretOffset = withContext(Dispatchers.EDT) { fixture.caretOffset }
        val classOrObject = readAction { file.findElementAt(caretOffset)?.getNonStrictParentOfType<KtClassOrObject>()!! }
        doTest(
            actionUnderWriteAction = { classOrObject.delete() },
            assertion = { before, after ->
                assertNotEquals(before, after)
            }
        )
    }

    @Test
    fun `test remove big nested block without backing field`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            "usage.kt",
            """
            val prop: Int
                get() {
                    run { 
                        <caret>class Foo { fun bar() = run { (fun() { return Unit })() } } 
                    }
                    
                    return 0
                }
        """.trimIndent()
        )

        val caretOffset = withContext(Dispatchers.EDT) { fixture.caretOffset }
        val classOrObject = readAction { file.findElementAt(caretOffset)?.getNonStrictParentOfType<KtClassOrObject>()!! }
        doTest(
            actionUnderWriteAction = { classOrObject.delete() },
            assertion = { before, after ->
                assertEquals(before, after)
            }
        )
    }

    @Test
    fun `test reorder accessors`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = configureByText(
            /* fileName = */ "usage.kt",
            /* text = */ """
            var x: String
                get() {
                    return ""
                }
                set(v: String) {
                    // test
                }
        """
        )

        val docManager = PsiDocumentManager.getInstance(project)
        val (getter, document, text) = readAction {
            val property = file.declarations.first() as KtProperty
            val getter = property.getter!!
            Triple(getter, docManager.getDocument(file)!!, getter.text)
        }

        doTest(
            actionUnderWriteAction = {
                document.deleteString(getter.textRange.startOffset, getter.textRange.endOffset)
                document.insertString(document.textLength - 1, text)
                docManager.commitDocument(document)
            },
            assertion = { before, after ->
                assertNotEquals(before, after)
            }
        )
    }

    private inline fun <T> buildPsi(action: KtPsiFactory.() -> T): T = KtPsiFactory(project).action()

    private suspend fun doBodyRemoveTest(
        declaration: KtDeclarationWithBody,
        assertionAfterTransformation: (before: Long, after: Long) -> Unit = { before, after -> assertNotEquals(before, after) },
    ) {
        doTest(
            actionUnderWriteAction = { declaration.bodyExpression!!.delete() },
            assertion = assertionAfterTransformation,
        )
    }

    private suspend fun doBlockAddTest(
        declaration: KtDeclarationWithBody,
        assertionAfterTransformation: (before: Long, after: Long) -> Unit = { before, after -> assertNotEquals(before, after) },
    ) {
        doTest(
            actionUnderWriteAction = { declaration.add(buildPsi { createBlock("") }) },
            assertion = { before, after ->
                assertNotNull(declaration.bodyBlockExpression)
                assertionAfterTransformation(before, after)
            }
        )
    }

    private suspend fun doBodyExpressionAddTest(
        declaration: KtDeclarationWithBody,
        assertionAfterTransformation: (before: Long, after: Long) -> Unit = { before, after -> assertNotEquals(before, after) },
    ) {
        doTest(
            actionUnderWriteAction = { declaration.add(buildPsi { createExpression("4") }) },
            assertion = { before, after ->
                assertNotNull(declaration.bodyExpression)
                assertionAfterTransformation(before, after)
            }
        )
    }

    private suspend fun doPrependExpressionToBodyTest(
        declaration: KtDeclarationWithBody,
        expressionText: String,
        assertionAfterTransformation: (blockExpression: KtBlockExpression, before: Long, after: Long) -> Unit,
    ) {
        val (blockExpression, statementCountBeforeTransformation) = readAction {
            val blockExpression = declaration.bodyBlockExpression!!
            blockExpression to blockExpression.statements.size
        }

        doTest(
            actionUnderWriteAction = {
                blockExpression.addBefore(
                    buildPsi { createExpression(expressionText) },
                    blockExpression.statements.firstOrNull(),
                )
            },
            assertion = { before, after ->
                assertEquals(statementCountBeforeTransformation + 1, blockExpression.statements.size)
                assertionAfterTransformation(blockExpression, before, after)
            },
        )
    }

    private suspend fun doRemoveExpressionFromBodyTest(
        declaration: KtDeclarationWithBody,
        expressionIndex: Int,
        assertionAfterTransformation: (blockExpression: KtBlockExpression, before: Long, after: Long) -> Unit,
    ) {
        val (blockExpression, statementCountBeforeTransformation) = readAction {
            val blockExpression = declaration.bodyBlockExpression!!
            blockExpression to blockExpression.statements.size
        }

        doTest(
            actionUnderWriteAction = {
                blockExpression.statements[expressionIndex].delete()
            },
            assertion = { before, after ->
                assertEquals(statementCountBeforeTransformation - 1, blockExpression.statements.size)
                assertionAfterTransformation(blockExpression, before, after)
            },
        )
    }

    private suspend fun doTest(actionUnderWriteAction: () -> Unit, assertion: (before: Long, after: Long) -> Unit) {
        val tracker = project.createProjectWideSourceModificationTracker()
        val before = tracker.modificationCount
        withContext(Dispatchers.EDT) {
            runUndoTransparentWriteAction {
                actionUnderWriteAction()
            }
        }

        val after = tracker.modificationCount
        readAction { assertion(before, after) }
    }

    private suspend fun configureByText(fileName: String, text: String): KtFile = withContext(Dispatchers.EDT) {
        fixture.configureByText(fileName, text) as KtFile
    }
}
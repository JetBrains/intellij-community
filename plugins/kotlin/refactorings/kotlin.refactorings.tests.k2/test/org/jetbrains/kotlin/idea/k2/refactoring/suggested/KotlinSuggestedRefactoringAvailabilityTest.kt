// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.suggested

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.refactoring.suggested.SuggestedRefactoringFixture
import com.intellij.refactoring.suggested.SuggestedRefactoringFixture.Availability
import com.intellij.refactoring.suggested.SuggestedRefactoringProviderImpl
import com.intellij.refactoring.suggested.suggestedRefactoringFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.resolve.ImportPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSuggestedRefactoringAvailabilityTest {
    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }

    private val suggested by suggestedRefactoringFixture(projectFixture, KotlinFileType.INSTANCE)

    @Test
    fun testNotAvailableWithSyntaxError() {
        suggested.doTestAvailability(
            """
                fun foo(p1: Int<caret>) {
                    foo(1)
                }
                
                fun bar() {
                    foo(2)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Disabled
        ) {
            type(", p2: Any")
            type(", p")
        }
    }

    @Test
    fun testInsertTrailingComma() {
        suggested.doTestAvailability(
            """
                fun foo(p1: Int<caret>) {
                    foo(1)
                }
                
                fun bar() {
                    foo(2)
                }
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            type(",")
        }
    }

    @Test
    fun testChangeNonVirtualPropertyType() {
        suggested.doTestAvailability(
            "val v: <caret>String = \"\"",
            expectedAvailability = Availability.Disabled
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testChangeParameterTypeNonVirtual() {
        suggested.doTestAvailability(
            "fun foo(p: <caret>String) {}",
            expectedAvailability = Availability.Disabled
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testChangeReturnTypeNonVirtual() {
        suggested.doTestAvailability(
            "fun foo(): <caret>String = \"\"",
            expectedAvailability = Availability.Disabled
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testChangeLocalVariableType() {
        suggested.doTestAvailability(
            """
                fun foo() {
                    val local: <caret>Int
                    local = 10
                } 
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            replaceTextAtCaret("Int", "Long")
        }
    }

    @Test
    fun testAddLocalVariableType() {
        suggested.doTestAvailability(
            """
                fun foo() {
                    var local<caret> = 10
                } 
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            type(": Long")
        }
    }

    @Test
    fun testTypeLocalVariableBeforeExpression() {
        suggested.doTestAvailability(
            """
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            type("val ")
            type("cod")
            type("e = ")
        }
    }

    @Test
    fun testChangeParameterTypeAndName() {
        suggested.doTestAvailability(
            """
                interface I {
                    fun foo(p: <caret>Int)
                } 
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages"))
        ) {
            replaceTextAtCaret("Int", "String")
            editor.caretModel.moveToOffset(editor.caretModel.offset - "p: ".length)
            replaceTextAtCaret("p", "pNew")
        }
    }

    @Test
    fun testRenameTwoParameters() {
        suggested.doTestAvailability(
            """
                interface I {
                    fun foo(<caret>p1: Int, p2: Int)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages"))
        ) {
            replaceTextAtCaret("p1", "p1New")
            editor.caretModel.moveToOffset(editor.caretModel.offset + "p1New: Int, ".length)
            replaceTextAtCaret("p2", "p2New")
        }
    }

    @Test
    fun testChangeParameterType() {
        suggested.doTestAvailability(
            """
                class C {
                    open fun foo(p1: <caret>Int, p2: Int) {
                    }
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides"))
        ) {
            replaceTextAtCaret("Int", "Any")
        }
    }

    @Test
    fun testChangeParameterTypeForAbstract() {
        suggested.doTestAvailability(
            """
                abstract class C {
                    abstract fun foo(p1: <caret>Int, p2: Int)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations"))
        ) {
            replaceTextAtCaret("Int", "Any")
        }
    }

    @Test
    fun testChangeParameterTypeInInterface() {
        suggested.doTestAvailability(
            """
                interface I {
                    fun foo(p1: <caret>Int, p2: Int)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations"))
        ) {
            replaceTextAtCaret("Int", "Any")
        }
    }

    @Test
    fun testChangeParameterTypeInInterfaceWithBody() {
        suggested.doTestAvailability(
            """
                interface I {
                    fun foo(p1: <caret>Int, p2: Int) {}
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides"))
        ) {
            replaceTextAtCaret("Int", "Any")
        }
    }
    
    @Test
    fun testChangeTypeOfPropertyWithImplementationInInterface() {
        suggested.doTestAvailability(
            """
                interface I {
                    val p: <caret>Int
                        get() = 0
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("p", "overrides"))
        ) {
            replaceTextAtCaret("Int", "Any")
        }
    }

    @Test
    fun testSpecifyExplicitType() {
        suggested.doTestAvailability(
            """
                open class C {
                    open fun foo()<caret> = 1
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides")),
            expectedAvailabilityAfterResolve = Availability.NotAvailable
        ) {
            type(": Int")
        }
    }

    @Test
    fun testSpecifyExplicitTypeWithSignatureChange() {
        suggested.doTestAvailability(
            """
                open class C {
                    open fun foo()<caret> = 1
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides")),
        ) {
            type(": Long")
        }
    }

    @Test
    fun testRemoveExplicitType() {
        suggested.doTestAvailability(
            """
                open class C {
                    open fun foo(): Int<caret> = 1
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides")),
            expectedAvailabilityAfterResolve = Availability.NotAvailable
        ) {
            deleteTextBeforeCaret(": Int")
        }
    }

    @Test
    fun testRemoveExplicitTypeWithSignatureChange() {
        suggested.doTestAvailability(
            """
                open class C {
                    open fun foo(): Long<caret> = 1
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "overrides")),
        ) {
            deleteTextBeforeCaret(": Long")
        }
    }

    @Test
    fun testImportNestedClass() {
        suggested.doTestAvailability(
            """
                package ppp
                
                class C {
                    class Nested
                }
                
                interface I {
                    fun foo(): <caret>C.Nested
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations")),
            expectedAvailabilityAfterResolve = Availability.NotAvailable
        ) {
            addImport("ppp.C.Nested")
            replaceTextAtCaret("C.Nested", "Nested")
        }
    }

    @Test
    fun testImportNestedClassForReceiverType() {
        suggested.doTestAvailability(
            """
                package ppp
                
                class C {
                    class Nested
                }
                
                interface I {
                    fun <caret>C.Nested.foo()
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations")),
            expectedAvailabilityAfterResolve = Availability.NotAvailable
        ) {
            addImport("ppp.C.Nested")
            replaceTextAtCaret("C.Nested", "Nested")
        }
    }

    @Test
    fun testImportNestedClassForParameterType() {
        suggested.doTestAvailability(
            """
                package ppp
                
                class C {
                    class Nested
                }
                
                interface I {
                    fun foo(p: <caret>C.Nested)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations")),
            expectedAvailabilityAfterResolve = Availability.NotAvailable
        ) {
            addImport("ppp.C.Nested")
            replaceTextAtCaret("C.Nested", "Nested")
        }
    }

    @Test
    fun testImportAnotherType() {
        suggested.doTestAvailability(
            """
                import java.util.ArrayList
                
                interface I {
                    fun foo(): <caret>ArrayList<Int>
                }
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable,
            expectedAvailabilityAfterResolve = Availability.Available((suggested.changeSignatureAvailableTooltip("foo", "implementations")))
        ) {
            replaceTextAtCaret("ArrayList<Int>", "kotlin.collections.ArrayList<Int>")
            removeImport("java.util.ArrayList")
            addImport("kotlin.collections.ArrayList")
            replaceTextAtCaret("kotlin.collections.ArrayList<Int>", "ArrayList<Int>")
        }
    }

    @Test
    fun testDuplicateProperty() {
        suggested.doTestAvailability(
            """
                const val <caret>CONST1 = 1
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            performAction(IdeActions.ACTION_EDITOR_DUPLICATE)
            replaceTextAtCaret("CONST1", "CONST2")
        }
    }

    @Test
    fun testDuplicateMethod() {
        suggested.doTestAvailability(
            """
                class Test {
                    fun <caret>foo(p: Int) {}
                }
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable
        ) {
            performAction(IdeActions.ACTION_EDITOR_DUPLICATE)
            replaceTextAtCaret("foo", "bar")
        }
    }

    @Test
    fun testNotDuplicateMethod() {
        suggested.doTestAvailability(
            """
                class Test {
                    fun <caret>foo(p: Int) {}
                    fun foo(p: String) {}
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.renameAvailableTooltip("foo", "bar"))
        ) {
            replaceTextAtCaret("foo", "bar")
        }
    }


    @Test
    fun testUnusedLocal() {
        suggested.doTestAvailability(
            """
                fun foo() {
                    val local<caret> = 0
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.renameAvailableTooltip("local", "local123")),
            expectedAvailabilityAfterBackgroundAmend = Availability.Disabled
        ) {
            type("123")
        }
    }

    @Test
    fun testPrivateMethod() {
        suggested.doTestAvailability(
            """
                private fun foo(<caret>) {
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
            expectedAvailabilityAfterBackgroundAmend = Availability.Disabled
        ) {
            type("p: Int")
        }
    }

    @Test
    fun testAddOptionalParameter() {
        suggested.doTestAvailability(
            """
                fun foo(p1: Int<caret>) {
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Disabled,
        ) {
            type(", p2: Int = 2")
        }
    }

    @Test
    fun testAddOptionalParameterWithContextParameters() {
        withCustomCompilerOptions("// COMPILER_ARGUMENTS: -Xcontext-parameters", suggested.project, suggested.fixture.module) {
            suggested.doTestAvailability(
                """
                    context(c1: String, c2: Long)
                    fun foo(p1: Int<caret>) {
                    }
                """.trimIndent(),
                expectedAvailability = Availability.Disabled
            ) {
                type(", p2: Int = 2")
            }
        }
    }

    @Test
    fun testAddOptionalParameterWithOverrides() {
        suggested.doTestAvailability(
            """
                interface I {
                    fun foo(p1: Int<caret>)
                }    
                
                class C : I {
                    override fun foo(p1: Int) {
                    }
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "implementations")),
        ) {
            type(", p2: Int = 2")
        }
    }

    @Test
    fun testAddOptionalParameterNotLast() {
        suggested.doTestAvailability(
            """
                fun foo(<caret>p1: Int) {
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
        ) {
            type("p0: Int = 0, ")
        }
    }

    @Test
    fun testAddOptionalParameterAndRenameParameter() {
        suggested.doTestAvailability(
            """
                fun foo(<caret>p1: Int) {
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
        ) {
            replaceTextAtCaret("p1", "p1New")
            editor.caretModel.moveToOffset(editor.caretModel.offset + "p1New: Int".length)
            type(", p2: Int = 2")
        }
    }

    @Test
    fun testAddTwoParameters() {
        suggested.doTestAvailability(
            """
                fun foo(p1: Int<caret>) {
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
        ) {
            type(", p2: Int, p3: Int = 3")
        }
    }

    @Test
    fun testAddExtensionReceiver() {
        suggested.doTestAvailability(
            """
                fun <caret>foo(p1: Int) {
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
        ) {
            type("String.")
        }
    }

    @Test
    fun testRemoveExtensionReceiver() {
        suggested.doTestAvailability(
            """
                fun String.<caret>foo(p1: Int) {
                }
                
                fun bar() {
                    "".foo(1)
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "usages")),
        ) {
            deleteTextBeforeCaret("String.")
        }
    }

    @Test
    fun testAddNameForFunctionalTypeParameter() {
        suggested.doTestAvailability(
            """
                fun sayHello(name: String) {}
                
                fun main() {
                    val greeter: (<caret>String) -> Unit = ::sayHello
                }
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable,
        ) {
            type("name: ")
        }
    }

    @Test
    fun testRemoveNameForFunctionalTypeParameter() {
        suggested.doTestAvailability(
            """
                fun sayHello(name: String) {}
                
                fun main() {
                    val greeter: (name: <caret>String) -> Unit = ::sayHello
                }
            """.trimIndent(),
            expectedAvailability = Availability.NotAvailable,
        ) {
            deleteTextBeforeCaret("name: ")
        }
    }

    @Test
    fun testExpectedFunction() {
        suggested.ignoreErrorsBefore = true
        suggested.doTestAvailability(
            """
                expect fun foo()<caret>
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "actual declarations")),
        ) {
            type(": Int")
        }
    }

    @Test
    fun testMemberInsideExpectedClass() {
        suggested.ignoreErrorsBefore = true
        suggested.doTestAvailability(
            """
                expect class C {
                    fun foo()<caret>
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "actual declarations")),
        ) {
            type(": Int")
        }
    }

    @Test
    fun testMemberDeepInsideExpectedClass() {
        suggested.ignoreErrorsBefore = true
        suggested.doTestAvailability(
            """
                expect class C {
                    class Nested {
                        fun foo()<caret>
                    }   
                }
            """.trimIndent(),
            expectedAvailability = Availability.Available(suggested.changeSignatureAvailableTooltip("foo", "actual declarations")),
        ) {
            type(": Int")
        }
    }

    @Test
    fun testRefineSignaturesOfStaleState(): Unit = timeoutRunBlocking {
        suggested.fixture.configureByText(
            KotlinFileType.INSTANCE,
            """
                interface I {
                    fun foo(p1: Int<caret>)
                }
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            with(suggested) {
                val provider = SuggestedRefactoringProviderImpl.getInstance(project)
                val amendStateInBackgroundSaved = provider._amendStateInBackgroundEnabled
                try {
                    provider._amendStateInBackgroundEnabled = false

                    executeEditingActions { type(", p2: Int") }

                    val state = provider.state!!

                    // the signature is edited further while the state still holds the previously recorded signatures
                    deleteTextBeforeCaret("p1: Int, p2: Int")

                    val refined = state.refactoringSupport.availability.refineSignaturesWithResolve(state)

                    assertEquals(state.oldSignature.parameters.map { it.name }, refined.oldSignature.parameters.map { it.name })
                    assertEquals(state.newSignature.parameters.map { it.name }, refined.newSignature.parameters.map { it.name })
                }
                finally {
                    provider._amendStateInBackgroundEnabled = amendStateInBackgroundSaved
                }
            }
        }
    }

    @Test
    fun testDetectAvailableRefactoringOfStaleState(): Unit = timeoutRunBlocking {
        suggested.fixture.configureByText(
            KotlinFileType.INSTANCE,
            """
                interface I {
                    fun foo(p1<caret>: Int)
                }
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            with(suggested) {
                val provider = SuggestedRefactoringProviderImpl.getInstance(project)
                val amendStateInBackgroundSaved = provider._amendStateInBackgroundEnabled
                try {
                    provider._amendStateInBackgroundEnabled = false

                    executeEditingActions { type("New") }

                    val state = provider.state!!

                    editor.caretModel.moveToOffset(editor.caretModel.offset + ": Int".length)
                    type(", p2: Int")

                    assertNull(state.refactoringSupport.availability.detectAvailableRefactoring(state))
                } finally {
                    provider._amendStateInBackgroundEnabled = amendStateInBackgroundSaved
                }
            }
        }
    }

    private fun SuggestedRefactoringFixture.addImport(fqName: String) = editAction {
        (file as KtFile).importList!!.add(KtPsiFactory(project).createImportDirective(ImportPath.fromString(fqName)))
    }

    private fun SuggestedRefactoringFixture.removeImport(fqName: String) = editAction {
        (file as KtFile).importList!!.imports.first { it.importedFqName?.asString() == fqName }.delete()
    }
}
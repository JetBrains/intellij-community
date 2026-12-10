// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.suggested

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.executeCommand
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.refactoring.suggested.SuggestedRefactoringChangeListenerFixture
import com.intellij.refactoring.suggested.suggestedRefactoringChangeListenerFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.psi.appendParameter
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.endOffset
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlin.resolve.ImportPath
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSuggestedRefactoringChangeListenerTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture()
    }

    private val listener by suggestedRefactoringChangeListenerFixture(projectFixture, KotlinFileType.INSTANCE)

    @Test
    fun test1() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p)'") { fixture.type("p") }

        listener.perform { fixture.type(":") }
        listener.perform("nextSignature: 'foo(p: S)'") { fixture.type(" S") }
        listener.perform("nextSignature: 'foo(p: Str)'") { fixture.type("tr") }
        listener.perform("nextSignature: 'foo(p: String)'") { fixture.type("ing") }
        listener.perform("nextSignature: 'foo(p: String, )'") { fixture.type(", ") }
    }

    @Test
    fun testCompletion() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: DoubleArra)'") { fixture.type("p: DoubleArra") }
        listener.perform("nextSignature: 'foo(p: DoubleArray)'") { fixture.completeBasic() }
    }

    @Test
    fun testChangeOutsideSignature() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: A)'") { fixture.type("p: A") }
        listener.perform("reset") {
            insertString(editor.document.textLength, "\nval")
        }
    }

    @Test
    fun testEditOtherSignature() {
        listener.setup("fun foo(<caret>) {}\nfun bar() = 0")

        val marker = runReadActionBlocking {
            val otherFunction = (listener.file as KtFile).declarations[1] as KtNamedFunction
            val offset = otherFunction.valueParameterList!!.startOffset + 1
            listener.editor.document.createRangeMarker(offset, offset)
        }

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: A)'") { fixture.type("p: A") }

        listener.perform("reset", "editingStarted: 'bar()'", "nextSignature: 'bar(p1: String)'") {
            assert(marker.isValid)
            insertString(marker.startOffset, "p1: String")
        }
    }

    @Test
    fun testChangeInAnotherFile() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: A)'") { fixture.type("p: A") }
        listener.perform("reset") {
            listener.setup("")
            fixture.type(" ")
        }
    }

    @Test
    fun testAddImport() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: Any)'") {
            fixture.type("p: Any")
        }
        listener.perform("nextSignature: 'foo(p: Any)'") {
            addImport("java.util.ArrayList")
        }
        listener.perform("nextSignature: 'foo(p: Any, p2: String)'") {
            fixture.type(", p2: String")
        }
        listener.perform("nextSignature: 'foo(p: Any, p2: String)'") {
            addImport("java.util.Date")
        }
    }

    @Test
    fun testAddImportWithBlankLineInsertion() {
        listener.setup(
            """
                import foo.bar
                fun foo(<caret>) {}
            """.trimIndent()
        )

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: ArrayList)'") {
            fixture.type("p: ArrayList")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList)'") {
            addImport("java.util.ArrayList")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList<String>)'") {
            fixture.type("<String>")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList<String>, p2: Any)'") {
            fixture.type(", p2: Any")
        }
    }

    @Test
    fun testAddImportWithBlankLinesRemoval() {
        listener.setup(
            """
                import foo.bar
                
                
                
                fun foo(<caret>) {}
            """.trimIndent()
        )

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p: ArrayList)'") {
            fixture.type("p: ArrayList")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList)'") {
            addImport("java.util.ArrayList")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList<String>)'") {
            fixture.type("<String>")
        }
        listener.perform("nextSignature: 'foo(p: ArrayList<String>, p2: Any)'") {
            fixture.type(", p2: Any")
        }
    }

    @Test
    fun testReorderParameters() {
        listener.setup("fun foo(p1: String, p2: Any, p3<caret>: Int) {}")

        listener.perform("editingStarted: 'foo(p1: String, p2: Any, p3: Int)'", "nextSignature: 'foo(p1: String, p3: Int, p2: Any)'") {
            fixture.performEditorAction(IdeActions.MOVE_ELEMENT_LEFT)
        }
        listener.perform("nextSignature: 'foo(p3: Int, p1: String, p2: Any)'") {
            fixture.performEditorAction(IdeActions.MOVE_ELEMENT_LEFT)
        }
        listener.perform("nextSignature: 'foo(p1: String, p3: Int, p2: Any)'") {
            fixture.performEditorAction(IdeActions.MOVE_ELEMENT_RIGHT)
        }
    }

    @Test
    fun testAddParameterViaPsi() {
        listener.setup("fun foo(p1: Int) {}")

        val function = runReadActionBlocking { (listener.file as KtFile).declarations.single() as KtFunction }
        listener.perform(
            "editingStarted: 'foo(p1: Int)'",
            "nextSignature: 'foo(p1: Int, p2: Int)'"
        ) {
            executeCommand {
                runWriteAction {
                    function.valueParameterList!!.appendParameter(KtPsiFactory(project).createParameter("p2: Int"))
                }
            }
        }
    }

    @Test
    fun testCommentTyping() {
        listener.setup("fun foo(<caret>) {}")

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(p1: Any)'") {
            fixture.type("p1: Any")
        }

        listener.perform("inconsistentState") {
            fixture.type("/*")
        }

        listener.perform("inconsistentState") {
            fixture.type(" this is comment for parameter")
        }

        listener.perform("nextSignature: 'foo(p1: Any/* this is comment for parameter*/)'") {
            fixture.type("*/")
        }

        listener.perform("inconsistentState") {
            fixture.type(", p2: Int /*")
        }

        listener.perform("inconsistentState") {
            fixture.type("this is comment for another parameter")
        }

        listener.perform("nextSignature: 'foo(p1: Any/* this is comment for parameter*/, p2: Int /*this is comment for another parameter*/)'") {
            fixture.type("*/")
        }
    }

    @Test
    fun testAddReturnType() {
        listener.setup(
            """
                interface I {
                    fun foo()<caret>
                }    
            """.trimIndent()
        )

        listener.perform("editingStarted: 'foo()'", "nextSignature: 'foo(): String'") { fixture.type(": String") }
    }

    @Test
    fun testNewLocal() {
        listener.setup(
            """
                fun foo() {
                    <caret>
                    print(a)
                }
            """.trimIndent()
        )

        listener.perform {
            fixture.type("val a")
            fixture.type("bcd")
        }
    }

    @Test
    fun testNewFunction() {
        listener.setup(
            """
                interface I {
                    <caret>
                }    
            """.trimIndent()
        )

        listener.perform {
            fixture.type("fun foo_bar123(_p1: Int)")
        }
    }

    @Test
    fun testNewProperty() {
        listener.setup(
            """
                interface I {
                    <caret>
                }    
            """.trimIndent()
        )

        listener.perform {
            fixture.type("val prop: I")
            fixture.type("nt")
        }
    }

    @Test
    fun testNewLocalWithNewUsage() {
        listener.setup(
            """
                fun foo() {
                    <caret>
                }
            """.trimIndent()
        )

        listener.perform {
            fixture.type("val a = 10")
            fixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
            fixture.type("print(a)")
        }

        listener.perform("editingStarted: 'a'", "nextSignature: 'abcd'") {
            val variable = file.findDescendantOfType<KtProperty>()!!
            fixture.editor.caretModel.moveToOffset(variable.nameIdentifier!!.endOffset)
            fixture.type("bcd")
        }
    }

    @Test
    fun testNewLocalBeforeExpression() {
        listener.setup(
            """
                fun foo(p: Int) {
                    <caret>p * p
                }
            """.trimIndent()
        )

        listener.perform {
            fixture.type("val a")
        }
        listener.perform {
            fixture.type("bcd = ")
        }
    }

    @Test
    fun testNewClassWithConstructor() {
        listener.setup("")

        listener.perform {
            fixture.type("class C")
        }
        listener.perform {
            fixture.type("(p: Int)")
        }
    }

    @Test
    fun testNewSecondaryConstructor() {
        listener.setup(
            """
                class C {
                    <caret>
                }
            """.trimIndent()
        )

        listener.perform {
            fixture.type("constructor(p1: Int)")
        }
        listener.perform {
            fixture.type("(, p2: String)")
        }
    }

    @Test
    fun testRenameComponentVar() {
        listener.setup(
            """
                fun f() {
                    val (<caret>a, b) = f()
                }
            """.trimIndent()
        )

        listener.perform("editingStarted: 'a'", "nextSignature: 'newa'") {
            fixture.type("new")
        }
    }

    private fun SuggestedRefactoringChangeListenerFixture.addImport(fqName: String) {
        executeCommand {
            runWriteAction {
                (file as KtFile).importList!!.add(KtPsiFactory(project).createImportDirective(ImportPath.fromString(fqName)))
            }
        }
    }
}
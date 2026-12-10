// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.suggested

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.refactoring.suggested.SuggestedRefactoringExecution
import com.intellij.refactoring.suggested.SuggestedRefactoringFixture
import com.intellij.refactoring.suggested.SuggestedRefactoringProviderImpl
import com.intellij.refactoring.suggested._suggestedChangeSignatureNewParameterValuesForTests
import com.intellij.refactoring.suggested.suggestedRefactoringFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.resolve.ImportPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSuggestedRefactoringTest {
    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }

    private val suggested by suggestedRefactoringFixture(projectFixture, KotlinFileType.INSTANCE)

    @BeforeEach
    fun setUpNewParameterValues() {
        _suggestedChangeSignatureNewParameterValuesForTests = {
            SuggestedRefactoringExecution.NewParameterValue.Expression(KtPsiFactory(suggested.project).createExpression("default$it"))
        }
    }

    @AfterEach
    fun resetNewParameterValues() {
        _suggestedChangeSignatureNewParameterValuesForTests = { SuggestedRefactoringExecution.NewParameterValue.None }
    }

    private fun doTestContextParameters(
        initialText: String,
        expectedTextAfter: String,
        usagesName: String,
        expectedPresentation: String? = null,
        editingActions: SuggestedRefactoringFixture.() -> Unit,
    ) {
        withCustomCompilerOptions("// COMPILER_ARGUMENTS: -Xcontext-parameters", suggested.project, suggested.fixture.module) {
            suggested.doTestChangeSignature(initialText, expectedTextAfter, usagesName, expectedPresentation, editingActions)
        }
    }

    @Test
    fun testAddParameter() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                fun foo(p1: Int<caret>) {
                    foo(1)
                }
                
                fun bar() {
                    foo(2)
                }
            """.trimIndent(),
            """
                fun foo(p1: Int, p2: Any<caret>) {
                    foo(1, default0)
                }
                
                fun bar() {
                    foo(2, default0)
                }
            """.trimIndent(),
            "usages",
        ) {
            type(", p2: Any")
        }
    }

    @Test
    fun testAddParameterWithContexts() {
        suggested.ignoreErrorsAfter = true
        doTestContextParameters(
            """
                context(a: String, b: Int, c: Double)
                fun foo(p1: Int<caret>) {
                    foo(1)
                }
                context(a: String, b: Int, c: Double)
                fun bar() {
                    foo(2)
                }
            """.trimIndent(),
            """
                context(a: String, b: Int, c: Double)
                fun foo(p1: Int, p2: Any<caret>) {
                    foo(1, default0)
                }
                context(a: String, b: Int, c: Double)
                fun bar() {
                    foo(2, default0)
                }
            """.trimIndent(),
            "usages",
        ) {
            type(", p2: Any")
        }
    }

    @Test
    fun testAddContextParameter() {
        suggested.ignoreErrorsAfter = true
        doTestContextParameters(
            """
                context(p1: Int<caret>)
                fun foo() {
                    with(1) {
                      foo()
                    }
                }
                context(p1: Int)
                fun bar() {
                    foo()
                }
            """.trimIndent(),
            """
                context(p1: Int, p2: Any)
                fun foo() {
                    with(1) {
                        context(default0) {
                            foo()
                        }
                    }
                }
                context(p1: Int)
                fun bar() {
                    context(default0) {
                        foo()
                    }
                }
            """.trimIndent(),
            "usages",
        ) {
            type(", p2: Any")
        }
    }

    @Test
    fun testRemoveContextParameter() {
        suggested.ignoreErrorsAfter = true
        doTestContextParameters(
            """
                context(p1: Int, p2: Any<caret>)
                fun foo() {
                    with(1) {
                        with("any") {
                            foo()
                        }
                    }
                }
                context(p1: Int)
                fun bar() {
                    with("any") {
                        foo()
                    }
                }
            """.trimIndent(),
            """
                context(p1: Int)
                fun foo() {
                    with(1) {
                        with("any") {
                            foo()
                        }
                    }
                }
                context(p1: Int)
                fun bar() {
                    with("any") {
                        foo()
                    }
                }
            """.trimIndent(),
            "usages",
        ) {
            deleteTextBeforeCaret(", p2: Any")
        }
    }

    @Test
    fun testRenameContextParameter() {
        withCustomCompilerOptions("// COMPILER_ARGUMENTS: -Xcontext-parameters", suggested.project, suggested.fixture.module) {
            suggested.doTestRename(
                initialText = """
                                abstract class Foo {
                                    context(b<caret>: String)
                                    abstract fun foo(a: String)
                                }
                
                                class Bar : Foo() {
                                    context(b: String) override fun foo(a: String) {}
                                }
                            """.trimIndent(),
                textAfterRefactoring = """
                                abstract class Foo {
                                    context(bc: String)
                                    abstract fun foo(a: String)
                                }
                                
                                class Bar : Foo() {
                                    context(bc: String) override fun foo(a: String) {}
                                }
                            """.trimIndent(),
                oldName = "b",
                newName = "bc"
            ) {
                type("c")
            }
        }
    }

    @Test
    fun testRemoveParameter() {
        suggested.doTestChangeSignature(
            """
                fun foo(p1: Any?, p2: Int<caret>) {
                    foo(null, 1)
                }
                
                fun bar() {
                    foo(1, 2)
                }
            """.trimIndent(),
            """
                fun foo(p1: Any?<caret>) {
                    foo(null)
                }
                
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            "usages"
        ) {
            deleteTextBeforeCaret(", p2: Int")
        }
    }

    @Test
    fun testRemoveParameterWithContext() {
        doTestContextParameters(
            """
                context(a: String, b: Int, c: Double)
                fun foo(p1: Any?, p2: Int<caret>) {
                    foo(null, 1)
                }
                context(a: String, b: Int, c: Double)
                fun bar() {
                    foo(1, 2)
                }
            """.trimIndent(),
            """
                context(a: String, b: Int, c: Double)
                fun foo(p1: Any?<caret>) {
                    foo(null)
                }
                context(a: String, b: Int, c: Double)
                fun bar() {
                    foo(1)
                }
            """.trimIndent(),
            "usages"
        ) {
            deleteTextBeforeCaret(", p2: Int")
        }
    }

    @Test
    fun testReorderParameters1() {
        suggested.doTestChangeSignature(
            """
                fun foo(p1: Any?, p2: Int, p3: Boolean<caret>) {
                    foo(null, 1, true)
                }
                
                fun bar() {
                    foo(1, 2, false)
                }
            """.trimIndent(),
            """
                fun foo(p3: Boolean, p1: Any?, p2: Int) {
                    foo(true, null, 1)
                }
                
                fun bar() {
                    foo(false, 1, 2)
                }
            """.trimIndent(),
            "usages",
        ) {
            performAction(IdeActions.MOVE_ELEMENT_LEFT)
            performAction(IdeActions.MOVE_ELEMENT_LEFT)
        }
    }

    @Test
    fun testReorderParameters2() {
        suggested.doTestChangeSignature(
            """
                fun foo(p1: Any?, <caret>p2: Int, p3: Boolean) {
                    foo(null, 1, true)
                }
                
                fun bar() {
                    foo(1, 2, false)
                }
            """.trimIndent(),
            """
                fun foo(p2: Int, p1: Any?, p3: Boolean) {
                    foo(1, null, true)
                }
                
                fun bar() {
                    foo(2, 1, false)
                }
            """.trimIndent(),
            "usages",
        ) {
            performAction(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET)
            performAction(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET)
            performAction(IdeActions.ACTION_EDITOR_CUT)
            editor.caretModel.moveToOffset(editor.caretModel.offset - 10)
            performAction(IdeActions.ACTION_EDITOR_PASTE)
            type(", ")
            editor.caretModel.moveToOffset(editor.caretModel.offset + 10)
            performAction(IdeActions.ACTION_EDITOR_DELETE)
            performAction(IdeActions.ACTION_EDITOR_DELETE)
        }
    }

    @Test
    fun testChangeParameterType() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(p: <caret>String)
                }
                
                class C : I {
                    override fun foo(p: String) {
                    }
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(p: <caret>Any)
                }
                
                class C : I {
                    override fun foo(p: Any) {
                    }
                }
            """.trimIndent(),
            "implementations",
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testChangeParameterTypeExpectFunction() {
        suggested.ignoreErrorsBefore = true
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            "expect fun foo(p: <caret>String)",
            "expect fun foo(p: <caret>Any)",
            "actual declarations",

            ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testUnresolvedParameterType() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(p: <caret>String)
                }
                
                class C : I {
                    override fun foo(p: String) {
                    }
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(p: XXX)
                }
                
                class C : I {
                    override fun foo(p: XXX) {
                    }
                }
            """.trimIndent(),
            "implementations",
        ) {
            replaceTextAtCaret("String", "XXX")
        }
    }

    @Test
    fun testChangeParameterTypeWithImportInsertion() {
        suggested.fixture.addFileToProject(
            "X.kt",
            """
                package xxx
                class X
            """.trimIndent()
        )

        val otherFile = suggested.fixture.addFileToProject(
            "Other.kt",
            """
                class D : I {
                    override fun foo(p: String) {
                    }
                }
            """.trimIndent()
        )

        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(p: <caret>String)
                }
                
                class C : I {
                    override fun foo(p: String) {
                    }
                }
            """.trimIndent(),
            """
                import xxx.X
                
                interface I {
                    fun foo(p: <caret>X)
                }
                
                class C : I {
                    override fun foo(p: X) {
                    }
                }
            """.trimIndent(),
            "implementations",
        ) {
            replaceTextAtCaret("String", "X")
            addImport("xxx.X")
        }

        assertEquals(
            """
            import xxx.X
            
            class D : I {
                override fun foo(p: X) {
                }
            }
            """.trimIndent(),
            runReadActionBlocking { otherFile.text }
        )
    }

    @Test
    fun testChangeReturnType() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(): <caret>String
                }
                
                class C : I {
                    override fun foo(): String = ""
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(): <caret>Any
                }
                
                class C : I {
                    override fun foo(): Any = ""
                }
            """.trimIndent(),
            "implementations",
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testAddReturnType() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo()<caret>
                }
                
                class C : I {
                    override fun foo() {}
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(): String<caret>
                }
                
                class C : I {
                    override fun foo(): String {}
                }
            """.trimIndent(),
            "implementations",
        ) {
            type(": String")
        }
    }

    @Test
    fun testRemoveReturnType() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo()<caret>: String
                }
                
                class C : I {
                    override fun foo(): String = ""
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo()<caret>
                }
                
                class C : I {
                    override fun foo() = ""
                }
            """.trimIndent(),
            "implementations",
        ) {
            deleteTextAtCaret(": String")
        }
    }

    @Test
    fun testRenameAndAddReturnType() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo<caret>()
                }
                
                class C : I {
                    override fun foo() {}
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo<caret>New(): String
                }
                
                class C : I {
                    override fun fooNew(): String {}
                }
            """.trimIndent(),
            "usages",
        ) {
            editAction {
                val offset = editor.caretModel.offset
                editor.document.insertString(offset, "New")
            }
            editAction {
                val offset = editor.caretModel.offset
                editor.document.insertString(offset + "New()".length, ": String")
            }
        }
    }

    @Test
    fun testChangeParameterTypeWithImportReplaced() {
        suggested.fixture.addFileToProject(
            "XY.kt",
            """
                package xxx
                class X
                class Y
            """.trimIndent()
        )

        val otherFile = suggested.fixture.addFileToProject(
            "Other.kt",
            """
                import xxx.X
                
                class D : I {
                    override fun foo(p: X) {
                    }
                }
            """.trimIndent()
        )

        suggested.doTestChangeSignature(
            """
                import xxx.X

                interface I {
                    fun foo(p: <caret>X)
                }
            """.trimIndent(),
            """
                import xxx.Y
                
                interface I {
                    fun foo(p: <caret>Y)
                }
            """.trimIndent(),
            "implementations",
        ) {
            editAction {
                val offset = editor.caretModel.offset
                editor.document.replaceString(offset, offset + "X".length, "Y")
            }
            addImport("xxx.Y")
            removeImport("xxx.X")
        }

        assertEquals(
            """
            import xxx.Y
            
            class D : I {
                override fun foo(p: Y) {
                }
            }
            """.trimIndent(),
            runReadActionBlocking { otherFile.text }
        )
    }

    @Test
    fun testPreserveCommentsAndFormatting() {
        suggested.doTestChangeSignature(
            """
                class A : I {
                    override fun foo() {
                    }
                }

                interface I {
                    fun foo(<caret>)
                }     
            """.trimIndent(),
            """
                class A : I {
                    override fun foo(p1: Int, p2: Long, p3: Any?) {
                    }
                }

                interface I {
                    fun foo(p1: Int/*comment 1*/, p2: Long/*comment 2*/,
                            p3: Any?/*comment 3*/<caret>)
                }     
            """.trimIndent(),
            "usages",
        ) {
            type("p1: Int/*comment 1*/")
            type(", p2: Long/*comment 2*/")
            type(",")
            performAction(IdeActions.ACTION_EDITOR_ENTER)
            type("p3: Any?/*comment 3*/")
        }
    }

    @Test
    fun testParameterCompletion() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            "package ppp\nclass Abcdef\nfun foo(<caret>p: Int) { }\nfun bar() { foo(1) }",
            "package ppp\nclass Abcdef\nfun foo(abcdef: Abcdef, <caret>p: Int) { }\nfun bar() { foo(default0, 1) }",
            "usages",
        ) {
            type("abcde")
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            suggested.fixture.completeBasic()
            suggested.fixture.finishLookup('\n')
            type(", ")
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
    }

    @Test
    fun testRenameTwoParameters() {
        suggested.doTestChangeSignature(
            """
                fun foo(<caret>p1: Int, p2: String) {
                    p1.hashCode()
                    p2.hashCode()
                }
            """.trimIndent(),
            """
                fun foo(<caret>p1New: Int, p2New: String) {
                    p1New.hashCode()
                    p2New.hashCode()
                }
            """.trimIndent(),
            "usages",
        ) {
            editAction {
                val function = (file as KtFile).declarations.single() as KtFunction
                function.valueParameters[0].setName("p1New")
                function.valueParameters[1].setName("p2New")
            }
        }
    }

    @Test
    fun testChangePropertyType() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    var v: <caret>String
                }
                
                class C : I {
                    override var v: String = ""
                }
            """.trimIndent(),
            """
                interface I {
                    var v: <caret>Any
                }
                
                class C : I {
                    override var v: Any = ""
                }
            """.trimIndent(),
            "implementations",
            expectedPresentation = """
                Old:
                  'var '
                  'v'
                  ': '
                  'String' (modified)
                New:
                  'var '
                  'v'
                  ': '
                  'Any' (modified)
            """.trimIndent()
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testRenameClass() {
        suggested.doTestRename(
            """
                var v: C? = null

                interface C<caret> 
            """.trimIndent(),
            """
                var v: CNew? = null

                interface CNew<caret> 
            """.trimIndent(),
            "C",
            "CNew",
        ) {
            type("New")
        }
    }

    @Test
    fun testRenameLocalVar() {
        suggested.doTestRename(
            """
                fun foo() {
                    var v<caret> = 0
                    v++
                }
            """.trimIndent(),
            """
                fun foo() {
                    var vNew<caret> = 0
                    vNew++
                }
            """.trimIndent(),
            "v",
            "vNew",
        ) {
            type("New")
        }
    }

    @Test
    fun testRenameComponentVar() {
        suggested.doTestRename(
            """
                data class Pair<T1, T2>(val t1: T1, val t2: T2)
                
                fun f(): Pair<String, Int> = Pair("a", 1)
                
                fun g() {
                    val (a, b<caret>) = f()
                    b.hashCode()
                }
            """.trimIndent(),
            """
                data class Pair<T1, T2>(val t1: T1, val t2: T2)

                fun f(): Pair<String, Int> = Pair("a", 1)
                
                fun g() {
                    val (a, b1<caret>) = f()
                    b1.hashCode()
                }
            """.trimIndent(),
            "b",
            "b1",
        ) {
            type("1")
        }
    }

    @Test
    fun testRenameLoopVar() {
        suggested.doTestRename(
            """
                fun f(list: List<String>) {
                    for (s<caret> in list) {
                        s.hashCode()
                    }
                }
            """.trimIndent(),
            """
                fun f(list: List<String>) {
                    for (s1<caret> in list) {
                        s1.hashCode()
                    }
                }
            """.trimIndent(),
            "s",
            "s1",
        ) {
            type("1")
        }
    }

    @Test
    fun testRenameParameter() {
        suggested.doTestRename(
            """
                fun foo(p<caret>: String) {
                    p.hashCode()
                }
            """.trimIndent(),
            """
                fun foo(pNew<caret>: String) {
                    pNew.hashCode()
                }
            """.trimIndent(),
            "p",
            "pNew",
        ) {
            type("New")
        }
    }

    @Test
    fun testRenameParametersInOverrides() {
        suggested.doTestRename(
            """
                interface I {
                    fun foo(p<caret>: String)
                }
                    
                class C : I {
                    override fun foo(p: String) {
                        p.hashCode()
                    }    
                }    
            """.trimIndent(),
            """
                interface I {
                    fun foo(pNew<caret>: String)
                }
                    
                class C : I {
                    override fun foo(pNew: String) {
                        pNew.hashCode()
                    }    
                }    
            """.trimIndent(),
            "p",
            "pNew",
        ) {
            type("New")
        }
    }

    @Test
    fun testAddPrimaryConstructorParameter() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                class C(private val x: String, y: Int<caret>)

                fun foo() {
                    val c = C("a", 1)
                }    
            """.trimIndent(),
            """
                class C(private val x: String, y: Int, z: Any<caret>)

                fun foo() {
                    val c = C("a", 1, default0)
                }    
            """.trimIndent(),
            "usages",
            expectedPresentation = """
                Old:
                  'C'
                  '('
                  LineBreak('', true)
                  Group:
                    'x'
                    ': '
                    'String'
                  ','
                  LineBreak(' ', true)
                  Group:
                    'y'
                    ': '
                    'Int'
                  LineBreak('', false)
                  ')'
                New:
                  'C'
                  '('
                  LineBreak('', true)
                  Group:
                    'x'
                    ': '
                    'String'
                  ','
                  LineBreak(' ', true)
                  Group:
                    'y'
                    ': '
                    'Int'
                  ','
                  LineBreak(' ', true)
                  Group (added):
                    'z'
                    ': '
                    'Any'
                  LineBreak('', false)
                  ')'
              """.trimIndent()
        ) {
            type(", z: Any")
        }
    }

    @Test
    fun testAddSecondaryConstructorParameter() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                class C {
                    constructor(x: String<caret>)
                }

                fun foo() {
                    val c = C("a")
                }    
            """.trimIndent(),
            """
                class C {
                    constructor(x: String, y: Int<caret>)
                }

                fun foo() {
                    val c = C("a", default0)
                }    
            """.trimIndent(),
            "usages",
            expectedPresentation = """
                Old:
                  'constructor'
                  '('
                  LineBreak('', true)
                  Group:
                    'x'
                    ': '
                    'String'
                  LineBreak('', false)
                  ')'
                New:
                  'constructor'
                  '('
                  LineBreak('', true)
                  Group:
                    'x'
                    ': '
                    'String'
                  ','
                  LineBreak(' ', true)
                  Group (added):
                    'y'
                    ': '
                    'Int'
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        ) {
            type(", y: Int")
        }
    }

    @Test
    fun testAddReceiver() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun <caret>foo()
                }
                
                class C : I {
                    override fun foo() {
                    }
                }
            """.trimIndent(),
            """
                interface I {
                    fun Int.<caret>foo()
                }
                
                class C : I {
                    override fun Int.foo() {
                    }
                }
            """.trimIndent(),
            "usages",
            expectedPresentation = """
                Old:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
                New:
                  'fun '
                  'Int.' (added)
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        )
        {
            type("Int.")
        }
    }

    @Test
    fun testAddReceiverAndParameter() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                fun <caret>foo() {
                }
                
                fun bar() {
                    foo()
                }
            """.trimIndent(),
            """
                fun Int.foo(o: Any<caret>) {
                }
                
                fun bar() {
                    default0.foo(default1)
                }
            """.trimIndent(),
            "usages",
        ) {
            type("Int.")
            repeat("foo(".length) {
                performAction(IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT)
            }
            type("o: Any")
        }
    }

    @Test
    fun testRemoveReceiver() {
        suggested.doTestChangeSignature(
            """
                fun <caret>Int.foo() {
                }
                
                fun bar() {
                    1.foo()
                }
            """.trimIndent(),
            """
                fun <caret>foo() {
                }
                
                fun bar() {
                    foo()
                }
            """.trimIndent(),
            "usages",
        ) {
            repeat(4) {
                performAction(IdeActions.ACTION_EDITOR_DELETE)
            }
        }
    }

    @Test
    fun testChangeReceiverType() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun <caret>Int.foo()
                }
                
                class C : I {
                    override fun Int.foo() {
                    }
                }
                
                fun I.f() {
                    1.foo()
                }
            """.trimIndent(),
            """
                interface I {
                    fun Any<caret>.foo()
                }
                
                class C : I {
                    override fun Any.foo() {
                    }
                }
                
                fun I.f() {
                    1.foo()
                }
            """.trimIndent(),
            "implementations",
            expectedPresentation = """
                Old:
                  'fun '
                  'Int' (modified)
                  '.'
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
                New:
                  'fun '
                  'Any' (modified)
                  '.'
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        ) {
            repeat("Int".length) {
                performAction(IdeActions.ACTION_EDITOR_DELETE)
            }
            type("Any")
        }
    }

    @Test
    fun testChangeReceiverTypeAndRemoveParameter() {
        suggested.doTestChangeSignature(
            """
                fun <caret>Int.foo(p: Any) {}
                
                fun bar() {
                    1.foo("a")
                }
            """.trimIndent(),
            """
                fun Any.foo() {}
                
                fun bar() {
                    1.foo()
                }
            """.trimIndent(),
            "usages",
        ) {
            repeat("Int".length) {
                performAction(IdeActions.ACTION_EDITOR_DELETE)
            }
            type("Any")
            editor.caretModel.moveToOffset(editor.caretModel.offset + ".foo(".length)
            repeat("p: Any".length) {
                performAction(IdeActions.ACTION_EDITOR_DELETE)
            }
        }
    }

    @Test
    fun testAddVarargParameter() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(p: Int<caret>)
                }
                    
                class C : I {
                    override fun foo(p: Int) {
                    }
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(p: Int, vararg s: String<caret>)
                }
                    
                class C : I {
                    override fun foo(p: Int, vararg s: String) {
                    }
                }
            """.trimIndent(),
            "usages",
            expectedPresentation = """
                Old:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group:
                    'p'
                    ': '
                    'Int'
                  LineBreak('', false)
                  ')'
                New:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group:
                    'p'
                    ': '
                    'Int'
                  ','
                  LineBreak(' ', true)
                  Group (added):
                    'vararg'
                    ' '
                    's'
                    ': '
                    'String'
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        ) {
            type(", vararg s: String")
        }
    }

    //TODO
    /*
        fun testAddVarargModifier() {
            suggested.doTestChangeSignature(
                """
                    interface I {
                        fun foo(<caret>p: Int)
                    }

                    class C : I {
                        override fun foo(p: Int) {
                        }
                    }
                """.trimIndent(),
                """
                    interface I {
                        fun foo(vararg <caret>p: Int)
                    }

                    class C : I {
                        override fun foo(vararg p: Int) {
                        }
                    }
                """.trimIndent(),
                { type("vararg ") },
                expectedPresentation = """
                    Old:
                      'fun '
                      'foo'
                      '('
                      LineBreak('', true)
                      Group:
                        'p'
                        ': '
                        'Int'
                      LineBreak('', false)
                      ')'
                    New:
                      'fun '
                      'foo'
                      '('
                      LineBreak('', true)
                      Group:
                        'vararg' (added)
                        ' '
                        'p'
                        ': '
                        'Int'
                      LineBreak('', false)
                      ')'
                """.trimIndent()
            )
        }

        fun testRemoveVarargModifier() {
            suggested.doTestChangeSignature(
                """
                    interface I {
                        fun foo(<caret>vararg p: Int)
                    }

                    class C : I {
                        override fun foo(vararg p: Int) {
                        }
                    }
                """.trimIndent(),
                """
                    interface I {
                        fun foo(<caret>p: Int)
                    }

                    class C : I {
                        override fun foo(p: Int) {
                        }
                    }
                """.trimIndent(),
                {
                    deleteStringAtCaret("vararg ")
                },
                expectedPresentation = """
                    Old:
                      'fun '
                      'foo'
                      '('
                      LineBreak('', true)
                      Group:
                        'vararg' (removed)
                        ' '
                        'p'
                        ': '
                        'Int'
                      LineBreak('', false)
                      ')'
                    New:
                      'fun '
                      'foo'
                      '('
                      LineBreak('', true)
                      Group:
                        'p'
                        ': '
                        'Int'
                      LineBreak('', false)
                      ')'
                """.trimIndent()
            )
        }
    */

    @Test
    fun testSwapConstructorParameters() {
        suggested.doTestChangeSignature(
            """
                class C(
                    p1: Int,
                    p2: String<caret>
                )
                
                fun foo() {
                    C(1, "")
                }
            """.trimIndent(),
            """
                class C(
                    p2: String,
                    p1: Int
                )
                
                fun foo() {
                    C("", 1)
                }
            """.trimIndent(),
            "usages",
        ) {
            performAction(IdeActions.ACTION_MOVE_STATEMENT_UP_ACTION)
        }
    }

    @Test
    fun testChangeParameterTypeOfVirtualExtensionMethod() {
        suggested.doTestChangeSignature(
            """
                abstract class Base {
                    protected abstract fun Int.foo(p: <caret>String)
                    
                    fun bar() {
                        1.foo("a")
                    }
                }
                
                class Derived : Base() {
                    override fun Int.foo(p: String) {
                    }
                }
            """.trimIndent(),
            """
                abstract class Base {
                    protected abstract fun Int.foo(p: <caret>Any)
                    
                    fun bar() {
                        1.foo("a")
                    }
                }
                
                class Derived : Base() {
                    override fun Int.foo(p: Any) {
                    }
                }
            """.trimIndent(),
            "implementations",
        ) {
            replaceTextAtCaret("String", "Any")
        }
    }

    @Test
    fun testAddParameterToVirtualExtensionMethod() {
        suggested.ignoreErrorsAfter = true
        suggested.doTestChangeSignature(
            """
                abstract class Base {
                    protected abstract fun Int.foo(p: String<caret>)
                    
                    fun bar() {
                        1.foo("a")
                    }
                }
                
                class Derived : Base() {
                    override fun Int.foo(p: String) {
                    }
                }
            """.trimIndent(),
            """
                abstract class Base {
                    protected abstract fun Int.foo(p: String, p1: Int<caret>)
                    
                    fun bar() {
                        1.foo("a", default0)
                    }
                }
                
                class Derived : Base() {
                    override fun Int.foo(p: String, p1: Int) {
                    }
                }
            """.trimIndent(),
            "usages",
        ) {
            type(", p1: Int")
        }
    }

    @Test
    fun testAddParameterWithFullyQualifiedType() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(<caret>) 
                }
                
                class C : I {
                    override fun foo() {
                    }
                }
            """.trimIndent(),
            """
                import java.io.InputStream
                
                interface I {
                    fun foo(p: java.io.InputStream) 
                }
                
                class C : I {
                    override fun foo(p: InputStream) {
                    }
                }
            """.trimIndent(),
            "usages",
        ) {
            type("p: java.io.InputStream")
        }
    }

    @Test
    fun testAddOptionalParameter() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(p1: Int<caret>)
                }
                
                class C : I {
                    override fun foo(p1: Int) {
                    }
                }
                
                fun f(i: I) {
                    i.foo(1)
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(p1: Int, p2: Int = 10<caret>)
                }
                
                class C : I {
                    override fun foo(p1: Int, p2: Int) {
                    }
                }
                
                fun f(i: I) {
                    i.foo(1)
                }
            """.trimIndent(),
            "implementations",
            expectedPresentation = """
                Old:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group:
                    'p1'
                    ': '
                    'Int'
                  LineBreak('', false)
                  ')'
                New:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group:
                    'p1'
                    ': '
                    'Int'
                  ','
                  LineBreak(' ', true)
                  Group (added):
                    'p2'
                    ': '
                    'Int'
                    ' = '
                    '10'
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        ) {
            type(", p2: Int = 10")
        }
    }

    @Test
    fun testReorderOptionalParameter() {
        suggested.doTestChangeSignature(
            """
                interface I {
                    fun foo(<caret>p1: Int, p2: Int = 10)
                }
                
                class C : I {
                    override fun foo(p1: Int, p2: Int) {
                    }
                }
                
                fun f(i: I) {
                    i.foo(2)
                }
            """.trimIndent(),
            """
                interface I {
                    fun foo(p2: Int = 10, <caret>p1: Int)
                }
                
                class C : I {
                    override fun foo(p2: Int, p1: Int) {
                    }
                }
                
                fun f(i: I) {
                    i.foo(p1 = 2)
                }
            """.trimIndent(),
            "usages",
            expectedPresentation = """
                Old:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group (moved):
                    'p1'
                    ': '
                    'Int'
                  ','
                  LineBreak(' ', true)
                  Group:
                    'p2'
                    ': '
                    'Int'
                    ' = '
                    '10'
                  LineBreak('', false)
                  ')'
                New:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', true)
                  Group:
                    'p2'
                    ': '
                    'Int'
                    ' = '
                    '10'
                  ','
                  LineBreak(' ', true)
                  Group (moved):
                    'p1'
                    ': '
                    'Int'
                  LineBreak('', false)
                  ')'
            """.trimIndent()
        ) {
            performAction(IdeActions.MOVE_ELEMENT_RIGHT)
        }
    }

    @Test
    fun testReplaceTypeWithItsAlias() {
        suggested.doTestChangeSignature(
            """
                typealias StringToUnit = (String) -> Unit
                
                interface I {
                    fun foo(): <caret>(String) -> Unit
                }
                
                class C : I {
                    override fun foo(): (String) -> Unit {
                        throw UnsupportedOperationException()
                    }
                }
            """.trimIndent(),
            """
                typealias StringToUnit = (String) -> Unit
                
                interface I {
                    fun foo(): <caret>StringToUnit
                }
                
                class C : I {
                    override fun foo(): StringToUnit {
                        throw UnsupportedOperationException()
                    }
                }
            """.trimIndent(),
            "implementations",
            expectedPresentation = """
                Old:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
                  ': '
                  '(String) -> Unit' (modified)
                New:
                  'fun '
                  'foo'
                  '('
                  LineBreak('', false)
                  ')'
                  ': '
                  'StringToUnit' (modified)
            """.trimIndent()
        ) {
            replaceTextAtCaret("(String) -> Unit", "StringToUnit")
        }
    }

    @Test
    fun testNewParameterValueReferencesAnotherParameter() {
        _suggestedChangeSignatureNewParameterValuesForTests = {
            val declaration = SuggestedRefactoringProviderImpl.getInstance(suggested.project).state!!.declaration
            val codeFragment = KtPsiFactory(suggested.project).createExpressionCodeFragment("p1 * p1", declaration)
            SuggestedRefactoringExecution.NewParameterValue.Expression(codeFragment.getContentElement()!!)
        }
        suggested.doTestChangeSignature(
            """
                fun foo(p1: Int<caret>) {
                }
                
                fun bar() {
                    foo(1)
                    foo(2)
                }
            """.trimIndent(),
            """
                fun foo(p1: Int, p2: Int<caret>) {
                }
                
                fun bar() {
                    foo(1, 1 * 1)
                    foo(2, 2 * 2)
                }
            """.trimIndent(),
            "usages"
        )
        {
            type(", p2: Int")
        }
    }

    private fun SuggestedRefactoringFixture.addImport(fqName: String) = editAction {
        (file as KtFile).importList!!.add(KtPsiFactory(project).createImportDirective(ImportPath.fromString(fqName)))
    }

    private fun SuggestedRefactoringFixture.removeImport(fqName: String) = editAction {
        (file as KtFile).importList!!.imports.first { it.importedFqName?.asString() == fqName }.delete()
    }
}
// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.progress.impl.ProgressManagerImpl
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.targetKey
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceLambdaParameterHandler
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceParameterHandler
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.ModPlanKotlinIntroduceParameterFlow
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.ModPlanKotlinIntroduceParameterOptions
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.ModPlanKotlinIntroduceParameterRefactoring
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.createIntroduceParameterRequest
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinIntroduceParameterHelper
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * The behaviour of Introduce Parameter of Kotlin on the ModPlan engine that the data of the generated tests cannot express, because the
 * legacy refactoring answers its popup by itself in a unit test: the question about the base declarations and its answer "no", the
 * conflicts of the plan, which is accepted with them, a refusal that the legacy test framework cannot set up (an actual function), the
 * questions for a request that answers only the expression, as LSP sends it, also for a lambda parameter, and "Create
 * parameter from usage", whose quick fix module the tests of this module do not see.
 */
@TestApplication
class ModPlanKotlinIntroduceParameterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val source = """
        interface I {
            fun f(a: Int)
        }

        class A : I {
            override fun f(a: Int) {
                val p = <selection>42</selection>
            }
        }

        fun use(a: A) {
            a.f(1)
        }
    """.trimIndent()

    /** The function overrides a declaration: the engine asks what the legacy popup of `checkSuperMethods` asks, as a chooser in plain text. */
    @Test
    fun testOverridingFunctionAsksAboutTheBaseDeclarations() {
        val askedQuestions = ArrayList<String>()
        myFixture.configureByText("Test.kt", source)

        inBackground {
            ModPlanTestUtil.runAnswering(request(ModPlanOptionValues.EMPTY), { chainBuilder: ModPlanChainBuilder ->
                ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
            }) { question, values -> values.also { askedQuestions.add(render(question, values)) } }
        }

        assertEquals(
            listOf(
                """
                function A.f(Int) overrides function I.f(Int). Introduce the parameter in the base declaration?
                  Introduce the parameter in function I.f(Int)
                  Introduce the parameter only in function A.f(Int)
                """.trimIndent(),
            ),
            askedQuestions,
        )
    }

    /**
     * A request with the expression only is analyzed after the question about the declaration and before the others, as the handler shows
     * its error after that popup and before its dialog: an expression of the type `Unit` is refused with the message of the handler.
     */
    @Test
    fun testRefusalOfTheAnalysisComesAfterTheDeclarationOnly() {
        myFixture.configureByText(
            "Test.kt",
            """
            interface I {
                fun f(a: Int)
            }

            class A : I {
                override fun f(a: Int) {
                    <selection>while (false) {}</selection>
                }
            }
            """.trimIndent(),
        )
        val askedQuestions = ArrayList<String>()

        val plan = inBackground {
            val request = expressionOnlyRequest()
            ModPlanTestUtil.runAnswering(request, { chainBuilder: ModPlanChainBuilder ->
                ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
            }) { question, values -> values.also { askedQuestions.add(render(question, values)) } }.run(request)
        }

        assertEquals(
            """
            Introduce parameter to declaration
              override fun f(a: Int)
              class A
            """.trimIndent(),
            askedQuestions.joinToString("\n"),
        )
        assertEquals("Cannot introduce parameter of type 'Unit'", (plan as ModPlan.RefusedPlan).message)
    }

    /**
     * A selection in a default value of a parameter is refused with the message of the handler before any question, as the legacy change
     * signature cannot refactor it. The IDE handler checks only the element at the caret, so a selection that ends after the parameter list
     * comes this far.
     */
    @Test
    fun testSelectionInADefaultValueIsRefusedBeforeTheFirstQuestion() {
        myFixture.configureByText(
            "Test.kt",
            """
            fun f(a: Int, b: Int = <selection>a + 1</selection>) {}

            fun use() {
                f(1)
                f(1, 2)
            }
            """.trimIndent(),
        )
        val askedQuestions = ArrayList<ModPlanQuestion>()

        val plan = inBackground {
            val request = expressionOnlyRequest()
            ModPlanTestUtil.runAnswering(request, { chainBuilder: ModPlanChainBuilder ->
                ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
            }) { question, values -> values.also { askedQuestions.add(question) } }.run(request)
        }

        assertEquals(emptyList<ModPlanQuestion>(), askedQuestions)
        assertEquals("Introduce Parameter is not available for default value", (plan as ModPlan.RefusedPlan).message)
    }

    /** The answer "yes", which the legacy popup gives in a unit test, changes the base declaration and its overrider. */
    @Test
    fun testBaseDeclarationsAreChangedByDefault() {
        introduce(ModPlanOptionValues.EMPTY)

        assertEquals(
            """
            interface I {
                fun f(a: Int, i: Int)
            }

            class A : I {
                override fun f(a: Int, i: Int) {
                    val p = i
                }
            }

            fun use(a: A) {
                a.f(1, 42)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** As the Java refactoring: the calls are searched in the scope of the request, so a call outside it stays. */
    @Test
    fun testTheRunSearchesTheScopeOfTheRequest() {
        val callerFile = myFixture.addFileToProject("Caller.kt", "fun baz() { foo(3) }")
        myFixture.configureByText("Test.kt", "fun foo(a: Int) { println(<selection>a + 1</selection>) }\nfun bar() { foo(2) }")
        val request = request(ModPlanOptionValues.EMPTY)
        val fileScopeRequest = ModPlanRequest(request.project(), request.subjects(), request.optionValues(),
                                              ModPlanRequest.searchScopeSupplier(GlobalSearchScope.fileScope(myFixture.file)))

        execute(inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(fileScopeRequest) })

        assertEquals("fun foo(a: Int, i: Int) { println(i) }\nfun bar() { foo(2, 2 + 1) }", text())
        assertEquals("fun baz() { foo(3) }", runReadActionBlocking { callerFile.text })
    }

    /**
     * The answer "no" is the answer "No" of the legacy popup: the overriding function only changes, and loses `override`, as it overrides
     * nothing then (the legacy `dropOverrideKeywordIfNecessary`).
     */
    @Test
    fun testOverridingFunctionOnlyIsChangedIfTheAnswerIsNo() {
        introduce(ModPlanOptionValues.EMPTY.with(ModPlanKotlinIntroduceParameterOptions.REFACTOR_BASE_DECLARATIONS, false))

        assertEquals(
            """
            interface I {
                fun f(a: Int)
            }

            class A : I {
                fun f(a: Int, i: Int) {
                    val p = i
                }
            }

            fun use(a: A) {
                a.f(1, 42)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** As the legacy `conflictDuplicatingBaseParameter`: the base declaration already has a parameter with the new name. */
    @Test
    fun testDuplicatingParameterOfTheBaseDeclarationIsAConflict() {
        val conflictMessages = findConflictMessages(
            """
            open class B {
                open fun foo(i: Int) {}
            }

            class C : B() {
                override fun foo(a: Int) {
                    val x = <selection>1</selection>
                }
            }
            """.trimIndent(),
            "i", "kotlin.Int", KtNamedFunction::class.java,
        )

        assertEquals(listOf("Duplicating parameter 'i'"), conflictMessages)
    }

    /** As the legacy `conflictParameterUsedInBaseFunction` and `conflictParameterUsedInOtherOverrider`: only the function of the selection stops using `a`. */
    @Test
    fun testRemovedParameterUsedInTheHierarchyIsAConflict() {
        val conflictMessages = findConflictMessages(
            """
            open class Base {
                open fun calculate(a: Int): Int = a + 1
            }

            class Derived : Base() {
                override fun calculate(a: Int): Int = <selection>a + 1</selection>
            }

            class Other : Base() {
                override fun calculate(a: Int): Int = a * 2
            }

            class Unused : Base() {
                override fun calculate(a: Int): Int = 0
            }
            """.trimIndent(),
            "i", "kotlin.Int", KtNamedFunction::class.java,
            ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "0"),
        )

        assertEquals(listOf("'a' is used in declaration body", "'a' is used in declaration body"), conflictMessages)
    }

    /** As the legacy `conflictSameSignatureOverload`: the new signature is the one of another function. */
    @Test
    fun testSameSignatureAsAnotherOverloadIsAConflict() {
        val conflictMessages = findConflictMessages(
            """
            fun foo(a: Int) {
                val x = <selection>"s"</selection>
            }

            fun foo(a: Int, s: String) {}
            """.trimIndent(),
            "s", "kotlin.String", KtNamedFunction::class.java,
        )

        assertEquals(listOf("Function 'foo' is already declared in package"), conflictMessages)
    }

    /** As the legacy `conflictClassPropertyName`: the new `val` parameter of the primary constructor has the name of a property of the class. */
    @Test
    fun testPropertyParameterWithTheNameOfAPropertyIsAConflict() {
        val conflictMessages = findConflictMessages(
            """
            class A(val a: Int) {
                val p = 0

                fun foo() = <selection>2</selection> * a
            }

            fun test() {
                A(1)
            }
            """.trimIndent(),
            "p", "kotlin.Int", KtClass::class.java,
        )

        assertEquals(listOf("Property 'p' is already declared in class 'A'"), conflictMessages)
    }

    private val sourceWithTwoOccurrences = """
        fun foo(a: Int) {
            println(<selection>a + 1</selection>)
            println(a + 1)
        }

        fun use() {
            foo(2)
        }
    """.trimIndent()

    /**
     * A request with the expression only is asked the occurrences and the name; the other options take the start state of the dialog.
     * `a` is removed, as only the replaced occurrences use it.
     */
    @Test
    fun testQuestionsStartWithTheStartStateOfTheDialog() {
        val askedQuestions = askAndIntroduce(listOf(ALL_OCCURRENCES))

        assertEquals(
            """
            Replace all 2 occurrences of the expression?
              Replace all 2 occurrences with the parameter
              Replace only the selected occurrence with the parameter
            Form: parameterName=i, withDefaultValue=false
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            fun foo(sum: Int) {
                println(sum)
                println(sum)
            }

            fun use() {
                foo(2 + 1)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** With the selected occurrence only, the dialog disables the parameters to remove, so `a` stays. */
    @Test
    fun testSelectedOccurrenceOnlyKeepsTheParameters() {
        val askedQuestions = askAndIntroduce(listOf(SELECTED_OCCURRENCE))

        assertEquals(
            """
            Replace all 2 occurrences of the expression?
              Replace all 2 occurrences with the parameter
              Replace only the selected occurrence with the parameter
            Form: parameterName=i, withDefaultValue=false
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            fun foo(a: Int, sum: Int) {
                println(sum)
                println(a + 1)
            }

            fun use() {
                foo(2, 2 + 1)
            }
            """.trimIndent(),
            text(),
        )
    }

    /**
     * A selected local variable is not asked which occurrences to replace: its declaration is removed, so "only the selected one" would
     * leave `t` in `println(t + i)` unresolved. All the references are replaced.
     */
    @Test
    fun testLocalVariableIsNotAskedAboutTheOccurrences() {
        val source = """
            fun foo(i: Int) {
                <selection>val t = 1</selection>
                println(t + i)
            }

            fun test() {
                foo(5)
            }
        """.trimIndent()

        val askedQuestions = askAndIntroduce(source, emptyList(), isLambda = false)

        assertEquals("Form: parameterName=i1, withDefaultValue=false", askedQuestions)
        assertEquals(
            """
            fun foo(i: Int, sum: Int) {
                println(sum + i)
            }

            fun test() {
                foo(5, 1)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** With the default value checked in the form of the name, the calls do not change and `a` stays, as the dialog disables the parameters to remove. */
    @Test
    fun testDefaultValueFromTheNameFormKeepsTheCalls() {
        val askedQuestions = askAndIntroduce(listOf(ALL_OCCURRENCES), withDefaultValue = true)

        assertEquals(
            """
            Replace all 2 occurrences of the expression?
              Replace all 2 occurrences with the parameter
              Replace only the selected occurrence with the parameter
            Form: parameterName=i, withDefaultValue=false
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            fun foo(a: Int, sum: Int = a + 1) {
                println(sum)
                println(sum)
            }

            fun use() {
                foo(2)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** A request with the expression only is asked about the base declarations after the name, as the legacy popup comes after the dialog. */
    @Test
    fun testRequestWithTheExpressionOnlyIsAskedAboutTheBaseDeclarations() {
        val askedQuestions = askAndIntroduce(
            source, listOf("override fun f(a: Int)", "Introduce the parameter in function I.f(Int)"), isLambda = false,
        )

        assertEquals(
            """
            Introduce parameter to declaration
              override fun f(a: Int)
              class A
            Form: parameterName=i, withDefaultValue=false
            function A.f(Int) overrides function I.f(Int). Introduce the parameter in the base declaration?
              Introduce the parameter in function I.f(Int)
              Introduce the parameter only in function A.f(Int)
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            interface I {
                fun f(a: Int, sum: Int)
            }

            class A : I {
                override fun f(a: Int, sum: Int) {
                    val p = sum
                }
            }

            fun use(a: A) {
                a.f(1, 42)
            }
            """.trimIndent(),
            text(),
        )
    }

    /**
     * A request with the caret only, as LSP sends it without a selection, is asked the expression around the caret, then the declaration
     * around the chosen expression; the class gets a constructor parameter.
     */
    @Test
    fun testCaretAsksTheExpressionAndTheDeclaration() {
        val askedQuestions = askAndIntroduce(
            """
            class A {
                fun foo(): Int {
                    return 1 + <caret>2
                }
            }

            fun use() {
                A().foo()
            }
            """.trimIndent(),
            listOf("1 + 2", "class A"), isLambda = false, createRequest = ::caretRequest,
        )

        assertEquals(
            """
            Expressions
              2
              1 + 2
            Introduce parameter to declaration
              fun foo(): Int
              class A
            Form: parameterName=i, withDefaultValue=false
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            class A(val sum: Int) {
                fun foo(): Int {
                    return sum
                }
            }

            fun use() {
                A(1 + 2).foo()
            }
            """.trimIndent(),
            text(),
        )
    }

    /** A call of the constructor of `Foo` cannot pass `n`, so the class is not offered, and the only declaration left is not asked. */
    @Test
    fun testClassIsNotOfferedForAParameterOfItsFunction() {
        val askedQuestions = askAndIntroduce(
            """
            class Foo {
                fun foo(n: Int): Int {
                    return <selection>n + 1</selection>
                }
            }

            fun test() {
                Foo().foo(2)
            }
            """.trimIndent(),
            emptyList(), isLambda = false,
        )

        assertEquals("Form: parameterName=i, withDefaultValue=false", askedQuestions)
        assertEquals(
            """
            class Foo {
                fun foo(sum: Int): Int {
                    return sum
                }
            }

            fun test() {
                Foo().foo(2 + 1)
            }
            """.trimIndent(),
            text(),
        )
    }

    /** An expression of the caret that no declaration can get a parameter for is not offered: a property has no parameters. */
    @Test
    fun testCaretInATopLevelPropertyIsNotOffered() {
        myFixture.configureByText("Test.kt", "val p = 1 + <caret>2")

        assertEquals(null, inBackground { findCaretRequest() })
    }

    /**
     * The write tells the listeners what the legacy change signature tells them: the changed function before and after the write, and no
     * default value of the new parameter, as the Kotlin change has none.
     */
    @Test
    fun testWriteEventsTellTheChangedFunction() {
        myFixture.configureByText("Test.kt", sourceWithTwoOccurrences)
        val plan = inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(ModPlanOptionValues.EMPTY)) }
        val writeEvent = runReadActionBlocking { (plan as ModPlan.AcceptedPlan).writeEvents.get() }

        val beforeData = writeEvent.beforeData()!!
        assertEquals("foo", runReadActionBlocking { (beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY) as KtNamedFunction).name })
        assertEquals(null, beforeData.getUserData(RefactoringEventData.STRING_PROPERTIES))
        val afterData = writeEvent.afterData().get()!!
        assertEquals("foo", runReadActionBlocking { (afterData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY) as KtNamedFunction).name })
    }

    /**
     * Two calls of one statement that both need a variable for their argument get them in the order of the calls, with different names.
     * The legacy writes `foo(i * a) + foo(i1 * a)`: it substitutes only the first reference of the parameter.
     */
    @Test
    fun testTwoCallsOfOneStatementGetTheirVariables() {
        myFixture.configureByText(
            "Test.kt",
            """
            fun foo(a: Int): Int {
                return <selection>a * a</selection>
            }

            fun test() {
                var x = 1
                var y = 2
                val s = foo(x++) + foo(y++)
            }
            """.trimIndent(),
        )

        execute(inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "0"))) })

        assertEquals(
            """
            fun foo(i: Int): Int {
                return i
            }

            fun test() {
                var x = 1
                var y = 2
                val i = x++
                val i1 = y++
                val s = foo(i * i) + foo(i1 * i1)
            }
            """.trimIndent(),
            text(),
        )
    }

    /**
     * An entry of an enum class without arguments would need the argument of the new parameter after the default of another one: the engine
     * refuses, as the legacy leaves the entry as it is, which does not compile.
     */
    @Test
    fun testEnumEntryWithoutArgumentsAndAnOptionalParameterIsRefused() {
        myFixture.configureByText(
            "Test.kt",
            """
            enum class E(val a: Int = 0) {
                A, B(2);

                val n = <selection>1</selection>
            }
            """.trimIndent(),
        )

        val plan = inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(ModPlanOptionValues.EMPTY, subjectClass = KtClass::class.java)) }

        assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, (plan as ModPlan.RefusedPlan).reason)
    }

    /**
     * LSP-3006: the overriding function only changes, and the new parameter takes the place of the removed one with the same type, so the
     * function still overrides the base one and keeps `override`.
     */
    @Test
    fun testOverrideStaysIfTheSignatureIsTheSame() {
        introduceInFunctionOnly(
            """
            open class Base {
                open fun calculate(a: Int): Int = a + 1
            }

            class Derived : Base() {
                override fun calculate(a: Int): Int = <selection>a + 1</selection>
            }

            fun test() = Derived().calculate(2)
            """.trimIndent(),
            "kotlin.Int", parametersToRemove = "0",
        )

        assertEquals(
            """
            open class Base {
                open fun calculate(a: Int): Int = a + 1
            }

            class Derived : Base() {
                override fun calculate(i: Int): Int = i
            }

            fun test() = Derived().calculate(2 + 1)
            """.trimIndent(),
            text(),
        )
    }

    /** As [testOverrideStaysIfTheSignatureIsTheSame], but the new parameter has another type: the function overrides nothing. */
    @Test
    fun testOverrideIsDroppedIfTheParameterTypeDiffers() {
        introduceInFunctionOnly(
            """
            open class Base {
                open fun print(a: Int) {}
            }

            class Derived : Base() {
                override fun print(a: Int) {
                    println(<selection>a.toString()</selection>)
                }
            }

            fun test() = Derived().print(2)
            """.trimIndent(),
            "kotlin.String", parametersToRemove = "0",
        )

        assertEquals(
            """
            open class Base {
                open fun print(a: Int) {}
            }

            class Derived : Base() {
                fun print(i: String) {
                    println(i)
                }
            }

            fun test() = Derived().print(2.toString())
            """.trimIndent(),
            text(),
        )
    }

    /** The type of the parameter of the base class is substituted, and the type of the new parameter needs an import. */
    @Test
    fun testOverrideStaysForAGenericBaseAndATypeWithoutImport() {
        introduceInFunctionOnly(
            """
            open class Base<T> {
                open fun use(a: T) {}
            }

            class Derived : Base<java.io.File>() {
                override fun use(a: java.io.File) {
                    println(<selection>a.absoluteFile</selection>)
                }
            }
            """.trimIndent(),
            "java.io.File", parametersToRemove = "0",
        )

        assertEquals(
            """
            import java.io.File

            open class Base<T> {
                open fun use(a: T) {}
            }

            class Derived : Base<java.io.File>() {
                override fun use(i: File) {
                    println(i)
                }
            }
            """.trimIndent(),
            text(),
        )
    }

    /** The overriding function only changes, and the Java base class has an overload that it overrides then: `override` stays. */
    @Test
    fun testOverrideStaysForAnOverloadOfTheJavaBase() {
        myFixture.addFileToProject("B.java", "public class B { public void f() {} public void f(int a) {} }")

        introduceInFunctionOnly(sourceWithBaseClass, "kotlin.Int")

        assertEquals(resultWithBaseClass, text())
    }

    /** As [testOverrideStaysForAnOverloadOfTheJavaBase], for a Kotlin base class. */
    @Test
    fun testOverrideStaysForAnOverloadOfTheKotlinBase() {
        myFixture.addFileToProject("B.kt", "open class B { open fun f() {}; open fun f(a: Int) {} }")

        introduceInFunctionOnly(sourceWithBaseClass, "kotlin.Int")

        assertEquals(resultWithBaseClass, text())
    }

    private val resultWithBaseClass = """
        class C : B() {
            override fun f(i: Int) {
                val p = i
            }
        }
    """.trimIndent()

    private val sourceWithBaseClass = """
        class C : B() {
            override fun f() {
                val p = <selection>1</selection>
            }
        }
    """.trimIndent()

    /** A call of the Java base declaration would get an empty argument, as in the legacy: the engine refuses. */
    @Test
    fun testCallOfTheJavaBaseIsRefused() {
        myFixture.addFileToProject("B.java", "public class B { public void f() {} static void use(B b) { b.f(); } }")

        assertNotSupported(sourceWithBaseClass, ModPlanOptionValues.EMPTY)
    }

    /** The argument `x++` needs a variable before the call, which an expression body has no place for: the legacy makes a block first. */
    @Test
    fun testVariableOfACallInAnExpressionBodyIsRefused() {
        assertNotSupported(
            """
            fun foo(a: Int): Int {
                return <selection>a * a</selection>
            }

            var x = 1

            fun test() = foo(x++)
            """.trimIndent(),
            ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "0"),
        )
    }

    /** As [testVariableOfACallInAnExpressionBodyIsRefused], for a branch without braces. */
    @Test
    fun testVariableOfACallInABranchWithoutBracesIsRefused() {
        assertNotSupported(
            """
            fun foo(a: Int): Int {
                return <selection>a * a</selection>
            }

            fun test(condition: Boolean) {
                var x = 1
                if (condition) foo(x++)
            }
            """.trimIndent(),
            ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "0"),
        )
    }

    /** A safe call whose receiver is removed becomes `s?.let { foo(it.length + 1) }` in the legacy: the engine refuses. */
    @Test
    fun testSafeCallWithARemovedReceiverIsRefused() {
        assertNotSupported(
            """
            fun String.foo(): Int {
                return <selection>length + 1</selection>
            }

            fun test(s: String?) {
                s?.foo()
            }
            """.trimIndent(),
            ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "receiver"),
        )
    }

    /** Asserts that the engine leaves the selection in [text] with [answers] to the legacy refactoring. */
    private fun assertNotSupported(text: String, answers: ModPlanOptionValues) {
        myFixture.configureByText("Test.kt", text)

        val plan = inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(answers)) }

        assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, (plan as? ModPlan.RefusedPlan)?.reason)
    }

    private val sourceWithDuplicate = """
        fun foo(a: Int, s: String): Int {
            val t = (a + 1) * 2
            return <selection>a + 1</selection> - t
        }

        fun test() {
            foo(1, "2")
        }
    """.trimIndent()

    /**
     * A lambda parameter for a request with the expression only: the name, which starts with the suggested name, then the list of the
     * duplicates that the legacy question "Process Duplicates" asks about, all chosen. A chosen duplicate becomes a call of the parameter
     * too, as the legacy does; the call passes the lambda outside the parentheses.
     */
    @Test
    fun testLambdaParameterAsksTheNameAndTheDuplicates() {
        val askedQuestions = askAndIntroduce(sourceWithDuplicate, emptyList(), isLambda = true)

        assertEquals(
            """
            Form: parameterName=i, withDefaultValue=false
            Form: duplicates=[x] (a + 1) (Test.kt:2)
            """.trimIndent(),
            askedQuestions,
        )
        assertEquals(
            """
            fun foo(a: Int, s: String, sum: (Int) -> Int): Int {
                val t = sum(a) * 2
                return sum(a) - t
            }

            fun test() {
                foo(1, "2") { a -> a + 1 }
            }
            """.trimIndent(),
            text(),
        )
    }

    /** A duplicate that is not chosen stays, as the answer no to "Process Duplicates" leaves it in the legacy. */
    @Test
    fun testLambdaParameterLeavesTheDuplicatesThatAreNotChosen() {
        askAndIntroduce(sourceWithDuplicate, emptyList(), isLambda = true, replacesDuplicates = false)

        assertEquals(
            """
            fun foo(a: Int, s: String, sum: (Int) -> Int): Int {
                val t = (a + 1) * 2
                return sum(a) - t
            }

            fun test() {
                foo(1, "2") { a -> a + 1 }
            }
            """.trimIndent(),
            text(),
        )
    }

    private val sourceWithCall = """
        fun bar(x: Int): Int = x

        fun foo(a: Int): Int {
            return <selection>bar(a)</selection>
        }
    """.trimIndent()

    /** The selection `add` of `a add b` is an operation reference, which the legacy lambda handler refuses as having no type; no question comes first. */
    @Test
    fun testLambdaParameterOfOperationReferenceIsRefusedBeforeAnyQuestion() {
        myFixture.configureByText(
            "Test.kt",
            """
            infix fun Int.add(o: Int) = this + o

            fun f(a: Int, b: Int) = a <selection>add</selection> b
            """.trimIndent(),
        )
        val askedQuestions = ArrayList<ModPlanQuestion>()

        val plan = inBackground {
            val request = expressionOnlyRequest(isLambda = true)
            ModPlanTestUtil.runAnswering(request, { chainBuilder: ModPlanChainBuilder ->
                ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
            }) { question, values -> values.also { askedQuestions.add(question) } }.run(request)
        }

        assertEquals(emptyList<ModPlanQuestion>(), askedQuestions)
        assertEquals("Expression has no type", (plan as ModPlan.RefusedPlan).message)
    }

    /** The analyses of the extraction of the engine mark `bar`, which the selection calls, and remove the mark when they are done. */
    @Test
    fun testLambdaParameterLeavesNoMarkOnTheCalledDeclaration() {
        myFixture.configureByText("Test.kt", sourceWithCall)

        val plan = inBackground {
            val request = expressionOnlyRequest(isLambda = true)
            val values = request.optionValues()
                .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "i")
                .with(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE, false)
            ModPlanKotlinIntroduceParameterRefactoring().plan(ModPlanRequest(request.project(), request.subjects(), values))
        }

        assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan)
        assertEquals(null, findBarMark())
    }

    /** A cancellation during the analysis of the extraction of a lambda parameter removes the mark of the analysis on `bar` too. */
    @Test
    fun testLambdaParameterCancelledInTheAnalysisLeavesNoMark() {
        myFixture.configureByText("Test.kt", sourceWithCall)
        val request = runReadActionBlocking { expressionOnlyRequest(isLambda = true) }
        val indicator = ProgressIndicatorBase()
        val hook = CoreProgressManager.CheckCanceledHook {
            val isInAnalysis = StackWalker.getInstance().walk { frames ->
                frames.anyMatch { it.methodName == "performAnalysis" && it.className.endsWith("ExtractionDataAnalyzer") }
            }
            if (isInAnalysis && !indicator.isCanceled) {
                indicator.cancel()
                true
            }
            else {
                false
            }
        }

        assertThrows(ProcessCanceledException::class.java) {
            (ProgressManager.getInstance() as ProgressManagerImpl).runWithHook(hook) {
                ProgressManager.getInstance().runProcess(Runnable {
                    runReadActionBlocking {
                        val _ = ModPlanTestUtil.runAnswering(request, { chainBuilder: ModPlanChainBuilder ->
                            ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
                        }) { _, values -> values }
                    }
                }, indicator)
            }
        }

        assertEquals(null, findBarMark())
    }

    /** The legacy lambda handler removes the mark of its analysis on `bar` too, also as its dialog does not end the extraction engine. */
    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testLegacyLambdaParameterLeavesNoMarkOnTheCalledDeclaration(@TestDisposable disposable: Disposable) {
        Registry.get("refactoring.introduceParameter.modPlan").setValue(false, disposable)
        myFixture.configureByText("Test.kt", sourceWithCall)

        runInEdtAndWait {
            val selection = myFixture.editor.selectionModel
            val expression = PsiTreeUtil.findElementOfClassAtRange(myFixture.file, selection.selectionStart, selection.selectionEnd, KtExpression::class.java)!!
            val function = PsiTreeUtil.getParentOfType(expression, KtNamedFunction::class.java)!!
            allowAnalysisOnEdt {
                KotlinFirIntroduceLambdaParameterHandler().invoke(myFixture.project, myFixture.editor, expression, function)
            }
            FileDocumentManager.getInstance().saveAllDocuments()
        }

        assertEquals(
            """
            fun bar(x: Int): Int = x

            fun foo(a: Int, i: (Int) -> Int): Int {
                return i(a)
            }
            """.trimIndent(),
            text(),
        )
        assertEquals(null, findBarMark())
    }

    /** The mark of the analysis of the extraction on the function `bar` of [sourceWithCall]. */
    private fun findBarMark(): KtReferenceExpression? = runReadActionBlocking {
        val bar = PsiTreeUtil.findChildrenOfType(myFixture.file, KtNamedFunction::class.java).single { it.name == "bar" }
        bar.getCopyableUserData(targetKey)
    }

    /**
     * "Create parameter from usage" runs the handler without a value and with the answer whether the parameter is a property: the engine
     * adds `val foo: Int` to the class, which gets a primary constructor, and the reference stays.
     */
    @Test
    fun testCreateParameterFromUsageAddsAPropertyParameter(@TestDisposable disposable: Disposable) {
        createParameterFromUsage(
            """
            class A {
                fun test(n: Int) {
                    val t: Int = <selection>foo</selection>
                }
            }
            """.trimIndent(),
            KtClass::class.java, KotlinValVar.Val, disposable,
        )

        assertEquals(
            """
            class A(val foo: Int) {
                fun test(n: Int) {
                    val t: Int = foo
                }
            }
            """.trimIndent(),
            text(),
        )
    }

    /** As the legacy, the parameter for a reference in a default value goes before the parameter of the default value. */
    @Test
    fun testCreateParameterFromUsageInADefaultValueGoesBeforeItsParameter(@TestDisposable disposable: Disposable) {
        createParameterFromUsage(
            "fun forDefaultValue(a: Int, p: Int = <selection>foo</selection>) {}",
            KtNamedFunction::class.java, KotlinValVar.None, disposable,
        )

        assertEquals("fun forDefaultValue(a: Int, foo: Int, p: Int = foo) {}", text())
    }

    /**
     * Runs the handler on the selection of [source] as `K2CreateParameterFromUsageBuilder` does, with the registry key of the engine, for
     * the declaration of [containerClass] around the selection, the name `foo`, the type `Int` and [valVar]; fails if the legacy ran.
     */
    private fun createParameterFromUsage(source: String, containerClass: Class<out KtNamedDeclaration>, valVar: KotlinValVar, disposable: Disposable) {
        Registry.get("refactoring.introduceParameter.modPlan").setValue(true, disposable)
        val legacyRuns = ModPlanKotlinIntroduceParameterFlow.watchLegacyInTests(disposable)
        myFixture.configureByText("Test.kt", source)
        val helper = object : KotlinIntroduceParameterHelper<KtNamedDeclaration> {
            override fun configure(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>): IntroduceParameterDescriptor<KtNamedDeclaration> =
                descriptor.also { it.valVar = valVar }
        }

        runInEdtAndWait {
            val selection = myFixture.editor.selectionModel
            val expression = PsiTreeUtil.findElementOfClassAtRange(myFixture.file, selection.selectionStart, selection.selectionEnd, KtExpression::class.java)!!
            val container = PsiTreeUtil.getParentOfType(expression, containerClass)!!
            KotlinFirIntroduceParameterHandler(helper).addParameter(
                myFixture.project, myFixture.editor, expression, null, container, { findIntType() }, { listOf("foo") }, true,
            )
            FileDocumentManager.getInstance().saveAllDocuments()
        }

        assertFalse(legacyRuns.get(), "The legacy refactoring runs instead of the ModPlan engine")
    }

    context(_: KaSession)
    private fun findIntType(): KaType = builtinTypes.int

    private fun askAndIntroduce(chosenAnswers: List<String>, withDefaultValue: Boolean = false): String =
        askAndIntroduce(sourceWithTwoOccurrences, chosenAnswers, isLambda = false, withDefaultValue = withDefaultValue)

    /**
     * Runs the chain on [source] for a request with the expression only: each chooser takes the next of [chosenAnswers], a form takes
     * its start values with the name `sum` and [withDefaultValue], and without the duplicates unless [replacesDuplicates]; then the plan
     * is executed.
     *
     * @param isLambda whether the request is that of a lambda parameter
     * @param createRequest the request for the configured file, by default that of its selection
     * @return the asked questions, one per line, each chooser with its answers, the form with its start values
     */
    private fun askAndIntroduce(
        source: String,
        chosenAnswers: List<String>,
        isLambda: Boolean,
        replacesDuplicates: Boolean = true,
        withDefaultValue: Boolean = false,
        createRequest: () -> ModPlanRequest = { expressionOnlyRequest(isLambda) },
    ): String {
        myFixture.configureByText("Test.kt", source)
        val askedQuestions = ArrayList<String>()
        val remainingAnswers = ArrayDeque(chosenAnswers)
        val plan = inBackground {
            val request = createRequest()
            var answers = request.optionValues()
            val finalStep = ModPlanTestUtil.runAnswering(request, { chainBuilder: ModPlanChainBuilder ->
                ModPlanKotlinIntroduceParameterRefactoring().chain(chainBuilder)
            }) { question, values ->
                askedQuestions.add(render(question, values))
                answers = when (question) {
                    is ModPlanQuestion.Chooser<*> -> choose(question, values, remainingAnswers.removeFirst())
                    is ModPlanQuestion.Form -> {
                        val formAnswers = question.storage()!!.load(values).with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "sum")
                            .with(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE, withDefaultValue)
                        if (replacesDuplicates) { formAnswers } else { formAnswers.with(ModPlanKotlinIntroduceParameterOptions.DUPLICATES, "") }
                    }
                    else -> error("unexpected question: $question")
                }
                answers
            }
            finalStep.run(ModPlanRequest(request.project(), request.subjects(), answers))
        }
        execute(plan)
        return askedQuestions.joinToString("\n")
    }

    private fun render(question: ModPlanQuestion, values: ModPlanOptionValues): String = when (question) {
        is ModPlanQuestion.Chooser<*> -> question.question() + question.answers().joinToString("") { "\n  " + it.text() }
        is ModPlanQuestion.Form -> {
            val startValues = question.storage()!!.load(values)
            "Form: " + question.options().joinToString { "${it.id}=${renderValue(question, it, startValues)}" }
        }
        else -> error("unexpected question: $question")
    }

    /** The value of [option] in [values], a multi-selector as its choices, each `[x]` if chosen, with its secondary text, such as `[x] a + 1 (Test.kt:2)`. */
    private fun renderValue(form: ModPlanQuestion.Form, option: ModPlanOption<*>, values: ModPlanOptionValues): String {
        val selector = form.pane().findControls(option.id).singleOrNull() as? OptMultiSelector ?: return values.get(option).toString()
        @Suppress("UNCHECKED_CAST")
        val chosenKeys = values.chosenKeys(option as ModPlanOption<String>)
        return selector.elements().joinToString("; ") { element ->
            val choice = element as ModPlanQuestion.Choice
            val mark = if (choice.key in chosenKeys) { "[x]" } else { "[ ]" }
            "$mark ${choice.text}" + (choice.secondaryText?.let { " ($it)" } ?: "")
        }
    }

    private fun <T : Any> choose(chooser: ModPlanQuestion.Chooser<T>, values: ModPlanOptionValues, answerText: String): ModPlanOptionValues =
        values.with(chooser.option(), chooser.answers().single { it.text() == answerText }.value())

    /** The messages of the conflicts of the plan, which is accepted with them, for the selection in [text] and the declaration of [subjectClass] around it. */
    private fun findConflictMessages(
        text: String,
        name: String,
        type: String,
        subjectClass: Class<out KtNamedDeclaration>,
        answers: ModPlanOptionValues = ModPlanOptionValues.EMPTY,
    ): List<String> {
        myFixture.configureByText("Test.kt", text)
        val plan = inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(answers, name, type, subjectClass)) }
        val acceptedPlan = plan as? ModPlan.AcceptedPlan ?: error("refused: ${(plan as ModPlan.RefusedPlan).reason}")
        return acceptedPlan.conflicts.conflicts.flatMap { it.messages }
    }

    private fun introduce(answers: ModPlanOptionValues) {
        myFixture.configureByText("Test.kt", source)
        execute(inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(answers)) })
    }

    /** Introduces the parameter `i` of [type] for the selection in [text] only in the overriding function, without its [parametersToRemove]. */
    private fun introduceInFunctionOnly(text: String, type: String, parametersToRemove: String = "") {
        myFixture.configureByText("Test.kt", text)
        val answers = REFACTOR_FUNCTION_ONLY.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, parametersToRemove)
        execute(inBackground { ModPlanKotlinIntroduceParameterRefactoring().plan(request(answers, type = type)) })
    }

    private fun execute(plan: ModPlan) {
        val execution = (plan as? ModPlan.AcceptedPlan)?.execution ?: error("refused: ${(plan as ModPlan.RefusedPlan).reason}")
        runInEdtAndWait {
            assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
            FileDocumentManager.getInstance().saveAllDocuments()
        }
    }

    private fun request(
        answers: ModPlanOptionValues,
        name: String = "i",
        type: String = "kotlin.Int",
        subjectClass: Class<out KtNamedDeclaration> = KtNamedFunction::class.java,
    ): ModPlanRequest {
        return runReadActionBlocking {
            val selection = myFixture.editor.selectionModel
            val expression = PsiTreeUtil.findElementOfClassAtRange(myFixture.file, selection.selectionStart, selection.selectionEnd, KtExpression::class.java)!!
            val function = PsiTreeUtil.getParentOfType(expression, subjectClass)!!
            val values = answers
                .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(expression))
                .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, name)
                .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, type)
                .with(ModPlanKotlinIntroduceParameterOptions.OCCURRENCES,
                      ModPlanIntroduceParameterOptions.locationOf(expression))
                // As the IDE flow answers them.
                .with(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE, false)
                .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, answers.takeIf { it.has(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE) }
                    ?.get(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE).orEmpty())
            ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(function)), values)
        }
    }

    /** The request of the selection that answers only the expression, as LSP sends it, of a lambda parameter if [isLambda]. */
    private fun expressionOnlyRequest(isLambda: Boolean = false): ModPlanRequest {
        val request = request(ModPlanOptionValues.EMPTY)
        val expression = request.optionValues().get(ModPlanIntroduceParameterOptions.EXPRESSION)
        val values = ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.EXPRESSION, expression)
            .with(ModPlanKotlinIntroduceParameterOptions.LAMBDA, isLambda)
        return ModPlanRequest(request.project(), request.subjects(), values)
    }

    /** The request of the caret, as LSP creates it without a selection. */
    private fun caretRequest(): ModPlanRequest = findCaretRequest()!!

    private fun findCaretRequest(): ModPlanRequest? = runReadActionBlocking {
        val offset = myFixture.caretOffset
        createIntroduceParameterRequest(myFixture.file as KtFile, TextRange(offset, offset), offset, isLambda = false)
    }

    private fun text(): String = runReadActionBlocking { myFixture.file.text }

    private fun <T> inBackground(action: () -> T): T =
        ProgressManager.getInstance().runProcess<T>({ runReadActionBlocking(action) }, EmptyProgressIndicator())

    companion object {
        /** The answer "no" to the question about the base declarations. */
        private val REFACTOR_FUNCTION_ONLY: ModPlanOptionValues =
            ModPlanOptionValues.EMPTY.with(ModPlanKotlinIntroduceParameterOptions.REFACTOR_BASE_DECLARATIONS, false)

        private const val ALL_OCCURRENCES = "Replace all 2 occurrences with the parameter"
        private const val SELECTED_OCCURRENCE = "Replace only the selected occurrence with the parameter"

        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

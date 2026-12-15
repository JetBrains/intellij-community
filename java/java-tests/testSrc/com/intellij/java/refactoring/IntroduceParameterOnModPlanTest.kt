// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.modcommand.ModStartRename
import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiCodeBlock
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.introduceField.ElementToWorkOn
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterRefactoring
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.ModPlanIntroduceParameterTestSupport
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The tests of [IntroduceParameterTest] on the ModPlan engine: the legacy test builds the processor, and the hook gives what it was built
 * with to the engine, which refuses with an [AssertionError] instead of running the legacy processor.
 */
@TestApplication
@RegistryKey(key = "refactoring.introduceParameter.modPlan", value = "true")
class IntroduceParameterOnModPlanTest : IntroduceParameterTest() {
  @BeforeEach
  fun failOnLegacyFlow(@TestDisposable disposable: Disposable) {
    ModPlanIntroduceParameterFlow.failOnLegacyInTests(disposable)
  }

  override fun run(processor: IntroduceParameterProcessor, replaceDuplicates: Boolean) {
    ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(processor, replaceDuplicates)
  }

  /**
   * A client without the dialog, such as LSP, is asked the occurrences only; the options take the start values of the dialog: the name
   * `i`, the unused parameter is removed, the parameter is not final and the method has no delegate. The command ends with the rename
   * of the parameter.
   */
  @Test
  fun testAClientWithoutTheDialogIsAskedNothingButTheOccurrences() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "Test.java",
      "class Test { void foo(int a) { System.out.println(<selection>a + 1</selection>); System.out.println(a + 1); } void bar() { foo(1); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val values = ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(expression))
        .with(ModPlanIntroduceParameterOptions.LOCAL_VARIABLE, "")
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }
    val askedOptions = ArrayList<ModPlanOption<*>>()

    val answers = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<ModPlanOptionValues> {
      var lastValues = ModPlanOptionValues.EMPTY
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          when (question) {
            is ModPlanQuestion.Custom -> {
              assertNull(question.fallback())
              values
            }
            is ModPlanQuestion.Chooser<*> -> {
              askedOptions.add(question.option)
              answerFirst(values, question)
            }
            else -> values
          }.also { lastValues = it }
        }
      }
      lastValues
    })
    val rename = introduceInBatch(ModPlanChain.withOptionValues(request, answers))

    assertEquals(listOf(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES), askedOptions)
    fixture.checkResult("class Test { void foo(int i) { System.out.println(i); System.out.println(i); } void bar() { foo(1 + 1); } }")
    assertEquals("int i", runReadActionBlocking { rename.symbolRange.range.substring(fixture.file.text) })
  }

  /**
   * A local variable is not asked which references to replace, as the dialog on a declaration replaces all of them and removes the
   * declaration: "only the selected one" would remove the declaration and leave the other references unresolved. A client without the
   * dialog is asked nothing, and the parameter gets the name of the variable.
   */
  @Test
  fun testALocalVariableIsAskedNothing() {
    checkLocalVariableIsAskedNothing("int <caret>b = 1;")
  }

  /** The same for the selected declaration. */
  @Test
  fun testASelectedLocalVariableDeclarationIsAskedNothing() {
    checkLocalVariableIsAskedNothing("<selection>int b = 1;</selection>")
  }

  /** @param declaration the declaration of `b` with the caret or the selection that the request is created for, as LSP creates it */
  private fun checkLocalVariableIsAskedNothing(declaration: String) {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "Test.java",
      "class Test { void foo() { $declaration System.out.println(b); System.out.println(b + 2); } void bar() { foo(); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val range = TextRange(selection.selectionStart, selection.selectionEnd)
      val request = ModPlanIntroduceParameterFlow.createRequest(fixture.file, range, fixture.caretOffset)!!
      ModPlanChain.withOptionValues(request, request.optionValues().with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, false))
    }
    val askedOptions = ArrayList<ModPlanOption<*>>()

    val answers = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<ModPlanOptionValues> {
      var lastValues = ModPlanOptionValues.EMPTY
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          when (question) {
            is ModPlanQuestion.Custom -> {
              assertNull(question.fallback())
              values
            }
            is ModPlanQuestion.Chooser<*> -> {
              askedOptions.add(question.option)
              answerFirst(values, question)
            }
            else -> values
          }.also { lastValues = it }
        }
      }
      lastValues
    })
    val rename = introduceInBatch(ModPlanChain.withOptionValues(request, answers))

    assertEquals(listOf<ModPlanOption<*>>(), askedOptions)
    fixture.checkResult("class Test { void foo(int b) {\n    System.out.println(b); System.out.println(b + 2); } void bar() { foo(1); } }")
    assertEquals("int b", runReadActionBlocking { rename.symbolRange.range.substring(fixture.file.text) })
  }

  /**
   * The selected part of a polyadic expression is replaced after the other occurrences in the same parent, which keep their replacement.
   * The legacy processor gives `a + b + c + x` here: it loses the replacement of the selected part.
   */
  @Test
  fun testPartOfPolyadicKeepsTheOtherOccurrence() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "Test.java",
      "class Test { void foo(int a, int b, int c) { System.out.println(<selection>a + b</selection> + c + (a + b)); } void bar() { foo(1, 2, 3); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val selected = ElementToWorkOn.findSelectedElement(fixture.file, TextRange(selection.selectionStart, selection.selectionEnd))!!
      val method = PsiTreeUtil.getParentOfType(fixture.file.findElementAt(selection.selectionStart), PsiMethod::class.java)!!
      val values = ModPlanIntroduceParameterFlow.findLocations(selected.expression, null)!!
        .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(method))
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "x")
        .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, false)
        .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "")
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }

    runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request) }

    fixture.checkResult(
      "class Test { void foo(int a, int b, int c, int x) { System.out.println(x + c + x); } void bar() { foo(1, 2, 3, 1 + 2); } }")
  }

  /**
   * A request without the answer of the popup of the handler, such as the one of LSP, first asks the method whose signature changes, with
   * the super method first, as the checkbox "Refactor super method" of the popup starts checked; the IDE flow answers it, so it asks
   * nothing new.
   */
  @Test
  fun testTheChooserOfTheMethodStartsWithTheSuperMethod() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "Test.java",
      "class Base { void foo(int a) {} } class Test extends Base { void foo(int a) { System.out.println(<selection>a + 1</selection>); } }")
    var expectedAnswers = listOf<Pair<Any, String>>()
    val request = runReadActionBlocking {
      val file = fixture.file
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      expectedAnswers = listOf(ModPlanIntroduceParameterOptions.locationOf(method.findSuperMethods().single()) to "Base.foo(int)",
                               ModPlanIntroduceParameterOptions.locationOf(method) to "Test.foo(int)")
      val values = ModPlanIntroduceParameterFlow.findLocations(expression, null)!!
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }
    val choosers = ArrayList<ModPlanQuestion.Chooser<*>>()

    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread {
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          when (question) {
            is ModPlanQuestion.Custom -> values
              .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "x")
              .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, "")
              .with(ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS, ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters.NONE)
              .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "")
            is ModPlanQuestion.Chooser<*> -> {
              choosers.add(question)
              answerFirst(values, question)
            }
            else -> values
          }
        }
      }
    })

    val methodChooser = choosers.first()
    assertEquals(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, methodChooser.option)
    assertEquals(RefactoringBundle.message("refactoring.introduce.parameter.popup.title"), methodChooser.question)
    assertEquals(expectedAnswers, methodChooser.answers.map { it.value to it.text })
  }

  /**
   * Plans [request] and writes the command of the plan in a batch, which ignores the rename that a request without the name ends with.
   *
   * @return that rename
   */
  private fun introduceInBatch(request: ModPlanRequest): ModStartRename {
    val fixture = codeInsightFixture.get()
    val plan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<ModPlan> {
      runReadActionBlocking { ModPlanIntroduceParameterRefactoring().plan(request) }
    }) as ModPlan.AcceptedPlan
    val command = plan.execution.command
    runInEdtAndWait {
      CommandProcessor.getInstance().executeCommand(fixture.project, {
        ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(fixture.editor, fixture.file), command)
      }, null, null)
    }
    return command.unpack().last() as ModStartRename
  }

  private fun <T : Any> answerFirst(values: ModPlanOptionValues, chooser: ModPlanQuestion.Chooser<T>): ModPlanOptionValues {
    return values.with(chooser.option, chooser.answers.first().value)
  }

  private val blockScopeText = """
    class Demo {
      void caller() { test(1); }
      void test(int x) {
        if (x > 0) {
          System.out.println("hello");
          System.out.println(<selection>"hello"</selection>);
        } else {
          System.out.println("hello");
        }
      }
    }
    """.trimIndent()

  /** The request of the block-scope data; [replaceOccurrences] gets the code block of the `if` and gives the option text, null leaves it unanswered. */
  private fun createBlockScopeRequest(replaceOccurrences: (PsiCodeBlock) -> String?): ModPlanRequest {
    val fixture = codeInsightFixture.get()
    fixture.configureByText("Demo.java", blockScopeText)
    return runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val answer = replaceOccurrences(PsiTreeUtil.getParentOfType(expression, PsiCodeBlock::class.java)!!)
      val values = ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(expression))
        .with(ModPlanIntroduceParameterOptions.LOCAL_VARIABLE, "")
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "hello")
        .let { if (answer == null) { it } else { it.with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, answer) } }
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }
  }

  private fun checkBlockScopeResult(replacedInThen: Boolean, replacedInElse: Boolean) {
    val inElse = if (replacedInElse) { "hello" } else { "\"hello\"" }
    codeInsightFixture.get().checkResult("""
      class Demo {
        void caller() { test(1, "hello"); }
        void test(int x, String hello) {
          if (x > 0) {
            System.out.println(${if (replacedInThen) { "hello" } else { "\"hello\"" }});
            System.out.println(hello);
          } else {
            System.out.println($inElse);
          }
        }
      }
      """.trimIndent())
  }

  /** The run searches the calls in the scope of the request only: the call in `B`, outside the scope, stays as it is. */
  @Test
  fun testTheRunSearchesTheScopeOfTheRequest() {
    val fixture = codeInsightFixture.get()
    val callerFile = fixture.addFileToProject("B.java", "class B { void baz() { new A().foo(3); } }")
    fixture.configureByText("A.java", "class A { void foo(int a) { System.out.println(<selection>a + 1</selection>); } void bar() { foo(2); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val values = ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(expression))
        .with(ModPlanIntroduceParameterOptions.LOCAL_VARIABLE, "")
        .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(method))
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "sum")
        .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, false)
        .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "")
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values,
                     ModPlanRequest.searchScopeSupplier(GlobalSearchScope.fileScope(fixture.file)))
    }

    runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request) }

    fixture.checkResult("class A { void foo(int a, int sum) { System.out.println(sum); } void bar() { foo(2, 2 + 1); } }")
    assertEquals("class B { void baz() { new A().foo(3); } }", runReadActionBlocking { callerFile.text })
  }

  /**
   * The preview lists the usages of the legacy processor, the call and the occurrence, and an excluded call stays as it is, as the legacy
   * processor does not write an excluded usage.
   */
  @Test
  fun testThePreviewListsTheUsagesAndAnExcludedCallStays() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText("A.java", "class A { void foo(int a) { System.out.println(<selection>a + 1</selection>); } void bar() { foo(2); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val values = ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(expression))
        .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(method))
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "sum")
        .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, false)
        .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "")
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }
    val usages = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<List<SmartPsiFileRange>> {
      runReadActionBlocking { (ModPlanIntroduceParameterRefactoring().plan(request) as ModPlan.AcceptedPlan).usages }
    })
    val text = fixture.file.text
    assertEquals("foo\na + 1", runReadActionBlocking { usages.joinToString("\n") { TextRange.create(it.range!!).substring(text) } })

    val call = usages.filter { TextRange.create(it.range!!).substring(text) == "foo" }
    val excludingRequest = ModPlanChain.withOptionValues(request, request.optionValues()
      .with(ModPlanRefactoring.EXCLUDED_USAGES, ModPlanRefactoring.excludedUsagesOf(call)))
    runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(excludingRequest) }

    fixture.checkResult("class A { void foo(int a, int sum) { System.out.println(sum); } void bar() { foo(2); } }")
  }

  @Test
  fun testReplaceOccurrencesNone() {
    runInEdtAndWait {
      ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(createBlockScopeRequest { "none" })
      checkBlockScopeResult(replacedInThen = false, replacedInElse = false)
    }
  }

  @Test
  fun testReplaceOccurrencesAll() {
    runInEdtAndWait {
      ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(createBlockScopeRequest { "all" })
      checkBlockScopeResult(replacedInThen = true, replacedInElse = true)
    }
  }

  @Test
  fun testReplaceOccurrencesInsideTheBlock() {
    runInEdtAndWait {
      ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(
        createBlockScopeRequest { "inside " + ModPlanIntroduceParameterOptions.locationOf(it) })
      checkBlockScopeResult(replacedInThen = true, replacedInElse = false)
    }
  }

  @Test
  fun testReplaceOccurrencesInsideAGoneElementIsRefused() {
    val request = createBlockScopeRequest { "inside file:///gone/Demo.java:0:10" }
    val error = assertThrows(AssertionError::class.java) {
      runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request) }
    }
    assertEquals("refused: NOT_APPLICABLE ", error.message)
  }

  @Test
  fun testReplaceOccurrencesOfAnUnknownTextIsRefused() {
    val request = createBlockScopeRequest { "sometimes" }
    val error = assertThrows(AssertionError::class.java) {
      runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request) }
    }
    assertEquals("refused: NOT_APPLICABLE ", error.message)
  }

  /** A client without the dialog chooses between the choices of the chooser of the handler, with its texts. */
  @Test
  fun testTheChooserOfTheOccurrencesHasTheChoicesOfTheHandler() {
    var blockLocation = ""
    val request = createBlockScopeRequest {
      blockLocation = ModPlanIntroduceParameterOptions.locationOf(it)
      null
    }
    val choosers = ArrayList<ModPlanQuestion.Chooser<*>>()
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread {
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          if (question is ModPlanQuestion.Chooser<*>) {
            choosers.add(question)
            answerFirst(values, question)
          }
          else {
            values
          }
        }
      }
    })
    val replaceChooser = choosers.single { it.option == ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES }
    assertEquals(
      listOf(
        "all" to "Replace all 3 occurrences",
        "none" to "Replace this occurrence only",
        "inside $blockLocation" to "Replace 2 occurrences in 'if-then' block",
      ),
      replaceChooser.answers.map { it.value to it.text })
  }

  /** Only the chosen duplicates of the changed method become its calls: the not chosen one stays as it is. */
  @Test
  fun testOnlyTheChosenDuplicateBecomesACall() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "Test.java",
      "class Test { void foo() { System.out.println(<selection>\"abc\"</selection>); } void a() { System.out.println(\"x\"); } void b() { System.out.println(\"y\"); } }")
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val method = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val values = ModPlanIntroduceParameterFlow.findLocations(expression, null)!!
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "s")
        .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, false)
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(method)), values)
    }
    val answers = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<ModPlanOptionValues> {
      var lastValues = request.optionValues()
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          when {
            question is ModPlanQuestion.Form && ModPlanIntroduceParameterOptions.DUPLICATES in question.options -> {
              val keys = question.storage!!.load(values).chosenKeys(ModPlanIntroduceParameterOptions.DUPLICATES).toList()
              values.withChosenKeys(ModPlanIntroduceParameterOptions.DUPLICATES, keys, keys.take(1))
            }
            question is ModPlanQuestion.Chooser<*> -> answerFirst(values, question)
            else -> values
          }.also { lastValues = it }
        }
      }
      lastValues
    })
    runInEdtAndWait {
      ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(ModPlanChain.withOptionValues(request, answers))
    }

    fixture.checkResult(
      "class Test { void foo(String s) { System.out.println(s); } void a() {\n    foo(\"x\");\n} void b() { System.out.println(\"y\"); } }")
  }

  /** The chooser of the popup of the handler lists the methods around the expression, the innermost first. */
  @Test
  fun testTheChooserOfTheEnclosingMethodListsTheMethodsAroundTheExpression() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText(
      "A.java", "class A { void foo(int a) { class Local { void baz() { System.out.println(<selection>a + 1</selection>); } } } }")
    var expectedAnswers = listOf<Pair<Any, String>>()
    val request = runReadActionBlocking {
      val selection = fixture.editor.selectionModel
      val expression = PsiTreeUtil.findElementOfClassAtRange(fixture.file, selection.selectionStart, selection.selectionEnd, PsiExpression::class.java)!!
      val baz = PsiTreeUtil.getParentOfType(expression, PsiMethod::class.java)!!
      val foo = PsiTreeUtil.getParentOfType(baz, PsiMethod::class.java)!!
      expectedAnswers = listOf(ModPlanIntroduceParameterOptions.locationOf(baz) to "Local.baz()",
                               ModPlanIntroduceParameterOptions.locationOf(foo) to "A.foo(int)")
      ModPlanRequest(fixture.project, listOf(SymbolPointer.of(baz)), ModPlanIntroduceParameterFlow.findLocations(expression, null)!!)
    }
    val choosers = ArrayList<ModPlanQuestion.Chooser<*>>()
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread {
      runReadActionBlocking {
        ModPlanTestUtil.runAnswering(request, ModPlanIntroduceParameterRefactoring()::chain) { question, values ->
          if (question is ModPlanQuestion.Chooser<*>) {
            choosers.add(question)
            answerFirst(values, question)
          }
          else {
            values
          }
        }
      }
    })

    val methodChooser = choosers.single { it.option == ModPlanIntroduceParameterOptions.ENCLOSING_METHOD }
    assertEquals(RefactoringBundle.message("refactoring.introduce.parameter.popup.title"), methodChooser.question)
    assertEquals(expectedAnswers, methodChooser.answers.map { it.value to it.text })
  }

  /** The expression chosen at the caret, a call of an unknown method, is refused with the error of the handler: its type is unknown. */
  @Test
  fun testAnExpressionWithoutATypeAtTheCaretIsRefused() {
    val fixture = codeInsightFixture.get()
    fixture.configureByText("Test.java", "class Test { void bar() { foo(1<caret> + 2); } }")
    val request = runReadActionBlocking {
      val caretRequest = ModPlanIntroduceParameterFlow.createRequest(fixture.file, TextRange.EMPTY_RANGE, fixture.caretOffset)!!
      val unresolvedCall = PsiTreeUtil.getParentOfType(fixture.file.findElementAt(fixture.caretOffset), PsiMethodCallExpression::class.java)!!
      ModPlanChain.withOptionValues(caretRequest, caretRequest.optionValues()
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(unresolvedCall)))
    }
    val error = assertThrows(CommonRefactoringUtil.RefactoringErrorHintException::class.java) {
      runInEdtAndWait { ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request) }
    }
    assertEquals("Cannot perform refactoring.\nType of selected expression cannot be determined.", error.message)
  }
}

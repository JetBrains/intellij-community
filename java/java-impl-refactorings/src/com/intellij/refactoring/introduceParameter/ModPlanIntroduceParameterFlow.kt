// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter

import com.intellij.codeInsight.CodeInsightUtil
import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.introduceField.ElementToWorkOn
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow.REGISTRY_KEY
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow.introduce
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.ModPlanUiInterpreter
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.util.CommonJavaRefactoringUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/**
 * The interactive Introduce Parameter on the ModPlan engine: the request of [ModPlanFlow]. It is on only if the registry key
 * [REGISTRY_KEY] is on; the legacy flow of [IntroduceParameterHandler] runs otherwise. Where the inplace refactoring is on, the legacy
 * popup [InplaceIntroduceParameterPopup] draws, and only its change is written here, see [introduce] with the popup. Otherwise the handler
 * gives the chosen expression to [introduce], which asks the popups of the handler and the dialog through the engine, and the selected
 * statements of the functional parameter to [introduceFunctional].
 */
@ApiStatus.Internal
object ModPlanIntroduceParameterFlow {
  private const val REGISTRY_KEY = "refactoring.introduceParameter.modPlan"

  @Volatile
  private var failsOnLegacyInTests: Boolean = false

  /** A test on the ModPlan engine fails with an [AssertionError] if the legacy flow runs instead. */
  @TestOnly
  @JvmStatic
  fun failOnLegacyInTests(disposable: Disposable) {
    failsOnLegacyInTests = true
    Disposer.register(disposable) { failsOnLegacyInTests = false }
  }

  /**
   * Introduces the parameter of [expression] or [localVariable], which the handler took from the editor, if the registry key is on and the
   * legacy popup does not draw: the engine asks the popups of the handler, then the dialog, or, in a unit test, the answers that the legacy
   * handler gives its processor there take its place.
   *
   * @return false if the legacy flow has to run: the key is off, the inplace refactoring is on (the legacy popup draws as
   * `IntroduceParameterHandler.Introducer` decides), or the engine cannot find the expression again, see [findLocations]
   */
  @JvmStatic
  @RequiresEdt
  fun introduce(project: Project, editor: Editor?, expression: PsiExpression?, localVariable: PsiLocalVariable?): Boolean {
    if (!isEnabled()) return false
    if (editor != null && editor.settings.isVariableInplaceRenameEnabled && expression?.isPhysical != false) return false
    return introduce(editor, runReadActionBlocking { createHandlerRequest(createTargetRequest(project, expression, localVariable)) })
  }

  /**
   * Introduces the functional parameter of [elements], the selected statements or expression of [file], if the registry key is on, as
   * `IntroduceParameterHandler.introduceStrategy` does. There is no inplace template, as in legacy.
   *
   * For example, the selected `System.out.println(i);` of `void foo() { int i = 1; System.out.println(i); }` asks `Consumer` or
   * `IntConsumer`, and `IntConsumer` gives `void foo(IntConsumer anObject) { int i = 1; anObject.accept(i); }`
   * (`IntroduceFunctionalParameterTest#testIntConsumer` on the engine).
   *
   * @return false if the legacy flow has to run: the key is off, or the elements are in no method
   */
  @JvmStatic
  @RequiresEdt
  fun introduceFunctional(editor: Editor?, file: PsiFile, elements: Array<PsiElement>): Boolean {
    if (!isEnabled()) return false
    return introduce(editor, runReadActionBlocking { createHandlerRequest(createFunctionalRequest(file, elements)) })
  }

  private fun introduce(editor: Editor?, request: ModPlanRequest?): Boolean {
    if (request == null) return runLegacy()
    val isUnitTestMode = ApplicationManager.getApplication().isUnitTestMode
    val isFunctional = request.optionValues().get(ModPlanIntroduceParameterOptions.FUNCTIONAL)
    if (isFunctional && !isUnitTestMode) {
      // No template: the flow asks the popups and the dialog in one chain.
      editor?.selectionModel?.removeSelection()
      return runPlan(request, true)
    }
    val refactoring = ModPlanIntroduceParameterRefactoring()
    val target = ModPlanUiInterpreter.getInstance().interpret(refactoring.title(), request) { builder ->
      ModPlanIntroduceParameterRefactoring.askTarget(builder) { answered -> answered.passValue(answered.request) }
    } ?: return true
    editor?.selectionModel?.removeSelection()
    val answeredRequest = if (isUnitTestMode) {
      runReadActionBlocking { withUnitTestAnswers(target.value) } ?: return true
    }
    else {
      target.value
    }
    return runPlan(answeredRequest, !isUnitTestMode)
  }

  /**
   * Writes the change of the legacy [popup] with its answers if the registry key is on: the popup draws, the plan asks only the duplicates
   * of the changed method, as the legacy processor offers them after its run. No delegate is generated: the popup already generated it.
   *
   * For example, `a + 1` in `void foo(int a) { System.out.println(a + 1); }` with the typed name `x` gives
   * `void foo(int a, int x) { System.out.println(x); }` (`InplaceIntroduceParameterOnModPlanTest`).
   *
   * @return [ModPlanFlow.Result.LEGACY] if the legacy processor has to run: the key is off, or the engine cannot find the expression again
   */
  @JvmStatic
  @RequiresEdt
  fun introduce(popup: InplaceIntroduceParameterPopup): ModPlanFlow.Result {
    if (!isEnabled()) return ModPlanFlow.Result.LEGACY
    val panel = popup.panel
    val localVariable = popup.localVariable as PsiLocalVariable?
    val request = runReadActionBlocking {
      findLocations(popup.expr, localVariable)?.let { locations ->
        val values = locations
          .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(popup.methodToSearchFor))
          .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, popup.inputName ?: "")
          .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, popup.type?.canonicalText ?: "")
          .with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, ModPlanIntroduceParameterOptions.formatReplaceChoice(popup.replaceChoice))
          .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, popup.isDeclareFinal)
          .with(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE, false)
          .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, false)
          .with(ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE, localVariable != null && panel.isDeleteLocalVariable)
          .with(ModPlanIntroduceParameterOptions.USE_INITIALIZER, localVariable != null && panel.isUseInitializer)
          .with(ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS,
                ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters.ofLegacyValue(panel.replaceFieldsWithGetters))
          .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE,
                ModPlanIntroduceParameterOptions.formatParametersToRemove(panel.parametersToRemove))
        ModPlanRequest(popup.methodToSearchFor.project, listOf(SymbolPointer.of(popup.methodToSearchFor)), values)
      }
    }
    val result = if (request == null) {
      ModPlanFlow.Result.LEGACY
    }
    else {
      ModPlanFlow(ModPlanIntroduceParameterRefactoring()).run(request, true) {}
    }
    if (result == ModPlanFlow.Result.LEGACY) runLegacy()
    return result
  }

  /**
   * Opens the dialog of the engine for the shortcut pressed again in the legacy popup, which is stopped by now, if the registry key is on:
   * the dialog starts with the typed name, the occurrences and the delegate of the popup, as the legacy dialog does.
   *
   * @return false if the legacy dialog has to run: the key is off, or the engine cannot find the expression again
   */
  @JvmStatic
  @RequiresEdt
  fun showMoreOptions(
    methodToSearchFor: PsiMethod,
    expression: PsiExpression?,
    localVariable: PsiLocalVariable?,
    replaceChoice: IntroduceVariableBase.JavaReplaceChoice,
    enteredName: String?,
    generatesDelegate: Boolean,
  ): Boolean {
    if (!isEnabled()) return false
    val request = runReadActionBlocking {
      findLocations(expression, localVariable)?.let { locations ->
        val values = locations
          .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(methodToSearchFor))
          .with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, ModPlanIntroduceParameterOptions.formatReplaceChoice(replaceChoice))
          .with(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE, generatesDelegate)
        val namedValues = if (enteredName != null) {
          values.with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, enteredName)
        }
        else {
          values
        }
        ModPlanRequest(methodToSearchFor.project, listOf(SymbolPointer.of(methodToSearchFor)), namedValues)
      }
    } ?: return runLegacy()
    return runPlan(request, true)
  }

  /** @return false if the legacy flow has to run, see [ModPlanFlow.Result.LEGACY] */
  @RequiresEdt
  private fun runPlan(request: ModPlanRequest, interactive: Boolean): Boolean {
    val result = ModPlanFlow(ModPlanIntroduceParameterRefactoring()).run(request, interactive) {}
    return result != ModPlanFlow.Result.LEGACY || runLegacy()
  }

  /**
   * The request of the expression or the local variable of the selection of [file], or of the caret at [offset] if [selection] is empty, as
   * [IntroduceParameterHandler] takes them from an editor. With several expressions around the caret, the request has the caret, and the
   * refactoring asks the expression, see [ModPlanIntroduceParameterOptions.CARET]; its subject is the method at the caret then.
   *
   * For example, the caret before `1` in `System.out.println(a + 1);` gives a request whose chain asks `1` or `a + 1`
   * (`LspJavaIntroduceParameterRequestTest#caretChooser`), and the caret before `42` in `System.out.println(42);` a request of `42`
   * (`LspJavaIntroduceParameterRequestTest#caretSingleExpression`).
   *
   * Selected statements, or the line of the caret with statements, get the functional parameter, see [createFunctionalRequest].
   *
   * @return null if the selection or the caret holds nothing that the handler accepts
   */
  @JvmStatic
  @RequiresReadLock
  fun createRequest(file: PsiFile, selection: TextRange, offset: Int): ModPlanRequest? {
    if (!selection.isEmpty) return createSelectionRequest(file, selection)
    return when (val target = ElementToWorkOn.findCaretTarget(file, offset) { true }) {
      is ElementToWorkOn.CaretTarget.Found -> target.element?.let { element -> createElementRequest(file.project, element) }
      is ElementToWorkOn.CaretTarget.Line -> createSelectionRequest(file, target.range)
      is ElementToWorkOn.CaretTarget.Expressions -> {
        val method = PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiMethod::class.java) ?: return null
        val caret = ModPlanIntroduceParameterOptions.locationOf(file, TextRange(offset, offset))
        ModPlanRequest(file.project, listOf(SymbolPointer.of(method)), ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.CARET, caret))
      }
    }
  }

  /** @return the request of the selected [range]; for selected statements the functional parameter, as the handler gives them to it */
  private fun createSelectionRequest(file: PsiFile, range: TextRange): ModPlanRequest? {
    val element = ElementToWorkOn.findSelectedElement(file, range) ?: return null
    if (element.expression == null && element.localVariable == null) {
      return createFunctionalRequest(file, CodeInsightUtil.findStatementsInRange(file, range.startOffset, range.endOffset))
    }
    return createElementRequest(file.project, element)
  }

  /** @return the request of [element]; null if [IntroduceParameterHandler.findErrorReason] refuses it */
  private fun createElementRequest(project: Project, element: ElementToWorkOn): ModPlanRequest? {
    val method = Util.getContainingMethod(element.expression ?: element.localVariable ?: return null)
    if (IntroduceParameterHandler.findErrorReason(element.expression, element.localVariable, method, element.isInvokedOnDeclaration) != null) {
      return null
    }
    return createTargetRequest(project, element.expression, element.localVariable)
  }

  /** @return the request of [expression] or [localVariable] in the first of their enclosing methods, as the popup of the handler starts */
  private fun createTargetRequest(project: Project, expression: PsiExpression?, localVariable: PsiLocalVariable?): ModPlanRequest? {
    val method = Util.getContainingMethod(expression ?: localVariable ?: return null) ?: return null
    val firstMethod = CommonJavaRefactoringUtil.getEnclosingMethods(method).firstOrNull() ?: return null
    val values = findLocations(expression, localVariable) ?: return null
    return ModPlanRequest(project, listOf(SymbolPointer.of(firstMethod)), values)
  }

  /**
   * The request of the functional parameter of [elements], the selected statements or expression of [file], in the first of the methods
   * around them. For example, the selected `bc` of `"abcd"`, a literal of its own in no file, gives the range of `bc`.
   */
  @JvmStatic
  @RequiresReadLock
  fun createFunctionalRequest(file: PsiFile, elements: Array<PsiElement>): ModPlanRequest? {
    val firstElement = elements.firstOrNull() ?: return null
    val method = Util.getContainingMethod(firstElement) ?: return null
    val firstMethod = CommonJavaRefactoringUtil.getEnclosingMethods(method).firstOrNull() ?: return null
    val range = if (firstElement.isPhysical) {
      TextRange(firstElement.textRange.startOffset, elements.last().textRange.endOffset)
    }
    else {
      firstElement.getUserData(ElementToWorkOn.TEXT_RANGE)?.textRange ?: return null
    }
    val values = ModPlanOptionValues.EMPTY
      .with(ModPlanIntroduceParameterOptions.FUNCTIONAL, true)
      .with(ModPlanIntroduceParameterOptions.EXPRESSION, ModPlanIntroduceParameterOptions.locationOf(file, range))
    return ModPlanRequest(file.project, listOf(SymbolPointer.of(firstMethod)), values)
  }

  /**
   * The request of the functional parameter of one of the expressions around the caret at [offset] of [file]: the refactoring asks which
   * one, as for [ModPlanIntroduceParameterOptions.CARET] without [ModPlanIntroduceParameterOptions.FUNCTIONAL]. Its subject is the method
   * at the caret; the first method around the chosen expression gets the parameter.
   */
  @JvmStatic
  @RequiresReadLock
  fun createFunctionalCaretRequest(file: PsiFile, offset: Int): ModPlanRequest? {
    val method = PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiMethod::class.java) ?: return null
    val values = ModPlanOptionValues.EMPTY
      .with(ModPlanIntroduceParameterOptions.FUNCTIONAL, true)
      .with(ModPlanIntroduceParameterOptions.CARET, ModPlanIntroduceParameterOptions.locationOf(file, TextRange(offset, offset)))
    return ModPlanRequest(file.project, listOf(SymbolPointer.of(method)), values)
  }

  /** @return [request] with the innermost method itself, not its super method, in a unit test, as the popup of the handler takes it there */
  private fun createHandlerRequest(request: ModPlanRequest?): ModPlanRequest? {
    if (request == null) return null
    if (!ApplicationManager.getApplication().isUnitTestMode) return request
    val method = request.subjects().first().element() ?: return null
    return ModPlanChain.withOptionValues(request, request.optionValues()
      .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(method)))
  }

  /**
   * @return [request] with the answers that the legacy handler gives its processor in a unit test: the name `anObject`, the local
   * variable deleted, no getters, final only if it must be, the start values of the dialog for the rest; null if an element of the
   * request is gone
   */
  private fun withUnitTestAnswers(request: ModPlanRequest): ModPlanRequest? {
    val located = ModPlanIntroduceParameterRefactoring.Located.find(request) ?: return null
    val expression = located.expression()
    var values = request.optionValues()
    if (expression != null) {
      // As the chooser of the handler, which takes the only choice without asking.
      val choices = IntroduceVariableBase.OccurrencesInfo(located.findOccurrences(), false).buildOccurrencesMap(expression)
      if (choices.size == 1) {
        values = values.with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, ModPlanIntroduceParameterOptions.formatReplaceChoice(choices.keys.first()))
      }
    }
    val replaceChoice = ModPlanIntroduceParameterOptions.findReplaceChoice(
      request.project(), values.get(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES))
    val mustBeFinal = Util.isFinalRequired(
      located.methodToReplaceIn(), expression, located.findReplacedOccurrences(replaceChoice))
    val answers = values
      .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "anObject")
      .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, mustBeFinal)
      .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, "")
      .with(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE, false)
      .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, false)
      .with(ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE, true)
      .with(ModPlanIntroduceParameterOptions.USE_INITIALIZER, located.localVariable() != null && expression == null)
      .with(ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS, ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters.NONE)
    return ModPlanChain.withOptionValues(request, ModPlanIntroduceParameterRefactoring.withStartValues(located, answers))
  }

  @JvmStatic
  fun isEnabled(): Boolean = Registry.`is`(REGISTRY_KEY)

  /**
   * @return the locations of [expression] and [localVariable]; null if [expression] is in no file and has not the data to find its place.
   * For example, `a + b` selected in `a + b + c`, which the handler builds in no file, is the selected range.
   */
  @RequiresReadLock
  fun findLocations(expression: PsiExpression?, localVariable: PsiLocalVariable?): ModPlanOptionValues? {
    val expressionLocation = when {
      expression == null -> ""
      expression.isPhysical -> ModPlanIntroduceParameterOptions.locationOf(expression)
      ModPlanIntroduceParameterRefactoring.Located.isReplaceable(expression) -> ModPlanIntroduceParameterOptions.locationOf(
        expression.getUserData(ElementToWorkOn.PARENT)!!.containingFile, expression.getUserData(ElementToWorkOn.TEXT_RANGE)!!.textRange)
      else -> return null
    }
    return ModPlanOptionValues.EMPTY
      .with(ModPlanIntroduceParameterOptions.EXPRESSION, expressionLocation)
      .with(ModPlanIntroduceParameterOptions.LOCAL_VARIABLE, localVariable?.let { ModPlanIntroduceParameterOptions.locationOf(it) } ?: "")
  }

  /** @return false, as the legacy flow runs; in a test on the engine, see [failOnLegacyInTests], an [AssertionError] */
  private fun runLegacy(): Boolean {
    if (failsOnLegacyInTests) throw AssertionError("The legacy flow runs instead of the ModPlan engine")
    return false
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.CommonBundle
import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.codeInspection.options.OptPane
import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts.DialogMessage
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.ElementDescriptionUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.search.SearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.refactoring.util.RefactoringDescriptionLocation
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.psi.unifier.toRange
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.KotlinK2RefactoringsBundle
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.introduceVariable.findStringTemplateFragment
import org.jetbrains.kotlin.idea.k2.refactoring.overriddenDeclarations
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.refactoring.introduce.extractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.INTRODUCE_PARAMETER
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.substringContextOrThis
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.isIdentifier
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Supplier

/**
 * The options of [ModPlanKotlinIntroduceParameterRefactoring] that [ModPlanIntroduceParameterOptions] does not have: the answers of
 * [IntroduceParameterDescriptor] that the handler holds when it performs the refactoring. The expression, the caret, the declaration that
 * gets the parameter (`ENCLOSING_METHOD`), the name, the type and the parameters to remove are the options of the Java refactoring; the keys of the parameters to remove, one per line, are the index of a
 * value parameter, `receiver` for the extension receiver and `context` with the index of a context parameter, such as `0`, `receiver`
 * and `context0`.
 */
@ApiStatus.Internal
object ModPlanKotlinIntroduceParameterOptions {
    /** Whether the new parameter gets the expression as its default value, and the calls do not change. */
    val WITH_DEFAULT_VALUE: ModPlanOption<Boolean> =
        ModPlanOption.bool("withDefaultValue", false, KotlinBundle.messagePointer("text.introduce.default.value"))

    /** Whether the parameter is introduced in the first base declaration of the function, if it overrides one. */
    val REFACTOR_BASE_DECLARATIONS: ModPlanOption<Boolean> =
        ModPlanOption.bool("refactorBaseDeclarations", true, KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.refactor.base.declarations"))

    /**
     * The occurrences of the expression that the new parameter replaces, one location per line, in the format of `EXPRESSION`. A
     * location of `EXPRESSION` or of an occurrence that is no expression is the selected part of a string template, see [findOccurrence].
     */
    val OCCURRENCES: ModPlanOption<String> =
        ModPlanOption.text("occurrences", "", KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.occurrences"))

    /**
     * Whether the parameter is a lambda, as `KotlinFirIntroduceLambdaParameterHandler` introduces it: the calls pass the selection as a
     * lambda, and the selection becomes a call of the parameter. The type and the occurrences come from the extraction, not from options.
     */
    val LAMBDA: ModPlanOption<Boolean> =
        ModPlanOption.bool("lambda", false, KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.lambda"))

    /**
     * The duplicates of the selection in the body of the declaration that become calls of the lambda parameter too, as the legacy question
     * "Process Duplicates" replaces them after the dialog; only for [LAMBDA]. The keys of the chosen duplicates, one per line, each the
     * location of a duplicate in the format of `EXPRESSION`; none by default.
     */
    val DUPLICATES: ModPlanOption<String> =
        ModPlanOption.text("duplicates", "", KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.replace.duplicates"))

    /**
     * Whether the calls get the expression as the argument of the new parameter. The quick fix "Create parameter from usage" says no:
     * its expression is the unresolved reference that the parameter declares, and the calls do not change.
     */
    val PASS_ARGUMENT: ModPlanOption<Boolean> =
        ModPlanOption.bool("passArgument", true, KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.pass.argument"))

    /** [KotlinValVar.keywordName] of the new parameter of a class, as the handler decides it; empty for the default of the descriptor. */
    val VAL_VAR: ModPlanOption<String> =
        ModPlanOption.text("valVar", "", KotlinK2RefactoringsBundle.messagePointer("introduce.parameter.modplan.val.var"))
}

/**
 * Introduce Parameter of Kotlin on the ModPlan engine, for a Kotlin function, a secondary constructor or a class: the subject of the
 * request is the declaration that the selection is in (another one around it is an option), and the selection, the name, the type and the other answers of the handler are options, see
 * [ModPlanKotlinIntroduceParameterOptions]. The final step builds the [IntroduceParameterDescriptor] of the legacy handler again on the
 * physical PSI and gives it to [createIntroduceParameterEdits], which does what the Kotlin change signature does.
 *
 * The IDE flow answers the dialog and asks the question of the legacy `checkSuperMethods`, which the handler asks after its dialog:
 * whether the first base declaration of a function that overrides one is the declaration to change. A request that does not answer the
 * dialog, such as one of LSP, is asked the expression, the declaration, the occurrences, the name with the default value and that question, see [chain]; the type and
 * the parameters to remove take the start state of the handler.
 */
@ApiStatus.Internal
class ModPlanKotlinIntroduceParameterRefactoring : ModPlanRefactoring {
    override fun id(): String = REFACTORING_ID

    override fun title(): String = RefactoringBundle.message("introduce.parameter.title")

    override fun isSupported(request: ModPlanRequest): Boolean =
        super.isSupported(request) && request.subjects().size == 1 && isSupportedTarget(request.subjects().first().element())

    /**
     * A request that does not answer the dialog of the handler, such as one of LSP, is asked the expression at the caret and the declaration
     * around it first, as the popups of the handler, see [findExpressionQuestion] and [findDeclarationQuestion]. Then the expression is
     * analyzed, as the handler analyzes it before its dialog: one that the handler refuses, such as one of the type `Unit`, is refused before
     * any further question. Then it is asked whether every occurrence is replaced (only if there are several, and not for a
     * local variable, whose declaration is removed), the name, which starts with the
     * first suggested name, with the default value, and the question of the base declarations; the other options take the start state of the dialog for these
     * answers, see [withParametersToRemove]. The IDE flow answers every option of the dialog from the descriptor of the handler, so it
     * analyzes nothing again. A selection in a default value of a parameter is refused before the declaration is asked, as the legacy cannot refactor it.
     *
     * For example, the selection `a + 1` with two occurrences, all replaced, and the name `sum`
     * (`ModPlanKotlinIntroduceParameterTest.testQuestionsStartWithTheStartStateOfTheDialog`) gives, `a` removed as the dialog starts:
     * ```
     * fun foo(a: Int) {             fun foo(sum: Int) {
     *     println(a + 1)      ->        println(sum)
     *     println(a + 1)                println(sum)
     * }                             }
     * foo(2)                        foo(2 + 1)
     * ```
     */
    override fun chain(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanFinalStep<ModPlan>> =
        chainBuilder.ask(findExpressionQuestion(chainBuilder.request)) { afterExpression ->
            val request = afterExpression.request
            val expressionError = findChosenExpressionError(request)
            when {
                expressionError != null -> afterExpression.finish(ModPlanFinalStep {
                    ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, it.subjects().first().element(), expressionError)
                })
                isSelectionInDefaultValue(request) -> afterExpression.finish(ModPlanFinalStep {
                    refused(it.subjects().first().element(), KotlinBundle.message("error.text.introduce.parameter.is.not.available.for.default.value"))
                })
                isDialogAnswered(request) -> chainParameter(afterExpression)
                else -> afterExpression.ask(findDeclarationQuestion(request), ::chainParameter)
            }
        }

    /** The chain after the expression and the declaration are known, see [chain]. */
    private fun chainParameter(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanFinalStep<ModPlan>> {
        val request = chainBuilder.request
        val values = request.optionValues()
        if (values.get(ModPlanKotlinIntroduceParameterOptions.LAMBDA)) return chainLambda(chainBuilder)
        if (isDialogAnswered(request)) {
            return chainBuilder.ask(findBaseDeclarationsQuestion(request)) { answered ->
                answered.finish(ModPlanFinalStep { buildPlan(it, ModPlanOptionValues.EMPTY) })
            }
        }
        val callable = findCallable(request)
        val expression = callable?.let { findOccurrence(it.project, values.get(ModPlanIntroduceParameterOptions.EXPRESSION)) }
        if (callable == null || expression == null) return chainBuilder.finish(ModPlanFinalStep { refused(it.subjects().first().element()) })
        val startValues = analyze(callable) {
            val handler = KotlinFirIntroduceParameterHandler()
            val introduction = handler.analyzeIntroduction(
                expression, expression, callable, handler.createExpressionTypeEvaluator(expression), handler.createNameSuggester(expression, callable),
            )
            when (introduction) {
                is Introduction.Refused -> {
                    val message = introduction.message
                    return chainBuilder.finish(ModPlanFinalStep {
                        ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, it.subjects().first().element(), message)
                    })
                }
                is Introduction.Found -> findOptionValues(introduction.descriptor, false)
            }
        } ?: return chainBuilder.finish(ModPlanFinalStep { refused(it.subjects().first().element()) })
        // The declaration of a selected variable is deleted, so "only the selected occurrence" would leave its references unresolved.
        val occurrencesChooser = if (expression is KtProperty) { null } else { createOccurrencesChooser(startValues) }
        return chainBuilder.ask(occurrencesChooser) { afterOccurrences ->
            afterOccurrences.ask(createNameForm(startValues)) { afterName ->
                afterName.ask(findBaseDeclarationsQuestion(afterName.request)) { answered ->
                    answered.finish(ModPlanFinalStep { buildPlan(it, withParametersToRemove(startValues, it.optionValues())) })
                }
            }
        }
    }

    /**
     * The chain of a lambda parameter, in the order of the legacy questions: the name (only for a request that does not answer the dialog,
     * such as one of LSP), the list of the duplicates if the selection has some, and the question of `checkSuperMethods`. The selection is
     * analyzed first, as the handler does before its dialog, see [analyzeLambdaExtraction]. The IDE
     * flow answers the dialog after the handler showed its errors, and the user went on after a non-critical one; on LSP such an error is a
     * refusal with its message, as the client cannot go on after it.
     *
     * For example, the selection `a + 1` of a request that answers only the expression, with the name `sum` and the duplicate chosen
     * (`ModPlanKotlinIntroduceParameterTest.testLambdaParameterAsksTheNameAndTheDuplicates`), asks:
     * ```
     * Form: parameterName=i
     * Form: duplicates=[x] (a + 1) (Test.kt:2)
     * ```
     */
    private fun chainLambda(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanFinalStep<ModPlan>> {
        val request = chainBuilder.request
        val values = request.optionValues()
        val isDialogAnswered = isDialogAnswered(request)
        val callable = findCallable(request)
        val range = callable?.let { parseLocation(it.project, values.get(ModPlanIntroduceParameterOptions.EXPRESSION))?.second }
        val extraction = if (callable == null || range == null) {
            LambdaExtraction.Refused(null)
        }
        else {
            analyzeLambdaExtraction(callable, range, isDialogAnswered)
        }
        val descriptor = when (extraction) {
            is LambdaExtraction.Refused -> {
                val message = extraction.message
                return chainBuilder.finish(ModPlanFinalStep {
                    val element = it.subjects().first().element()
                    if (message == null) {
                        refused(element)
                    }
                    else {
                        ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, element, message)
                    }
                })
            }
            is LambdaExtraction.Found -> extraction.descriptor
        }
        val duplicateChoices = try {
            findDuplicateChoices(descriptor)
        }
        finally {
            Disposer.dispose(descriptor.extractionData)
        }
        val suggestedName = descriptor.suggestedNames.firstOrNull() ?: ""
        val startValues = ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, suggestedName)
        return chainBuilder.ask(if (isDialogAnswered) { null } else { createNameForm(startValues) }) { afterName ->
            afterName.ask(createDuplicatesQuestion(duplicateChoices)) { afterDuplicates ->
                afterDuplicates.ask(findBaseDeclarationsQuestion(afterDuplicates.request)) { answered ->
                    answered.finish(ModPlanFinalStep { buildLambdaPlan(it, startValues) })
                }
            }
        }
    }

    /**
     * The list of the duplicates that the legacy `processDuplicates` asks about one by one after the dialog: each chosen duplicate becomes a
     * call of the parameter; all start chosen, as the legacy replaces them all in a unit test. Null if the selection has no duplicates, as
     * then nothing is asked.
     */
    private fun createDuplicatesQuestion(duplicateChoices: List<ModPlanQuestion.Choice>): ModPlanQuestion.Form? {
        if (duplicateChoices.isEmpty()) return null
        val option = ModPlanKotlinIntroduceParameterOptions.DUPLICATES
        val selector = OptPane.multiSelector(option.id, duplicateChoices, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
        return ModPlanQuestion.Form(
            OptPane.pane(OptPane.group(option.description.get(), selector)), listOf(option),
            ModPlanQuestion.Storage.chooseAll(option, duplicateChoices.map { it.key }),
        )
    }

    /** The checkbox "Replace all occurrences" of the dialog, which starts checked; null if there is one occurrence, as the dialog has no checkbox then. */
    private fun createOccurrencesChooser(startValues: ModPlanOptionValues): ModPlanQuestion.Chooser<String>? {
        val allOccurrences = startValues.get(ModPlanKotlinIntroduceParameterOptions.OCCURRENCES)
        val occurrenceCount = allOccurrences.lines().size
        if (occurrenceCount < 2) return null
        return ModPlanQuestion.Chooser(
            ModPlanKotlinIntroduceParameterOptions.OCCURRENCES,
            KotlinK2RefactoringsBundle.message("introduce.parameter.modplan.question.occurrences", occurrenceCount),
            listOf(
                ModPlanQuestion.Chooser.Answer(allOccurrences, KotlinK2RefactoringsBundle.message("introduce.parameter.modplan.answer.all.occurrences", occurrenceCount)),
                ModPlanQuestion.Chooser.Answer(startValues.get(ModPlanIntroduceParameterOptions.EXPRESSION),
                                               KotlinK2RefactoringsBundle.message("introduce.parameter.modplan.answer.selected.occurrence")),
            ),
        )
    }

    /**
     * The field of the name and the checkbox of the default value of the dialog, which start with [startValues] and remember nothing
     * between runs.
     */
    private fun createNameForm(startValues: ModPlanOptionValues): ModPlanQuestion.Form {
        val options = listOf(ModPlanIntroduceParameterOptions.PARAMETER_NAME, ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE)
        return ModPlanQuestion.Form.of(options, object : ModPlanQuestion.Storage {
            override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = withMissing(optionValues, startValues, options)

            override fun store(answers: ModPlanOptionValues) {
            }
        })
    }

    /**
     * The question of the popup of `checkSuperMethods`, which lists the base declarations, in plain text; the answer yes changes the first
     * of them, as the legacy refactoring does.
     *
     * For example, `A.f` that overrides `I.f` (`ModPlanKotlinIntroduceParameterTest.testOverridingFunctionAsksAboutTheBaseDeclarations`):
     * ```
     * function A.f(Int) overrides function I.f(Int). Introduce the parameter in the base declaration?
     *   Introduce the parameter in function I.f(Int)
     *   Introduce the parameter only in function A.f(Int)
     * ```
     * The answer yes gives (`testBaseDeclarationsAreChangedByDefault`):
     * ```
     * interface I { fun f(a: Int) }                         interface I { fun f(a: Int, i: Int) }
     * override fun f(a: Int) { val p = 42 }         ->      override fun f(a: Int, i: Int) { val p = i }
     * a.f(1)                                                a.f(1, 42)
     * ```
     *
     * @return null if the function overrides nothing
     */
    private fun findBaseDeclarationsQuestion(request: ModPlanRequest): ModPlanQuestion? {
        val callable = findCallable(request) as? KtNamedFunction ?: return null
        val baseDeclarations = overriddenDeclarations(callable, emptyList())
        if (baseDeclarations.isEmpty()) return null
        val callableDescription = describe(callable)
        return ModPlanQuestion.Chooser.yesNo(
            ModPlanKotlinIntroduceParameterOptions.REFACTOR_BASE_DECLARATIONS,
            KotlinK2RefactoringsBundle.message(
                "introduce.parameter.modplan.question.base.declarations", callableDescription, baseDeclarations.joinToString { describe(it) },
            ),
            KotlinK2RefactoringsBundle.message("introduce.parameter.modplan.answer.base.declaration", describe(baseDeclarations.first())),
            KotlinK2RefactoringsBundle.message("introduce.parameter.modplan.answer.this.declaration", callableDescription),
        )
    }

    /** @return the description of [declaration] in the popup of `checkSuperMethods`, without its HTML, such as `function Base.foo(Int)` */
    private fun describe(declaration: PsiElement): String =
        StringUtil.removeHtmlTags(ElementDescriptionUtil.getElementDescription(declaration, RefactoringDescriptionLocation.WITH_PARENT))

    /** @param startValues the values of the options of the dialog that the request does not answer */
    private fun buildPlan(request: ModPlanRequest, startValues: ModPlanOptionValues): ModPlan {
        val callable = findCallable(request) ?: return refused(null)
        val values = withMissing(request.optionValues(), startValues, DIALOG_OPTIONS)
        val name = findParameterName(values) ?: return refusedName(callable)
        val descriptor = createDescriptor(callable, values, name) ?: return refused(callable)
        return createPlan(request.searchScope().get(), descriptor, values.get(ModPlanKotlinIntroduceParameterOptions.REFACTOR_BASE_DECLARATIONS), null)
    }

    /**
     * The plan of a lambda parameter: the extraction runs again, as the dialog of the handler generates the function of the lambda only
     * after its answers, and gives the type, the lambda and the calls that replace the selection and the duplicates.
     *
     * @param startValues the name that the dialog starts with, if the request does not answer it
     */
    private fun buildLambdaPlan(request: ModPlanRequest, startValues: ModPlanOptionValues): ModPlan {
        val callable = findCallable(request) ?: return refused(null)
        val values = withMissing(request.optionValues(), startValues, LAMBDA_DIALOG_OPTIONS)
        val (file, range) = parseLocation(callable.project, values.get(ModPlanIntroduceParameterOptions.EXPRESSION)) ?: return refused(callable)
        // The chain refused a non-critical error of the analysis already, unless the user went on after it in the IDE.
        val name = findParameterName(values) ?: return refusedName(callable)
        val extraction = analyzeLambdaExtraction(callable, range, true) as? LambdaExtraction.Found ?: return refused(callable)
        val duplicateKeys = values.chosenKeys(ModPlanKotlinIntroduceParameterOptions.DUPLICATES)
        val lambda = try {
            createLambdaParameter(extraction.descriptor, name, duplicateKeys)
        }
        finally {
            Disposer.dispose(extraction.descriptor.extractionData)
        }
        if (lambda == null) return refused(callable)
        val occurrences = lambda.occurrenceCalls.map { (occurrenceRange, _) -> findOccurrenceAt(file, occurrenceRange)?.toRange() ?: return refused(callable) }
        val descriptor = IntroduceParameterDescriptor(
            originalRange = occurrences.first(),
            callable = callable,
            callableDescriptor = callable,
            newParameterName = name,
            newParameterTypeText = lambda.typeText,
            argumentValue = KtPsiFactory(callable.project).createExpression(lambda.lambdaText),
            withDefaultValue = values.get(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE),
            parametersUsages = MultiMap.empty(),
            occurrencesToReplace = occurrences,
            parametersToRemove = emptyList(),
        )
        return createPlan(
            request.searchScope().get(), descriptor, values.get(ModPlanKotlinIntroduceParameterOptions.REFACTOR_BASE_DECLARATIONS),
            lambda.occurrenceCalls.map { it.second },
        )
    }

    /** @param lambdaCalls the calls of a lambda parameter that replace the occurrences, see [createIntroduceParameterEdits] */
    private fun createPlan(
        searchScope: SearchScope,
        descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
        refactorBaseDeclarations: Boolean,
        lambdaCalls: List<String>?,
    ): ModPlan {
        val callable = descriptor.callable
        val target = findTargetDeclaration(callable, refactorBaseDeclarations)
        // As the legacy, a base declaration that cannot be changed, such as a method of a library, refuses with its message.
        if (!target.canRefactorElement()) {
            return ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, callable, createCannotModifyMessage(target))
        }
        val (edits, conflicts) = createIntroduceParameterEdits(descriptor, target, searchScope, lambdaCalls) ?: return refused(callable)
        return ModPlan.createPlan(
            edits, conflicts, INTRODUCE_PARAMETER, REFACTORING_ID, callable, false, emptyList(), createWriteEvent(target),
        )
    }

    /**
     * What the legacy change signature tells the listeners (`ChangeSignatureProcessorBase.getBeforeData` and `getAfterData`): the declaration
     * whose signature changes before and after the write, the primary constructor of a class, and the default values of the new parameters
     * of the change, which a Java base declaration has (an empty text) and the Kotlin change does not.
     */
    private fun createWriteEvent(target: PsiElement): Supplier<ModPlanRefactoring.WriteEvent> {
        val method = (target as? KtClass)?.primaryConstructor ?: target
        val methodPointer = SmartPointerManager.createPointer(method)
        // The default value of a new Java parameter, as `ParameterInfoImpl.create(-1)` has it.
        val defaultValue = if (target is PsiMethod) { "" } else { null }
        return Supplier {
            val beforeData = RefactoringEventData()
            methodPointer.element?.let { beforeData.addElement(it) }
            defaultValue?.let { beforeData.addStringProperties(it) }
            ModPlanRefactoring.WriteEvent(beforeData, emptyList()) {
                RefactoringEventData().also { afterData -> methodPointer.element?.let { afterData.addElement(it) } }
            }
        }
    }

    /**
     * The refusal of what the engine does not support yet, so that the IDE runs the legacy refactoring; LSP shows [message], by default
     * "Introduce Parameter is not supported in current context".
     */
    private fun refused(element: PsiElement?, message: @DialogMessage String = RefactoringBundle.message("is.not.supported.in.the.current.context", INTRODUCE_PARAMETER)): ModPlan =
        ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, element, message)

    /** The refusal of a name that is no identifier even in backticks, such as an empty one, with the error of the dialog. */
    private fun refusedName(element: PsiElement): ModPlan =
        ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, element, KotlinBundle.message("error.text.invalid.parameter.name"))

    /**
     * The descriptor that the handler builds for the same answers, on the physical PSI: the places of the options are found again, the
     * parameters that the function uses in the value are searched again.
     */
    private fun createDescriptor(callable: KtNamedDeclaration, values: ModPlanOptionValues, name: String): IntroduceParameterDescriptor<KtNamedDeclaration>? {
        val project = callable.project
        val expression = findOccurrence(project, values.get(ModPlanIntroduceParameterOptions.EXPRESSION)) ?: return null
        val occurrences = values.get(ModPlanKotlinIntroduceParameterOptions.OCCURRENCES).lines().filter { it.isNotEmpty() }
            .map { findOccurrence(project, it)?.toRange() ?: return null }
        val removableParameters = findRemovableParameters(callable)
        val parametersToRemove = values.chosenKeys(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE).map { removableParameters[it] ?: return null }
        val parametersUsages = analyze(callable) { with(KotlinFirIntroduceParameterHandler()) { findInternalUsagesOfParametersAndReceiver(callable) } }
        val descriptor = IntroduceParameterDescriptor(
            originalRange = expression.toRange(),
            callable = callable,
            callableDescriptor = callable,
            newParameterName = name,
            newParameterTypeText = values.get(ModPlanIntroduceParameterOptions.PARAMETER_TYPE),
            argumentValue = if (values.get(ModPlanKotlinIntroduceParameterOptions.PASS_ARGUMENT)) { expression } else { null },
            withDefaultValue = values.get(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE),
            parametersUsages = parametersUsages,
            occurrencesToReplace = occurrences,
            parametersToRemove = parametersToRemove,
        )
        val valVar = values.get(ModPlanKotlinIntroduceParameterOptions.VAL_VAR)
        KotlinValVar.entries.find { it.keywordName == valVar }?.let { descriptor.valVar = it }
        return descriptor
    }

    companion object {
        private const val REFACTORING_ID = "refactoring.introduceParameter"

        /** The options that the dialog of the handler answers. */
        private val DIALOG_OPTIONS: List<ModPlanOption<*>> = listOf(
            ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE,
            ModPlanKotlinIntroduceParameterOptions.OCCURRENCES,
            ModPlanIntroduceParameterOptions.PARAMETER_NAME,
            ModPlanIntroduceParameterOptions.PARAMETER_TYPE,
            ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE,
        )

        /** The options that the dialog of the lambda handler answers: its type and its occurrences come from the extraction. */
        private val LAMBDA_DIALOG_OPTIONS: List<ModPlanOption<*>> = listOf(
            ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE,
            ModPlanIntroduceParameterOptions.PARAMETER_NAME,
        )

        /** Whether [request] answers the dialog of the handler, as the one of the IDE flow does; one of LSP does not. */
        private fun isDialogAnswered(request: ModPlanRequest): Boolean {
            val values = request.optionValues()
            val dialogOptions = if (values.get(ModPlanKotlinIntroduceParameterOptions.LAMBDA)) { LAMBDA_DIALOG_OPTIONS } else { DIALOG_OPTIONS }
            return dialogOptions.all { values.has(it) }
        }

        /**
         * [startValues] with the parameters to remove of the dialog for [answers]: none if the parameter gets a default value or one
         * occurrence is replaced, as the dialog disables and clears the checkboxes then.
         *
         * For example, the answer to replace only the selected one of two occurrences of `a + 1` leaves `a`
         * (`ModPlanKotlinIntroduceParameterTest.testSelectedOccurrenceOnlyKeepsTheParameters`):
         * ```
         * fun foo(a: Int) {             fun foo(a: Int, sum: Int) {
         *     println(a + 1)      ->        println(sum)
         *     println(a + 1)                println(a + 1)
         * }                             }
         * foo(2)                        foo(2, 2 + 1)
         * ```
         */
        private fun withParametersToRemove(startValues: ModPlanOptionValues, answers: ModPlanOptionValues): ModPlanOptionValues {
            val occurrences = ModPlanKotlinIntroduceParameterOptions.OCCURRENCES
            val replacesAll = !answers.has(occurrences) || answers.get(occurrences) == startValues.get(occurrences)
            if (replacesAll && !answers.get(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE)) return startValues
            return startValues.with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, "")
        }

        /** [values] with the value of [startValues] for each of [options] that [values] do not answer */
        private fun withMissing(values: ModPlanOptionValues, startValues: ModPlanOptionValues, options: List<ModPlanOption<*>>): ModPlanOptionValues =
            options.fold(values) { result, option -> if (values.has(option) || !startValues.has(option)) { result } else { withValue(result, startValues, option) } }

        private fun <T : Any> withValue(values: ModPlanOptionValues, startValues: ModPlanOptionValues, option: ModPlanOption<T>): ModPlanOptionValues =
            values.with(option, startValues.get(option))
    }
}

/**
 * Runs [ModPlanKotlinIntroduceParameterRefactoring] where the handler performs the refactoring, after the dialog or the inplace template
 * answered, if the registry key [REGISTRY_KEY] is on, as `ModPlanIntroduceParameterFlow` does for Java. The legacy refactoring runs if
 * the answers are not supported or the engine refuses, see [run].
 */
@ApiStatus.Internal
object ModPlanKotlinIntroduceParameterFlow {
    private const val REGISTRY_KEY = "refactoring.introduceParameter.modPlan"

    @Volatile
    private var legacyRunsInTests: AtomicBoolean? = null

    /**
     * A test that runs the data of a legacy test on the ModPlan engine learns from the result whether the legacy refactoring ran instead,
     * as it does for what the engine does not support. The legacy refactoring does run, as a failure here would be taken for a conflict of
     * the data of the test.
     *
     * @return whether the legacy refactoring ran since this call
     */
    @TestOnly
    fun watchLegacyInTests(disposable: Disposable): AtomicBoolean {
        val legacyRuns = AtomicBoolean()
        legacyRunsInTests = legacyRuns
        Disposer.register(disposable) { legacyRunsInTests = null }
        return legacyRuns
    }

    /**
     * Runs the engine for the answers of [descriptor]. For a lambda parameter, where the dialog of the lambda handler generates the
     * function of the lambda, [lambdaExtractionDescriptor] is the analysis of the dialog; the engine asks what the legacy asks after it,
     * the duplicates and the question of `checkSuperMethods`. In a unit test every duplicate is replaced, as the legacy question answers
     * itself there.
     *
     * @return true if the engine handled the refactoring, also if the user cancelled it; false if the legacy refactoring has to run
     */
    fun run(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>, lambdaExtractionDescriptor: ExtractableCodeDescriptor? = null): Boolean {
        if (!Registry.`is`(REGISTRY_KEY)) return false
        val request = runReadActionBlocking { createRequest(descriptor, lambdaExtractionDescriptor) }
        val result = if (request == null) null else KotlinIntroduceParameterFlow().run(request, !isUnitTestMode()) {}
        if (result == null || result == ModPlanFlow.Result.LEGACY) {
            legacyRunsInTests?.set(true)
            return false
        }
        return true
    }

    /**
     * @return the request for the answers of [descriptor]; null if the engine does not support them: a target that is not a function, a
     * secondary constructor or a class, a value that is neither the selection nor absent (`addParameter` passes none), an occurrence that
     * is not a plain expression or a part of a string template
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun createRequest(
        descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
        lambdaExtractionDescriptor: ExtractableCodeDescriptor?,
    ): ModPlanRequest? {
        val callable = descriptor.callable.takeIf { isSupportedTarget(it) } ?: return null
        val values = findOptionValues(descriptor, lambdaExtractionDescriptor != null) ?: return null
        val answeredValues = if (lambdaExtractionDescriptor != null && isUnitTestMode()) {
            // The dialog runs the flow on the EDT; the duplicates of its analysis are searched when they are read first.
            val keys = allowAnalysisOnEdt { findDuplicateChoices(lambdaExtractionDescriptor) }.map { it.key }
            values.withChosenKeys(ModPlanKotlinIntroduceParameterOptions.DUPLICATES, keys, keys)
        }
        else {
            values
        }
        return ModPlanRequest(callable.project, listOf(SymbolPointer.of(callable)), answeredValues)
    }
}

/**
 * The IDE flow of [ModPlanKotlinIntroduceParameterRefactoring], which shows a refusal as the legacy handler does: "Refactoring cannot be
 * performed" and the message, such as "Cannot modify 'run() of interface java.lang.Runnable' declaration from 'Runnable.class' file".
 */
private class KotlinIntroduceParameterFlow : ModPlanFlow(ModPlanKotlinIntroduceParameterRefactoring()) {
    override fun showRefusal(ui: ModPlanFlowUi, project: Project, message: @DialogMessage String?) {
        val text = RefactoringBundle.message("refactoring.cannot.be.performed") + if (message == null) { "" } else { "\n" + message }
        CommonRefactoringUtil.showErrorHint(project, null, text, CommonBundle.getErrorTitle(), INTRODUCE_PARAMETER)
    }
}

/**
 * @param isLambda whether [descriptor] is that of the dialog of the lambda handler, whose value is a placeholder until the extraction
 * @return the option values of the answers of [descriptor]; null if the engine does not support them, see `createRequest`
 */
private fun findOptionValues(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>, isLambda: Boolean): ModPlanOptionValues? {
    val callable = descriptor.callable
    val expression = descriptor.originalRange.elements.singleOrNull() as? KtExpression ?: return null
    if (!isLambda && descriptor.argumentValue != null && descriptor.argumentValue != expression) return null
    val project = callable.project
    val occurrences = descriptor.occurrencesToReplace.map { it.elements.singleOrNull() as? KtExpression ?: return null }
    val locations = (listOf(expression) + occurrences).map { occurrence ->
        locateOccurrence(occurrence)?.takeIf { isLocated(project, it, occurrence) } ?: return null
    }
    val keysByParameter = findRemovableParameters(callable).entries.associate { [key, parameter] -> parameter to key }
    val parameterKeysToRemove = (if (descriptor.withDefaultValue) emptyList() else descriptor.parametersToRemove).map { keysByParameter[it] ?: return null }
    return ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceParameterOptions.EXPRESSION, locations.first())
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, descriptor.newParameterName)
        .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, descriptor.newParameterTypeText)
        .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE, parameterKeysToRemove.joinToString("\n"))
        .with(ModPlanKotlinIntroduceParameterOptions.PASS_ARGUMENT, isLambda || descriptor.argumentValue != null)
        .with(ModPlanKotlinIntroduceParameterOptions.VAL_VAR, descriptor.valVar.keywordName)
        .with(ModPlanKotlinIntroduceParameterOptions.WITH_DEFAULT_VALUE, descriptor.withDefaultValue)
        .with(ModPlanKotlinIntroduceParameterOptions.OCCURRENCES, locations.drop(1).joinToString("\n"))
        .with(ModPlanKotlinIntroduceParameterOptions.LAMBDA, isLambda)
}

/**
 * The parameters of [callable] that the dialog can remove, by their keys in [ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE]: the
 * value parameters by their index, the extension receiver as `receiver` and the context parameters as `context` with their index.
 */
private fun findRemovableParameters(callable: KtNamedDeclaration): Map<String, KtElement> {
    val removableParameters = LinkedHashMap<String, KtElement>()
    findParameters(callable).forEachIndexed { index, parameter -> removableParameters[index.toString()] = parameter }
    (callable as? KtCallableDeclaration)?.receiverTypeReference?.let { removableParameters["receiver"] = it }
    callable.modifierList?.contextParameterList?.contextParameters.orEmpty().forEachIndexed { index, parameter ->
        removableParameters["context$index"] = parameter
    }
    return removableParameters
}

/**
 * The name of [ModPlanIntroduceParameterOptions.PARAMETER_NAME] in backticks if it needs them, as the dialog takes it; null if it is no
 * identifier even so, such as an empty name.
 */
private fun findParameterName(values: ModPlanOptionValues): String? =
    values.get(ModPlanIntroduceParameterOptions.PARAMETER_NAME).quoteIfNeeded().takeIf { it.isIdentifier() }

/**
 * Whether the selection of [request] is in a default value of a parameter and the calls get a value, which the legacy cannot refactor: its
 * change signature fails on the argument of a call. "Create parameter from usage" passes no value, and the parameter goes before the one
 * of the default value then.
 */
private fun isSelectionInDefaultValue(request: ModPlanRequest): Boolean {
    val values = request.optionValues()
    if (!values.get(ModPlanKotlinIntroduceParameterOptions.PASS_ARGUMENT)) return false
    val expression = findOccurrence(request.project(), values.get(ModPlanIntroduceParameterOptions.EXPRESSION)) ?: return false
    return expression.substringContextOrThis.parentOfType<KtParameter>() != null
}

/**
 * The location of [occurrence] for [findOccurrence]: of a physical expression, or of the selected part of the string template for an
 * expression that the handler made of the part; null for another expression that is in no file.
 */
internal fun locateOccurrence(occurrence: KtExpression): String? {
    val substringInfo = occurrence.extractableSubstringInfo
    if (substringInfo == null) {
        return if (occurrence.isPhysical) { ModPlanIntroduceParameterOptions.locationOf(occurrence) } else { null }
    }
    val range = substringInfo.contentRange
    return "${substringInfo.template.containingFile.virtualFile.url}:${range.startOffset}:${range.length}"
}

/**
 * Whether [findOccurrence] finds [occurrence] at [location]. A part of a string template is made again of the template entries at the
 * offsets, which needs `analyze`, so here it is only checked that no expression is at the location.
 */
internal fun isLocated(project: Project, location: String, occurrence: KtExpression): Boolean {
    val (file, range) = parseLocation(project, location) ?: return false
    val expression = PsiTreeUtil.findElementOfClassAtRange(file, range.startOffset, range.endOffset, KtExpression::class.java)
    return if (occurrence.extractableSubstringInfo == null) { expression == occurrence } else { expression == null }
}

/**
 * @return the expression at [location], in the format of [ModPlanIntroduceParameterOptions.locationOf]; if no expression is there, the
 * selected part of a string template, as an expression made of the part, which the handler makes of the selection, so that its text is
 * the value of the parameter.
 *
 * For example, the location of `cd` gives the expression `"cd"`, the value of the parameter (test `singleEntrySubstring`), and the
 * location of `true` gives `true` (test `extractTrue`):
 * ```
 * "ab<selection>cd</selection>ef"     ->   "cd"
 * "ab<selection>true</selection>def"  ->   true
 * ```
 */
internal fun findOccurrence(project: Project, location: String): KtExpression? {
    val (file, range) = parseLocation(project, location) ?: return null
    return findOccurrenceAt(file, range)
}

/** @return the expression at [range] of [file], or the part of a string template there, see [findOccurrence] */
internal fun findOccurrenceAt(file: KtFile, range: TextRange): KtExpression? =
    PsiTreeUtil.findElementOfClassAtRange(file, range.startOffset, range.endOffset, KtExpression::class.java)
    ?: findStringTemplateFragment(file, range.startOffset, range.endOffset, ElementKind.EXPRESSION)

/** @return the file and the range of [location], in the format of [ModPlanIntroduceParameterOptions.locationOf] */
internal fun parseLocation(project: Project, location: String): Pair<KtFile, TextRange>? {
    val lengthSeparator = location.lastIndexOf(':')
    val offsetSeparator = location.lastIndexOf(':', lengthSeparator - 1)
    if (offsetSeparator < 0) return null
    val file = VirtualFileManager.getInstance().findFileByUrl(location.substring(0, offsetSeparator)) ?: return null
    val psiFile = PsiManager.getInstance(project).findFile(file) as? KtFile ?: return null
    val offset = location.substring(offsetSeparator + 1, lengthSeparator).toIntOrNull() ?: return null
    val length = location.substring(lengthSeparator + 1).toIntOrNull() ?: return null
    return psiFile to TextRange.from(offset, length)
}

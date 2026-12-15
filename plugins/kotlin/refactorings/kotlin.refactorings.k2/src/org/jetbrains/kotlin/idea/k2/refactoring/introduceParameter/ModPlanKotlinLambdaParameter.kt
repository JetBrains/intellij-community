// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.refactoring.modplan.ModPlanQuestion
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.base.psi.unifier.toRange
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionData
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionDataAnalyzer
import org.jetbrains.kotlin.idea.refactoring.introduce.extractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.AnalysisResult
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ControlFlow
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.DuplicateInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionTarget
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.OutputValue
import org.jetbrains.kotlin.idea.refactoring.introduce.substringContextOrThis
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded

/** The result of [analyzeLambdaExtraction]. */
internal sealed interface LambdaExtraction {
    /** The handler refuses the selection with [message], or the engine does not support it if [message] is null. */
    class Refused(val message: @Nls String?) : LambdaExtraction

    /**
     * The descriptor that the handler gives to its dialog. Its analysis marks the PSI that it reads; the caller removes the marks with
     * `descriptor.extractionData.dispose()` when it does not need the descriptor any more.
     */
    class Found(val descriptor: ExtractableCodeDescriptor) : LambdaExtraction
}

/**
 * The parameter that [createLambdaParameter] gives: its type, the lambda that the calls pass, and the calls of the parameter that replace
 * the selection and the duplicates, each with the range of the occurrence in the file, the selection first.
 */
internal class LambdaParameter(val typeText: String, val lambdaText: String, val occurrenceCalls: List<Pair<TextRange, String>>)

/**
 * Analyzes the selection at [range] of the file of [callable] for a lambda parameter of [callable], as `KotlinFirIntroduceLambdaParameterHandler`
 * does before its dialog. It runs on the physical file: the analysis of the extraction makes copies of the code itself, which cannot be
 * analyzed in a copy of the file.
 *
 * For example, the selection `add` of `a add b` is refused with the message of the handler "Expression has no type"
 * (`ModPlanKotlinIntroduceParameterTest.testLambdaParameterOfOperationReferenceIsRefusedBeforeAnyQuestion`):
 * ```
 * fun f(a: Int, b: Int) = a <selection>add</selection> b
 * ```
 *
 * @param acceptsNonCriticalErrors whether the user went on after a non-critical error of the analysis, as the handler lets the user do in
 * its balloon; otherwise such an error refuses, as on LSP
 */
internal fun analyzeLambdaExtraction(callable: KtNamedDeclaration, range: TextRange, acceptsNonCriticalErrors: Boolean): LambdaExtraction {
    val expression = findOccurrenceAt(callable.containingKtFile, range) ?: return LambdaExtraction.Refused(null)
    // An operation reference such as `add` of `a add b` has no type: the legacy lambda handler ends with this message too.
    if (expression is KtOperationReferenceExpression) return LambdaExtraction.Refused(KotlinBundle.message("error.text.expression.has.no.type"))
    val duplicateContainer = findDuplicateContainer(callable) ?: return LambdaExtraction.Refused(null)
    val extractionData = ExtractionData(callable.containingKtFile, expression.toRange(), callable, duplicateContainer, ExtractionOptions.DEFAULT)
    var extraction: LambdaExtraction? = null
    try {
        val analysisResult = ExtractionDataAnalyzer(extractionData).performAnalysis()
        val descriptor = analysisResult.descriptor as? ExtractableCodeDescriptor
        // The messages of the handler, joined by line breaks as it joins them.
        @Suppress("HardCodedStringLiteral")
        val analysisMessage: @Nls String = analysisResult.messages.joinToString("\n") { it.renderMessage() }
        val isAccepted = analysisResult.status == AnalysisResult.Status.SUCCESS ||
                         analysisResult.status == AnalysisResult.Status.NON_CRITICAL_ERROR && acceptsNonCriticalErrors
        extraction = when {
            !isAccepted -> LambdaExtraction.Refused(analysisMessage)
            descriptor == null -> LambdaExtraction.Refused(null)
            !ExtractionTarget.FAKE_LAMBDALIKE_FUNCTION.isAvailable(descriptor) || !isSupportedControlFlow(descriptor.controlFlow) ->
                LambdaExtraction.Refused(KotlinBundle.message("error.text.can.t.introduce.lambda.parameter.for.this.expression"))
            else -> LambdaExtraction.Found(descriptor)
        }
        return extraction
    }
    finally {
        // The caller disposes a found extraction; a refusal or a cancellation leaves no mark on the PSI.
        if (extraction !is LambdaExtraction.Found) Disposer.dispose(extractionData)
    }
}

/**
 * The choices of the duplicates of the selection that [createLambdaParameter] replaces, in the order of the file: the key is the location
 * of the duplicate in the format of `EXPRESSION`, the text is the duplicate, the secondary text its file and line.
 *
 * For example, the selection `a + 1` in `Test.kt` gives the choice `(a + 1)` with `Test.kt:2`
 * (`ModPlanKotlinIntroduceParameterTest.testLambdaParameterAsksTheDialogAndTheDuplicates`):
 * ```
 * fun foo(a: Int, s: String): Int {
 *     val t = (a + 1) * 2
 *     return <selection>a + 1</selection> - t
 * }
 * ```
 */
internal fun findDuplicateChoices(descriptor: ExtractableCodeDescriptor): List<ModPlanQuestion.Choice> =
    findReplaceableDuplicates(descriptor).map { (key, duplicate) ->
        val element = duplicate.range.elements.single()
        val physicalElement = element.substringContextOrThis
        val file = physicalElement.containingFile
        val line = PsiDocumentManager.getInstance(file.project).getDocument(file)?.getLineNumber(physicalElement.textRange.startOffset) ?: 0
        val text = StringUtil.shortenTextWithEllipsis(StringUtil.collapseWhiteSpace(element.text), 60, 0)
        ModPlanQuestion.Choice(key, text, "${file.name}:${line + 1}")
    }

/**
 * The lambda parameter [name] of [descriptor] of [analyzeLambdaExtraction], with the duplicates of the selection whose keys of
 * [findDuplicateChoices] are in [duplicateKeys], as the dialog of the handler makes it with [generateLambdaFunction], [createFunctionalType]
 * and [createLambdaForArgument]. The function is generated in no file, and the selection is not replaced, so nothing is written. Each
 * occurrence gets the call that `makeCall` of the extraction writes for it.
 *
 * For example, the selection `a + 1` with the name `sum` and the duplicate chosen gives the type `(Int) -> Int`, the lambda
 * `{ a -> a + 1 }`, and the call `sum(a)` at the selection and at the duplicate `(a + 1)`, which the plan writes so
 * (`ModPlanKotlinIntroduceParameterTest.testLambdaParameterAsksTheDialogAndTheDuplicates`):
 * ```
 * fun foo(a: Int, s: String): Int {          fun foo(a: Int, s: String, sum: (Int) -> Int): Int {
 *     val t = (a + 1) * 2              ->        val t = sum(a) * 2
 *     return a + 1 - t                           return sum(a) - t
 * }                                          }
 * foo(1, "2")                                foo(1, "2") { a -> a + 1 }
 * ```
 *
 * @return null if the selection is not one element or the function cannot be generated
 */
internal fun createLambdaParameter(descriptor: ExtractableCodeDescriptor, name: String, duplicateKeys: Set<String>): LambdaParameter? {
    val selection = descriptor.extractionData.originalElements.singleOrNull() ?: return null
    val selectionArguments = descriptor.parameters.filter { !it.contextParameter }.map { it.argumentText }
    val duplicates = findReplaceableDuplicates(descriptor).filter { (key, _) -> key in duplicateKeys }.map { it.second }
    val occurrences = listOf(Triple(selection, descriptor.controlFlow, selectionArguments)) +
                      duplicates.map { Triple(it.range.elements.single(), it.controlFlow, it.arguments) }
    val function = generateLambdaFunction(descriptor, name, false).declaration as? KtFunction ?: return null
    val callee = function.name?.quoteIfNeeded() ?: return null
    val occurrenceCalls = occurrences.map { (element, controlFlow, arguments) ->
        val range = (element as? KtExpression)?.extractableSubstringInfo?.contentRange ?: element.textRange
        range to (findCallText(controlFlow, "$callee(${arguments.joinToString(", ")})") ?: return null)
    }
    return LambdaParameter(createFunctionalType(function, descriptor), createLambdaForArgument(function).text, occurrenceCalls)
}

/**
 * The duplicates of [descriptor] that become a call of the parameter as the selection does, each with its key of [findDuplicateChoices]:
 * one expression, not an operation reference, whose control flow [isSupportedControlFlow] accepts. A duplicate has the control flow of the selection, which the handler
 * checked, so this leaves nothing out in practice.
 */
private fun findReplaceableDuplicates(descriptor: ExtractableCodeDescriptor): List<Pair<String, DuplicateInfo<KaType>>> =
    descriptor.duplicates.mapNotNull { duplicate ->
        val expression = duplicate.range.elements.singleOrNull() as? KtExpression ?: return@mapNotNull null
        if (expression is KtOperationReferenceExpression || !isSupportedControlFlow(duplicate.controlFlow)) return@mapNotNull null
        val key = locateOccurrence(expression) ?: return@mapNotNull null
        key to duplicate
    }

/**
 * Whether the occurrence of [controlFlow] has its value as the only result, or none, so that its call replaces it, as `makeCall` writes it
 * for such an occurrence. The handler accepts nothing else for the selection (`ExtractionTarget.FAKE_LAMBDALIKE_FUNCTION`) but a declaration
 * that the code after it uses, such as `val t = a + 1`, whose function the legacy dialog cannot make a lambda of: it fails on the two
 * statements of the function.
 */
private fun isSupportedControlFlow(controlFlow: ControlFlow<KaType>): Boolean = findCallText(controlFlow, "") != null

/**
 * The text that replaces an occurrence with [callText], as `makeCall` of the extraction writes it for an occurrence whose only result is
 * its value, or that has none.
 *
 * @return null for another result, such as a variable that the occurrence changes
 */
private fun findCallText(controlFlow: ControlFlow<KaType>, callText: String): String? {
    if (controlFlow.declarationsToCopy.isNotEmpty()) return null
    val value = controlFlow.outputValues.singleOrNull() ?: return callText.takeIf { controlFlow.outputValues.isEmpty() }
    if (value !is OutputValue.ExpressionValue || value.callSiteReturn || value != controlFlow.defaultOutputValue) return null
    return controlFlow.outputValueBoxer.getUnboxingExpressions(callText)[value]
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.model.SymbolPointer
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRequest
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.utils.getExpressionShortText
import org.jetbrains.kotlin.idea.refactoring.chooseContainer.popupPresentationProvider
import org.jetbrains.kotlin.idea.refactoring.findElementsToExtract
import org.jetbrains.kotlin.idea.refactoring.findSingleElementToExtract
import org.jetbrains.kotlin.idea.refactoring.getSmartSelectSuggestions
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.findParameterContainers
import org.jetbrains.kotlin.idea.refactoring.introduce.substringContextOrThis
import org.jetbrains.kotlin.idea.refactoring.introduce.validateExpressionElements
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * The request of Introduce Parameter for a client without the handler, such as LSP: the expression of [selection], as
 * [KotlinFirIntroduceParameterHandler] takes it from the selection of an editor and checks it. Without a selection, it is the only
 * expression at [offset], or the refactoring asks which one, see [findExpressionQuestion]. The refactoring asks the rest too, such as the
 * declaration to add the parameter to, see [findDeclarationQuestion].
 *
 * @param isLambda whether the parameter is a lambda, see [ModPlanKotlinIntroduceParameterOptions.LAMBDA]
 * @return null if the handler does not accept the selection or the only expression at [offset], or the engine supports no declaration
 * around it; for a lambda parameter, also if the declaration has no body
 */
@ApiStatus.Internal
fun createIntroduceParameterRequest(file: KtFile, selection: TextRange, offset: Int, isLambda: Boolean): ModPlanRequest? {
    val elementAtCaret = file.findElementAt(offset) ?: return null
    if (elementAtCaret.getNonStrictParentOfType<KtAnnotationEntry>() != null || elementAtCaret.getNonStrictParentOfType<KtParameter>() != null) {
        return null
    }
    val values = ModPlanOptionValues.EMPTY.with(ModPlanKotlinIntroduceParameterOptions.LAMBDA, isLambda)
    if (selection.isEmpty && findCaretExpressions(file, offset).size > 1) {
        val declaration = elementAtCaret.parents.firstOrNull { isSupportedTarget(it) } ?: return null
        val caret = ModPlanIntroduceParameterOptions.locationOf(file, TextRange(offset, offset))
        return ModPlanRequest(file.project, listOf(SymbolPointer.of(declaration)), values.with(ModPlanIntroduceParameterOptions.CARET, caret))
    }
    val elementKinds = listOf(ElementKind.EXPRESSION)
    val elements = findSingleElementToExtract(file, selection, elementKinds)?.let { listOf(it) }
                   ?: findElementsToExtract(file, selection, elementKinds)
    val expression = ((elements.singleOrNull() as? KtBlockExpression)?.statements ?: elements).singleOrNull() as? KtExpression ?: return null
    if (findExpressionError(expression) != null) return null
    val declaration = findDeclarations(expression, isLambda).firstOrNull() ?: return null
    val location = locateOccurrence(expression)?.takeIf { isLocated(file.project, it, expression) } ?: return null
    return ModPlanRequest(file.project, listOf(SymbolPointer.of(declaration)), values.with(ModPlanIntroduceParameterOptions.EXPRESSION, location))
}

/**
 * The question of the popup of the handler for [ModPlanIntroduceParameterOptions.CARET]: the expressions around the caret, innermost first.
 * For example, the caret before `1` in `println(a + 1)` asks `1` or `a + 1`. Only a request without the handler has it, such as one of LSP.
 *
 * @return null if the request has the expression
 */
internal fun findExpressionQuestion(request: ModPlanRequest): ModPlanQuestion? {
    val (file, range) = parseLocation(request.project(), request.optionValues().get(ModPlanIntroduceParameterOptions.CARET)) ?: return null
    val answers = findCaretExpressions(file, range.startOffset).map { expression ->
        ModPlanQuestion.Chooser.Answer(ModPlanIntroduceParameterOptions.locationOf(expression), getExpressionShortText(expression))
    }
    return ModPlanQuestion.Chooser(ModPlanIntroduceParameterOptions.EXPRESSION, KotlinBundle.message("popup.title.expressions"), answers)
}

/**
 * The question of the popup of `selectNewParameterContext`: the declaration around the expression to add the parameter to, innermost first.
 * For example, an expression in `fun foo()` of `class A` asks `fun foo()` or `class A`.
 *
 * @return null if one declaration fits
 */
internal fun findDeclarationQuestion(request: ModPlanRequest): ModPlanQuestion? {
    val declarations = findDeclarations(request)
    if (declarations.size < 2) return null
    val presentationProvider = popupPresentationProvider()
    return ModPlanQuestion.Chooser(
        ModPlanIntroduceParameterOptions.ENCLOSING_METHOD,
        KotlinBundle.message("title.introduce.parameter.to.declaration"),
        declarations.map { declaration ->
            ModPlanQuestion.Chooser.Answer(
                ModPlanIntroduceParameterOptions.locationOf(declaration), presentationProvider.getPresentation(declaration).presentableText,
            )
        },
    )
}

/**
 * @return the error that the handler shows for the expression that [findExpressionQuestion] asked; null if the handler accepts it, or the
 * request came with the expression, which is checked already
 */
internal fun findChosenExpressionError(request: ModPlanRequest): @Nls String? {
    val values = request.optionValues()
    if (values.get(ModPlanIntroduceParameterOptions.CARET).isEmpty()) return null
    val expression = findOccurrence(request.project(), values.get(ModPlanIntroduceParameterOptions.EXPRESSION))
                     ?: return KotlinBundle.message("cannot.refactor.no.expression")
    return findExpressionError(expression)
}

/**
 * @return the declaration that gets the parameter: the answer of [findDeclarationQuestion], else the subject of [request]. The subject of a
 * request with [ModPlanIntroduceParameterOptions.CARET] is only around the caret, so there it is the innermost declaration around the
 * chosen expression.
 */
internal fun findCallable(request: ModPlanRequest): KtNamedDeclaration? {
    val values = request.optionValues()
    val location = values.get(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD)
    if (location.isNotEmpty()) {
        val (file, range) = parseLocation(request.project(), location) ?: return null
        return PsiTreeUtil.findElementOfClassAtRange(file, range.startOffset, range.endOffset, KtNamedDeclaration::class.java)
    }
    if (values.get(ModPlanIntroduceParameterOptions.CARET).isEmpty()) return request.subjects().first().element() as? KtNamedDeclaration
    return findDeclarations(request).firstOrNull()
}

private fun findCaretExpressions(file: KtFile, offset: Int): List<KtExpression> =
    getSmartSelectSuggestions(file, offset, ElementKind.EXPRESSION).filterIsInstance<KtExpression>()

/**
 * The error that the handler shows for [expression] before its dialog, as `selectElementsWithTargetParent` and `addParameter` check it: a
 * declaration or a parameter, or no declaration around it that can get the parameter.
 *
 * @return null if the handler accepts [expression]
 */
private fun findExpressionError(expression: KtExpression): @Nls String? {
    validateExpressionElements(listOf(expression))?.let { return it }
    val physicalExpression = expression.substringContextOrThis
    if (findParameterContainers(physicalExpression).isEmpty()) return KotlinBundle.message("cannot.refactor.no.container")
    if (physicalExpression is KtProperty && physicalExpression.isLocal && physicalExpression.nameIdentifier == null) {
        return KotlinBundle.message("cannot.refactor.no.expression")
    }
    return null
}

private fun findDeclarations(request: ModPlanRequest): List<KtNamedDeclaration> {
    val values = request.optionValues()
    val expression = findOccurrence(request.project(), values.get(ModPlanIntroduceParameterOptions.EXPRESSION)) ?: return emptyList()
    return findDeclarations(expression, values.get(ModPlanKotlinIntroduceParameterOptions.LAMBDA))
}

/**
 * The declarations around [expression] that can get the parameter and that the engine supports, innermost first. A class is left out if a
 * call of its constructor cannot pass [expression], see [usesLocalDeclarationOfNestedFunction]; a lambda parameter has no such limit. If
 * no declaration is left, all stay, so that the refactoring refuses with its message.
 *
 * For example, `n + 1` gives only `fun foo` (`ModPlanKotlinIntroduceParameterTest.testClassIsNotOfferedForAParameterOfItsFunction`):
 * ```
 * class Foo { fun foo(n: Int): Int { return n + 1 } }
 * ```
 */
private fun findDeclarations(expression: KtExpression, isLambda: Boolean): List<KtNamedDeclaration> {
    val physicalExpression = expression.substringContextOrThis
    val declarations = findParameterContainers(physicalExpression).filter { isSupportedTarget(it) }
    if (isLambda) return declarations.filter { findDuplicateContainer(it) != null }
    return declarations.filterNot { usesLocalDeclarationOfNestedFunction(physicalExpression, it) }.ifEmpty { declarations }
}

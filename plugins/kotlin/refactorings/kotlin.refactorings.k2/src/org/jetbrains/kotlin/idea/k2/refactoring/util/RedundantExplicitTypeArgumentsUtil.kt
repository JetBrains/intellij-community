// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.util

import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticWithPsi
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.projectStructure.copyOrigin
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.importableFqName
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypePointer
import org.jetbrains.kotlin.analysis.api.types.hasFlexibleNullability
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.idea.base.codeInsight.handlers.fixers.end
import org.jetbrains.kotlin.idea.base.codeInsight.handlers.fixers.range
import org.jetbrains.kotlin.idea.base.codeInsight.handlers.fixers.start
import org.jetbrains.kotlin.idea.base.psi.copied
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis

private val INLINE_REIFIED_FUNCTIONS_WITH_INSIGNIFICANT_TYPE_ARGUMENTS: Set<String> = setOf("kotlin.arrayOf")

context(session: KaSession)
fun areTypeArgumentsRedundant(
    typeArgumentList: KtTypeArgumentList,
    approximateFlexible: Boolean = false,
): Boolean {
    val callExpression = typeArgumentList.parent as? KtCallExpression ?: return false
    val symbol = callExpression.resolveSuccessfulSymbol() ?: return false
    if (isInlineReifiedFunction(symbol)) return false

    if (symbol.receiverType == null && callExpression.valueArguments.isEmpty()) {
        // no reasons to check cases like `val list = emptyList<T>()`
        val parent = callExpression.parent
        val property =
            // `val list = emptyList<T>()`
            parent as? KtProperty
            // `val list = emptyList<T>().smth{...}`
                ?: (parent as? KtDotQualifiedExpression)?.parent as? KtProperty
        if (property != null && property.typeReference == null) {
            return false
        }
    }

    val newCallExpression = buildCallExpressionWithoutTypeArgs(callExpression) ?: return false
    return areTypeArgumentsEqual(callExpression, newCallExpression, approximateFlexible)
}

/**
 * Checks a call with and without its type arguments. Use this for automatic rewrites
 * when the call's target, inferred types, and result type must remain the same.
 */
context(_: KaSession)
fun canRemoveTypeArgumentsPreservingResolution(typeArgumentList: KtTypeArgumentList): Boolean {
    val call = typeArgumentList.parent as? KtCallExpression ?: return false
    val resolution = call.resolveSuccessfulCall()?.function ?: return false
    val symbol = resolution.symbol
    if (isInlineReifiedFunction(symbol)) return false

    val types = resolution.collectRigidCallTypes(call) ?: return false
    if (call.hasErrors()) return false
    val symbolPointer = symbol.createPointer()
    val updatedCall = buildCallExpressionWithoutTypeArgs(call) ?: return false
    return analyze(updatedCall) {
        val updatedResolution = updatedCall.resolveSuccessfulCall()?.function ?: return false
        if (updatedResolution.symbol != symbolPointer.restoreSymbol()) return false

        val updatedTypes = updatedResolution.collectRigidCallTypes(updatedCall) ?: return false
        val originalTypes = restoreTypes(types) ?: return false
        val inferredTypes = restoreTypes(updatedTypes) ?: return false
        areAllTypesEqual(originalTypes, inferredTypes, approximateFlexible = false) && !updatedCall.hasErrors()
    }
}

context(_: KaSession)
private fun KaFunctionCall<*>.collectRigidCallTypes(call: KtCallExpression): List<KaTypePointer<KaType>>? {
    val typeArguments = symbol.typeParameters.map { typeArgumentsMapping[it] ?: return null }
    if (typeArguments.isEmpty()) return null
    val resultType = call.getQualifiedExpressionForSelectorOrThis().expressionType ?: return null
    val types = typeArguments + resultType
    if (!types.all { it.isRigidClassType() }) return null
    return types.map { it.createPointer() }
}

context(_: KaSession)
private fun KtCallExpression.hasErrors(): Boolean = diagnostics().any { it.severity == KaSeverity.ERROR }

context(_: KaSession)
private fun KaType.isRigidClassType(): Boolean =
    this is KaClassType && this !is KaErrorType && !hasFlexibleNullability &&
            qualifiers.all { qualifier -> qualifier.typeArguments.all { it.type?.isRigidClassType() == true } }

private fun buildCallExpressionWithoutTypeArgs(element: KtCallExpression): KtCallExpression? {
    val context = element.findContextToAnalyze() ?: return null
    val typeArgumentListRange = element.typeArgumentList?.textRange ?: return null
    val contextStartOffset = context.range.start

    val textWithoutTypeArgs = context.text.removeRange(
        typeArgumentListRange.start - contextStartOffset,
        typeArgumentListRange.end - contextStartOffset,
    )

    val (prefix, suffix) = if (hasPropertyAccessorBetween(element, context)) {
        "object __Obj__  {" to "}"
    } else "" to ""

    val codeFragment = KtPsiFactory(
        element.project,
        markGenerated = false,
    ).createBlockCodeFragment("$prefix$textWithoutTypeArgs$suffix", context)

    return codeFragment.findElementAt(typeArgumentListRange.start + prefix.length - contextStartOffset)?.parentOfType()
}

/**
 * Detects whether the code fragment is created inside a property accessor.
 * This is needed because `KtBlockCodeFragment` loses expected-type information
 * for property accessors.
 *
 * See:
 * - org.jetbrains.kotlin.idea.inspections.tests.K2LocalInspectionTestGenerated.RemoveExplicitTypeArgumentsFormerIntentionTest#testGetterBody
 * - org.jetbrains.kotlin.idea.inspections.tests.K2LocalInspectionTestGenerated.RemoveExplicitTypeArgumentsFormerIntentionTest#testGetterBodyInsideClass
 * - org.jetbrains.kotlin.idea.inspections.tests.K2LocalInspectionTestGenerated.RemoveExplicitTypeArgumentsFormerIntentionTest#testSetterBody
 * - org.jetbrains.kotlin.idea.inspections.tests.K2LocalInspectionTestGenerated.RemoveExplicitTypeArgumentsFormerIntentionTest#testSetterBodyInsideClass
 */
private fun hasPropertyAccessorBetween(element: KtElement, context: KtElement): Boolean {
    var current = element.parent
    while (current != null && current != context) {
        if (current is KtPropertyAccessor) return true
        current = current.parent
    }
    return false
}

context(session: KaSession)
private fun isInlineReifiedFunction(symbol: KaFunctionSymbol): Boolean =
    symbol is KaNamedFunctionSymbol &&
            symbol.importableFqName?.asString() !in INLINE_REIFIED_FUNCTIONS_WITH_INSIGNIFICANT_TYPE_ARGUMENTS &&
            symbol.isInline &&
            symbol.typeParameters.any { it.isReified }

context(_: KaSession)
private fun areTypeArgumentsEqual(
    originalCallExpression: KtCallExpression,
    newCallExpression: KtCallExpression,
    approximateFlexible: Boolean,
): Boolean {
    val originalCallInfo = collectCallExpressionInfo(originalCallExpression) ?: return false
    return analyze(newCallExpression) {
        val newCallInfo = collectCallExpressionInfo(newCallExpression) ?: return false

        val originalTypeArgs = restoreTypes(originalCallInfo) ?: return false
        val newTypeArgs = restoreTypes(newCallInfo) ?: return false

        areAllTypesEqual(originalTypeArgs, newTypeArgs, approximateFlexible) &&
                !hasNewDiagnostics(originalCallExpression, newCallExpression)
    }
}

context(_: KaSession)
private fun collectCallExpressionInfo(callExpression: KtCallExpression): List<KaTypePointer<KaType>>? {
    return callExpression
        .tryResolveCall()?.single?.function
        ?.typeArgumentsMapping
        ?.values
        ?.map { it.createPointer() }
}

context(_: KaSession)
private fun areAllTypesEqual(
    originalTypeArgs: List<KaType>,
    newTypeArgs: List<KaType>,
    approximateFlexible: Boolean,
): Boolean {
    return originalTypeArgs.size == newTypeArgs.size &&
            originalTypeArgs.zip(newTypeArgs).all { (originalType, newType) ->
                areTypesEqual(originalType, newType, approximateFlexible)
            }
}

context(_: KaSession)
private fun hasNewDiagnostics(originalCallExpression: KtCallExpression, newCallExpression: KtCallExpression): Boolean {
    val newDiagnosticsCount = newCallExpression.nestedDiagnostics.count()
    if (newDiagnosticsCount == 0) return false

    val oldDiagnosticsCount = originalCallExpression.nestedDiagnostics.count()

    // Diagnostics cannot be compared directly since they have only identity equals/hashCode
    // Also, original call expression and new call expression files have a different set of psi instances since
    // they effectively in different files
    return newDiagnosticsCount != oldDiagnosticsCount
}

@OptIn(KaImplementationDetail::class)
context(session: KaSession)
private fun restoreTypes(typePointers: List<KaTypePointer<KaType>>): List<KaType>? =
    typePointers.map { it.restore(session) ?: return null }

context(_: KaSession)
private val KtCallExpression.nestedDiagnostics: Sequence<KaDiagnosticWithPsi<*>>
    get() = diagnostics().filter { diagnostic ->
            when (diagnostic) {
                is KaFirDiagnostic.UnresolvedReference,
                is KaFirDiagnostic.BuilderInferenceStubReceiver,
                is KaFirDiagnostic.ImplicitNothingReturnType,
                is KaFirDiagnostic.AmbiguousContextArgument
                    -> true

                else -> false
            }
        }

context(session: KaSession)
private fun areTypesEqual(
    type1: KaType,
    type2: KaType,
    approximateFlexible: Boolean,
): Boolean = when (type1) {
    is KaTypeParameterType if type2 is KaTypeParameterType -> {
        type1.name == type2.name
    }

    is KaDefinitelyNotNullType if type2 is KaDefinitelyNotNullType -> {
        areTypesEqual(type1.original, type2.original, approximateFlexible)
    }

    else -> (approximateFlexible || type1.hasFlexibleNullability == type2.hasFlexibleNullability) &&
            type1.semanticallyEquals(type2)
}

context(_: KaSession)
fun KtTypeProjection.canBeReplacedWithUnderscore(callExpression: KtCallExpression): Boolean {
    val newCallExpression = buildCallExpressionWithUnderscores(callExpression, this)
        ?: return false

    return areTypeArgumentsEqual(callExpression, newCallExpression, false)
}

private fun buildCallExpressionWithUnderscores(element: KtCallExpression, typeProjectionToReplace: KtTypeProjection): KtCallExpression? {
    val copyOrigin = element.containingKtFile.copyOrigin
    val fileCopy = if (copyOrigin != null) {
        if (element.containingFile.isPhysical) {
            /**
             * It is a copy but marked as a physical.
             * It is necessary to collect problems and can be used FLC or Command Completion. The document should be up to date.
             * It is impossible to create a copy of a copy, so let's create a copy from the original file and replace the text.
             */
            val copyOrigin = copyOrigin
            val copied = copyOrigin.copied()
            val copyFileDocument = copied.fileDocument
            copyFileDocument.replaceString(0, copyFileDocument.text.length, element.containingKtFile.fileDocument.text)
            PsiDocumentManager.getInstance(element.project).commitDocument(copyFileDocument)
            copied
        } else {
            /**
             * In intention actions such as
             * [org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction],
             * the PSI context is recomputed on a copied file right before the intention is invoked.
             * In such cases, we can reuse and modify that existing copy instead of creating a new one.
             *
             * @see org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction.perform
             */
            element.containingFile
        }
    } else {
        element.containingKtFile.copied()
    }
    val elementCopy = PsiTreeUtil.findSameElementInCopy(element, fileCopy)
    val typeProjectionCopy = PsiTreeUtil.findSameElementInCopy(typeProjectionToReplace, fileCopy)
    return elementCopy?.also {
        val newTypeProjection = KtPsiFactory(element.project).createTypeArgument("_")
        typeProjectionCopy.replace(newTypeProjection)
    }
}

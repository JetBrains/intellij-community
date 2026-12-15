// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.parameterInfo

import com.intellij.lang.parameterInfo.ParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax.ParameterInfoHandlerWithColoredSyntaxData
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithTabActionSupport
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.psi.PsiFile
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleCall
import org.jetbrains.kotlin.analysis.api.resolution.collectCallCandidates
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaClassErrorType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaSubtypingErrorTypePolicy
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.createSubstitutor
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.analysis.api.visibility.createUseSiteVisibilityChecker
import org.jetbrains.kotlin.idea.base.analysis.api.utils.filterCandidateByReceiverTypeAndVisibility
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightingColors
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.lexer.KtSingleValueToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProjectionKind
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtTypeParameterListOwner
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtVariableDeclaration
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Presents type argument info for class type references (e.g., property type in declaration, base class in super types list).
 */
class KotlinHighLevelClassTypeArgumentInfoHandler : KotlinHighLevelTypeArgumentInfoHandlerBase() {
    context(_: KaSession)
    override fun findParameterOwners(argumentList: KtTypeArgumentList): Collection<KaDeclarationSymbol>? {
        val typeReference = argumentList.parentOfType<KtTypeReference>() ?: return null
        return when (val ktType = typeReference.type) {
            is KaClassType -> listOfNotNull(ktType.expandedSymbol as? KaNamedClassSymbol)
            is KaClassErrorType -> {
                ktType.candidateSymbols.mapNotNull { candidateSymbol ->
                    when (candidateSymbol) {
                        is KaClassSymbol -> candidateSymbol
                        is KaTypeAliasSymbol -> candidateSymbol.expandedType.expandedSymbol
                    } as? KaNamedClassSymbol
                }
            }
            else -> null
        }
    }

    override fun getArgumentListAllowedParentClasses(): Set<Class<KtUserType>> = setOf(KtUserType::class.java)
}

/**
 * Presents type argument info for function calls (including constructor calls).
 */
class KotlinHighLevelFunctionTypeArgumentInfoHandler : KotlinHighLevelTypeArgumentInfoHandlerBase() {
    context(_: KaSession)
    override fun findParameterOwners(argumentList: KtTypeArgumentList): Collection<KaDeclarationSymbol>? {
        val callElement = argumentList.parentOfType<KtCallElement>() ?: return null
        // A call element may not be syntactically complete (e.g., missing parentheses: `foo<>`). In that case, `callElement.resolveCallOld()`
        // will NOT return a KaCall because there is no FirFunctionCall there. We find the symbols using the callee name instead.
        if (callElement.calleeExpression?.references?.singleOrNull() !is KtSimpleNameReference) return null
        val explicitReceiver = callElement.getQualifiedExpressionForSelector()?.receiverExpression
        val fileSymbol = callElement.containingKtFile.symbol

        val visibilityChecker = createUseSiteVisibilityChecker(fileSymbol, explicitReceiver, callElement)
        val symbols = callElement.collectCallCandidates()
            .mapNotNull { (it.candidate as? KaSimpleCall<*, *>)?.signature }
            .filterIsInstance<KaFunctionSignature<*>>()
            .filter { candidate ->
                // We use the `LENIENT` error type policy to permit candidates even when there are partially specified type arguments (e.g.,
                // `foo<>` for `foo<A, B>`), as the specified type arguments may directly affect a candidate's receiver type.
                //
                // ```
                // fun <T, K> List<T>.foo() {}
                //
                // listOf(1).foo<<caret>>()
                // ```
                //
                // In this example, the call candidate for `fun <T, K> List<T>.foo() {}` has the following receiver type: `List<ERROR>`,
                // because `T` is not specified. But the call still fits `foo`. The user just hasn't written down the type argument yet.
                filterCandidateByReceiverTypeAndVisibility(
                    candidate,
                    callElement,
                    explicitReceiver,
                    visibilityChecker,
                    KaSubtypingErrorTypePolicy.LENIENT,
                )
            }

        // Multiple overloads may have the same type parameters (see Overloads.kt test), so we select the distinct ones.
        return symbols.distinctBy { presentationKey(it.symbol) }.map { it.symbol }
    }

    override fun getArgumentListAllowedParentClasses(): Set<Class<KtCallElement>> = setOf(KtCallElement::class.java)
}

/**
 * Presents the type parameters of the candidates of a type argument list, one colored signature for each candidate.
 */
abstract class KotlinHighLevelTypeArgumentInfoHandlerBase :
    ParameterInfoHandlerWithColoredSyntax<KtTypeArgumentList, KotlinHighLevelTypeArgumentInfoHandlerBase.TypeParametersPresentation>(),
    ParameterInfoHandlerWithTabActionSupport<KtTypeArgumentList, ParameterInfoHandlerWithColoredSyntaxData, KtTypeProjection> {

    context(_: KaSession)
    protected abstract fun findParameterOwners(argumentList: KtTypeArgumentList): Collection<KaDeclarationSymbol>?

    override fun getActualParameterDelimiterType(): KtSingleValueToken = KtTokens.COMMA

    override fun getActualParametersRBraceType(): KtSingleValueToken = KtTokens.GT

    override fun getArgumentListClass(): Class<KtTypeArgumentList> = KtTypeArgumentList::class.java

    override fun getActualParameters(o: KtTypeArgumentList): Array<KtTypeProjection> = o.arguments.toTypedArray()

    override fun getArgListStopSearchClasses(): Set<Class<out KtTypeParameterListOwner>> =
        setOf(KtNamedFunction::class.java, KtVariableDeclaration::class.java, KtClassOrObject::class.java)

    override val parameterListSeparator: String
        get() = ","

    override fun findParameterOwner(file: PsiFile, offset: Int): KtTypeArgumentList? {
        if (file !is KtFile) return null
        return file.findElementAt(offset)?.getParentOfType<KtTypeArgumentList>(true)
    }

    override fun findParameterOwner(context: UpdateParameterInfoContext): KtTypeArgumentList? {
        val argumentList = findParameterOwner(context.file, context.offset) ?: return null
        // The popup shows the candidates of one type argument list. Another list needs another popup.
        val parameterOwner = context.parameterOwner
        return argumentList.takeIf { parameterOwner == null || parameterOwner === it }
    }

    override fun buildSignaturePresentations(parameterOwner: KtTypeArgumentList): List<TypeParametersPresentation> {
        analyze(parameterOwner) {
            val parameterOwners = findParameterOwners(parameterOwner) ?: return emptyList()
            return parameterOwners.map { createPresentation(it, parameterOwner) }
        }
    }

    override fun getSignatureCurrentParameter(
        signature: TypeParametersPresentation,
        parameterOwner: KtTypeArgumentList,
        context: ParameterInfoContext,
    ): Int {
        val offset = context.offset
        val index = parameterOwner.allChildren
            .takeWhile { it.startOffset < offset }
            .count { it.node.elementType == KtTokens.COMMA }
        return index.takeIf { it < signature.typeParameters.size } ?: -1
    }

    override fun getMismatchedParameters(
        signature: TypeParametersPresentation,
        parameterOwner: KtTypeArgumentList,
    ): Set<ParameterHtmlPresentation> = signature.mismatchedParameters

    /** Returns a key that is equal for two symbols with the same presentation of the type parameters. */
    context(_: KaSession)
    protected fun presentationKey(parameterOwner: KaDeclarationSymbol): List<String> {
        val typeParameters = parameterOwner.typeParameters
        return typeParameters.map { typeParameterHtml(it) } + listOfNotNull(whereClauseHtml(typeParameters))
    }

    context(_: KaSession)
    private fun whereClauseHtml(typeParameters: List<KaTypeParameterSymbol>): String? =
        typeParameters
            .flatMap { parameter -> parameter.upperBounds.takeIf { it.size > 1 }.orEmpty().map { parameter to it } }
            .joinToString(KotlinParameterInfoHtml.styled(",", KotlinHighlightingColors.COMMA) + " ") { (parameter, bound) ->
                typeParameterNameHtml(parameter) + " " + KotlinParameterInfoHtml.styled(":", KotlinHighlightingColors.COLON) + " " +
                        KotlinParameterInfoHtml.type(bound)
            }
            .takeIf { it.isNotEmpty() }
            ?.let { " " + KotlinParameterInfoHtml.styled("where", KotlinHighlightingColors.KEYWORD) + " " + it }

    context(_: KaSession)
    private fun createPresentation(parameterOwner: KaDeclarationSymbol, argumentList: KtTypeArgumentList): TypeParametersPresentation {
        val typeParameters = parameterOwner.typeParameters
        val whereClause = whereClauseHtml(typeParameters)
        val presentations = typeParameters.mapIndexed { index, parameter ->
            // The where clause has no place of its own, so it follows the last type parameter, as its dimmed default value does.
            TypeParameterPresentation(typeParameterHtml(parameter), whereClause.takeIf { index == typeParameters.lastIndex })
        }
        val mismatchedIndices = findBoundViolations(typeParameters, argumentList)
        return TypeParametersPresentation(presentations, mismatchedIndices.mapTo(mutableSetOf()) { presentations[it] })
    }

    /**
     * Returns the indices of the type arguments of [argumentList] that violate the bounds of [typeParameters].
     * The check runs only when each type parameter gets a plain type argument, so that each bound can be substituted.
     */
    context(_: KaSession)
    private fun findBoundViolations(typeParameters: List<KaTypeParameterSymbol>, argumentList: KtTypeArgumentList): List<Int> {
        val arguments = argumentList.arguments
        if (arguments.size != typeParameters.size) return emptyList()
        val types = arguments.map { argument ->
            argument.takeIf { it.projectionKind == KtProjectionKind.NONE }?.typeReference?.type
                ?.takeUnless { it is KaErrorType } ?: return emptyList()
        }
        val substitutor = createSubstitutor(typeParameters.zip(types).toMap())
        return typeParameters.indices.filter { index ->
            typeParameters[index].upperBounds.any { bound ->
                !types[index].isSubtypeOf(substitutor.substitute(bound), KaSubtypingErrorTypePolicy.LENIENT)
            }
        }
    }

    context(_: KaSession)
    private fun typeParameterHtml(parameter: KaTypeParameterSymbol): String = buildString {
        if (parameter.isReified) {
            append(KotlinParameterInfoHtml.styled("reified", KotlinHighlightingColors.KEYWORD)).append(' ')
        }
        parameter.variance.label.takeIf { it.isNotEmpty() }?.let {
            append(KotlinParameterInfoHtml.styled(it, KotlinHighlightingColors.KEYWORD)).append(' ')
        }
        append(typeParameterNameHtml(parameter))
        val upperBound = parameter.upperBounds.singleOrNull()
        if (upperBound != null && !upperBound.isNullableAnyOrFlexibleAny()) { // skip Any? or Any!
            append(' ').append(KotlinParameterInfoHtml.styled(":", KotlinHighlightingColors.COLON)).append(' ')
            append(KotlinParameterInfoHtml.type(upperBound))
        }
    }

    private fun typeParameterNameHtml(parameter: KaTypeParameterSymbol): String =
        KotlinParameterInfoHtml.styled(parameter.name.asString(), KotlinHighlightingColors.TYPE_PARAMETER)

    context(_: KaSession)
    private fun KaType.isNullableAnyOrFlexibleAny(): Boolean =
        if (this is KaFlexibleType) {
            lowerBound.classId == KaStandardTypeClassIds.ANY && !lowerBound.isMarkedNullable &&
                    upperBound.classId == KaStandardTypeClassIds.ANY && upperBound.isMarkedNullable
        } else {
            classId == KaStandardTypeClassIds.ANY && isMarkedNullable
        }

    /**
     * The type parameters of a candidate, as one signature.
     *
     * @property mismatchedParameters The type parameters whose type argument violates a bound.
     */
    class TypeParametersPresentation internal constructor(
        val typeParameters: List<TypeParameterPresentation>,
        val mismatchedParameters: Set<ParameterHtmlPresentation>,
    ) : SignatureHtmlPresentation {
        override val parameters: List<ParameterHtmlPresentation>
            get() = typeParameters
    }

    /**
     * A type parameter with its modifiers and its single bound. The last type parameter holds the where clause as its default value.
     */
    class TypeParameterPresentation internal constructor(
        override val nameAndType: String,
        override val defaultValue: String?,
    ) : ParameterHtmlPresentation
}

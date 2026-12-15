// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.parameterInfo

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax.ParameterInfoHandlerWithColoredSyntaxData
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithTabActionSupport
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.KaApplicableCallCandidate
import org.jetbrains.kotlin.analysis.api.resolution.KaCallCandidate
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.deprecation
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaSubtypingErrorTypePolicy
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.CallParameterInfoProvider
import org.jetbrains.kotlin.idea.base.analysis.api.utils.CallParameterInfoProvider.isArraySetCall
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectCallCandidates
import org.jetbrains.kotlin.idea.base.analysis.api.utils.defaultValue
import org.jetbrains.kotlin.idea.base.analysis.api.utils.unwrapSmartCasts
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.codeinsights.impl.base.parameterInfo.KotlinParameterInfoBase
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightingColors
import org.jetbrains.kotlin.idea.util.realName
import org.jetbrains.kotlin.idea.util.withShortDenotableSubtypes
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.lexer.KtSingleValueToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.load.java.NULLABILITY_ANNOTATIONS
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtVariableDeclaration
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import kotlin.math.min
import kotlin.reflect.KClass

// TODO: Overall structure is similar to FE 1.0 version (KotlinParameterInfoWithCallHandlerBase). Extract common logic to base class.
abstract class KotlinHighLevelParameterInfoWithCallHandlerBase<TArgumentList : KtElement, TArgument : KtElement>(
    private val argumentListClass: KClass<TArgumentList>
) : ParameterInfoHandlerWithColoredSyntax<TArgumentList, KotlinHighLevelParameterInfoWithCallHandlerBase.CallSignaturePresentation>(),
    ParameterInfoHandlerWithTabActionSupport<TArgumentList, ParameterInfoHandlerWithColoredSyntaxData, TArgument> {

    companion object {
        private val STOP_SEARCH_CLASSES: Set<Class<out KtElement>> = setOf(
            KtNamedFunction::class.java,
            KtVariableDeclaration::class.java,
            KtValueArgumentList::class.java,
            KtLambdaArgument::class.java,
            KtContainerNode::class.java,
            KtTypeArgumentList::class.java
        )

        private const val SINGLE_LINE_PARAMETERS_COUNT = 3
    }

    override fun getActualParameterDelimiterType(): KtSingleValueToken = KtTokens.COMMA

    override fun getArgListStopSearchClasses(): Set<Class<out KtElement>> = STOP_SEARCH_CLASSES

    override fun getArgumentListClass(): Class<TArgumentList> = argumentListClass.java

    override val parameterListSeparator: String
        get() = ","

    override fun findParameterOwner(file: PsiFile, offset: Int): TArgumentList? =
        (file as? KtFile)?.let { findElementForParameterInfo(it, offset) }

    override fun findParameterOwner(context: CreateParameterInfoContext): TArgumentList? {
        val file = context.file as? KtFile ?: return null

        // Do not auto-popup the parameter info when the typed character is in a comment.
        // A non-negative parameter list start marks an auto-popup.
        val offset = context.offset
        if (context.parameterListStart >= 0 && offset > 0 &&
            PsiTreeUtil.getNonStrictParentOfType(file.findElementAt(offset - 1), PsiComment::class.java) != null
        ) {
            return null
        }
        return findElementForParameterInfo(file, offset)
    }

    fun findElementForParameterInfo(file: KtFile, offset: Int): TArgumentList? {
        val token = file.findElementAt(offset) ?: return null
        return PsiTreeUtil.getParentOfType(token, argumentListClass.java, true, *STOP_SEARCH_CLASSES.toTypedArray())
    }

    override fun findParameterOwner(context: UpdateParameterInfoContext): TArgumentList? {
        val element = context.file.findElementAt(context.offset) ?: return null
        val argumentList = PsiTreeUtil.getParentOfType(element, argumentListClass.java) ?: return null
        // The popup shows the candidates of one call. Another argument list needs another popup.
        val parameterOwner = context.parameterOwner
        return argumentList.takeIf { parameterOwner == null || parameterOwner === it }
    }

    // The candidates cannot change while the popup is shown, because the name of the call cannot change.
    // But a change of the arguments can change the argument mappings, so the base class builds the presentations again.
    // TODO: Filter shadowed candidates. See use of ShadowedDeclarationsFilter in KotlinFunctionParameterInfoHandler.kt.
    override fun buildSignaturePresentations(parameterOwner: TArgumentList): List<CallSignaturePresentation> {
        val useMultilineParameters = Registry.`is`("kotlin.multiline.function.parameters.info", false)
        return createCallInfos(parameterOwner).map { CallSignaturePresentation(it, useMultilineParameters) }
    }

    override fun computeSignaturesState(
        signatures: List<CallSignaturePresentation>,
        parameterOwner: TArgumentList,
        context: UpdateParameterInfoContext,
    ): SignaturesState {
        val currentArgumentIndex = getCurrentArgumentIndex(context.offset, parameterOwner)
        // The popup highlights the candidate that the call resolves to only among several candidates.
        val highlightedSignature = if (signatures.size > 1) signatures.indexOfFirst { it.callInfo.shouldHighlightGreen } else -1
        return SignaturesState(signatures.map { it.computeState(currentArgumentIndex) }, highlightedSignature, currentArgumentIndex)
    }

    fun createCallInfos(argumentList: TArgumentList): List<CallInfo> {
        val callElement = argumentList.parent as? KtElement ?: return emptyList()
        return analyze(callElement) {
            if (callElement !is KtCallElement && callElement !is KtArrayAccessExpression) return@analyze emptyList()

            val arguments: List<KtExpression?> = CallParameterInfoProvider.getArgumentOrIndexExpressions(callElement)
            val valueArguments: List<KtValueArgument> = (callElement as? KtCallElement)?.valueArgumentList?.arguments.orEmpty()

            val callCandidateInfos = collectCallCandidates(callElement)
            val hasMultipleApplicableBestCandidates =
                callCandidateInfos.count { it is KaApplicableCallCandidate && it.isInBestCandidates } > 1

            callCandidateInfos.map {
                createCallInfo(
                    it,
                    callElement,
                    arguments,
                    valueArguments,
                    callCandidateInfos.size == 1,
                    hasMultipleApplicableBestCandidates
                )
            }.toList()
        }
    }

    open fun getCurrentArgumentIndex(offset: Int, argumentList: TArgumentList): Int {
        return argumentList.allChildren
            .takeWhile { it.startOffset < offset }
            .count { it.node.elementType == KtTokens.COMMA }
    }

    context(session: KaSession)
    private fun createCallInfo(
        callCandidateInfo: KaCallCandidate,
        callElement: KtElement,
        arguments: List<KtExpression?>,
        valueArguments: List<KtValueArgument>,
        isSingleCandidateInfo: Boolean,
        hasMultipleApplicableBestCandidates: Boolean
    ): CallInfo {
        val functionCall = callCandidateInfo.candidate as KaFunctionCall<*>
        val candidateSignature = functionCall.signature
        val argumentMapping = functionCall.valueArgumentMapping
        val isApplicableBestCandidate = callCandidateInfo is KaApplicableCallCandidate && callCandidateInfo.isInBestCandidates

        // For array set calls, we only want the index arguments in brackets, which are all except the last (the value to set).
        val isArraySetCall = isArraySetCall(callElement, candidateSignature)
        val boundParameterCount = functionCall.boundFunctionTypeParameterCount(callElement)
        val valueParameters = candidateSignature.valueParameters
            .let { if (isArraySetCall) it.dropLast(1) else it }
            .drop(boundParameterCount)

        // TODO: When resolvedCall is KtFunctionalTypeVariableCall, the candidate is FunctionN.invoke() and parameter names are "p1", "p2", etc.
        // We need to get the type of the target variable, and retrieve the parameter names from the type (KaFunctionType).
        // The names need to be added to KaFunctionType (currently only types are there) and populated in KtSymbolByFirBuilder.TypeBuilder.

        val parameterToIndexMap = valueParameters.withIndex().associate { (index, parameter) -> parameter to index }

        val valueParameterTextList = valueParameters.map { renderParameter(it) }
        val valueParameterHtmlList = valueParameters.map { renderParameterHtml(it) }
        val valueParameterDefaultHtmlList = valueParameters.map { renderParameterDefaultHtml(it, callElement) }

        val argumentToParameterIndexMap = CallParameterInfoProvider.mapArgumentsToParameterIndices(
            callElement,
            candidateSignature,
            argumentMapping
        ).mapNotNull { (argument, index) -> (index - boundParameterCount).takeIf { it >= 0 }?.let { argument to it } }.toMap()

        val contextParameters = if (callElement.languageVersionSettings.supportsFeature(LanguageFeature.ExplicitContextArguments))
            candidateSignature.contextParameters
        else
            emptyList()

        val unnamedContextParamLocalIndices = contextParameters.indices
            .filter { contextParameters[it].symbol.name.let { name -> name.isSpecial || name.asString() == "_" } }
            .toSet()

        val contextParameterToSignatureIndexMap = contextParameters.withIndex().associate { (i, sig) -> sig to i }
        val contextArgumentToParameterIndexMap: Map<KtExpression, Int> = functionCall.contextArgumentMapping
            .mapNotNull { (argument, param) ->
                contextParameterToSignatureIndexMap[param]?.let { argument to (valueParameters.size + it) }
            }.toMap()

        // Context parameters are rendered as a separate `context(...)` group after the value parameters.
        val contextParameterTextList = contextParameters.map { renderContextParameter(it) }
        val contextParameterHtmlList = contextParameters.map { renderContextParameterHtml(it) }

        // If the last argument is for a vararg parameter, then the argument about to be entered after it is for the same parameter.
        val lastArgumentVarargParameterIndex = arguments.lastOrNull()
            ?.let { argumentMapping[it] }
            ?.takeIf { it.symbol.isVararg }
            ?.let { parameterToIndexMap[it] }

        // We only want to report a type mismatch if it can *definitely* be proved. If an argument has a type error instead,
        // the parameter info may still be applicable and even help the user fix the error.
        val mismatchedArgumentIndices = arguments.withIndex().mapNotNullTo(mutableSetOf()) { (index, argument) ->
            val parameter = argument?.let { argumentMapping[it] } ?: return@mapNotNullTo null
            // A spread argument has the array type, but the signature of a vararg parameter has the element type.
            if ((argument.parent as? KtValueArgument)?.getSpreadElement() != null) return@mapNotNullTo null
            val argumentType = argument.expressionType ?: return@mapNotNullTo null
            index.takeUnless { argumentType.isSubtypeOf(parameter.returnType, KaSubtypingErrorTypePolicy.LENIENT) }
        }
        val mismatchedParameterIndices = mismatchedArgumentIndices.mapNotNullTo(mutableSetOf()) { index ->
            arguments[index]?.let { argumentToParameterIndexMap[it] }
        }

        // We want to highlight the candidate green if it is the only best/final candidate selected and is applicable.
        // However, if there is only one candidate available, we want to highlight it green regardless of its applicability.
        val shouldHighlightGreen =
            (isApplicableBestCandidate && !hasMultipleApplicableBestCandidates) || isSingleCandidateInfo

        val firstArgumentInNamedMode = when (callElement) {
            is KtCallElement -> CallParameterInfoProvider.firstArgumentInNamedMode(
                callElement,
                candidateSignature,
                argumentMapping,
                callElement.languageVersionSettings
            )

            else -> null
        }

        val supportsTrailingCommas = callElement.languageVersionSettings.supportsFeature(LanguageFeature.TrailingCommas)
        val representation = CallStringRepresentation.createCallStringRepresentation(candidateSignature)
        return CallInfo(
            candidateSignature.symbol.psi,
            valueArguments,
            firstArgumentInNamedMode,
            arguments,
            argumentToParameterIndexMap,
            valueParameterTextList,
            valueParameterHtmlList,
            valueParameterDefaultHtmlList,
            contextArgumentToParameterIndexMap,
            contextParameterTextList,
            contextParameterHtmlList,
            unnamedContextParamLocalIndices,
            shouldHighlightGreen,
            mismatchedArgumentIndices,
            mismatchedParameterIndices,
            lastArgumentVarargParameterIndex,
            isDeprecated = candidateSignature.symbol.deprecation != null,
            representation,
            supportsTrailingCommas,
        )
    }

    /**
     * Returns the number of leading `invoke` parameters that the receiver and the context parameters of a function type take
     * when this call is an implicit `invoke` on a value of that function type, as in `"".f(1)` for `f: String.(Int) -> Unit`.
     */
    private fun KaFunctionCall<*>.boundFunctionTypeParameterCount(callElement: KtElement): Int {
        val calleeExpression = (callElement as? KtCallExpression)?.calleeExpression ?: return 0
        val receiver = dispatchReceiver ?: return 0
        val explicitReceiver = receiver.unwrapSmartCasts() as? KaExplicitReceiverValue ?: return 0
        if (explicitReceiver.expression != calleeExpression) return 0
        val functionType = receiver.type as? KaFunctionType ?: return 0
        return (signature.valueParameters.size - functionType.parameters.size).coerceAtLeast(0)
    }

    context(session: KaSession)
    private fun renderParameter(
        parameter: KaVariableSignature<KaValueParameterSymbol>,
    ): String {
        return buildString {
            val annotationFqNames =
                parameter.symbol.annotations
                    .mapNotNull { it.classId?.asSingleFqName() }
                    .filter { it !in NULLABILITY_ANNOTATIONS }
            annotationFqNames.forEach { append("@${it.shortName().asString()} ") }

            if (parameter.symbol.isVararg) {
                append("vararg ")
            }

            parameter.realName?.let {
                append(it)
                append(": ")
            }

            val returnType = parameter.returnType.takeUnless { it is KaErrorType } ?: parameter.symbol.returnType
            append(KaRenderer.withShortNames.renderToString(returnType))

            parameter.symbol.defaultValue?.let { defaultValue ->
                append(" = ")
                val expressionValue = KotlinParameterInfoBase.getDefaultValueStringRepresentation(defaultValue)
                if (defaultValue is KtNameReferenceExpression) {
                    val referencedName = defaultValue.getReferencedName()
                    if (expressionValue.isConstValue) {
                        append(referencedName)
                        append(" = ")
                    }
                }
                append(expressionValue.text)
            }
        }
    }

    context(_: KaSession)
    private fun renderContextParameter(parameter: KaVariableSignature<KaParameterSymbol>): String {
        val returnType = parameter.returnType.takeUnless { it is KaErrorType } ?: parameter.symbol.returnType
        return buildString {
            val name = parameter.symbol.name.takeIf { !it.isSpecial }?.render() ?: "_"
            append(name)
            append(": ")
            append(KaRenderer.withShortNames.renderToString(returnType))
        }
    }

    /** Renders [parameter] as [renderParameter] does, in HTML and without the default value. */
    context(_: KaSession)
    private fun renderParameterHtml(parameter: KaVariableSignature<KaValueParameterSymbol>): String {
        return buildString {
            parameter.symbol.annotations
                .mapNotNull { it.classId?.asSingleFqName() }
                .filter { it !in NULLABILITY_ANNOTATIONS }
                .forEach { append(KotlinParameterInfoHtml.styled("@${it.shortName().asString()}", KotlinHighlightingColors.ANNOTATION)).append(' ') }

            if (parameter.symbol.isVararg) {
                append(KotlinParameterInfoHtml.styled("vararg", KotlinHighlightingColors.KEYWORD)).append(' ')
            }

            parameter.realName?.let {
                append(KotlinParameterInfoHtml.plain(it.toString()))
                append(KotlinParameterInfoHtml.styled(":", KotlinHighlightingColors.COLON)).append(' ')
            }

            val returnType = parameter.returnType.takeUnless { it is KaErrorType } ?: parameter.symbol.returnType
            append(KotlinParameterInfoHtml.type(returnType))
        }
    }

    /** Renders the default value of [parameter] as [renderParameter] does, in HTML, or returns `null`. */
    context(_: KaSession)
    private fun renderParameterDefaultHtml(parameter: KaVariableSignature<KaValueParameterSymbol>, callElement: KtElement): String? {
        val defaultValue = parameter.symbol.defaultValue ?: return null
        val project = callElement.project
        val assignment = " " + KotlinParameterInfoHtml.styled("=", KotlinHighlightingColors.OPERATOR_SIGN) + " "
        return buildString {
            append(assignment)
            val expressionValue = KotlinParameterInfoBase.getDefaultValueStringRepresentation(defaultValue)
            if (defaultValue is KtNameReferenceExpression && expressionValue.isConstValue) {
                append(KotlinParameterInfoHtml.code(project, defaultValue.getReferencedName()))
                append(assignment)
            }
            append(KotlinParameterInfoHtml.code(project, expressionValue.text))
        }
    }

    /** Renders [parameter] as [renderContextParameter] does, in HTML. */
    context(_: KaSession)
    private fun renderContextParameterHtml(parameter: KaVariableSignature<KaParameterSymbol>): String {
        val returnType = parameter.returnType.takeUnless { it is KaErrorType } ?: parameter.symbol.returnType
        return buildString {
            append(KotlinParameterInfoHtml.plain(parameter.symbol.name.takeIf { !it.isSpecial }?.render() ?: "_"))
            append(KotlinParameterInfoHtml.styled(":", KotlinHighlightingColors.COLON)).append(' ')
            append(KotlinParameterInfoHtml.type(returnType))
        }
    }

    sealed interface SignaturePart {
        val text: String

        data class Text(override val text: String) : SignaturePart
        /**
         * @property html The colored [text] without a default value.
         * @property defaultValueHtml The colored default value, or `null`.
         * @property parameterIndex The index of the parameter in the candidate. A context parameter follows the value parameters.
         *   A marker part without text has no index.
         */
        data class Parameter(
            override val text: String,
            val isHighlighted: Boolean,
            val innerHighlightStart: Int = 0,
            val innerHighlightEnd: Int = text.length,
            val html: String = StringUtil.escapeXmlEntities(text),
            val defaultValueHtml: String? = null,
            val parameterIndex: Int? = null,
        ) : SignaturePart
    }

    data class UiModel(
        val signatureModel: SignatureModel,
        val isDisabled: Boolean,
        val isDisabledBeforeHighlight: Boolean,
    )

    data class SignatureModel(
        val parts: List<SignaturePart>,
    ) {
        val text: String get() = parts.joinToString("") { it.text }

        private val ranges by lazy {
            var offset = 0
            val result = mutableListOf<Pair<Int, Int>>()
            for (piece in parts) {
                result += Pair(offset, offset + piece.text.length)
                offset += piece.text.length
            }
            result
        }

        fun getRange(index: Int): Pair<Int, Int> = ranges[index]
    }

    internal data class ParameterInfoState(
        var wasParameterHighlighted: Boolean = false,
        var isDisabledBeforeHighlight: Boolean = false,
        var hasUnmappedArgument: Boolean = false,
        var hasUnmappedArgumentBeforeCurrent: Boolean = false,
        var lastMappedArgumentIndex: Int = -1,
        var namedMode: Boolean = false,
        var argumentIndex: Int = 0,
        val signatureParts: MutableList<SignaturePart> = mutableListOf(),
        val usedParameterIndices: MutableSet<Int> = mutableSetOf(),
        val usedContextParameterIndices: MutableList<Int> = mutableListOf(),
    )

    data class CallInfo(
        val target: PsiElement?,
        val valueArguments: List<KtValueArgument>,
        val firstArgumentInNamedMode: KtValueArgument?,
        val arguments: List<KtExpression?>,
        val valueArgumentToParameterIndexMap: Map<KtExpression, Int>,
        val valueParameterTextList: List<String>,
        val valueParameterHtmlList: List<String>,
        val valueParameterDefaultHtmlList: List<String?>,
        val contextArgumentToParameterIndexMap: Map<KtExpression, Int>,
        val contextParameterTextList: List<String>,
        val contextParameterHtmlList: List<String>,
        val unnamedContextParamLocalIndices: Set<Int>,
        val shouldHighlightGreen: Boolean,
        /** The indices in [arguments] of the arguments whose type does not match their parameter. */
        val mismatchedArgumentIndices: Set<Int>,
        /** The indices of the value parameters that get an argument of a wrong type. */
        val mismatchedParameterIndices: Set<Int>,
        val lastArgumentVarargParameterIndex: Int?,
        val isDeprecated: Boolean,
        val representation: CallStringRepresentation,
        val supportsTrailingCommas: Boolean,
    ) {
        internal fun appendValueParameter(
            parameterIndex: Int?,
            shouldHighlight: Boolean = false,
            isNamed: Boolean = false,
            markUsedUnusedParameterBorder: Boolean = false,
            parameterInfoState: ParameterInfoState,
        ) {
            if (parameterIndex == null) return
            val surroundInBrackets = isNamed || parameterInfoState.namedMode
            val parameterText = buildString {
                if (surroundInBrackets) append("[")
                append(valueParameterTextList[parameterIndex])
                if (surroundInBrackets) append("]")
            }
            val openBracketHtml = if (surroundInBrackets) KotlinParameterInfoHtml.styled("[", KotlinHighlightingColors.BRACKETS) else ""
            val closeBracketHtml = if (surroundInBrackets) KotlinParameterInfoHtml.styled("]", KotlinHighlightingColors.BRACKETS) else ""
            val defaultValueHtml = valueParameterDefaultHtmlList[parameterIndex]
            updateParameterInfoState(
                parameterText, shouldHighlight, markUsedUnusedParameterBorder, parameterInfoState,
                html = openBracketHtml + valueParameterHtmlList[parameterIndex] + (if (defaultValueHtml == null) closeBracketHtml else ""),
                defaultValueHtml = defaultValueHtml?.let { it + closeBracketHtml },
                parameterIndex = parameterIndex,
            )
        }

        internal fun appendContextParameter(
            parameterIndex: Int,
            isFirstContextParameter: Boolean,
            isLastContextParameter: Boolean,
            shouldHighlight: Boolean = false,
            markUsedUnusedParameterBorder: Boolean = false,
            parameterInfoState: ParameterInfoState,
        ) {
            val prefix = if (isFirstContextParameter) "context(" else ""
            val paramName = contextParameterTextList[parameterIndex]
            val suffix = if (isLastContextParameter) ")" else ""
            val parameterText = prefix + paramName + suffix
            val prefixHtml = if (isFirstContextParameter) {
                KotlinParameterInfoHtml.styled("context", KotlinHighlightingColors.KEYWORD) +
                        KotlinParameterInfoHtml.styled("(", KotlinHighlightingColors.PARENTHESIS)
            } else ""
            val suffixHtml = if (isLastContextParameter) KotlinParameterInfoHtml.styled(")", KotlinHighlightingColors.PARENTHESIS) else ""
            updateParameterInfoState(
                parameterText, shouldHighlight, markUsedUnusedParameterBorder, parameterInfoState,
                innerHighlightStart = prefix.length,
                innerHighlightEnd = prefix.length + paramName.length,
                html = prefixHtml + contextParameterHtmlList[parameterIndex] + suffixHtml,
                parameterIndex = valueParameterTextList.size + parameterIndex,
            )
        }

        private fun updateParameterInfoState(
            parameterText: String,
            shouldHighlight: Boolean,
            markUsedUnusedParameterBorder: Boolean,
            parameterInfoState: ParameterInfoState,
            innerHighlightStart: Int = 0,
            innerHighlightEnd: Int = parameterText.length,
            html: String,
            defaultValueHtml: String? = null,
            parameterIndex: Int,
        ) = with(parameterInfoState) {
            argumentIndex++
            if (signatureParts.isNotEmpty()) {
                signatureParts.add(SignaturePart.Text(","))
                if (markUsedUnusedParameterBorder) {
                    // This is used to "disable" the used parameters when in "named mode" and there are more unused parameters.
                    // See NamedParameter3.kt test. Disabling them gives a visual cue that they are already used.
                    signatureParts.add(SignaturePart.Parameter("", isHighlighted = true))
                    isDisabledBeforeHighlight = true
                    wasParameterHighlighted = true
                }
                signatureParts.add(SignaturePart.Text(" "))
            }
            if (shouldHighlight) {
                wasParameterHighlighted = true
            }
            signatureParts.add(
                SignaturePart.Parameter(
                    parameterText, shouldHighlight, innerHighlightStart, innerHighlightEnd, html, defaultValueHtml, parameterIndex
                )
            )
        }

        fun toUiModel(
            currentParameterIndex: Int,
            appendNoParametersMessage: Boolean = true,
        ): UiModel? {
            val currentArgumentIndex = min(currentParameterIndex, arguments.size)
            if (currentArgumentIndex < 0) return null
            val highlightParameterIndex = calculateHighlightParameterIndex(currentParameterIndex)
            val parameterInfoState = ParameterInfoState()

            if (valueArguments.isNotEmpty()) {
                for ((argumentPosition, valueArgument) in valueArguments.withIndex()) {
                    val argumentExpression = valueArgument.getArgumentExpression()
                    var parameterIndex: Int?
                    var onMapped: (_: Int) -> Unit
                    if (argumentExpression in contextArgumentToParameterIndexMap) {
                        parameterIndex = contextArgumentToParameterIndexMap[argumentExpression]
                        onMapped = { index ->
                            parameterInfoState.usedContextParameterIndices += index
                            parameterInfoState.argumentIndex++
                        }

                    } else {
                        if (valueArgument == firstArgumentInNamedMode) {
                            parameterInfoState.namedMode = true
                        }
                        parameterIndex = valueArgumentToParameterIndexMap[argumentExpression]
                            ?: argumentPosition.takeIf {
                                argumentExpression == null &&
                                        !parameterInfoState.namedMode &&
                                        argumentPosition == valueArguments.lastIndex &&
                                        currentArgumentIndex == arguments.size &&
                                        it < valueParameterTextList.size
                            }
                        onMapped = { _ ->
                            appendValueParameter(
                                parameterIndex,
                                shouldHighlight = parameterIndex == highlightParameterIndex,
                                valueArgument.isNamed(),
                                parameterInfoState = parameterInfoState
                            )
                        }
                    }
                    processArgument(currentArgumentIndex, parameterIndex, parameterInfoState, onMapped)
                }

                appendValueParameters(parameterInfoState, highlightParameterIndex)
                appendContextParameters(parameterInfoState, highlightParameterIndex)
            } else {
                // This is for array get/set calls which don't have KtValueArguments.
                for (argument in arguments) {
                    processArgument(
                        currentArgumentIndex,
                        valueArgumentToParameterIndexMap[argument],
                        parameterInfoState
                    ) { parameterIndex ->
                        appendValueParameter(
                            parameterIndex,
                            shouldHighlight = parameterIndex == highlightParameterIndex,
                            parameterInfoState = parameterInfoState
                        )
                    }
                }
                appendValueParameters(parameterInfoState, highlightParameterIndex)
                appendContextParameters(parameterInfoState, highlightParameterIndex)
            }

            if (appendNoParametersMessage && parameterInfoState.signatureParts.isEmpty()) {
                parameterInfoState.signatureParts.add(SignaturePart.Text(CodeInsightBundle.message("parameter.info.no.parameters")))
            }

            // Disabled when there are too many arguments.
            val namedContextParamCount = contextParameterTextList.size - unnamedContextParamLocalIndices.size
            val allParametersUsed = parameterInfoState.usedParameterIndices.size == valueParameterTextList.size + namedContextParamCount
            val afterTrailingComma = arguments.isNotEmpty() && currentArgumentIndex == arguments.size
            val isInPositionToEnterArgument = !supportsTrailingCommas && afterTrailingComma
            val isAfterMappedArgs = currentArgumentIndex > parameterInfoState.lastMappedArgumentIndex
            val tooManyArgs =
                allParametersUsed && (isInPositionToEnterArgument || parameterInfoState.hasUnmappedArgument) && (isAfterMappedArgs || parameterInfoState.namedMode)

            val hasTypeMismatchBeforeCurrent = mismatchedArgumentIndices.any { it < currentParameterIndex }
            val isDisabled = tooManyArgs || hasTypeMismatchBeforeCurrent || parameterInfoState.hasUnmappedArgumentBeforeCurrent

            return UiModel(
                SignatureModel(parameterInfoState.signatureParts),
                isDisabled,
                parameterInfoState.isDisabledBeforeHighlight,
            )
        }

        private fun calculateHighlightParameterIndex(currentArgumentIndex: Int): Int? {
            val currentArgument = arguments.getOrNull(currentArgumentIndex)
            if (currentArgument != null) {
                return valueArgumentToParameterIndexMap[currentArgument] ?: contextArgumentToParameterIndexMap[currentArgument]
            }
            // If last argument is for a vararg parameter, then the argument about to be entered at the cursor should also be
            // for that same vararg parameter.
            if (arguments.isEmpty() || currentArgumentIndex != arguments.size) {
                return null
            }
            return lastArgumentVarargParameterIndex
        }

        private fun appendValueParameters(parameterInfoState: ParameterInfoState, highlightParameterIndex: Int?) {
            for (parameterIndex in valueParameterTextList.indices) {
                if (parameterIndex in parameterInfoState.usedParameterIndices) continue
                appendValueParameter(
                    parameterIndex,
                    shouldHighlight = parameterIndex == highlightParameterIndex ||
                            (highlightParameterIndex == null && !parameterInfoState.namedMode && !parameterInfoState.wasParameterHighlighted),
                    markUsedUnusedParameterBorder = parameterInfoState.namedMode && !parameterInfoState.wasParameterHighlighted,
                    parameterInfoState = parameterInfoState
                )
            }
        }

        private fun appendContextParameters(
            parameterInfoState: ParameterInfoState,
            highlightParameterIndex: Int?,
        ) {
            if (contextParameterTextList.isEmpty()) return

            val orderedAbsoluteIndices = buildList {
                addAll(parameterInfoState.usedContextParameterIndices)
                for (localIndex in contextParameterTextList.indices) {
                    val absoluteIndex = valueParameterTextList.size + localIndex
                    if (absoluteIndex !in parameterInfoState.usedParameterIndices) {
                        add(absoluteIndex)
                    }
                }
            }

            if (orderedAbsoluteIndices.isEmpty()) return

            orderedAbsoluteIndices.forEachIndexed { index, absoluteIndex ->
                val indexInContextParametersList = absoluteIndex - valueParameterTextList.size
                val isAlreadyProvided = absoluteIndex in parameterInfoState.usedContextParameterIndices
                val isUnnamed = indexInContextParametersList in unnamedContextParamLocalIndices
                appendContextParameter(
                    parameterIndex = indexInContextParametersList,
                    isFirstContextParameter = index == 0,
                    isLastContextParameter = index == orderedAbsoluteIndices.lastIndex,
                    shouldHighlight = absoluteIndex == highlightParameterIndex ||
                            (!isAlreadyProvided && !isUnnamed && highlightParameterIndex == null && !parameterInfoState.wasParameterHighlighted),
                    markUsedUnusedParameterBorder = index == 0 && parameterInfoState.namedMode && !parameterInfoState.wasParameterHighlighted,
                    parameterInfoState,
                )
            }
        }

        private fun processArgument(
            currentArgumentIndex: Int,
            parameterIndex: Int?,
            parameterInfoState: ParameterInfoState,
            onMapped: (parameterIndex: Int) -> Unit,
        ) {
            if (parameterIndex == null) {
                parameterInfoState.hasUnmappedArgument = true
                if (parameterInfoState.argumentIndex < currentArgumentIndex) {
                    parameterInfoState.hasUnmappedArgumentBeforeCurrent = true
                }
                parameterInfoState.argumentIndex++
                return
            }
            parameterInfoState.lastMappedArgumentIndex = parameterInfoState.argumentIndex
            if (!parameterInfoState.usedParameterIndices.add(parameterIndex)) return
            onMapped(parameterIndex)
        }
    }

    /**
     * The colored presentation of a call candidate. Its parameters come in the order of [CallInfo.toUiModel].
     */
    class CallSignaturePresentation internal constructor(val callInfo: CallInfo, useMultilineParameters: Boolean) : SignatureHtmlPresentation {
        override val parameters: List<CallParameterPresentation>

        override val deprecated: Boolean
            get() = callInfo.isDeprecated

        init {
            val parts = callInfo.toUiModel(callInfo.arguments.size)?.signatureModel?.parts.orEmpty()
            val parameterParts = parts.filterIsInstance<SignaturePart.Parameter>().filter { it.parameterIndex != null }
            // The multiline mode puts each parameter on its own line.
            val breakLines = useMultilineParameters && parts.size > SINGLE_LINE_PARAMETERS_COUNT
            parameters = if (parameterParts.isEmpty()) {
                listOf(CallParameterPresentation(KotlinParameterInfoHtml.plain(CodeInsightBundle.message("parameter.info.no.parameters")), null, null))
            } else {
                parameterParts.mapIndexed { index, part ->
                    CallParameterPresentation(if (breakLines && index > 0) "<br>" + part.html else part.html, part.defaultValueHtml, part.parameterIndex)
                }
            }
        }

        internal fun computeState(currentArgumentIndex: Int): SignatureState {
            val uiModel = callInfo.toUiModel(currentArgumentIndex) ?: return SignatureState(-1, emptySet(), false)
            val highlightedParameterIndex = uiModel.signatureModel.parts
                .firstOrNull { it is SignaturePart.Parameter && it.isHighlighted && it.parameterIndex != null }
                ?.let { (it as SignaturePart.Parameter).parameterIndex }
            val currentParameter = if (highlightedParameterIndex == null) -1 else parameters.indexOfFirst { it.parameterIndex == highlightedParameterIndex }
            val mismatchedParameters = parameters.filterTo(mutableSetOf()) { it.parameterIndex in callInfo.mismatchedParameterIndices }
            return SignatureState(currentParameter, mismatchedParameters, !uiModel.isDisabled)
        }
    }

    /**
     * A colored parameter of [CallSignaturePresentation].
     *
     * @property parameterIndex The index of the parameter in the candidate, as [SignaturePart.Parameter.parameterIndex] gives it.
     */
    class CallParameterPresentation internal constructor(
        override val nameAndType: String,
        override val defaultValue: String?,
        val parameterIndex: Int?,
    ) : ParameterHtmlPresentation

    data class CallStringRepresentation(
        val beforeParameters: String,
        val afterParameters: String,
    ) {
        companion object {
            context(_: KaSession)
            fun createCallStringRepresentation(candidateSignature: KaFunctionSignature<KaFunctionSymbol>): CallStringRepresentation {
                val beforeParameters = buildString {
                    candidateSignature.receiverType?.let {
                        append(KaRenderer.withShortDenotableSubtypes.renderToString(it))
                        append(".")
                    }
                    val name = when (val symbol = candidateSignature.symbol) {
                        is KaConstructorSymbol -> (symbol.containingDeclaration as? KaClassSymbol)?.name
                        else -> symbol.name
                    }
                    append(name?.render())
                }
                val afterParameters = buildString {
                    when (candidateSignature.symbol) {
                        is KaConstructorSymbol -> {}
                        else -> {
                            append(": ")
                            append(KaRenderer.withShortDenotableSupertypes.renderToString(candidateSignature.returnType))
                        }
                    }
                }
                return CallStringRepresentation(beforeParameters, afterParameters)
            }
        }
    }

}

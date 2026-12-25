// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages

import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiSuperMethodUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.refactoring.changeSignature.CallerUsageInfo
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.ContainerUtil
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.components.compositeScope
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.errors
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.isSuccessful
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassifierSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.defaultValue
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.psi.deleteValueArgument
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.codeinsight.utils.addTypeArguments
import org.jetbrains.kotlin.idea.codeinsight.utils.getRenderedTypeArguments
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.DISPATCH_RECEIVER_INDEX
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfoBase
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinParameterInfo
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.introduceVariable.K2IntroduceVariableHandler
import org.jetbrains.kotlin.idea.k2.refactoring.util.collectContextParameterValues
import org.jetbrains.kotlin.idea.k2.refactoring.util.createContextArgumentReplacementMapForFunctionCall
import org.jetbrains.kotlin.idea.k2.refactoring.util.createReplacementReceiverArgumentExpression
import org.jetbrains.kotlin.idea.refactoring.canMoveLambdaOutsideParentheses
import org.jetbrains.kotlin.idea.refactoring.isInsideOfCallerBody
import org.jetbrains.kotlin.idea.refactoring.moveFunctionLiteralOutsideParentheses
import org.jetbrains.kotlin.idea.refactoring.replaceListPsiAndKeepDelimiters
import org.jetbrains.kotlin.idea.refactoring.updateSimpleName
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.search.KotlinSearchUsagesSupport
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtOperationExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtTypeParameterListOwner
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.createExpressionByPattern
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getParentOfTypeAndBranch
import org.jetbrains.kotlin.psi.psiUtil.getPossiblyQualifiedCallExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isTopLevelKtOrJavaMember
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlin.resolution.KtResolvableCall
import org.jetbrains.kotlin.types.expressions.OperatorConventions

internal class KotlinFunctionCallUsage(
    element: KtCallElement,
    private val callee: PsiElement
) : UsageInfo(element), KotlinBaseChangeSignatureUsage, WithContextParameters {

    /**
     * The arguments of the call, by the old parameter index.
     *
     * @property indexToExpMap one argument for each parameter, the receiver at [Int.MAX_VALUE]
     * @property varargIndexToExpressions all arguments of each vararg parameter, an empty list for a vararg parameter without arguments
     * @property varargIndexToArrayFunction the function that makes the array of each vararg parameter of its arguments, such as
     * `intArrayOf` for `vararg a: Int` and `arrayOf<String>` for `vararg a: String`
     * @property localNamesAtCall the names of the local declarations visible at the call, if the implicit dispatch receiver of a member
     * extension is the innermost implicit receiver there; else null
     * @property inferredTypeArguments the type arguments that the call infers; null if it has explicit ones or infers none
     */
    private data class CallArguments(
        val indexToExpMap: Map<Int, SmartPsiElementPointer<KtExpression>>,
        val varargIndexToExpressions: Map<Int, List<SmartPsiElementPointer<KtExpression>>>,
        val varargIndexToArrayFunction: Map<Int, String>,
        val localNamesAtCall: Set<String>?,
        val inferredTypeArguments: InferredTypeArguments?,
    )

    /**
     * @property text the type arguments with fully qualified types, such as `<kotlin.Int>`
     * @property indicesInSignature the indices of the type parameters that the types of the parameters and of the receiver use
     */
    private class InferredTypeArguments(val text: String, val typeParameterCount: Int, val indicesInSignature: List<Int>)

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
    private val callArguments: CallArguments? = allowAnalysisFromWriteAction {
        allowAnalysisOnEdt {
            analyze(element) {
                val resolutionAttempt = element.tryResolveCall()
                val functionCall = resolutionAttempt?.single?.function
                    ?: return@allowAnalysisOnEdt null
                if (!resolutionAttempt.isSuccessful && (functionCall.signature.valueParameters.size != element.valueArguments.size ||
                            resolutionAttempt.errors.firstOrNull()?.diagnostic is KaFirDiagnostic.NamedParameterNotFound)
                ) {
                    //don't update broken call sites e.g. if new parameter is added as follows
                    //first add new argument to all function usages and only then call refactoring to update function hierarchy
                    return@allowAnalysisOnEdt null
                }
                val receiverOffset = if (callee is KtCallableDeclaration && callee.receiverTypeReference != null) 1 else 0
                val map = mutableMapOf<Int, SmartPsiElementPointer<KtExpression>>()
                val varargIndexToExpressions = mutableMapOf<Int, MutableList<SmartPsiElementPointer<KtExpression>>>()

                val oldIdxMap: Map<KaValueParameterSymbol, Int> =
                    functionCall.signature.valueParameters.mapIndexed { idx, s -> s.symbol to (idx + receiverOffset) }.toMap()
                val varargIndexToArrayFunction = functionCall.signature.valueParameters.withIndex()
                    .filter { (_, signature) -> signature.symbol.isVararg }
                    .associate { (idx, signature) ->
                        val arguments = functionCall.valueArgumentMapping.filterValues { it.symbol == signature.symbol }.keys
                        (idx + receiverOffset) to findArrayFunction(signature.symbol.returnType, signature.returnType, arguments)
                    }
                functionCall.valueArgumentMapping.forEach { [expr, variableSymbol] ->
                    val oldIndex = oldIdxMap[variableSymbol.symbol]!!
                    map[oldIndex] = expr.createSmartPointer()
                    if (variableSymbol.symbol.isVararg) {
                        varargIndexToExpressions.getOrPut(oldIndex) { mutableListOf() } += expr.createSmartPointer()
                    }
                }
                for ((key, value) in oldIdxMap) {
                    if (key.isVararg) varargIndexToExpressions.getOrPut(value) { mutableListOf() }
                    if (!map.containsKey(value)) {
                        key.defaultValue?.let {
                            //create copy because the (unused) parameter might be removed during introduce parameter refactoring
                            map[value] = (it.copy() as KtExpression).createSmartPointer()
                        }
                    }
                }
                var localNamesAtCall: Set<String>? = null
                if (functionCall.extensionReceiver != null) {
                    val dispatchReceiver = functionCall.dispatchReceiver
                    if (dispatchReceiver is KaImplicitReceiverValue) {
                        val scopeContext = element.containingKtFile.scopeContext(element)
                        if (scopeContext.implicitReceivers.firstOrNull()?.ownerSymbol == dispatchReceiver.symbol) {
                            localNamesAtCall = scopeContext.compositeScope { it is KaScopeKind.LocalScope }.getPossibleCallableNames()
                                .mapTo(mutableSetOf()) { it.asString() }
                        }
                    }
                    val dispatchReceiverExpression = when (dispatchReceiver) {
                        is KaImplicitReceiverValue -> (dispatchReceiver.symbol as? KaClassifierSymbol)?.takeIf { it !is KaAnonymousObjectSymbol }
                            ?.let { KtPsiFactory.contextual(callee).createExpression("this@" + it.name!!.asString()) }
                        else -> null
                    }
                    dispatchReceiverExpression?.let { map[DISPATCH_RECEIVER_INDEX] = it.createSmartPointer() }
                }
                val receiver = ((functionCall.extensionReceiver
                    ?: functionCall.dispatchReceiver) as? KaExplicitReceiverValue)?.expression
                if (receiver != null) {
                    val receiverPointer = receiver.createSmartPointer()
                    if (receiverOffset > 0) map[0] = receiverPointer
                    map[Int.MAX_VALUE] = receiverPointer
                } else {
                    val symbol = ((functionCall.extensionReceiver
                        ?: functionCall.dispatchReceiver) as? KaImplicitReceiverValue)?.symbol
                    val thisText = if (symbol is KaClassifierSymbol && symbol !is KaAnonymousObjectSymbol) {
                        "this@" + symbol.name!!.asString()
                    } else {
                        "this"
                    }
                    map[Int.MAX_VALUE] = KtPsiFactory.contextual(callee).createExpression(thisText).createSmartPointer()
                }
                return@allowAnalysisOnEdt CallArguments(
                    map, varargIndexToExpressions, varargIndexToArrayFunction, localNamesAtCall,
                    findInferredTypeArguments(element, functionCall.signature.symbol),
                )
            }
        }
    }

    context(_: KaSession)
    private fun findInferredTypeArguments(call: KtCallElement, function: KaFunctionSymbol): InferredTypeArguments? {
        if (call !is KtCallExpression || call.typeArgumentList != null) return null
        val text = getRenderedTypeArguments(call) ?: return null
        val signatureTypes = buildList {
            function.valueParameters.mapTo(this) { it.returnType }
            function.contextParameters.mapTo(this) { it.returnType }
            addAll(listOfNotNull(function.receiverType))
        }
        val psiFactory = KtPsiFactory(call.project)
        val namesInSignature = signatureTypes.flatMapTo(HashSet()) {
            findUnqualifiedTypeNames(KaRenderer.withQualifiedNames.renderToString(it), psiFactory)
        }
        val typeParameters = function.typeParameters
        return InferredTypeArguments(text, typeParameters.size,
            typeParameters.indices.filter {
                typeParameters[it].name.asString() in namesInSignature
            })
    }

    /**
     * The type arguments, such as `<kotlin.Int>`, that this call needs after the change, as it cannot infer them any more: the types of
     * the old parameters use a type parameter that no type of the new ones uses. For example, `foo(1)` of `fun <T> foo(a: T)` that
     * becomes `fun <T> foo(i: Int)` needs them; it does not if the function keeps a parameter of the type `List<T>`.
     */
    internal fun findTypeArgumentsToAdd(changeInfo: KotlinChangeInfoBase): String? {
        val inferred = callArguments?.inferredTypeArguments ?: return null
        // An overrider may name its type parameters differently, so they are matched by the index.
        val typeParameterNames = when (val method = changeInfo.method) {
            is KtConstructor<*> -> method.containingClassOrObject?.typeParameters.orEmpty().map { it.name }
            is KtTypeParameterListOwner -> method.typeParameters.map { it.name }
            is PsiMethod -> {
                val classTypeParameters = method.containingClass?.takeIf { method.isConstructor }
                    ?.typeParameters?.toList().orEmpty()
                (classTypeParameters + method.typeParameters.toList()).map { it.name }
            }
            else -> return null
        }
        if (typeParameterNames.size != inferred.typeParameterCount) return null
        val psiFactory = KtPsiFactory(project)
        val newNames = changeInfo.newParameters.flatMapTo(HashSet()) { findUnqualifiedTypeNames(it.currentType.text.orEmpty(), psiFactory) }
        return inferred.text.takeIf { inferred.indicesInSignature.any { typeParameterNames[it] !in newNames } }
    }

    internal fun addLostTypeArguments(changeInfo: KotlinChangeInfoBase) {
        val call = element as? KtCallElement ?: return
        findTypeArgumentsToAdd(changeInfo)?.let { addTypeArguments(call, it, call.project) }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
    private val contextParameters: Map<Int, SmartPsiElementPointer<KtExpression>>? = allowAnalysisFromWriteAction {
        allowAnalysisOnEdt {
            analyze(element) {
                createContextArgumentReplacementMapForFunctionCall(element)
            }
        }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
    private val explicitToImplicitExtensionReceiver: Pair<String?, String?> =
        allowAnalysisFromWriteAction {
            allowAnalysisOnEdt {
                analyze(element) {
                    val receiverValue = element.tryResolveCall()?.single?.function?.extensionReceiver
                    when (val receiver = (receiverValue as? KaSmartCastedReceiverValue)?.original ?: receiverValue) {
                        is KaExplicitReceiverValue -> receiver.expression.text to null
                        is KaImplicitReceiverValue -> {
                            val symbol = receiver.symbol
                            val thisText = if (symbol is KaClassifierSymbol && symbol !is KaAnonymousObjectSymbol) {
                                "this@" + symbol.name!!.asString()
                            } else {
                                "this"
                            }
                            null to thisText
                        }
                        else -> null to null
                    }
                }
            }
        }

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
    private val onReceiver  = allowAnalysisFromWriteAction { allowAnalysisOnEdt { analyze(element) { onReceiver(element) } } }

    context(_: KaSession)
    private fun onReceiver(element: KtResolvableCall): Boolean {
        val call = element.resolveSuccessfulCall()?.simple ?: return false
        val receiverValue = (call.dispatchReceiver ?: call.extensionReceiver)?.let { (it as? KaSmartCastedReceiverValue)?.original ?: it }

        if ((receiverValue as? KaImplicitReceiverValue)?.symbol is KaReceiverParameterSymbol) return true

        return receiverValue is KaExplicitReceiverValue &&
                (receiverValue.expression as? KtResolvableCall)?.let { onReceiver(it) } == true
    }

    override fun getContextParametersValues(changeInfo: KotlinChangeInfoBase): List<String> =
        collectContextParameterValues(changeInfo) { callArguments?.indexToExpMap?.get(it.oldIndex) }

    override fun processUsage(
      changeInfo: KotlinChangeInfoBase,
      element: KtElement,
      allUsages: Array<out UsageInfo>
    ): KtElement? {
        if (element !is KtCallElement) return null
        processUsageAndGetResult(changeInfo, element, allUsages)
        return null
    }

    fun processUsageAndGetResult(
        changeInfo: KotlinChangeInfoBase,
        element: KtCallElement,
        allUsages: Array<out UsageInfo>,
    ): KtElement? {
        var result: KtElement? = element

        (element.calleeExpression as? KtSimpleNameExpression)?.updateSimpleName(changeInfo)

        if (element.valueArgumentList == null && changeInfo.isParameterSetOrOrderChanged && element.lambdaArguments.isNotEmpty()) {
            val anchor = element.typeArgumentList ?: element.calleeExpression
            if (anchor != null) {
                element.addAfter(KtPsiFactory(element.project).createCallArguments("()"), anchor)
            }
        }
        if (element.valueArgumentList != null) {
            if (changeInfo.isParameterSetOrOrderChanged) {
                result = updateArgumentsAndReceiver(changeInfo, element, allUsages)
            } else {
                changeArgumentNames(changeInfo, element)
            }
        }

        if (changeInfo.newParameters.isEmpty() && element is KtSuperTypeCallEntry) {
            val enumEntry = element.getStrictParentOfType<KtEnumEntry>()
            if (enumEntry != null && enumEntry.initializerList == element.parent) {
                val initializerList = enumEntry.initializerList
                enumEntry.deleteChildRange(enumEntry.getColon() ?: initializerList, initializerList)
            }
        }

        return result
    }

    internal fun canPreserveExplicitDispatchReceiver(changeInfo: KotlinChangeInfoBase): Boolean {
        val element = element as? KtCallElement ?: return false
        val argumentMapping = callArguments?.indexToExpMap ?: return false
        val fullCallElement = element.getQualifiedExpressionForSelector() ?: element
        return getExplicitDispatchReceiverToPreserve(changeInfo, fullCallElement, argumentMapping) != null
    }

    class ArgumentInfo(
        val parameter: KotlinParameterInfo,
        val parameterIndex: Int,
        val resolvedArgument: SmartPsiElementPointer<KtExpression>?,
        val receiverValue: String?
    ) {
        val wasNamed: Boolean = (resolvedArgument?.element?.parent as? KtValueArgument)?.isNamed() == true

        var name: String? = null
            private set

        fun makeNamed() {
            name = parameter.getInheritedName(null)//todo
        }

        fun shouldSkip(): Boolean {
            val defaultValue = parameter.defaultValue
            return defaultValue != null && resolvedArgument?.let { defaultValue.text == it.element?.text } != false //&& mainValueArgument == null
        }
    }

    private fun ArgumentInfo.getArgumentByDefaultValue(
        element: KtCallElement,
        allUsages: Array<out UsageInfo>,
        psiFactory: KtPsiFactory
    ): KtValueArgument {
        val isInsideOfCallerBody = element.isInsideOfCallerBody(allUsages) { isCaller(it) }
        val defaultValueForCall = parameter.defaultValueForCall
        val argValue = when {
            isInsideOfCallerBody -> psiFactory.createExpression(parameter.name)
            defaultValueForCall != null -> substituteReferences(
                defaultValueForCall,
                parameter.defaultValueParameterReferences,
                psiFactory,
            )

            else -> null
        }

        val argName = (if (isInsideOfCallerBody) null else name)?.let { Name.identifier(it) }
        return psiFactory.createArgument(argValue ?: psiFactory.createExpression("0"), argName).apply {
            if (argValue == null) {
                getArgumentExpression()?.delete()
            }
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)//under potemkin progress
    private fun updateArgumentsAndReceiver(
        changeInfo: KotlinChangeInfoBase,
        element: KtCallElement,
        allUsages: Array<out UsageInfo>,
    ): KtElement? {
        val (indexToExpMap, varargIndexToExpressions) = callArguments ?: return null
        val fullCallElement = element.getQualifiedExpressionForSelector() ?: element

        val oldArguments = element.valueArguments
        val newParameters = changeInfo.newParameters.filter { changeInfo.receiverParameterInfo != it && !it.isContextParameter }

        val contextValues = getContextParametersValues(changeInfo)

        val purelyNamedCall = element is KtCallExpression && oldArguments.isNotEmpty() && oldArguments.all { it.isNamed() }

        val newReceiverInfo = changeInfo.receiverParameterInfo
        val originalReceiverInfo = changeInfo.oldReceiverInfo

        val newArgumentInfos = newParameters.asSequence().withIndex().map {
            val (index, param) = it
            val oldIndex = param.oldIndex
            val resolvedArgument = if (param.wasContextParameter) contextParameters?.get(param.oldIndex) else indexToExpMap[oldIndex]
            val receiverValue = if (oldIndex == originalReceiverInfo?.oldIndex && !param.wasContextParameter) {
                val explicitExtensionReceiver = explicitToImplicitExtensionReceiver.first
                if (PsiTreeUtil.isAncestor(changeInfo.method, element, false)) {
                    if (onReceiver) {
                        param.name + (if (explicitExtensionReceiver != null) ".$explicitExtensionReceiver" else "")
                    } else {
                        explicitExtensionReceiver ?: param.name
                    }
                } else {
                    explicitExtensionReceiver ?: explicitToImplicitExtensionReceiver.second
                }
            } else null
            ArgumentInfo(param, index, resolvedArgument, receiverValue)
        }.toList()

        // `s?.bar()` becomes `s?.let { bar(it) }` when the receiver becomes a value argument
        val safeCallReceiverArgument = if (fullCallElement is KtSafeQualifiedExpression && newReceiverInfo == null) {
            newArgumentInfos.firstOrNull { it.receiverValue != null }
        } else null
        val implicitLambdaParameter = StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME.asString()
        val safeCallLambdaParameter = safeCallReceiverArgument?.let { argument ->
            fun KtNameReferenceExpression.isImplicitLambdaParameter(): Boolean = getReferencedName() == implicitLambdaParameter
            val usesImplicitLambdaParameter = element.valueArguments.any { valueArgument ->
                val expression = valueArgument.getArgumentExpression() ?: return@any false
                (expression as? KtNameReferenceExpression)?.isImplicitLambdaParameter() == true ||
                        expression.anyDescendantOfType<KtNameReferenceExpression> { it.isImplicitLambdaParameter() }
            }
            if (usesImplicitLambdaParameter) argument.parameter.name else implicitLambdaParameter
        }

        val lastParameterIndex = newParameters.lastIndex
        val canMixArguments = element.languageVersionSettings.supportsFeature(LanguageFeature.MixedNamedArgumentsInTheirOwnPosition)
        var firstNamedIndex = newArgumentInfos.firstOrNull {
            !canMixArguments && it.wasNamed ||
                    it.parameter.isNewParameter && it.parameter.defaultValue != null ||
                    it.shouldSkip()
        }?.parameterIndex

        if (firstNamedIndex == null) {
            val lastNonDefaultArgIndex = (lastParameterIndex downTo 0).firstOrNull { !newArgumentInfos[it].shouldSkip() } ?: -1
            firstNamedIndex = (0..lastNonDefaultArgIndex).firstOrNull { newArgumentInfos[it].shouldSkip() }
        }

        val lastPositionalIndex = if (firstNamedIndex != null) firstNamedIndex - 1 else lastParameterIndex
        val namedRange = lastPositionalIndex + 1..lastParameterIndex
        for ((index, argument) in newArgumentInfos.withIndex()) {
            if (purelyNamedCall || argument.wasNamed || index in namedRange) {
                argument.makeNamed()
            }
        }

        val psiFactory = KtPsiFactory(element.project)

        val newArgumentList = psiFactory.createCallArguments("()").apply {
            for (argInfo in newArgumentInfos) {
                if (argInfo.shouldSkip()) continue

                val name = argInfo.name?.let { Name.identifier(it) }

                if (argInfo.receiverValue != null) {
                    val value = if (argInfo === safeCallReceiverArgument) safeCallLambdaParameter!! else argInfo.receiverValue
                    appendValueArgument(psiFactory.createArgument(psiFactory.createExpression(value), name))
                    continue
                }

                when (val resolvedArgument = argInfo.resolvedArgument) {
                    null -> {
                        if (!argInfo.parameter.wasContextParameter && varargIndexToExpressions[argInfo.parameter.oldIndex]?.isEmpty() == true) continue
                        val argument = argInfo.getArgumentByDefaultValue(element, allUsages, psiFactory)
                        appendValueArgument(argument)
                    }
                    else -> {
                        val varargExpressions = varargIndexToExpressions[argInfo.parameter.oldIndex]
                        if (!argInfo.parameter.wasContextParameter && varargExpressions != null && varargExpressions.size > 1) {
                            varargExpressions
                                .mapNotNull { it.element?.parent as? KtValueArgument }
                                .sortedBy { it.startOffset }
                                .forEach { appendValueArgument(it) }
                            continue
                        }

                        val expression = resolvedArgument.element ?: continue
                        if (!expression.isPhysical) {
                            appendValueArgument(psiFactory.createArgument(expression, name))
                            continue
                        }
                        var newArgument: KtValueArgument = expression.parent as? KtValueArgument ?: continue
                        if (newArgument.getArgumentName()?.asName != name || newArgument is KtLambdaArgument) {
                            newArgument = psiFactory.createArgument(newArgument.getArgumentExpression(), name)
                        }
                        appendValueArgument(newArgument)
                    }
                }
            }
        }
        val receiver: PsiElement? = if (newReceiverInfo?.oldIndex != originalReceiverInfo?.oldIndex && newReceiverInfo != null) {
            createReplacementReceiverArgumentExpression(psiFactory, newReceiverInfo, indexToExpMap, contextParameters)
        } else {
            null
        }
        val dispatchReceiverToPreserve = getExplicitDispatchReceiverToPreserve(changeInfo, fullCallElement, indexToExpMap)
        val receiverToUse = if (dispatchReceiverToPreserve != null) {
            getLabeledThisReceiverArgument(receiver, element, psiFactory)
        } else {
            receiver
        }

        newArgumentList.arguments.singleOrNull()?.let {
            if (it.getArgumentExpression() == null) {
                newArgumentList.deleteValueArgument(it)
            }
        }

        val lastOldArgument = oldArguments.lastOrNull()
        val lastNewParameter = newParameters.lastOrNull()
        val oldLastResolvedArgument = indexToExpMap[lastNewParameter?.oldIndex ?: -1]?.element
        val lambdaArgumentNotTouched = lastOldArgument is KtLambdaArgument && oldLastResolvedArgument == lastOldArgument

        if (lambdaArgumentNotTouched) {
            newArgumentList.deleteValueArgument(newArgumentList.arguments.last())
        } else {
            val lambdaArguments = element.lambdaArguments
            if (lambdaArguments.isNotEmpty()) {
                element.deleteChildRange(lambdaArguments.first(), lambdaArguments.last())
            }
        }

        val oldArgumentList = element.valueArgumentList ?: throw AssertionError("Argument list is expected: " + element.text)
        for (argument in replaceListPsiAndKeepDelimiters(changeInfo, oldArgumentList, newArgumentList) { arguments }.arguments) {
            if (argument.getArgumentExpression() == null) argument.delete()
        }

        var newElement: KtElement = element
        if (newReceiverInfo?.oldIndex != originalReceiverInfo?.oldIndex) {
            val replacingElement: PsiElement = if (newReceiverInfo != null) {
                psiFactory.createExpressionByPattern("$0.$1", receiverToUse!!, element)
            } else {
                element.copy()
            }

            newElement = fullCallElement.replace(replacingElement) as KtElement
            if (safeCallReceiverArgument != null) {
                val lambdaParameterPrefix =
                    if (safeCallLambdaParameter == implicitLambdaParameter) "" else "$safeCallLambdaParameter -> "
                newElement = newElement.replace(
                    psiFactory.createExpressionByPattern("$0?.let { $lambdaParameterPrefix$1 }", safeCallReceiverArgument.receiverValue!!, newElement)
                ) as KtElement
            }
            if (dispatchReceiverToPreserve != null) {
                newElement.qualifyNestedThisExpressions()
                newElement = newElement.replace(psiFactory.createExpression("with(${dispatchReceiverToPreserve.text}) {\n${newElement.text}\n}")) as KtElement
            }
            if (changeInfo is KotlinChangeInfo) {
                val declaration = changeInfo.methodDescriptor.method
                // A member of a class is called with its implicit dispatch receiver, and only a member of an object can be imported.
                if (declaration is KtCallableDeclaration && declaration.containingClassOrObject is KtObjectDeclaration) {
                    declaration.kotlinFqName?.let {
                        newElement.containingKtFile.addImport(it)
                    }
                }
            }
        }
        wrapIntoContextValues(newElement, contextValues, psiFactory) { currentElement ->
            (currentElement.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == currentElement } ?: currentElement
        }?.let { newElement = it }

        val newCallExpression = (newElement as? KtExpression)?.getPossiblyQualifiedCallExpression()
        if (newCallExpression != null && allowAnalysisFromWriteAction {
                allowAnalysisOnEdt {
                    analyze(newCallExpression) {
                        newCallExpression.canMoveLambdaOutsideParentheses(false)
                    }
                }
            }) {
            newCallExpression.moveFunctionLiteralOutsideParentheses()
        }
        shortenVarargArrayTypes(newElement)

        return newElement
    }

    private fun getLabeledThisReceiverArgument(
        receiver: PsiElement?,
        element: KtElement,
        psiFactory: KtPsiFactory,
    ): PsiElement? {
        if (receiver !is KtThisExpression || receiver.labelQualifier != null) return receiver
        val callableName = element.getStrictParentOfType<KtCallableDeclaration>()?.name ?: return receiver
        return psiFactory.createExpression("this@$callableName")
    }

    private fun getExplicitDispatchReceiverToPreserve(
        changeInfo: KotlinChangeInfoBase,
        fullCallElement: KtElement,
        argumentMapping: Map<Int, SmartPsiElementPointer<KtExpression>>,
    ): KtExpression? {
        if (changeInfo.oldReceiverInfo != null || changeInfo.receiverParameterInfo == null) return null
        if (changeInfo.newParameters.any { it != changeInfo.receiverParameterInfo && !it.isContextParameter }) return null
        if (callee !is KtCallableDeclaration || callee.isTopLevelKtOrJavaMember()) return null
        if (fullCallElement !is KtQualifiedExpression) return null

        val resolvedReceiver = (fullCallElement as? KtDotQualifiedExpression)?.receiverExpression?.mainReference?.resolve()
        if (resolvedReceiver is KtObjectDeclaration) return null
        return argumentMapping[Int.MAX_VALUE]?.element?.takeIf { it.isPhysical }
    }

    private fun changeArgumentNames(changeInfo: KotlinChangeInfoBase, element: KtCallElement) {
        for (argument in element.valueArguments) {
            val argumentName = argument.getArgumentName()
            val argumentNameExpression = argumentName?.referenceExpression ?: continue
            val referencedName = argumentNameExpression.getReferencedName()
            val parameterInfo = changeInfo.newParameters.find { it.oldName == referencedName } ?: continue
            val identifier = argumentNameExpression.getIdentifier() ?: continue
            val newName = if (callee is KtCallableDeclaration) parameterInfo.getInheritedName(callee) else parameterInfo.name
            identifier.replace(KtPsiFactory(project).createIdentifier(newName))
        }
    }

    /**
     * [expression] with each reference of [referenceMap] replaced by the argument of this call for its parameter, see
     * [KotlinParameterInfo.defaultValueParameterReferences]. A physical argument that [needSeparateVariable] is given to
     * [separateVariable], whose result replaces the reference.
     *
     * @param separateVariable by default, introduces a variable for the argument before the call and returns its name
     */
    internal fun substituteReferences(
        expression: KtExpression,
        referenceMap: MutableMap<PsiReference, Int>,
        psiFactory: KtPsiFactory,
        separateVariable: (KtExpression) -> KtExpression = { introduceVariable(it, psiFactory) },
    ): KtExpression {
        if (referenceMap.isEmpty()) return expression

        var newExpression = expression.copy() as KtExpression

        fun createNameCounterpartMap(from: KtElement, to: KtElement): Map<KtSimpleNameExpression, KtSimpleNameExpression> {
            return from.collectDescendantsOfType<KtSimpleNameExpression>().zip(to.collectDescendantsOfType<KtSimpleNameExpression>()).toMap()
        }

        val nameCounterpartMap = createNameCounterpartMap(expression, newExpression)

        fun separateVariableIfNeeded(argumentExpression: KtExpression): KtExpression {
            if (argumentExpression.isPhysical &&  //don't create variable for default value expression
                needSeparateVariable(argumentExpression)
                && PsiTreeUtil.getNonStrictParentOfType(
                    element,
                    KtConstructorDelegationCall::class.java,
                    KtSuperTypeListEntry::class.java,
                    KtParameter::class.java
                ) == null
            ) {
                return separateVariable(argumentExpression)
            }
            return argumentExpression
        }

        val varargArrays = mutableMapOf<Int, KtExpression?>()
        val replacements = ArrayList<Pair<KtExpression, KtExpression>>()
        loop@ for ([ref, paramIdx] in referenceMap.entries) {
            if (paramIdx == DISPATCH_RECEIVER_INDEX) {
                val thisExpression = nameCounterpartMap[ref.element]?.parent as? KtThisExpression ?: continue
                replacements += findDispatchReceiverReplacement(thisExpression, psiFactory)
                continue
            }
            val addReceiver: Boolean = paramIdx == Int.MAX_VALUE
            val argumentExpression = varargArrays.getOrPut(paramIdx) { createVarargArray(paramIdx, psiFactory, ::separateVariableIfNeeded) }
                ?: separateVariableIfNeeded(callArguments?.indexToExpMap?.get(paramIdx)?.element ?: continue)

            var expressionToReplace: KtExpression = nameCounterpartMap[ref.element] ?: continue
            val parent = expressionToReplace.parent

            if (parent is KtThisExpression) {
                expressionToReplace = parent
            }

            val thisQualified = expressionToReplace.getQualifiedExpressionForSelector()?.takeIf { it.receiverExpression is KtThisExpression }
            if (!addReceiver && thisQualified != null) {
                expressionToReplace = thisQualified
            }

            if (addReceiver && expressionToReplace !is KtThisExpression) {
                val callExpression = expressionToReplace.getParentOfTypeAndBranch<KtCallExpression>(true) { calleeExpression }
                when {
                    callExpression != null -> expressionToReplace = callExpression
                    parent is KtOperationExpression && parent.operationReference == expressionToReplace -> continue@loop
                }

                val replacement = psiFactory.createExpression("${argumentExpression.text}.${expressionToReplace.text}")
                replacements.add(expressionToReplace to replacement)
            } else {
                replacements.add(expressionToReplace to argumentExpression)
            }
        }

        // Sort by descending offset so that call arguments are replaced before call itself
        ContainerUtil.sort(replacements, Comparator<Pair<KtElement, KtElement>> { p1, p2 ->
            PsiUtil.compareElementsByPosition(p2.first, p1.first)
        })

        for ((expressionToReplace, replacingExpression) in replacements) {
            val replaced = expressionToReplace.replaced(replacingExpression)
            if (expressionToReplace == newExpression) {
                newExpression = replaced
            }
        }

        return newExpression
    }

    /**
     * The replacement of [thisExpression], `this@A` of the value of a member extension `fun B.foo()` of `class A`, by the dispatch receiver of
     * this call: its explicit dispatch receiver, `this@C` for the implicit one of a class `C`, else nothing, as the call has the same implicit
     * receiver. `this@C` is dropped too where it is the innermost implicit receiver and no local declaration has the name of the member.
     * For example, the value `this@A.a + a` and the call `A(1).foo()` in a function of the class `A` give `a + a1.a`, in `fun B.bar()` of `A`
     * or next to a local `val a` they give `this@A.a + a1.a`, and the call `A(2).foo()` in `with(A(1)) { }` gives `a + a1.a`.
     */
    private fun findDispatchReceiverReplacement(thisExpression: KtThisExpression, psiFactory: KtPsiFactory): Pair<KtExpression, KtExpression> {
        val dispatchReceiver = callArguments?.indexToExpMap?.get(DISPATCH_RECEIVER_INDEX)?.element
        val qualified = (thisExpression.parent as? KtDotQualifiedExpression)?.takeIf { it.receiverExpression == thisExpression }
        val selector = qualified?.selectorExpression
        val localNamesAtCall = callArguments?.localNamesAtCall
        val memberName = (selector as? KtNameReferenceExpression)?.getReferencedName()
            ?: ((selector as? KtCallExpression)?.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        val isDispatchReceiverImplied = localNamesAtCall != null && (memberName == null || memberName !in localNamesAtCall)
        if (dispatchReceiver != null && !isDispatchReceiverImplied) return thisExpression to dispatchReceiver
        if (selector == null) return thisExpression to psiFactory.createThisExpression()
        return qualified to selector
    }

    @OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
    private fun introduceVariable(argumentExpression: KtExpression, psiFactory: KtPsiFactory): KtExpression {
        var result = argumentExpression
        allowAnalysisFromWriteAction {
            allowAnalysisOnEdt {
                K2IntroduceVariableHandler.collectCandidateTargetContainersAndDoRefactoring(
                    project, null, argumentExpression,
                    isVar = false,
                    occurrencesToReplace = listOf(argumentExpression),
                    onNonInteractiveFinish = {
                        result = psiFactory.createExpression(it.name!!)
                    })
            }
        }
        return result
    }

    /**
     * The array of the arguments of the vararg parameter [parameterIndex], which a reference to the parameter stands for; null if the
     * parameter is not a vararg one. Each argument goes through [separateVariableIfNeeded] first. For example, `foo(1, 2)` and `foo(*a)` of
     * `fun foo(vararg a: Int)` give `intArrayOf(1, 2)` and `intArrayOf(*a)`, and `foo()` gives `intArrayOf()`.
     */
    private fun createVarargArray(
        parameterIndex: Int,
        psiFactory: KtPsiFactory,
        separateVariableIfNeeded: (KtExpression) -> KtExpression,
    ): KtExpression? {
        val arguments = callArguments?.varargIndexToExpressions?.get(parameterIndex) ?: return null
        val arrayFunction = callArguments.varargIndexToArrayFunction[parameterIndex] ?: return null
        val argumentTexts = arguments.mapNotNull { pointer ->
            val expression = pointer.element ?: return@mapNotNull null
            val spread = if ((expression.parent as? KtValueArgument)?.isSpread == true) { "*" } else { "" }
            spread + separateVariableIfNeeded(expression).text
        }
        val array = psiFactory.createExpression(argumentTexts.joinToString(", ", "$arrayFunction(", ")"))
        (array as? KtCallExpression)?.typeArgumentList?.putCopyableUserData(VARARG_ARRAY_TYPE_KEY, true)
        return array
    }

    /**
     * Shortens the fully qualified types of the vararg arrays that [createVarargArray] put into [call], importing them where needed:
     * `arrayOf<b.Item>(a)` becomes `arrayOf<Item>(a)` with `import b.Item`. Other qualified names of the call stay.
     */
    private fun shortenVarargArrayTypes(call: KtElement) {
        val typeArgumentLists = call.collectDescendantsOfType<KtTypeArgumentList> { it.getCopyableUserData(VARARG_ARRAY_TYPE_KEY) == true }
        for (typeArgumentList in typeArgumentLists) {
            typeArgumentList.putCopyableUserData(VARARG_ARRAY_TYPE_KEY, null)
            shortenReferences(typeArgumentList)
        }
    }
}

internal val VARARG_ARRAY_TYPE_KEY: Key<Boolean> = Key.create("VARARG_ARRAY_TYPE")

/** The names that [typeText] uses without a qualifier, such as `List` and `T` for `List<T>`; empty if it is not a type. */
private fun findUnqualifiedTypeNames(typeText: String, psiFactory: KtPsiFactory): List<String> =
    psiFactory.createTypeIfPossible(typeText)?.collectDescendantsOfType<KtUserType> { it.qualifier == null }
        ?.mapNotNull { it.referencedName }.orEmpty()

/** Whether an argument [element], which the new value of a call uses, is written into a variable before the call. */
internal fun needSeparateVariable(element: PsiElement): Boolean {
    return when (element) {
        is KtConstantExpression, is KtThisExpression, is KtSimpleNameExpression -> false
        is KtBinaryExpression if OperatorConventions.ASSIGNMENT_OPERATIONS.contains(element.operationToken) -> true
        is KtUnaryExpression if OperatorConventions.INCREMENT_OPERATIONS.contains(element.operationToken) -> true
        is KtCallExpression -> element.calleeExpression?.mainReference?.resolve() is KtConstructor<*>
        else -> element.children.any { needSeparateVariable(it) }
    }
}

/**
 * The function that makes the array of a vararg parameter of the declared element type [declaredType] and the element type [elementType]
 * at the call: `intArrayOf` for `vararg a: Int`, `arrayOf<T>` for another type, such as `arrayOf<IntArray>` for `vararg rows: IntArray`
 * and `arrayOf<Any>` for `vararg a: Any` called as `foo(1, 2)`. The type is fully qualified, as the call may not import it;
 * [shortenVarargArrayTypes] shortens it after the array is in the call. If the [arguments] alone give the type, it is left out: `arrayOf`
 * for `vararg a: T` called as `foo(1, 2)`.
 */
context(_: KaSession)
private fun findArrayFunction(declaredType: KaType, elementType: KaType, arguments: Collection<KtExpression>): String {
    val classId = declaredType.classId
    if (!declaredType.isMarkedNullable && (classId in StandardClassIds.primitiveTypes || classId in StandardClassIds.unsignedTypes)) {
        return classId!!.shortClassName.asString().lowercase() + "ArrayOf"
    }
    if (arguments.isNotEmpty() && arguments.all { hasOwnType(it, elementType) }) return "arrayOf"
    return "arrayOf<${KaRenderer.withQualifiedNames.renderToString(elementType)}>"
}

/**
 * Whether [argument] has exactly the type [type] with no expected type. False for any argument that is not a literal or a name, as its type
 * may come from the expected one: `emptyList()` and, for `Long`, the literal `1`.
 */
context(_: KaSession)
private fun hasOwnType(argument: KtExpression, type: KaType): Boolean {
    val isSupported = when (argument) {
        is KtConstantExpression -> when (argument.node.elementType) {
            KtNodeTypes.INTEGER_CONSTANT -> type.classId == StandardClassIds.Int
            KtNodeTypes.NULL -> false
            else -> true
        }
        is KtStringTemplateExpression, is KtNameReferenceExpression -> true
        else -> false
    }
    return isSupported && argument.expressionType?.semanticallyEquals(type) == true
}

@OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class)
internal fun PsiElement.isCaller(u: Array<out UsageInfo>): Boolean {
    val callers = u.mapNotNull { (it as? CallerUsageInfo)?.element }
    val usagesSupport = KotlinSearchUsagesSupport.getInstance(project)
    return callers.contains(this) || callers.any { caller ->
        when (this) {
            is KtDeclaration -> allowAnalysisFromWriteAction {
                allowAnalysisOnEdt {
                    caller is PsiNamedElement && usagesSupport.isCallableOverride(this, caller)
                }
            }

            is PsiMethod -> caller.toLightMethods().any { PsiSuperMethodUtil.isSuperMethod(this, it) }

            else -> false
        }
    }
}

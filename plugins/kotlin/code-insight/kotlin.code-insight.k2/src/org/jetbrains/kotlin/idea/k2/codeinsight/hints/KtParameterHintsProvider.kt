// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.hints

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.hints.ExcludeListDialog
import com.intellij.codeInsight.hints.InlayInfo
import com.intellij.codeInsight.hints.ParameterNameHintsSuppressor
import com.intellij.codeInsight.hints.declarative.CollapseState
import com.intellij.codeInsight.hints.declarative.CollapsiblePresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.HintColorKind
import com.intellij.codeInsight.hints.declarative.HintFontSize
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayActionData
import com.intellij.codeInsight.hints.declarative.InlayActionPayload
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayPayload
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionNavigationHandler
import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionPayload
import com.intellij.codeInsight.hints.declarative.StringInlayActionPayload
import com.intellij.codeInsight.hints.parameters.AbstractDeclarativeParameterHintsCustomSettingsProvider
import com.intellij.codeInsight.hints.parameters.ParameterHintsExcludeListConfigProvider
import com.intellij.codeInsight.hints.parameters.ParameterHintsExcludeListService
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.util.NlsActions
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.createSmartPointer
import com.intellij.psi.impl.light.LightCompactConstructorParameter
import com.intellij.psi.impl.light.LightRecordCanonicalConstructor.LightRecordConstructorParameter
import com.intellij.psi.util.endOffset
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.codeInsight.hints.SHOW_COMPILED_PARAMETERS
import org.jetbrains.kotlin.idea.codeInsight.hints.SHOW_CONTEXT_PARAMETERS
import org.jetbrains.kotlin.idea.codeInsight.hints.SHOW_EXCLUDED_PARAMETERS
import org.jetbrains.kotlin.idea.codeinsights.impl.base.ArgumentNameCommentInfo
import org.jetbrains.kotlin.idea.codeinsights.impl.base.isExpectedArgumentNameComment
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.idea.util.realName
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.siblings
import org.jetbrains.kotlin.psi.psiUtil.startOffset

class KtParameterHintsProvider : AbstractKtInlayHintsProvider() {
    override fun collectFromElement(
        element: PsiElement,
        sink: InlayTreeSink
    ) {
        val callElement = element as? KtCallElement ?: return
        analyze(callElement) {
            collectFromParameters(callElement, sink)
        }
    }

    context(session: KaSession)
    private fun collectFromParameters(
        callElement: KtCallElement,
        sink: InlayTreeSink
    ) {
        val functionCall: KaFunctionCall<*> = callElement.tryResolveCall()?.single?.function ?: return
        val functionSymbol: KaFunctionSymbol = functionCall.symbol
        val valueParameters: List<KaValueParameterSymbol> = functionSymbol.valueParameters

        val excludeListed: Boolean
        val contextMenuPayloads: List<InlayPayload>?
        val callableFqName = functionSymbol.callableId?.asSingleFqName()?.asString()
            ?: (functionSymbol as? KaConstructorSymbol)?.containingClassId?.asSingleFqName()?.asString()
        if (callableFqName != null) {
            val parameterNames = valueParameters.map { it.name.asString() }
            excludeListed = isExcludeListed(callableFqName, parameterNames)
            contextMenuPayloads = if (!excludeListed) {
                createAddToExcludeListActionPayloads(
                    callableFqName, callableFqName + "(" + parameterNames.joinToString(", ") + ")", KotlinLanguage.INSTANCE
                )
            } else null
        } else {
            excludeListed = false
            contextMenuPayloads = null
        }

        sink.whenOptionEnabled(SHOW_EXCLUDED_PARAMETERS.name) {
            if (excludeListed) {
                val valueParametersWithNames =
                    calculateValueParametersWithNames(functionSymbol, callElement, valueParameters) ?: return@whenOptionEnabled

                collectFromParameters(callElement, functionCall, valueParametersWithNames, contextMenuPayloads, sink)
            }
        }

        if (excludeListed) return

        val valueParametersWithNames = calculateValueParametersWithNames(functionSymbol, callElement, valueParameters) ?: return

        val compiledSource = valueParametersWithNames.any { pair ->
            val psi = pair.first.takeIf { it.origin == KaSymbolOrigin.JAVA_LIBRARY }?.psi ?: return@any false
            // not very nice way to detect true origin of the parameter
            psi == psi.navigationElement
        }

        if (compiledSource) {
            sink.whenOptionEnabled(SHOW_COMPILED_PARAMETERS.name) {
                collectFromParameters(callElement, functionCall, valueParametersWithNames, contextMenuPayloads, sink)
            }
        } else {
            collectFromParameters(callElement, functionCall, valueParametersWithNames, contextMenuPayloads, sink)
        }
    }

    context(session: KaSession)
    private fun calculateValueParametersWithNames(
        functionSymbol: KaFunctionSymbol,
        callElement: KtCallElement,
        valueParameters: List<KaValueParameterSymbol>
    ): List<Pair<KaValueParameterSymbol, Name?>>? {
        val valueParametersWithNames =
            if ((functionSymbol as? KaNamedFunctionSymbol)?.isBuiltinFunctionInvoke == true) {
                val expressionType = callElement.calleeExpression?.expressionType as? KaFunctionType
                    ?: callElement.siblings(false).firstNotNullOfOrNull { it as? KtNameReferenceExpression }?.expressionType as? KaFunctionType
                    ?: return null

                /**
                 * Context receivers and receivers of extension functions in function references are not included in [KaFunctionType.parameters],
                 * even though they are required as arguments during the invocation.
                 * However, [valueParameters] include all the parameters required for the invocation, including all the receivers.
                 * That's why we have to calculate the number of receiver parameters we should skip from [valueParameters] to properly map them to names from [KaFunctionType.parameters].
                 */
                val receiverNumber = expressionType.contextParameterTypes.size + if (expressionType.hasReceiver) 1 else 0
                expressionType.parameters.mapIndexed { index, parameter ->
                    val name = parameter.name
                    val parameterSymbol = valueParameters[receiverNumber + index]
                    parameterSymbol to name
                }
            } else {
                valueParameters.map { it to (it.realName ?: it.name) }
            }
        return valueParametersWithNames
    }

    context(session: KaSession)
    private fun collectFromParameters(
        callElement: KtCallElement,
        functionCall: KaFunctionCall<*>,
        valueParametersWithNames: List<Pair<KaValueParameterSymbol, Name?>>,
        contextMenuPayloads: List<InlayPayload>?,
        sink: InlayTreeSink
    ) {
        val functionSymbol: KaFunctionSymbol = functionCall.symbol
        val contextParameters = functionSymbol.contextParameters
        val contextArguments: List<KaReceiverValue> = functionCall.contextArguments

        val explicitArgumentNames =
            callElement.valueArguments.mapNotNullTo(hashSetOf()) { it.getArgumentName()?.asName }

        val implicitContextParameterPairs =
            contextParameters.zip(contextArguments).filter {
                val name = it.first.name
                !name.isSpecial && name !in explicitArgumentNames
            }

        sink.whenOptionEnabled(SHOW_CONTEXT_PARAMETERS.name) {
            collectContextParameters(callElement, sink, contextMenuPayloads, implicitContextParameterPairs, valueParametersWithNames)
        }

        val args: Map<KtExpression, KaVariableSignature<KaValueParameterSymbol>> = functionCall.valueArgumentMapping
        val referencedName = (callElement.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        val numberOfValueParametersWithNames = valueParametersWithNames.size
        for (indexedValue in valueParametersWithNames.withIndex()) {
            val (symbol, name) = indexedValue.value
            if (name == null) continue

            val arg = args.filter { (_, signature) -> signature.symbol == symbol }.keys.firstOrNull() ?: continue
            val argument = arg.parent as? KtValueArgument

            // do not show inlay hint for lambda parameter out of parenthesis
            if (argument?.parent !is KtValueArgumentList) continue

            // do not put inlay hints for a named argument
            if (argument.isNamed()) {
                // it is possible to place named argument in a wrong position when there is some default value
                // after which you have to name rest arguments and no reason to proceed further
                if (argument.getArgumentName()?.asName != name) break
                continue
            }

            // do not show parameter name for single annotation attribute
            val containingSymbol = symbol.containingSymbol
            if (
                containingSymbol is KaConstructorSymbol &&
                (containingSymbol.containingSymbol as? KaClassSymbol)?.classKind == KaClassKind.ANNOTATION_CLASS &&
                numberOfValueParametersWithNames == 1
            ) {
                continue
            }

            if (argument.isArgumentNamed(symbol)) {
                continue
            }

            // do not show parameter name when it is similar to caller name, e.g. `Call("call =" )`
            if (indexedValue.index == 0
                && referencedName != null
                && isSimilarName(symbol.name.asString(), referencedName)) {
                continue
            }

            name.takeUnless(Name::isSpecial)?.asString()?.let { stringName ->
                val element = arg.getParentOfType<KtValueArgument>(true, KtValueArgumentList::class.java) ?: arg
                if (ParameterNameHintsSuppressor.isSuppressedFor(element.containingKtFile, InlayInfo("", element.startOffset))) continue
                sink.addPresentation(
                    InlineInlayPosition(element.startOffset, true),
                    payloads = contextMenuPayloads,
                    hintFormat = PARAMETER_HINT_FORMAT
                ) {
                    if (symbol.isVararg) text(Typography.ellipsis.toString())
                    text(stringName, symbol.asNavigatablePsiLoad())
                    text(" =")
                }
            }
        }
    }

    context(_: KaSession)
    private fun collectContextParameters(
        callElement: KtCallElement,
        sink: InlayTreeSink,
        contextMenuPayloads: List<InlayPayload>?,
        contextParameterPairs: List<Pair<KaContextParameterSymbol, KaReceiverValue>>,
        valueParametersWithNames: List<Pair<KaValueParameterSymbol, Name?>>
    ) {
        val contextValues = contextParameterPairs.mapNotNull { (parameterSymbol, receiverValue) ->
            createContextValueHint(callElement, parameterSymbol, receiverValue)
        }
        if (contextValues.isEmpty()) return

        val valueArgumentList = callElement.valueArgumentList

        val offset = valueArgumentList?.endOffset?.let { it - 1 }
            ?: callElement.lambdaArguments.firstOrNull()?.startOffset
            ?: callElement.endOffset

        val lambdaOnly = valueArgumentList == null

        sink.addPresentation(
            InlineInlayPosition(offset, true),
            payloads = contextMenuPayloads,
            hintFormat = CONTEXT_HINT_FORMAT
        ) {
            collapsibleList(
                state = if (isUnitTestMode()) CollapseState.Expanded else CollapseState.Collapsed,

                expandedState = {
                    if (lambdaOnly){
                        text("(")
                    } else if (callElement.valueArgumentList?.trailingComma == null) {
                        addParametersSeparator(valueParametersWithNames)
                    }

                    for ((index, contextValue) in contextValues.withIndex()) {
                        if (index > 0) text(" , ")
                        text(contextValue.parameterSymbol.name.asString(), contextValue.parameterSymbol.asNavigatablePsiLoad())
                        text(" = ")
                        text(contextValue.valueText, contextValue.valueTarget?.asNavigatablePsiLoad())
                    }

                    // a unicode char <<
                    toggleButton { text(" \u00AB ") }
                    if (lambdaOnly){
                        text(")")
                    }
                },

                collapsedState = {
                    toggleButton { text(Typography.ellipsis.toString()) }
                })
        }
    }

    private fun CollapsiblePresentationTreeBuilder.addParametersSeparator(
        valueParametersWithNames: List<Pair<KaValueParameterSymbol, Name?>>
    ) {
        if (valueParametersWithNames.isNotEmpty()) text(", ")
    }

    /**
     * Gives the hint for the value that the call passes to [parameterSymbol], or `null` when the value has no text.
     */
    context(_: KaSession)
    private fun createContextValueHint(
        originalCallElement: KtCallElement,
        parameterSymbol: KaContextParameterSymbol,
        receiverValue: KaReceiverValue
    ): ContextValueHint? {
        val value = receiverValue as? KaImplicitReceiverValue ?: return null
        val valueSymbol = value.symbol

        val valueText = if (valueSymbol is KaClassSymbol && valueSymbol.classKind.isObject) {
            objectReferenceText(valueSymbol)
        } else when (val psi = valueSymbol.psi) {
            is KtParameter -> psi.name?.takeUnless { (valueSymbol as? KaNamedSymbol)?.name?.isSpecial == true || it == "_" }
            is KtFunctionLiteral -> {
                val receiverParameterSymbol = valueSymbol as? KaReceiverParameterSymbol ?: return null
                val callExpression = receiverParameterSymbol.psi?.getParentOfType<KtCallExpression>(false, KtBlockExpression::class.java)
                val capturedFunctionLiteral = originalCallElement.getParentOfType<KtFunctionLiteral>(false, KtNamedDeclaration::class.java)
                val referenceName =
                    if (callExpression != null && capturedFunctionLiteral != psi) {
                        (callExpression.parent as? KtLabeledExpression)?.getLabelName()
                            ?: (callExpression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                    } else {
                        (psi.parent.parent as? KtLabeledExpression)?.getLabelName()
                    }
                val owningCallableSymbol = receiverParameterSymbol.owningCallableSymbol

                owningCallableSymbol.receiverParameter?.let {
                    buildString {
                        append("this")
                        referenceName?.let { append("@$it") }
                    }
                } ?: return null
            }
            is KtClass, is KtTypeReference -> thisReferenceText(originalCallElement, valueSymbol)
            else -> null
        } ?: if (valueSymbol is KaContextParameterSymbol) {
            "contextOf<${KaRenderer.withShortDenotableSupertypes.renderToString(value.type)}>()"
        } else {
            return null
        }

        val valueTarget = when (valueSymbol) {
            is KaContextParameterSymbol -> valueSymbol.psi ?: valueSymbol.containingSymbol?.psi
            is KaReceiverParameterSymbol -> {
                val element = valueSymbol.owningCallableSymbol.psi
                (element as? KtNamedFunction)?.receiverTypeReference ?: element
            }
            else -> valueSymbol.psi
        }

        return ContextValueHint(parameterSymbol, valueText, valueTarget)
    }

    /**
     * Gives `this` for the receiver of a class or of an extension function.
     * Gives `this@<name>` when a closer implicit receiver at [callElement] hides it.
     */
    context(_: KaSession)
    private fun thisReferenceText(callElement: KtCallElement, valueSymbol: KaSymbol): String? {
        val owner = when (valueSymbol) {
            is KaReceiverParameterSymbol -> valueSymbol.owningCallableSymbol
            is KaClassSymbol -> valueSymbol
            else -> return null
        }
        val innermostOwner = callElement.containingKtFile.scopeContext(callElement).implicitReceivers.firstOrNull()?.ownerSymbol
        if (innermostOwner == null || innermostOwner == owner) return "this"
        val label = (owner as? KaNamedSymbol)?.name?.takeUnless { it.isSpecial } ?: return null
        return "this@${label.render()}"
    }

    /**
     * Gives the name of an object, or the name of the containing class for a companion object.
     * Gives `this` for an object without a class id, for example an object expression.
     */
    private fun objectReferenceText(objectSymbol: KaClassSymbol): String {
        val classId = objectSymbol.classId ?: return "this"
        val referencedClassId = if (objectSymbol.classKind == KaClassKind.COMPANION_OBJECT) classId.outerClassId ?: classId else classId
        return referencedClassId.relativeClassName.pathSegments().joinToString(".") { it.render() }
    }

    private class ContextValueHint(
        val parameterSymbol: KaContextParameterSymbol,
        val valueText: String,
        val valueTarget: PsiElement?,
    )

    context(session: KaSession)
    private fun KtValueArgument.isArgumentNamed(symbol: KaValueParameterSymbol): Boolean {
        // avoid cases like "`value =` value"
        val argumentText = this.text
        val symbolName = symbol.name.asString()
        if (argumentText == symbolName) return true

        if (isSimilarName(symbolName, argumentText)) return true

        // avoid cases like "/* value = */ value"
        var sibling: PsiElement? = this.prevSibling
        while (sibling != null) {
            when(sibling) {
                is PsiComment -> {
                    val argumentNameCommentInfo = ArgumentNameCommentInfo(symbol, session)
                    return sibling.isExpectedArgumentNameComment(argumentNameCommentInfo)
                }
                !is PsiWhiteSpace -> break
            }
            sibling = sibling.prevSibling
        }

        return false
    }

    private fun isSimilarName(parameterName: String, otherName: String?): Boolean =
        if (otherName?.isNotEmpty() == true && parameterName.isNotEmpty()) {
            val lowercase = otherName.lowercase()
            val name = parameterName.lowercase()
            // avoid cases like "`type = Type(...)`" and "`value =` myValue"
            lowercase.startsWith(name) || lowercase.endsWith(name)
        } else {
            false
        }

    private fun KaSymbol.asNavigatablePsiLoad(): InlayActionData? =
        psi?.asNavigatablePsiLoad()

    private fun PsiElement.asNavigatablePsiLoad(): InlayActionData {
        val target = pointerTarget()
        return InlayActionData(
            PsiPointerInlayActionPayload(target.createSmartPointer()),
            PsiPointerInlayActionNavigationHandler.HANDLER_ID
        )
    }

    private fun PsiElement.pointerTarget(): PsiElement =
        // LSP-1717: PsiSerializablePointer does not support light PSI elements, so use their physical record components.
        when (this) {
            is LightRecordConstructorParameter -> recordComponent ?: this
            is LightCompactConstructorParameter -> recordComponent
            else -> this
        }
}

private val CONTEXT_HINT_FORMAT = HintFormat.default
    .withFontSize(HintFontSize.ABitSmallerThanInEditor)
    .withColorKind(HintColorKind.Parameter)

private val PARAMETER_HINT_FORMAT = HintFormat.default
    .withColorKind(HintColorKind.Parameter)

context(_: KaSession)
internal fun isExcludeListed(callableFqName: String, parameterNames: List<String>): Boolean {
    return ParameterHintsExcludeListService.getInstance().isExcluded(
        callableFqName,
        parameterNames,
        KotlinLanguage.INSTANCE
    )
}

class KtParameterHintsExcludeListConfigProvider : ParameterHintsExcludeListConfigProvider {
    override fun getDefaultExcludeList(): Set<String> = setOf(
        "*listOf", "*setOf", "*arrayOf", "*ListOf", "*SetOf", "*ArrayOf", "*assert*(*)", "*mapOf", "*MapOf",
        "kotlin.require*(*)", "kotlin.check*(*)", "*contains*(value)", "*containsKey(key)", "kotlin.lazyOf(value)",
        "*SequenceBuilder.resume(value)", "*SequenceBuilder.yield(value)", "kotlin.Triple",

        /* Gradle DSL especially annoying hints */
        "org.gradle.api.Project.property(propertyName)",
        "org.gradle.api.Project.hasProperty(propertyName)",
        "org.gradle.api.Project.findProperty(propertyName)",
        "org.gradle.api.Project.file(path)",
        "org.gradle.api.Project.uri(path)",
        "jvmArgs(arguments)",
        "org.gradle.kotlin.dsl.DependencyHandlerScope.*(notation)",
        "org.gradle.kotlin.dsl.PluginDependenciesSpecScope.*(*)",
        "org.gradle.kotlin.dsl.*(dependencyNotation)",
        // TODO '*' wildcard is only supported at the start or end of the method name
        // "org.gradle.api.tasks.util.*include(includes)",
        // "org.gradle.api.tasks.util.*exclude(excludes)",
        "org.gradle.kotlin.dsl.kotlin(module)",
        "org.gradle.kotlin.dsl.kotlin(module,version)",
        "org.gradle.kotlin.dsl.project(path,configuration)",
        "org.gradle.api.provider.Property.set(value)",
        "org.gradle.api.plugins.ObjectConfigurationAction.plugin(pluginId)",
    )

    override fun getExcludeListDependencyLanguage(): Language = JavaLanguage.INSTANCE
}

class KtParameterHintsCustomSettingsProvider : AbstractDeclarativeParameterHintsCustomSettingsProvider()

private const val METHOD_NAME: String = "addToExcludeList.name"
private const val PATTERN_TO_ADD: String = "addToExcludeList.pattern"
private const val LANG_ID: String = "addToExcludeList.lang"

fun createAddToExcludeListActionPayloads(methodName: String, patternToAdd: String, language: Language?): List<InlayPayload> = buildList {
    add(InlayPayload(METHOD_NAME, StringInlayActionPayload(methodName)))
    add(InlayPayload(PATTERN_TO_ADD, StringInlayActionPayload(patternToAdd)))
    if (language != null) {
        add(InlayPayload(LANG_ID, StringInlayActionPayload(language.id)))
    }
}

class KtAddToExcludeListAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val methodName = e.getInlayPayloads()?.getStringPayload(METHOD_NAME)

        if (methodName == null) {
            e.presentation.isEnabledAndVisible = false
        } else {
            e.presentation.isEnabledAndVisible = true
            e.presentation.text = getDisableHintText(methodName)
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val payloads = e.getInlayPayloads() ?: return
        val patternToAdd = payloads.getStringPayload(PATTERN_TO_ADD)?: return
        val lang = payloads.getStringPayload(LANG_ID)?.let { Language.findLanguageByID(it) } ?: return
        val config = ParameterHintsExcludeListService.getInstance().getConfig(lang) ?: return
        ExcludeListDialog(config, patternToAdd).show()
    }


    @NlsActions.ActionText
    private fun getDisableHintText(methodName: String): String =
        CodeInsightBundle.message("inlay.hints.show.settings", methodName)
}

private fun AnActionEvent.getInlayPayloads(): Map<String, InlayActionPayload>? =
    getData(InlayHintsProvider.INLAY_PAYLOADS)

private fun Map<String, InlayActionPayload>.getStringPayload(key: String): String? =
    (get(key) as? StringInlayActionPayload)?.text

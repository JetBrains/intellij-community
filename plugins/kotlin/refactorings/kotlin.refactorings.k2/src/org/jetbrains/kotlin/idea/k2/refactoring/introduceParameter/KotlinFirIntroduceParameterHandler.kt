// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.CommonBundle
import com.intellij.lang.findUsages.DescriptiveNameUtil
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts.DialogMessage
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiType
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.changeSignature.ChangeSignatureProcessor
import com.intellij.refactoring.changeSignature.JavaChangeInfo
import com.intellij.refactoring.changeSignature.JavaChangeInfoImpl
import com.intellij.refactoring.changeSignature.ParameterInfoImpl
import com.intellij.refactoring.introduce.inplace.AbstractInplaceIntroducer
import com.intellij.refactoring.util.CanonicalTypes
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.usageView.UsageInfo
import com.intellij.util.SmartList
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.asPsiType
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.expressions.returnType
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.analysis.api.utils.analyzeInModalWindow
import org.jetbrains.kotlin.idea.base.analysis.api.utils.unwrapSmartCasts
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinDeclarationNameValidator
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggestionProvider.ValidatorTarget
import org.jetbrains.kotlin.idea.base.psi.moveInsideParenthesesAndReplaceWith
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.shouldLambdaParameterBeNamed
import org.jetbrains.kotlin.idea.base.psi.unifier.KotlinPsiRange
import org.jetbrains.kotlin.idea.base.psi.unifier.toRange
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.utils.NamedArgumentUtils
import org.jetbrains.kotlin.idea.core.CollectingNameValidator
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeSignatureProcessor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinMethodDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinParameterInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinTypeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.createType
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinFunctionCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinOverrideUsageInfo
import org.jetbrains.kotlin.idea.k2.refactoring.checkSuperMethods
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptorWithConflicts
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionData
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionGeneratorConfiguration
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionResult
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.K2ExtractableSubstringInfo
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.K2SemanticMatcher
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionDataAnalyzer
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionEngineHelper
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.KotlinNameSuggester
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.approximateWithResolvableType
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.refactoring.introduce.extractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.AnalysisResult
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionTarget
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.IExtractionEngine
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.INTRODUCE_LAMBDA_PARAMETER
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.INTRODUCE_PARAMETER
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinInplaceParameterIntroducerBase
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinIntroduceParameterHelper
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.selectNewParameterContext
import org.jetbrains.kotlin.idea.refactoring.introduce.isObjectOrNonInnerClass
import org.jetbrains.kotlin.idea.refactoring.introduce.mustBeParenthesizedInInitializerPosition
import org.jetbrains.kotlin.idea.refactoring.introduce.removeTemplateEntryBracesIfPossible
import org.jetbrains.kotlin.idea.refactoring.introduce.replaceWith
import org.jetbrains.kotlin.idea.refactoring.introduce.showErrorHint
import org.jetbrains.kotlin.idea.refactoring.introduce.showErrorHintByKey
import org.jetbrains.kotlin.idea.refactoring.introduce.substringContextOrThis
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.idea.util.renderToStringIfPresent
import org.jetbrains.kotlin.idea.util.withQualifiedDenotableSubtypes
import org.jetbrains.kotlin.idea.util.withReflectionTypesAsFunctionTypes
import org.jetbrains.kotlin.idea.util.withShortDenotableSubtypes
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.idea.util.withoutFunctionTypeParameterNames
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getElementTextWithContext
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getValueParameters
import org.jetbrains.kotlin.psi.psiUtil.isLambdaOutsideParentheses
import org.jetbrains.kotlin.psi.psiUtil.parameterIndex
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.kotlin.resolution.KtResolvableCall
import org.jetbrains.kotlin.types.Variance
import java.util.Collections

private val NEW_PARAMETER_TYPE_RENDERER: KaRenderer = KaRenderer.withQualifiedDenotableSubtypes.copy {
    withReflectionTypesAsFunctionTypes()
    withoutFunctionTypeParameterNames()
}

open class KotlinFirIntroduceParameterHandler(private val helper: KotlinIntroduceParameterHelper<KtNamedDeclaration> = KotlinIntroduceParameterHelper.Default()) : RefactoringActionHandler {

    context(_: KaSession)
    internal fun findInternalUsagesOfParametersAndReceiver(
        targetParent: KtNamedDeclaration
    ): MultiMap<KtElement, KtElement> {
        val usages = MultiMap<KtElement, KtElement>()

        val receiverTypeRef = (targetParent as? KtFunction)?.receiverTypeReference
        targetParent.acceptChildren(
            object : KtTreeVisitorVoid() {
                override fun visitThisExpression(expression: KtThisExpression) {
                    super.visitThisExpression(expression)
                    if (receiverTypeRef != null && expression.instanceReference.mainReference.resolve() == receiverTypeRef) {
                        usages.putValue(receiverTypeRef, expression)
                    }
                }

                override fun visitKtElement(element: KtElement) {
                    super.visitKtElement(element)

                    // TODO: migration issue KTIJ-39782
                    val singleCall = (element as? KtResolvableCall)?.resolveSuccessfulCall()?.simple ?: return

                    val parameter = (singleCall.symbol as? KaParameterSymbol)?.psi as? KtParameter
                    if (parameter != null && !parameter.hasValOrVar() && parameter.ownerDeclaration == targetParent) {
                        usages.putValue(parameter, element)
                    }

                    singleCall.contextArguments.forEach { arg ->
                        val contextParameterSymbol = (arg.unwrapSmartCasts() as? KaImplicitReceiverValue)?.symbol as? KaContextParameterSymbol
                        val targetParameter = contextParameterSymbol?.psi as? KtParameter
                        if (targetParameter != null && targetParameter.ownerDeclaration == targetParent) {
                            usages.putValue(targetParameter, element)
                        }
                    }

                    fun isImplicitReceiverReference(receiverValue: KaReceiverValue?): Boolean =
                        ((receiverValue?.unwrapSmartCasts() as? KaImplicitReceiverValue)?.symbol as? KaReceiverParameterSymbol)?.psi == receiverTypeRef

                    if (receiverTypeRef != null && (isImplicitReceiverReference(singleCall.dispatchReceiver) || isImplicitReceiverReference(
                            singleCall.extensionReceiver
                        ))) {
                        usages.putValue(receiverTypeRef, element)
                    }
                }
            }
        )
        return usages
    }


    context(_: KaSession)
    private fun getExpressionType(
        physicalExpression: KtExpression,
        expression: KtExpression
    ): KaType? {
        val type = if (physicalExpression is KtProperty && physicalExpression.isLocal) {
            physicalExpression.returnType
        } else {
            (expression.extractableSubstringInfo as? K2ExtractableSubstringInfo)?.guessLiteralType() ?: physicalExpression.expressionType
        }
        return approximateWithResolvableType(type, physicalExpression)
    }

    open operator fun invoke(project: Project, editor: Editor, expression: KtExpression, targetParent: KtNamedDeclaration) {
        addParameter(
            project, editor, expression, expression, targetParent, createExpressionTypeEvaluator(expression),
            createNameSuggester(expression, targetParent),
        )
    }

    /** The type of the parameter of [invoke]: the type of the selected [expression], of the selected local variable or of the substring. */
    internal fun createExpressionTypeEvaluator(expression: KtExpression): context(KaSession) () -> KaType? {
        return {
            val physicalExpression = expression.substringContextOrThis
            getExpressionType(physicalExpression, expression)
        }
    }

    /** The names of the parameter of [invoke] that the dialog suggests, the first one first. */
    internal fun createNameSuggester(expression: KtExpression, targetParent: KtNamedDeclaration): context(KaSession) (KaType) -> List<String> {
        return { expressionType ->
            val suggestedNames = SmartList<String>()
            val physicalExpression = expression.substringContextOrThis
            val body = when (targetParent) {
                is KtFunction -> targetParent.bodyExpression
                is KtClass -> targetParent.body
                else -> null
            }
            val bodyValidator: ((String) -> Boolean) =
                body?.let { b ->
                    { name: String ->
                        KotlinDeclarationNameValidator(b, true, ValidatorTarget.PARAMETER).validate(name)
                    }
                } ?: { true }
            val nameValidator = CollectingNameValidator(targetParent.getValueParameters().mapNotNull { it.name }, bodyValidator)

            if (physicalExpression is KtProperty && !isUnitTestMode()) {
                ContainerUtil.addIfNotNull(suggestedNames, physicalExpression.name?.quoteIfNeeded())
            }
            suggestedNames.addAll(KotlinNameSuggester.suggestNamesByType(expressionType, targetParent, nameValidator, "p"))
            suggestedNames
        }
    }

    /**
     * run change signature refactoring, just like [invoke], but with configurable expression type, and name
     * (to be reused in "create parameter from usage" where both type and name are fixed, and computed a bit differently from the regular "introduce parameter")
     */
    fun addParameter(
        project: Project,
        editor: Editor,
        expression: KtExpression,
        argumentValue: KtExpression?,
        targetParent: KtNamedDeclaration,
        expressionTypeEvaluator: context(KaSession) () -> KaType?,
        nameSuggester: context(KaSession) (KaType) -> List<String>,
        silently: Boolean = false,
    ) {
        val physicalExpression = expression.substringContextOrThis
        if (physicalExpression is KtProperty && physicalExpression.isLocal && physicalExpression.nameIdentifier == null) {
            showErrorHintByKey(project, editor, "cannot.refactor.no.expression", INTRODUCE_PARAMETER)
            return
        }

        val introduction = analyzeInModalWindow(physicalExpression, KotlinBundle.message("find.usages.prepare.dialog.progress")) {
            analyzeIntroduction(expression, argumentValue, targetParent, expressionTypeEvaluator, nameSuggester)
        }
        val found = when (introduction) {
            is Introduction.Refused -> {
                showErrorHint(project, editor, introduction.message, INTRODUCE_PARAMETER)
                return
            }
            is Introduction.Found -> introduction
        }
        val introduceParameterDescriptor = found.descriptor
        val replacementType = found.type
        val suggestedNames = found.suggestedNames

        project.executeCommand(
            INTRODUCE_PARAMETER,
            null,
            fun() {
                val isTestMode = isWithoutUi()
                val haveLambdaArgumentsToReplace = introduceParameterDescriptor.occurrencesToReplace.any { range ->
                    range.elements.any { it is KtLambdaExpression && it.parent is KtLambdaArgument }
                }
                val inplaceIsAvailable = editor.settings.isVariableInplaceRenameEnabled
                        && !isTestMode
                        && !haveLambdaArgumentsToReplace
                        && expression.extractableSubstringInfo == null
                        && !expression.mustBeParenthesizedInInitializerPosition()
                        && PsiTreeUtil.isAncestor(introduceParameterDescriptor.callableDescriptor, physicalExpression, true)

                if (isTestMode || silently) {
                    introduceParameterDescriptor.performRefactoring(editor = editor)
                    return
                }

                if (inplaceIsAvailable) {

                    val introducer = object : KotlinInplaceParameterIntroducerBase<KaType, KtNamedDeclaration>(
                        introduceParameterDescriptor,
                        replacementType,
                        suggestedNames.toTypedArray(),
                        project,
                        editor
                    ) {
                        override fun performRefactoring(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>) {
                            descriptor.performRefactoring(editor = editor)
                        }

                        override fun switchToDialogUI() {
                            // TODO switch to dialog UI KTIJ-29637
                            //everything is invalidated after stopIntroduce call so, one need to start from scratch
                            //stopIntroduce(myEditor)
                            //showDialog(project, editor, physicalExpression, replacementType, suggestedNames, introduceParameterDescriptor)
                        }
                    }
                    if (introducer.startInplaceIntroduceTemplate()) return
                }

                showDialog(project, editor, physicalExpression, replacementType, suggestedNames, introduceParameterDescriptor)
            }
        )
    }

    /**
     * The analysis of [addParameter], without an editor: the type of the parameter, the names it suggests and the descriptor that the
     * dialog and the inplace template start with.
     */
    context(session: KaSession)
    internal fun analyzeIntroduction(
        expression: KtExpression,
        argumentValue: KtExpression?,
        targetParent: KtNamedDeclaration,
        expressionTypeEvaluator: context(KaSession) () -> KaType?,
        nameSuggester: context(KaSession) (KaType) -> List<String>,
    ): Introduction {
        val physicalExpression = expression.substringContextOrThis
        val expressionType = expressionTypeEvaluator.invoke(session)
        val message = if (expressionType == null) {
            KotlinBundle.message("error.text.expression.has.no.type")
        } else if (expressionType.classId == KaStandardTypeClassIds.UNIT || expressionType.classId == KaStandardTypeClassIds.NOTHING) {
            KotlinBundle.message(
                "cannot.introduce.parameter.of.0.type",
                KaRenderer.withShortNames.renderToString(expressionType),
            )
        } else if (usesLocalDeclarationOfNestedFunction(physicalExpression, targetParent)) {
            KotlinBundle.message("cannot.refactor.no.container")
        } else null

        if (message != null) {
            return Introduction.Refused(message)
        }
        require(expressionType != null)
        val suggestedNames = nameSuggester.invoke(session, expressionType)

        val parametersUsages = findInternalUsagesOfParametersAndReceiver(targetParent)

        val forbiddenRanges = (targetParent as? KtClass)?.declarations?.asSequence()
            ?.filter(::isObjectOrNonInnerClass)
            ?.map { it.textRange }
            ?.toList()
            ?: Collections.emptyList()

        val occurrencesToReplace = if (expression is KtProperty) {
            ReferencesSearch.search(expression).findAll().mapNotNullTo(SmartList(expression.toRange())) { it.element.toRange() }
        } else {
            K2SemanticMatcher.findMatches(patternElement = expression, scopeElement = targetParent)
                .filterNot {
                    val textRange = it.textRange
                    forbiddenRanges.any { range -> range.intersects(textRange) }
                }
                .mapNotNull { match ->
                    when (match) {
                        is KtExpression -> match
                        is KtStringTemplateEntryWithExpression -> match.expression
                        else -> null
                    }?.toRange()
                }
        }

        val psiFactory = KtPsiFactory(targetParent.project)
        val descriptor = introduceParameterDescriptor(
            expression,
            targetParent,
            suggestedNames,
            physicalExpression,
            expressionType,
            parametersUsages,
            occurrencesToReplace,
            psiFactory,
            argumentValue
        )
        return Introduction.Found(descriptor, expressionType, suggestedNames)
    }

    /** Whether the refactoring runs with the answers of the helper, without the inplace template and the dialog; an inplace test says no. */
    protected open fun isWithoutUi(): Boolean = isUnitTestMode()

    private fun showDialog(
        project: Project,
        editor: Editor,
        physicalExpression: KtExpression,
        replacementType: KaType,
        suggestedNames: List<String>,
        introduceParameterDescriptor: IntroduceParameterDescriptor<KtNamedDeclaration>
    ) {
        val types = analyzeInModalWindow(physicalExpression, KotlinBundle.message("find.usages.prepare.dialog.progress")) {
            buildList {
                add(KaRenderer.withShortNames.renderToString(replacementType))
                replacementType.allSupertypes(shouldApproximate = true).mapTo(this) {
                    KaRenderer.withShortNames.renderToString(it)
                }
            }
        }
        KotlinIntroduceParameterDialog(
            project,
            editor,
            introduceParameterDescriptor,
            suggestedNames.toTypedArray(),
            types,
            helper
        ).show()
    }

    @OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
    private fun introduceParameterDescriptor(
        originalExpression: KtExpression,
        targetParent: KtNamedDeclaration,
        suggestedNames: List<String>,
        physicalExpression: KtExpression,
        replacementType: KaType,
        parametersUsages: MultiMap<KtElement, KtElement>,
        occurrencesToReplace: List<KotlinPsiRange>,
        psiFactory: KtPsiFactory,
        argumentValue: KtExpression?
    ): IntroduceParameterDescriptor<KtNamedDeclaration> = helper.configure(
        IntroduceParameterDescriptor(
            originalRange = originalExpression.toRange(),
            callable = targetParent,
            callableDescriptor = targetParent,
            newParameterName = suggestedNames.first().quoteIfNeeded(),
            newParameterTypeText = analyze(physicalExpression) {
                NEW_PARAMETER_TYPE_RENDERER.renderToString(replacementType)
            },
            argumentValue = argumentValue,
            withDefaultValue = false,
            parametersUsages = parametersUsages,
            occurrencesToReplace = occurrencesToReplace,
            occurrenceReplacer = replacer@{
                val expressionToReplace = it.elements.single() as KtExpression
                val replacingExpression = psiFactory.createExpression(newParameterName)
                val substringInfo = expressionToReplace.extractableSubstringInfo
                val result = when {
                    expressionToReplace is KtProperty -> return@replacer expressionToReplace.delete()
                    expressionToReplace.isLambdaOutsideParentheses() -> {
                        val lambdaArgument = expressionToReplace
                            .getStrictParentOfType<KtLambdaArgument>()!!
                        val lambdaArgumentName = if (shouldLambdaParameterBeNamed(lambdaArgument)) {
                            //it's under potemkin progress
                            allowAnalysisOnEdt { allowAnalysisFromWriteAction { analyze(lambdaArgument) { NamedArgumentUtils.getStableNameFor(lambdaArgument) } } }
                        } else null
                        lambdaArgument
                            .moveInsideParenthesesAndReplaceWith(replacingExpression, lambdaArgumentName)
                    }

                    substringInfo != null -> substringInfo.replaceWith(replacingExpression)
                    else -> expressionToReplace.replaced(replacingExpression)
                }
                result.removeTemplateEntryBracesIfPossible()
            }
        )
    )

    override fun invoke(project: Project, editor: Editor, file: PsiFile, dataContext: DataContext?) {
        (AbstractInplaceIntroducer.getActiveIntroducer(editor) as? KotlinInplaceParameterIntroducerBase<*, *>)?.let {
            it.switchToDialogUI()
            return
        }

        if (file !is KtFile) return

        val elementAtCaret = file.findElementAt(editor.caretModel.offset) ?: return
        if (elementAtCaret.getNonStrictParentOfType<KtAnnotationEntry>() != null) {
            showErrorHint(
                project,
                editor,
                KotlinBundle.message("error.text.introduce.parameter.is.not.available.inside.of.annotation.entries"),
                INTRODUCE_PARAMETER
            )
            return
        }
        if (elementAtCaret.getNonStrictParentOfType<KtParameter>() != null) {
            showErrorHint(
                project,
                editor,
                KotlinBundle.message("error.text.introduce.parameter.is.not.available.for.default.value"),
                INTRODUCE_PARAMETER
            )
            return
        }

        selectNewParameterContext(editor, file) { elements, targetParent ->
            val expression = ((elements.singleOrNull() as? KtBlockExpression)?.statements ?: elements).singleOrNull()
            if (expression is KtExpression) {
                invoke(project, editor, expression, targetParent as KtNamedDeclaration)
            } else {
                showErrorHintByKey(project, editor, "cannot.refactor.no.expression", INTRODUCE_PARAMETER)
            }
        }
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext?) {
        throw AssertionError("$INTRODUCE_PARAMETER can only be invoked from editor")
    }
}

/** The result of [KotlinFirIntroduceParameterHandler.analyzeIntroduction]. */
internal sealed interface Introduction {
    /** The parameter cannot be introduced, for the reason [message], such as an expression of the type `Unit`. */
    class Refused(val message: @Nls String) : Introduction

    /** The descriptor that the dialog starts with, the type of the parameter and the names that the dialog suggests. */
    class Found(
        val descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
        val type: KaType,
        val suggestedNames: List<String>,
    ) : Introduction
}

/**
 * Whether [expression] uses something that exists only inside [targetParent], so that a call of [targetParent] cannot pass [expression]:
 * - the receiver, explicit or implicit, of an extension or a lambda around [expression]. For example, the second `a` in
 *   `class A(val a: Int) { fun A.foo() = this@A.a + a }` for the target `A`: a call of the constructor has no receiver of `foo`.
 * - a parameter or a local declaration that is not one of [targetParent] itself. For example, `o` in
 *   `class A(val a: Int) { fun f(o: A) = o.a + 1 }` and `t` in `class A(val a: Int) { init { val t = 1; use(t + a) } }` for the target `A`;
 */
internal fun usesLocalDeclarationOfNestedFunction(expression: KtExpression, targetParent: KtNamedDeclaration): Boolean {
    // Receivers. The implicit `a` resolves to the property of the class, so only the resolved call tells whose receiver it uses.
    val usesNestedReceiver = analyze(expression) {
        expression.collectDescendantsOfType<KtElement>().any { element ->
            val receivers = if (element is KtThisExpression) {
                listOf(element.instanceReference.resolveSuccessfulSymbol())
            } else {
                val call = (element as? KtResolvableCall)?.resolveSuccessfulCall()?.simple ?: return@any false
                (listOf(call.dispatchReceiver, call.extensionReceiver) + call.contextArguments)
                    .map { (it?.unwrapSmartCasts() as? KaImplicitReceiverValue)?.symbol }
            }
            receivers.any { receiver ->
                val owner = (receiver as? KaReceiverParameterSymbol)?.owningCallableSymbol?.psi
                owner != null && PsiTreeUtil.isAncestor(targetParent, owner, true) && !PsiTreeUtil.isAncestor(expression, owner, false)
            }
        }
    }
    if (usesNestedReceiver) return true

    // Parameters and local declarations, which a name resolves to directly.
    return expression.collectDescendantsOfType<KtSimpleNameExpression>().any { name ->
        val declaration = name.mainReference.resolve() as? KtDeclaration ?: return@any false
        val isLocal = if (declaration is KtParameter) !declaration.hasValOrVar() else KtPsiUtil.isLocal(declaration)
        val function = declaration.parentOfType<KtFunction>()
        isLocal && (function == null || function != targetParent && function != (targetParent as? KtClass)?.primaryConstructor) &&
                PsiTreeUtil.isAncestor(targetParent, declaration, true) && !PsiTreeUtil.isAncestor(expression, declaration, false)
    }
}

fun IntroduceParameterDescriptor<KtNamedDeclaration>.performRefactoring(editor: Editor) {
    if (ModPlanKotlinIntroduceParameterFlow.run(this)) return

    val superMethods = checkSuperMethods(callable, emptyList(), RefactoringBundle.message("to.refactor"))
    val targetCallable = superMethods.firstOrNull() ?: return

    if (!targetCallable.canRefactorElement()) {
        val message = RefactoringBundle.message("refactoring.cannot.be.performed") + "\n" + createCannotModifyMessage(targetCallable)
        CommonRefactoringUtil.showErrorHint(callable.project, editor, message, CommonBundle.getErrorTitle(), INTRODUCE_PARAMETER)
        return
    }

    if (targetCallable is PsiMethod) {
        val typeReference =
            KtPsiFactory.contextual(callable).createType(newParameterTypeText, callable, callable, Variance.INVARIANT)

        val psiType = analyzeInModalWindow(typeReference, KotlinBundle.message("fix.change.signature.prepare")) {
            typeReference.type.asPsiType(targetCallable, true)
        }

        object : ChangeSignatureProcessor(targetCallable.project, createJavaChangeInfo(targetCallable, psiType)) {
            override fun performRefactoring(usages: Array<out UsageInfo?>) {
                super.performRefactoring(usages)
                occurrencesToReplace.forEach {
                    occurrenceReplacer(it)
                }
            }
        }.run()
    }

    if (targetCallable !is KtNamedDeclaration) return

    val changeInfo = createChangeInfo(targetCallable)
    // The replacer writes the name of the parameter of its descriptor.
    val occurrenceDescriptors = if (callable is KtClass) {
        analyzeInModalWindow(callable, KotlinBundle.message("fix.change.signature.prepare")) {
            occurrencesToReplace.map { copy(newParameterName = findParameterReferenceText(it)) }
        }
    }
    else {
        occurrencesToReplace.map { this }
    }

    object : KotlinChangeSignatureProcessor(targetCallable.project, changeInfo) {
        //intentionally, change signature is not changed, waiting for ModPlan change signature
        private var removedParameterConflicts: MultiMap<PsiElement, String> = MultiMap.empty()

        override fun findUsages(): Array<UsageInfo> {
            val usages = super.findUsages()
            val overriders = usages.filterIsInstance<KotlinOverrideUsageInfo>().mapNotNull { it.element as? KtNamedFunction }
            removedParameterConflicts = findRemovedParameterConflicts(targetCallable, overriders)
            return usages
        }

        override fun showConflicts(conflicts: MultiMap<PsiElement, String>, usages: Array<out UsageInfo>?): Boolean {
            conflicts.putAllValues(removedParameterConflicts)
            return super.showConflicts(conflicts, usages)
        }

        override fun performRefactoring(usages: Array<out UsageInfo?>) {
            usages.filterIsInstance<KotlinFunctionCallUsage>().forEach { it.addLostTypeArguments(changeInfo) }
            super.performRefactoring(usages)
            occurrencesToReplace.zip(occurrenceDescriptors).forEach { (occurrence, descriptor) ->
                descriptor.occurrenceReplacer(descriptor, occurrence)
            }
        }
    }.run()
}

/**
 * The message that the declaration [target], such as a method of a library, cannot be changed: "Cannot modify 'run() of interface
 * java.lang.Runnable' declaration from 'Runnable.class' file".
 */
internal fun createCannotModifyMessage(target: PsiElement): @DialogMessage String =
    KotlinBundle.message("error.hint.cannot.modify.0.declaration.from.1.file", DescriptiveNameUtil.getDescriptiveName(target), target.containingFile.name)

/**
 * The change of the signature of the Java base declaration [base] that [performRefactoring] gives to the Java change signature: [base]
 * gets the new parameter of [psiType] at the end, with no default value, and keeps its parameters.
 */
internal fun IntroduceParameterDescriptor<KtNamedDeclaration>.createJavaChangeInfo(base: PsiMethod, psiType: PsiType?): JavaChangeInfo {
    val newParameter = ParameterInfoImpl.create(-1).withName(newParameterName).withType(psiType)
    val returnType = base.returnType?.let { CanonicalTypes.createTypeWrapper(it) }
    return JavaChangeInfoImpl.generateChangeInfo(
        base, false, true, null, base.name, returnType, ParameterInfoImpl.fromMethod(base) + newParameter, null, null, null,
    )
}

/** The change of the signature of [targetCallable] that [performRefactoring] gives to the Kotlin change signature. */
internal fun IntroduceParameterDescriptor<KtNamedDeclaration>.createChangeInfo(targetCallable: KtNamedDeclaration): KotlinChangeInfo {
    val methodDescriptor = KotlinMethodDescriptor((targetCallable as? KtClass)?.primaryConstructor ?: targetCallable)
    val changeInfo = KotlinChangeInfo(methodDescriptor)

    val defaultValue = (if (newArgumentValue is KtProperty) (newArgumentValue as KtProperty).initializer else newArgumentValue)?.let { KtPsiUtil.safeDeparenthesize(it) }

    if (!withDefaultValue) {
        parametersToRemove.filter { it is KtParameter && it.isContextParameter }
            .map { it.parameterIndex() }
            .sortedDescending()
            .forEach {
            changeInfo.removeContextParameter(it)
        }
        val parameters = callable.getValueParameters()
        val withReceiver = methodDescriptor.receiver != null
        parametersToRemove.filter { it is KtParameter && !it.isContextParameter || it !is KtParameter }
            .map {
                if (it is KtParameter) {
                    parameters.indexOf(it) + if (withReceiver) 1 else 0
                }
                else 0
            }
            .sortedDescending()
            .forEach { changeInfo.removeParameter(it) }

        // `parametersToRemove` is checked for `callable`, and `findRemovedParameterConflicts` checks the other declarations.
        changeInfo.checkUsedParameters = false
    }

    val parameterInfo = KotlinParameterInfo(
        originalType = KotlinTypeInfo(newParameterTypeText, targetCallable),
        name = newParameterName,
        originalIndex = -1,
        valOrVar = valVar,
        defaultValueForCall = defaultValue,
        defaultValueAsDefaultParameter = withDefaultValue,
        defaultValue = if (withDefaultValue) defaultValue else null,
        context = targetCallable
    )

    val containingParameter = originalRange.elements.firstOrNull()?.parentOfType<KtParameter>()

    val targetParameterIndex = containingParameter?.let { (callable as? KtFunction)?.valueParameterList?.parameters?.indexOf(containingParameter) } ?: -1

    changeInfo.addParameter(parameterInfo, targetParameterIndex)

    return changeInfo
}

open class KotlinFirIntroduceLambdaParameterHandler(
    private val helper: KotlinIntroduceParameterHelper<KtNamedDeclaration> = KotlinIntroduceParameterHelper.Default()
) : KotlinFirIntroduceParameterHandler(helper) {
    private val extractLambdaHelper = object : ExtractionEngineHelper(INTRODUCE_LAMBDA_PARAMETER) {
        private fun createDialog(
            project: Project,
            editor: Editor,
            lambdaExtractionDescriptor: ExtractableCodeDescriptor
        ): KotlinIntroduceParameterDialog {
            val callable = lambdaExtractionDescriptor.extractionData.targetSibling as KtNamedDeclaration
            val originalRange = lambdaExtractionDescriptor.extractionData.originalRange
            val (parametersUsages, returnType) = analyzeInModalWindow(callable, KotlinBundle.message("fix.change.signature.prepare")) {
                findInternalUsagesOfParametersAndReceiver(callable) to calculateFunctionalType(lambdaExtractionDescriptor)
            }
            val introduceParameterDescriptor = IntroduceParameterDescriptor(
                originalRange = originalRange,
                callable = callable,
                callableDescriptor = callable,
                newParameterName = "", // to be chosen in the dialog
                newParameterTypeText = "", // to be chosen in the dialog
                argumentValue = KtPsiFactory(project).createExpression("{}"), // substituted later
                withDefaultValue = false,
                parametersUsages = parametersUsages,
                occurrencesToReplace = listOf(originalRange),
                parametersToRemove = listOf()
            )
            return KotlinIntroduceParameterDialog(project, editor, introduceParameterDescriptor,
                                                  lambdaExtractionDescriptor.suggestedNames.toTypedArray(),
                                                  listOf(returnType),
                                                  helper,
                                                  lambdaExtractionDescriptor)
        }

        context(_: KaSession)
        fun calculateFunctionalType(
            oldDescriptor: ExtractableCodeDescriptor,
        ): String {
            val receiverText = KaRenderer.withShortDenotableSubtypes
                .renderToStringIfPresent(oldDescriptor.receiverParameter?.parameterType)?.let { "$it." } ?: ""

            val parameters = oldDescriptor.parameters
                .joinToString(", ", "(", ")") { KaRenderer.withShortDenotableSubtypes.renderToString(it.parameterType) }

            val returnTypeText = KaRenderer.withShortDenotableSupertypes.renderToString(oldDescriptor.returnType)
            return "$receiverText$parameters -> $returnTypeText"
        }

        override fun configureAndRun(
            project: Project,
            editor: Editor,
            descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
            onFinish: (ExtractionResult) -> Unit
        ) {
            val lambdaExtractionDescriptor = descriptorWithConflicts.descriptor
            // The engine disposes the extraction data only in onFinish, which the dialog does not call: its marks would stay on the PSI.
            try {
                if (!ExtractionTarget.FAKE_LAMBDALIKE_FUNCTION.isAvailable(lambdaExtractionDescriptor)) {
                    showErrorHint(
                        project,
                        editor,
                        KotlinBundle.message("error.text.can.t.introduce.lambda.parameter.for.this.expression"),
                        INTRODUCE_LAMBDA_PARAMETER
                    )
                    return
                }

                val dialog = createDialog(project, editor, lambdaExtractionDescriptor)
                if (isUnitTestMode()) {
                    dialog.performRefactoring()
                } else {
                    dialog.showAndGet()
                }
            }
            finally {
                lambdaExtractionDescriptor.extractionData.dispose()
            }
        }
    }

    override fun invoke(project: Project, editor: Editor, expression: KtExpression, targetParent: KtNamedDeclaration) {
        val duplicateContainer = findDuplicateContainer(targetParent)
            ?: throw AssertionError("Body element is not found: ${targetParent.getElementTextWithContext()}")
        val extractionData = ActionUtil.underModalProgress(project, KotlinBundle.message("fix.change.signature.prepare")) {
            ExtractionData(
                targetParent.containingKtFile,
                expression.toRange(),
                targetParent,
                duplicateContainer,
                ExtractionOptions.DEFAULT
            )
        }
        val engine = object :
            IExtractionEngine<KaType, ExtractionData, ExtractionGeneratorConfiguration, ExtractionResult, ExtractableCodeDescriptor, ExtractableCodeDescriptorWithConflicts>(
                extractLambdaHelper
            ) {
            override fun performAnalysis(extractionData: ExtractionData): AnalysisResult<KaType> {
                return ExtractionDataAnalyzer(extractionData).performAnalysis()
            }
        }
        engine.run(editor, extractionData)
    }
}

/** The body of [targetParent] where the lambda handler searches the duplicates of the selection; null if it has none. */
internal fun findDuplicateContainer(targetParent: KtNamedDeclaration): PsiElement? =
    when (targetParent) {
        is KtFunction -> targetParent.bodyExpression
        is KtClass -> targetParent.body
        else -> null
    }
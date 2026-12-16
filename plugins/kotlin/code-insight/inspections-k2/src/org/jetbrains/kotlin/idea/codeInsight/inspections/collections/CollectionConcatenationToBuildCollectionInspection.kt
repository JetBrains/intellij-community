// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections.collections

import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptPane.number
import com.intellij.codeInspection.options.OptPane.pane
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.isAncestor
import com.intellij.psi.util.parents
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.ShortenStrategy
import org.jetbrains.kotlin.analysis.api.components.compositeScope
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbol
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.psi.EditCommaSeparatedListHelper
import org.jetbrains.kotlin.idea.base.psi.appendTypeArgument
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.psi.getOrCreateValueArgumentList
import org.jetbrains.kotlin.idea.base.psi.safeDeparenthesize
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.utils.ThisRebinderForAddingNewReceiver
import org.jetbrains.kotlin.idea.codeinsight.utils.getImplicitReceiverInfo
import org.jetbrains.kotlin.idea.codeinsight.utils.getTopmostParenthesizedExpressionOrSelf
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.expressionVisitor
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType

/**
 * Applicable to a topmost [KtBinaryExpression] possibly wrapped into `()`
 */
class CollectionConcatenationToBuildCollectionInspection :
    KotlinApplicableInspectionBase.Simple<KtExpression, CollectionConcatenationToBuildCollectionInspection.Context>() {

    var numberOfOperationsThreshold: Int = 2

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean,
    ): KtVisitorVoid = expressionVisitor {
        visitTargetElement(it, holder, isOnTheFly)
    }

    override fun getOptionsPane(): OptPane =
        pane(number("numberOfOperationsThreshold", KotlinBundle.message("number.of.operations.threshold"), 2, 100))

    override fun getProblemDescription(element: KtExpression, context: Context): String =
        KotlinBundle.message("collection.concatenation.can.be.converted.to.build.collection")

    override fun getProblemHighlightType(element: KtExpression, context: Context): ProblemHighlightType =
        if (context.operations.size > numberOfOperationsThreshold) {
            ProblemHighlightType.GENERIC_ERROR_OR_WARNING
        } else {
            ProblemHighlightType.INFORMATION
        }

    override fun isApplicableByPsi(element: KtExpression): Boolean {
        if (element is KtParameter) return false
        val parent = element.parent
        if (element is KtNameReferenceExpression && parent is KtValueArgument) return false
        if (parent is KtParenthesizedExpression) {
            return false
        }
        val expression = element.safeDeparenthesize()
        val expressionToConvert = expression.expressionToConvert()
        return when (expressionToConvert) {
            is KtBinaryExpression -> {
                if (expressionToConvert != expression) return false
                expressionToConvert.hasApplicableToken() && isApplicablePossiblyNestedBinaryExpression(expressionToConvert)
            }

            else -> true
        }
    }

    override fun getApplicableRanges(element: KtExpression): List<TextRange> =
        listOf(TextRange(0, element.textLength))

    private fun isApplicablePossiblyNestedBinaryExpression(element: KtBinaryExpression): Boolean {
        return nestedBinaryExpressionSequence(element).all { binaryExpression ->
            binaryExpression.hasApplicableToken()
                    && binaryExpression.right != null // check if no syntax errors
        }
    }

    /**
     * Generates a sequence of binary expressions, where the result of `a + b + c` is represented as
     * `sequenceOf((a + b) + c, a + b)`.
     *
     * Parentheses are intentionally not ignored, so expressions like `(b + c)` are considered non-binary
     * expressions in cases such as `a + (b + c) + d`. Thus, they will not be converted to the `build<COLLECTION>` call.
     */
    private fun nestedBinaryExpressionSequence(element: KtBinaryExpression): Sequence<KtBinaryExpression> {
        return generateSequence(element) { it.left as? KtBinaryExpression }
    }

    private fun KtBinaryExpression.hasApplicableToken(): Boolean {
        return operationToken == KtTokens.PLUS || operationToken == KtTokens.MINUS
    }

    context(session: KaSession)
    override fun prepareContext(element: KtExpression): Context? {
        val expressionToConvert = element.safeDeparenthesize().expressionToConvert()
        val expressionType = expressionToConvert.expressionType ?: return null
        val collectionType = when {
            expressionType.classId == StandardClassIds.List -> Context.CollectionType.List
            expressionType.classId == StandardClassIds.Set -> Context.CollectionType.Set
            else -> null
        } ?: return null
        if (expressionToConvert !is KtBinaryExpression && expressionToConvert.isBuildCollectionCall(collectionType)) return null

        val operations = when (expressionToConvert) {
            is KtBinaryExpression -> buildList {
                val initialOperation = createInitialOperation(expressionToConvert) ?: return null
                add(initialOperation)

                for (binaryExpression in nestedBinaryExpressionSequence(expressionToConvert).toList().reversed()) {
                    val operation = binaryExpression.toOperation() ?: return null
                    add(operation)
                }
            }

            else -> listOf(expressionToConvert.toOperationForStandalone() ?: return null)
        }

        if (expressionToConvert.hasReferenceCapturedByBuilderReceiver(collectionType)) return null

        val rebinderContext = ThisRebinderForAddingNewReceiver.createContext(expressionToConvert) ?: return null
        return Context(collectionType, operations, rebinderContext)
    }

    /**
     * Whether a name without a receiver in this expression refers to a declaration outside of this expression,
     * and a member or an extension of the builder receiver with the same name takes precedence inside the builder lambda.
     * For example, `::add` of a top-level function becomes `MutableList.add` inside `buildList { }`.
     */
    context(_: KaSession)
    private fun KtExpression.hasReferenceCapturedByBuilderReceiver(collectionType: Context.CollectionType): Boolean {
        val builderReceiverClass = findClass(collectionType.builderReceiverClassId) ?: return false
        val scope = containingKtFile.scopeContext(this).compositeScope()
        val builderReceiverSupertypes = collectionType.builderReceiverSupertypeClassIds

        fun KaType.acceptsBuilderReceiver(): Boolean = when (this) {
            // `fun <T> T.bump()` accepts the builder receiver when the receiver satisfies each bound of `T`
            is KaTypeParameterType -> symbol.upperBounds.all { it.acceptsBuilderReceiver() }
            is KaDefinitelyNotNullType -> original.acceptsBuilderReceiver()
            else -> expandedSymbol?.classId in builderReceiverSupertypes
        }

        fun KaCallableSymbol.isExtensionOfBuilderReceiver(): Boolean =
            receiverParameter?.returnType?.acceptsBuilderReceiver() == true

        val element = this
        return anyDescendantOfType<KtNameReferenceExpression> { reference ->
            val parent = reference.parent
            val isCallee = (parent as? KtCallExpression)?.calleeExpression == reference
            val referenceOrCall = if (isCallee) parent else reference
            if ((referenceOrCall.parent as? KtQualifiedExpression)?.selectorExpression == referenceOrCall) return@anyDescendantOfType false
            // The receiver of `size::plus` is a variable reference.
            // The name after `::` of a reference with a receiver does not resolve in the builder scope.
            val callableReference = (parent as? KtCallableReferenceExpression)?.takeIf { it.callableReference == reference }
            if (callableReference?.receiverExpression != null) return@anyDescendantOfType false
            val argumentCount = (parent as? KtCallExpression)?.valueArguments?.size ?: 0
            fun KaCallableSymbol.hasKindOfReference(): Boolean = when {
                callableReference != null -> true
                isCallee -> this is KaFunctionSymbol && acceptsArgumentCount(argumentCount)
                else -> this is KaVariableSymbol
            }

            val name = reference.getReferencedNameAsName()
            val builderHasName = builderReceiverClass.memberScope.callables(name).any { it.hasKindOfReference() }
                    || scope.callables(name).any { it.hasKindOfReference() && it.isExtensionOfBuilderReceiver() }
            if (!builderHasName) return@anyDescendantOfType false

            val target = reference.mainReference.resolveToSymbol() ?: return@anyDescendantOfType false
            // `run { }` becomes `T.run { }` inside the builder lambda, and only the receiver of the block changes
            if ((target as? KaCallableSymbol)?.callableId == KOTLIN_RUN) return@anyDescendantOfType false
            if (target.psi?.let { element.isAncestor(it, strict = false) } == true) return@anyDescendantOfType false
            // The receiver of a lambda in a variable or of an anonymous object has no label for `this@label`
            val receiverInfo = reference.getImplicitReceiverInfo() ?: return@anyDescendantOfType true
            receiverInfo.receiverLabel == null && receiverInfo.receiverProvidedBy.isAncestor(element)
        }
    }

    private val KOTLIN_RUN: CallableId = CallableId(StandardNames.BUILT_INS_PACKAGE_FQ_NAME, Name.identifier("run"))

    private fun KaFunctionSymbol.acceptsArgumentCount(argumentCount: Int): Boolean {
        val requiredCount = valueParameters.count { !it.hasDefaultValue && !it.isVararg }
        return argumentCount >= requiredCount && (argumentCount <= valueParameters.size || valueParameters.any { it.isVararg })
    }

    context(_: KaSession)
    private fun createInitialOperation(element: KtBinaryExpression): Context.Operation? {
        val expression = nestedBinaryExpressionSequence(element).lastOrNull()?.left ?: return null
        val type = expression.expressionType ?: return null
        return expression.toOperationForPlus(isIterableSequenceOrArray(type))
    }

    context(_: KaSession)
    private fun KtExpression.toOperationForStandalone(): Context.Operation? {
        val type = expressionType ?: return null
        return toOperationForPlus(isIterableSequenceOrArray(type))
    }

    context(_: KaSession)
    private fun KtExpression.isBuildCollectionCall(collectionType: Context.CollectionType): Boolean {
        val callExpression = transformingCallExpression() ?: return false
        val resolvedTo = callExpression.resolveSuccessfulSymbol() ?: return false
        return resolvedTo.callableId?.asSingleFqName()?.asString() == collectionType.buildCallFqName
    }

    context(_: KaSession)
    private fun KtBinaryExpression.toOperation(): Context.Operation? {
        if (!operationReference.isDefaultStdlibCollectionOperation()) return null
        val rhs = right ?: return null
        val rhsType = rhs.expressionType ?: return null

        val isCollectionOrSequence = isIterableSequenceOrArray(rhsType)
        return when (operationToken) {
            KtTokens.MINUS -> when {
                isCollectionOrSequence -> Context.Operation.AddRemoveOperation(
                    rhs.createSmartPointer(),
                    Context.Operation.AddRemoveOperation.Kind.RemoveAll
                )

                else -> Context.Operation.AddRemoveOperation(
                    rhs.createSmartPointer(),
                    Context.Operation.AddRemoveOperation.Kind.Remove
                )
            }

            KtTokens.PLUS -> rhs.toOperationForPlus(isCollectionOrSequence)

            else -> null
        }
    }

    context(_: KaSession)
    private fun isIterableSequenceOrArray(rhsType: KaType): Boolean {
        return rhsType.isSubtypeOf(StandardClassIds.Iterable)
                || rhsType.isSubtypeOf(StandardClassIds.Sequence)
                || rhsType.isSubtypeOf(StandardClassIds.Array)
    }

    context(_: KaSession)
    private fun KtExpression.toOperationForPlus(isCollectionOrSequence: Boolean): Context.Operation {
        return when {
            isCollectionOrSequence -> toTransformingOperation()
                ?: Context.Operation.AddRemoveOperation(createSmartPointer(), Context.Operation.AddRemoveOperation.Kind.AddAll)

            else ->
                Context.Operation.AddRemoveOperation(createSmartPointer(), Context.Operation.AddRemoveOperation.Kind.Add)
        }
    }

    context(_: KaSession)
    private fun KtExpression.toTransformingOperation(): Context.Operation.TransformingOperation? {
        if (this !is KtQualifiedExpression) return null
        val callExpression = selectorExpression as? KtCallExpression ?: return null
        val resolvedTo = callExpression.resolveSuccessfulSymbol() ?: return null
        val fqName = resolvedTo.callableId?.asSingleFqName()?.asString() ?: return null
        val kind = Context.Operation.TransformingOperation.Kind.byCallFqName(fqName) ?: return null
        return Context.Operation.TransformingOperation(createSmartPointer(), kind)
    }


    /**
     * The `+`/`-` operators may be overridden by the user, so we ensure that these operations are from the standard library.
     */
    context(_: KaSession)
    private fun KtOperationReferenceExpression.isDefaultStdlibCollectionOperation(): Boolean {
        val resolvedTo = resolveSuccessfulSymbol() as? KaCallableSymbol ?: return false
        return resolvedTo.callableId?.packageName == StandardNames.COLLECTIONS_PACKAGE_FQ_NAME
    }

    override fun createQuickFix(
        element: KtExpression,
        context: Context,
    ): KotlinModCommandQuickFix<KtExpression> = object : KotlinModCommandQuickFix<KtExpression>() {
        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("collection.concatenation.to.build.collection.call.fix.text")

        override fun applyFix(
            project: Project,
            element: KtExpression,
            updater: ModPsiUpdater,
        ) {
            this@CollectionConcatenationToBuildCollectionInspection.applyFix(project, element, context, updater)
        }
    }

    private fun applyFix(
        project: Project,
        element: KtExpression,
        elementContext: Context,
        updater: ModPsiUpdater,
    ) {
        if (!elementContext.isValid()) return

        val writableElement = updater.getWritable(element)
        val writableOperations = elementContext.operations.map { operation ->
            operation.toWritable(updater) ?: return
        }
        val writableRebinderContext = elementContext.rebinderContext.toWritable(updater) ?: return

        val expression = writableElement.safeDeparenthesize()
        val expressionToConvert = expression.expressionToConvert()
        val replacementTarget = expressionToConvert.getTopmostParenthesizedExpressionOrSelf()
        val commentsBeforeOperations = commentsBeforeOperations(expressionToConvert)
        val operationExpressions = writableOperations.map { operation -> operation.expression.element ?: return }
        val replacements = ThisRebinderForAddingNewReceiver.apply(writableRebinderContext)

        val ktPsiFactory = KtPsiFactory(project)
        val buildCall = createBuildCallExpression(ktPsiFactory, expressionToConvert, elementContext)
        val bodyExpression = getSingleLambdaArgumentBody(buildCall)

        /**
         * [ThisRebinderForAddingNewReceiver] may replace some of our operands, so we watch on replacements to use correct PsiElement
         */
        fun KtExpression.elementOrReplacement() =
            replacements[this] ?: this

        val collectionType = elementContext.collectionType
        for (index in writableOperations.indices) {
            val operation = writableOperations[index]
            val expression = operationExpressions[index].elementOrReplacement()
            for (comment in commentsBeforeOperations.getOrNull(index).orEmpty()) {
                bodyExpression.addStatement(ktPsiFactory, comment)
            }
            when (operation) {
                is Context.Operation.AddRemoveOperation -> {
                    bodyExpression.addOperation(ktPsiFactory, collectionType.operationNames.getValue(operation.kind), expression)
                }

                is Context.Operation.TransformingOperation -> {
                    val callExpression = expression.transformingCallExpression() ?: return
                    val nameReferenceExpression = callExpression.calleeExpression as? KtNameReferenceExpression ?: return
                    val identifier = nameReferenceExpression.getIdentifier() ?: return
                    val valueArgumentList = callExpression.getOrCreateValueArgumentList()
                    valueArgumentList.insertThisArgumentFirst(ktPsiFactory)
                    identifier.replace(ktPsiFactory.createIdentifier(operation.kind.toCallShortName))

                    val typeArgumentsList = callExpression.typeArgumentList
                    if (typeArgumentsList != null && typeArgumentsList.arguments.isNotEmpty()) {
                        // If we have explicit type arguments,
                        // we add a new one because the `To` collection operators have an additional type argument
                        // for the result collection type, which can be inferred.
                        val newTypeArgument = ktPsiFactory.createTypeArgument("_")
                        when (operation.kind.resultCollectionTypeArgumentPosition) {
                            Context.Operation.TransformingOperation.Kind.ResultCollectionTypeArgumentPosition.First -> {
                                EditCommaSeparatedListHelper.addItemBefore(
                                    list = typeArgumentsList,
                                    allItems = typeArgumentsList.arguments,
                                    item = newTypeArgument,
                                    anchor = typeArgumentsList.arguments.first()
                                )
                            }
                            Context.Operation.TransformingOperation.Kind.ResultCollectionTypeArgumentPosition.Last -> {
                                callExpression.appendTypeArgument(newTypeArgument)
                            }
                        }
                    }
                    bodyExpression.addStatement(ktPsiFactory, expression)
                }
            }
        }
        val result = replacementTarget.replace(buildCall) as KtExpression
        val classesToShorten = elementContext.rebinderContext.allClasses().toSet()
        if (classesToShorten.isNotEmpty()) {
            shortenReferences(
                result,
                classShortenStrategy = { symbol ->
                    if (symbol.classId?.asSingleFqName() in classesToShorten) ShortenStrategy.SHORTEN_IF_ALREADY_IMPORTED else ShortenStrategy.DO_NOT_SHORTEN
                },
                callableShortenStrategy = { ShortenStrategy.DO_NOT_SHORTEN },
            )
        }
    }

    /**
     * Inserts `this` as the first value argument of this list.
     * The comments and the line breaks before the old first argument stay before that argument.
     */
    private fun KtValueArgumentList.insertThisArgumentFirst(ktPsiFactory: KtPsiFactory) {
        val thisArgument = ktPsiFactory.createArgument(ktPsiFactory.createThisExpression())
        val leftParenthesis = leftParenthesis
        if (arguments.isEmpty() || leftParenthesis == null) {
            appendValueArgument(thisArgument)
            return
        }
        val whiteSpace = leftParenthesis.nextSibling as? PsiWhiteSpace
        val firstItem = whiteSpace?.nextSibling ?: leftParenthesis.nextSibling
        val addedArgument = addBefore(thisArgument, firstItem)
        val comma = addAfter(ktPsiFactory.createComma(), addedArgument)
        addAfter(whiteSpace?.copy() ?: ktPsiFactory.createWhiteSpace(" "), comma)
    }

    private fun Context.Operation.toWritable(updater: ModPsiUpdater): Context.Operation? {
        val writableExpression = updater.getWritable(expression.element ?: return null).createSmartPointer()
        return when (this) {
            is Context.Operation.AddRemoveOperation -> Context.Operation.AddRemoveOperation(writableExpression, kind)
            is Context.Operation.TransformingOperation -> Context.Operation.TransformingOperation(writableExpression, kind)
        }
    }

    private fun ThisRebinderForAddingNewReceiver.Context.toWritable(
        updater: ModPsiUpdater,
    ): ThisRebinderForAddingNewReceiver.Context? {
        val callsToAddImplicitReceiver = callsToAddImplicitReceiver.map { call ->
            val element = call.call.element ?: return null
            ThisRebinderForAddingNewReceiver.Context.CallToAddImplicitReceiver(
                updater.getWritable(element).createSmartPointer(),
                call.labelToAdd,
                call.classToAdd,
            )
        }
        val thisExpressionsToAddLabels = thisExpressionsToAddLabels.map { thisExpression ->
            val element = thisExpression.thisExpression.element ?: return null
            ThisRebinderForAddingNewReceiver.Context.ThisExpressionToAddLabel(
                updater.getWritable(element).createSmartPointer(),
                thisExpression.labelToAdd,
            )
        }
        return ThisRebinderForAddingNewReceiver.Context(callsToAddImplicitReceiver, thisExpressionsToAddLabels, project)
    }

    private fun getSingleLambdaArgumentBody(buildCall: KtCallExpression): KtBlockExpression {
        val singleLambdaArgument = buildCall.lambdaArguments.single()
        val lambdaExpression = singleLambdaArgument.getLambdaExpression()
            ?: error("Expected lambda argument for lambda expression created by KtPsiFactory")
        return lambdaExpression.bodyExpression
            ?: error("Expected body expression for lambda expression created by KtPsiFactory")
    }

    private fun createBuildCallExpression(
        ktPsiFactory: KtPsiFactory,
        element: KtExpression,
        elementContext: Context
    ): KtCallExpression {
        val shortName = elementContext.collectionType.buildCallShortName
        val label = when (shortName) {
            in elementContext.rebinderContext.allLabels(),
            in element.getConflictingLabels() -> element.generateNonConflictingLabel(shortName) + "@"

            else -> ""
        }
        val dotQualifiedExpression =
            ktPsiFactory.createExpression("${elementContext.collectionType.buildCallFqName} $label{ }") as KtDotQualifiedExpression
        return dotQualifiedExpression.selectorExpression as KtCallExpression
    }

    private fun KtExpression.generateNonConflictingLabel(shortName: String): String {
        val conflictingLabels = getConflictingLabels()
        return generateSequence(1) { it + 1 }
            .firstNotNullOf { i ->
                "$shortName$i".takeUnless { it in conflictingLabels }
            }
    }

    private fun KtExpression.getConflictingLabels(): Set<String> {
        return parents(withSelf = true)
            .takeWhile { it !is KtFile }
            .mapNotNullTo(mutableSetOf()) { parent ->
                when (parent) {
                    is KtLabeledExpression -> parent.getLabelName()
                    is KtCallExpression -> (parent.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                    else -> null
                }
            }
    }

    /**
     * A binary parent extends the chain only if it is a `+` or `-` operation,
     * and the chain is not a receiver of a qualified expression, as in `1 + (a + b).size`.
     */
    private fun KtExpression.expressionToConvert(): KtExpression {
        var currentExpression: KtExpression = this
        var topmostBinaryExpression: KtBinaryExpression? = currentExpression as? KtBinaryExpression
        var isChainEnded = false
        while (true) {
            val parent = currentExpression.parent
            currentExpression = when (parent) {
                is KtParenthesizedExpression -> parent
                is KtQualifiedExpression -> {
                    if (topmostBinaryExpression != null) isChainEnded = true
                    parent
                }

                is KtBinaryExpression -> {
                    if (isChainEnded || !parent.hasApplicableToken()) break
                    topmostBinaryExpression = parent
                    parent
                }

                else -> break
            }
        }
        return topmostBinaryExpression ?: currentExpression
    }

    private fun KtExpression.transformingCallExpression(): KtCallExpression? {
        return when (this) {
            is KtCallExpression -> this
            is KtQualifiedExpression -> selectorExpression as? KtCallExpression
            else -> null
        }
    }

    private fun KtBlockExpression.addOperation(ktPsiFactory: KtPsiFactory, functionName: String, expression: KtExpression) {
        val call = ktPsiFactory.createExpression("$functionName()") as KtCallExpression
        val valueArgumentList = call.valueArgumentList
            ?: error("Expected value argument list for call expression created by KtPsiFactory")
        valueArgumentList.appendValueArgument(ktPsiFactory.createArgument(expression.safeDeparenthesize()))
        addStatement(ktPsiFactory, call)
    }


    /**
     * Returns the comments between the operands of [expression], grouped by the index of the operation that follows them.
     */
    private fun commentsBeforeOperations(expression: KtExpression): List<List<PsiComment>> {
        if (expression !is KtBinaryExpression) return emptyList()
        val binaryExpressions = nestedBinaryExpressionSequence(expression).toList().reversed()
        return listOf(emptyList<PsiComment>()) + binaryExpressions.map { binaryExpression ->
            binaryExpression.allChildren.filterIsInstance<PsiComment>().toList()
        }
    }

    private fun KtBlockExpression.addStatement(ktPsiFactory: KtPsiFactory, statement: PsiElement) {
        addBefore(statement, rBrace)
        addBefore(ktPsiFactory.createNewLine(), rBrace)
    }

    class Context(
        val collectionType: CollectionType,
        val operations: List<Operation>,
        val rebinderContext: ThisRebinderForAddingNewReceiver.Context,
    ) {
        fun isValid(): Boolean {
            if (operations.any { it.expression.element == null }) return false
            if (!rebinderContext.isValid()) return false
            return true
        }

        enum class CollectionType(
            val buildCallFqName: String,
            val builderReceiverClassId: ClassId,
            val builderReceiverSupertypeClassIds: kotlin.collections.Set<ClassId>,
            val operationNames: Map<Operation.AddRemoveOperation.Kind, String>,
        ) {
            List(
                buildCallFqName = "kotlin.collections.buildList",
                builderReceiverClassId = StandardClassIds.MutableList,
                builderReceiverSupertypeClassIds = setOf(
                    StandardClassIds.MutableList, StandardClassIds.List, StandardClassIds.MutableCollection, StandardClassIds.Collection,
                    StandardClassIds.MutableIterable, StandardClassIds.Iterable, StandardClassIds.Any,
                ),
                operationNames = mapOf(
                    Operation.AddRemoveOperation.Kind.Add to "add",
                    Operation.AddRemoveOperation.Kind.Remove to "remove",
                    Operation.AddRemoveOperation.Kind.AddAll to "addAll",
                    Operation.AddRemoveOperation.Kind.RemoveAll to "removeAll"
                )
            ),
            Set(
                buildCallFqName = "kotlin.collections.buildSet",
                builderReceiverClassId = StandardClassIds.MutableSet,
                builderReceiverSupertypeClassIds = setOf(
                    StandardClassIds.MutableSet, StandardClassIds.Set, StandardClassIds.MutableCollection, StandardClassIds.Collection,
                    StandardClassIds.MutableIterable, StandardClassIds.Iterable, StandardClassIds.Any,
                ),
                operationNames = mapOf(
                    Operation.AddRemoveOperation.Kind.Add to "add",
                    Operation.AddRemoveOperation.Kind.Remove to "remove",
                    Operation.AddRemoveOperation.Kind.AddAll to "addAll",
                    Operation.AddRemoveOperation.Kind.RemoveAll to "removeAll"
                )
            ),

            ;

            val buildCallShortName: String
                get() = buildCallFqName.substringAfterLast('.')
        }

        sealed interface Operation {
            val expression: SmartPsiElementPointer<out KtExpression>

            class AddRemoveOperation(
                override val expression: SmartPsiElementPointer<KtExpression>,
                val kind: Kind,
            ) : Operation {
                enum class Kind {
                    Add, Remove, AddAll, RemoveAll,
                }
            }

            class TransformingOperation(
                override val expression: SmartPsiElementPointer<KtExpression>,
                val kind: Kind,
            ) : Operation {
                enum class Kind(
                    val callFqName: String,
                    val resultCollectionTypeArgumentPosition: ResultCollectionTypeArgumentPosition = ResultCollectionTypeArgumentPosition.Last,
                ) {
                    Map("kotlin.collections.map"),
                    FlatMap("kotlin.collections.flatMap"),
                    MapNotNull("kotlin.collections.mapNotNull"),
                    MapIndex("kotlin.collections.mapIndexed"),
                    Filter("kotlin.collections.filter"),
                    FilterNotNull(
                        "kotlin.collections.filterNotNull",
                        resultCollectionTypeArgumentPosition = ResultCollectionTypeArgumentPosition.First
                    ),
                    FilterNot("kotlin.collections.filterNot"),
                    FilterIsInstance("kotlin.collections.filterIsInstance"),

                    ;

                    val toCallFqName: String = callFqName + "To"
                    val toCallShortName: String = toCallFqName.substringAfterLast(".")

                    enum class ResultCollectionTypeArgumentPosition {
                        First, Last,
                    }

                    companion object {
                        private val callFqNameToKind: Map<String, Kind> =
                            entries.associateBy { it.callFqName }

                        fun byCallFqName(fqName: String?): Kind? {
                            return callFqNameToKind[fqName]
                        }
                    }
                }
            }
        }
    }
}

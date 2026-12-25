// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.modplan.ModPlanEdit
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinDeclarationNameValidator
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggestionProvider
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinFunctionCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.VARARG_ARRAY_TYPE_KEY
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.moveFunctionLiteralOutsideParentheses
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getOutermostParenthesizerOrThis
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parameterIndex
import org.jetbrains.kotlin.psi.unpackFunctionLiteral
//todo will be deleted after ModPlan `Change signature`
/**
 * The calls of the target of [changeInfo] and what their edits share: the value with the references of the legacy
 * [org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinParameterInfo.defaultValueParameterReferences], and the variables
 * decided so far, whose names a later variable does not take.
 *
 * @param target the declaration whose signature changes, the class of a primary constructor
 * @param removedIndices the indices of the removed value parameters
 */
internal class CallSites(
    descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
    target: KtNamedDeclaration,
    private val changeInfo: KotlinChangeInfo,
    private val removedIndices: List<Int>,
    private val value: KtExpression,
) {
    private val name = descriptor.newParameterName
    // The value is in the declaration of the selection, which is an overrider of the target if the target is a base declaration; the
    // parameters of both have the same indices.
    private val newParameter = changeInfo.newParameters.first { it.isNewParameter }.also {
        it.collectDefaultValueParameterReferences(if (descriptor.callable == target) { changeInfo.method } else { descriptor.callable })
    }
    /** The names of the value parameters of the target after the change, which a call resolves to then. */
    private val newParameterNames = changeInfo.getNonReceiverParameters().filter { !it.isContextParameter }.map { it.name }
    private val keptParameterIndices = (0 until changeInfo.methodDescriptor.parametersCount).filter { it !in removedIndices }
    private val variables = ArrayList<SeparateVariable>()
    /** The imports of the types of the vararg arrays in the values and of the type arguments of the calls, see [shortenTypeArguments]. */
    val importEdits = ArrayList<ModPlanEdit>()

    /**
     * The edit of [call]: its variables before its statement, its arguments, and its receiver if [removesReceiver]; null if not supported.
     *
     * For example, the call of `fun A.foo()` whose receiver is removed, for the selection `n + 1` (test `unusedExtensionReceiver`): the
     * receiver gets a variable, as the value uses it:
     * ```
     * A(1).foo()   ->   val a = A(1)
     *                   foo(a.n + 1)
     * ```
     *
     * @param hasNestedCall whether a call of the target is in the arguments or the receiver of [call]: it changes in its own edit, and the
     * value, a variable or a removed receiver would take its old text, so such a call is supported only if it keeps them as they are
     */
    fun createCallEdit(call: KtCallElement, removesReceiver: Boolean, hasNestedCall: Boolean): ModPlanEdit? {
        if (call.valueArgumentList == null && call.lambdaArguments.isEmpty()) return null
        if (hasNestedCall && (removesReceiver || newParameter.defaultValueParameterReferences.isNotEmpty())) return null
        val callVariables = ArrayList<SeparateVariable>()
        val usage = KotlinFunctionCallUsage(call, changeInfo.method)
        val arguments = decideArguments(call, callVariables, usage) ?: return null
        // A call that cannot infer its type arguments after the change gets them: `foo(1)` of `fun <T> foo(a: T)` becomes `foo<Int>(...)`.
        val typeArgumentsText = usage.findTypeArgumentsToAdd(changeInfo)
            ?.let { KtPsiFactory(call.project).createTypeArguments(it).also { list -> shortenTypeArguments(list, call) }.text }
        val qualified = call.getQualifiedExpressionForSelector()
        // `s?.bar()` becomes `s?.let { bar(it) }` in the legacy.
        if (removesReceiver && qualified is KtSafeQualifiedExpression) return null
        val receiverVariableName = callVariables.firstOrNull { it.argument == qualified?.receiverExpression }?.name
        val qualifiedToChange = qualified?.takeIf { removesReceiver || receiverVariableName != null }
        // The legacy moves a lambda that is the last argument out of the parentheses of a call, as the new parameter is the last one.
        val movesLambdaOut = value.unpackFunctionLiteral() != null && call is KtCallExpression &&
                             call.getStrictParentOfType<KtDelegatedSuperTypeEntry>() == null
        val variableTexts = callVariables.map { variable -> "val ${variable.name} = ${variable.argument.text}" to variable.indent }
        val elements = buildList {
            add(call)
            callVariables.mapTo(this) { it.anchor }
            qualifiedToChange?.let { add(it) }
        }
        return ModPlanEdit.update(elements) { copies ->
            val callCopy = copies.first() as? KtCallElement ?: return@update
            val psiFactory = KtPsiFactory(callCopy.project)
            // As the legacy introduces a variable for an argument: on a line of its own before the statement of the call.
            variableTexts.forEachIndexed { index, (declarationText, indent) ->
                val statement = copies[index + 1]
                statement.parent.addBefore(psiFactory.createProperty(declarationText), statement)
                statement.parent.addBefore(psiFactory.createWhiteSpace("\n$indent"), statement)
            }
            typeArgumentsText?.let { callCopy.addAfter(psiFactory.createTypeArguments(it), callCopy.calleeExpression) }
            KotlinSignatureEdits.setArguments(callCopy, arguments)
            if (movesLambdaOut && callCopy is KtCallExpression) callCopy.moveFunctionLiteralOutsideParentheses()
            val qualifiedCopy = copies.getOrNull(variableTexts.size + 1) as? KtQualifiedExpression ?: return@update
            if (removesReceiver) {
                qualifiedCopy.selectorExpression?.let { qualifiedCopy.replace(it) }
            }
            else if (receiverVariableName != null) {
                qualifiedCopy.receiverExpression.replace(psiFactory.createExpression(receiverVariableName))
            }
        }
    }

    /**
     * The arguments that [call] gets, decided with the resolve of the call: the arguments of the removed parameters are left out, the named
     * ones are in the order of the parameters, a lambda outside the parentheses moves into them, and the new argument comes last, named
     * unless the call supplies every parameter that is left in order. A kept argument keeps its text, unless it gets a variable.
     *
     * For example, the call of `fun foo(a: Int, b: Int)` for the new parameter `i` and the value `42` (test `namedArgumentsReorder`) keeps
     * `a = 1` and `b = 3` in the order of the parameters and gets `i = 42`:
     * ```
     * foo(b = 3, a = 1)   ->   foo(a = 1, b = 3, i = 42)
     * ```
     *
     * @param callVariables gets the variables of the arguments that the value of the call needs before the call, see [decideVariable]
     * @return null if the call is not supported
     */
    fun decideArguments(
        call: KtCallElement,
        callVariables: MutableList<SeparateVariable>,
        usage: KotlinFunctionCallUsage = KotlinFunctionCallUsage(call, changeInfo.method),
    ): List<CallArgument>? = analyze(call) {
        val mapping = call.resolveSuccessfulCall()?.function?.valueArgumentMapping ?: return@analyze null
        val arguments = call.valueArgumentList?.arguments.orEmpty() + call.lambdaArguments
        val parameterIndices = arguments.map { argument ->
            val expression = argument.getArgumentExpression() ?: return@analyze null
            (mapping[expression]?.symbol?.psi as? KtParameter ?: return@analyze null).parameterIndex()
        }
        val valueText = substituteValue(call, callVariables, usage) ?: return@analyze null
        val keptPositions = arguments.indices.filter { parameterIndices[it] !in removedIndices }

        // Positional only if the call supplies every parameter that is left, in order; else the new argument is named.
        val isPositional = arguments.none { it.isNamed() } && keptPositions.map { parameterIndices[it] } == keptParameterIndices

        // The kept arguments with the index of their parameter, which orders the named ones. An argument with a variable is its name.
        val keptArguments = keptPositions.map { position ->
            val argument = arguments[position]
            val variableName = callVariables.firstOrNull { it.argument == argument.getArgumentExpression() }?.name
            val text = variableName?.let { (if (argument.isSpread) "*" else "") + it }
            parameterIndices[position] to CallArgument(position, argument.getArgumentName()?.text, text)
        }
        // A positional argument after a named one stays where it is: the order of the named ones is not changed then.
        val firstNamed = keptArguments.indexOfFirst { it.second.name != null }
        val sorted = if (firstNamed < 0 || keptArguments.drop(firstNamed).any { it.second.name == null }) {
            keptArguments
        }
        else {
            keptArguments.take(firstNamed) + keptArguments.drop(firstNamed).sortedBy { it.first }
        }
        sorted.map { it.second } + CallArgument(null, if (isPositional) { null } else { name }, valueText)
    }

    /**
     * The text of the value, which an argument of an entry of an enum class without arguments gets; null if the value uses a parameter or
     * the receiver, which such an entry does not pass.
     */
    fun findValueTextWithoutParameters(): String? = value.text.takeIf { newParameter.defaultValueParameterReferences.isEmpty() }

    /**
     * The text of the value for [call], by the legacy; null if a variable that the legacy introduces cannot be decided. The legacy writes
     * the type of a vararg array fully qualified and shortens it after the write; here it is shortened before, and its import goes to
     * [importEdits]. For example, the call of `fun foo(vararg units: java.util.concurrent.TimeUnit)` for the selection `units.size + 1`
     * (test `varargOfNotImportedType`, shortened) gets `import java.util.concurrent.TimeUnit`:
     * ```
     * foo(TimeUnit.SECONDS)   ->   foo(arrayOf<TimeUnit>(TimeUnit.SECONDS).size + 1)
     * ```
     */
    context(_: KaSession)
    private fun substituteValue(call: KtCallElement, callVariables: MutableList<SeparateVariable>, usage: KotlinFunctionCallUsage): String? {
        var isDecided = true
        val psiFactory = KtPsiFactory(call.project)
        val substituted = usage.substituteReferences(value, newParameter.defaultValueParameterReferences, psiFactory) { argument ->
            val variable = callVariables.firstOrNull { it.argument == argument } ?: decideVariable(argument, call)
            if (variable == null) {
                isDecided = false
                argument
            }
            else {
                if (variable !in callVariables) {
                    callVariables += variable
                    variables += variable
                }
                psiFactory.createExpression(variable.name)
            }
        }
        if (!isDecided) return null
        substituted.collectDescendantsOfType<KtTypeArgumentList> { it.getCopyableUserData(VARARG_ARRAY_TYPE_KEY) == true }
            .forEach { shortenTypeArguments(it, call) }
        return substituted.text
    }

    /** Shortens the types of [typeArguments], which are not in the file yet, as [call] sees them; their imports go to [importEdits]. */
    private fun shortenTypeArguments(typeArguments: KtTypeArgumentList, call: KtCallElement) {
        val psiFactory = KtPsiFactory(call.project)
        for (typeReference in typeArguments.arguments.mapNotNull { it.typeReference }) {
            val shortenedType = shortenTypeText(typeReference.text, call)
            typeReference.replace(psiFactory.createType(shortenedType.text))
            importEdits += createImportEdits(call.containingKtFile, shortenedType)
        }
    }

    /**
     * The variable that the legacy introduces before the statement of [call] for its [argument], as `K2IntroduceVariableHandler` does
     * without an editor: in the innermost block, with the first suggested name that is free there. The legacy changes the declaration
     * first, so an argument takes the name of the parameter it is passed to after the change, not before.
     *
     * For example, the call of `fun foo(a: Int, b: Int)` that becomes `fun foo(i: Int)` for the selection `a * b` (test
     * `substituteIncrement`): `++x` takes the name `i` of the first parameter after the change, `x++` is passed to no parameter and takes a
     * name by its expression:
     * ```
     * var x = 1          var x = 1
     * foo(++x, x++)  ->  val i = ++x
     *                    val x1 = x++
     *                    foo(i * x1)
     * ```
     *
     * @return null if the statement is not in a block, where the legacy makes a block first
     */
    context(_: KaSession)
    private fun decideVariable(argument: KtExpression, call: KtCallElement): SeparateVariable? {
        val statement = findStatement(argument) ?: return null
        val validator = KotlinDeclarationNameValidator(statement, true, KotlinNameSuggestionProvider.ValidatorTarget.VARIABLE)
        val isFree = { candidate: String ->
            validator.validate(candidate) && variables.none { it.name == candidate && PsiTreeUtil.isAncestor(it.anchor.parent, statement, false) }
        }
        val valueArgument = argument.getOutermostParenthesizerOrThis().parent as? KtValueArgument
        // The first name that the suggester gives an argument is the name of its parameter before the change.
        val namesByExpression = KotlinNameSuggester().suggestExpressionNames(argument, isFree).drop(if (valueArgument == null) 0 else 1)
        val parameterName = valueArgument?.let { findNewParameterName(call, it) }
        val nameByParameter = KotlinNameSuggester.suggestNameByValidIdentifierName(parameterName, isFree)
        val name = (listOfNotNull(nameByParameter).asSequence() + namesByExpression).firstOrNull() ?: return null
        val indent = (statement.prevSibling as? PsiWhiteSpace)?.text?.substringAfterLast('\n').orEmpty()
        return SeparateVariable(argument, statement, name, indent)
    }

    /** The name of the parameter that [argument] of [call] is passed to after the change; null if none. */
    private fun findNewParameterName(call: KtCallElement, argument: KtValueArgument): String? {
        val argumentName = argument.getArgumentName()?.asName?.asString()
        if (argumentName != null) return argumentName.takeIf { it in newParameterNames }
        val listArguments = call.valueArgumentList?.arguments.orEmpty()
        val position = listArguments.indexOf(argument)
        if (position < 0 || listArguments.take(position).any { it.isNamed() }) return null
        return newParameterNames.getOrNull(position)
    }
}

/**
 * A variable that the legacy introduces for [argument] before the statement [anchor] of its call, see
 * [org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.needSeparateVariable].
 *
 * @param indent the indentation of [anchor], which the declaration gets
 */
internal class SeparateVariable(val argument: KtExpression, val anchor: KtExpression, val name: String, val indent: String)

/**
 * The statement of a block that [expression] is in, before which the legacy introduces a variable; null if the innermost container of
 * [expression] is not a block, such as an expression body or a branch without braces, where the legacy makes a block first.
 */
private fun findStatement(expression: KtExpression): KtExpression? {
    var current: PsiElement = expression
    while (true) {
        val parent = current.parent ?: return null
        if (parent is KtBlockExpression) return current as? KtExpression
        if (parent is KtContainerNodeForControlStructureBody || parent is KtWhenEntry || parent is KtDeclarationWithBody ||
            parent is KtClassOrObject || parent is KtFile || parent is KtProperty && !parent.isLocal) {
            return null
        }
        current = parent
    }
}

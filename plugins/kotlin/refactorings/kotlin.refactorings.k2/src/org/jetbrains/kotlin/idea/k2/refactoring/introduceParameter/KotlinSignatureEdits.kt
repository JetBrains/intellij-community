// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.idea.base.psi.EditCommaSeparatedListHelper
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.deleteParameter
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructorParameterList
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.joinParametersKeepingTrailingComments
import org.jetbrains.kotlin.idea.refactoring.replaceListPsiAndKeepDelimiters
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtInitializerList
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParameterList
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.psiUtil.hasActualModifier
import org.jetbrains.kotlin.resolve.ImportPath

//todo will be deleted after ModPlan `Change signature`
/**
 * The primitives of a signature change on a writable copy. Every one takes plain values, decided on the physical PSI beforehand, and the
 * element of the copy; none resolves anything, so none needs `analyze`. A future ModPlan Change Signature is a list of these calls per
 * declaration, per overrider and per call site.
 */
internal object KotlinSignatureEdits {
    /**
     * Adds the parameter [parameterText], such as `val i: Int = 1`, to the declaration [declaration], a function, a secondary constructor or
     * a class, whose primary constructor gets its parameter list if it has none. The parameter gets [index] in the current list; an index
     * at the end appends. The list is written as the Kotlin change signature writes it.
     *
     * For example, the class `C` after [addParameter] 1 `i: Int = 1` (test `lastParameterHasEolComment`): the comment stays after the
     * comma of the last parameter, and the new parameter takes a line of its own, as the last one does:
     * ```
     * class C(                                      class C(
     *     val a: String // parameter comment   ->       val a: String, // parameter comment
     * )                                                 i: Int = 1
     *                                               )
     * ```
     */
    fun addParameter(declaration: KtDeclaration, index: Int, parameterText: String) {
        val parameterList = findParameterList(declaration) ?: return
        val psiFactory = KtPsiFactory(declaration.project)
        val parameters = parameterList.parameters
        val newParameters = parameters.map { it.copy() as KtParameter }.toMutableList()
        newParameters.add(index, psiFactory.createParameter(parameterText))
        val originalIndexes = parameters.indices.toMutableList()
        originalIndexes.add(index, -1)
        val newList = psiFactory.createParameterList("(" + joinParametersKeepingTrailingComments(newParameters) + ")")
        replaceListPsiAndKeepDelimiters(originalIndexes, parameterList, newList) { this.parameters }
    }

    /** Removes the value parameter [index] of the current list from the declaration [declaration], as [addParameter] takes it. */
    fun removeParameter(declaration: KtDeclaration, index: Int) {
        findParameterList(declaration)?.deleteParameter(index)
    }

    private fun findParameterList(declaration: KtDeclaration): KtParameterList? {
        if (declaration !is KtClass) return (declaration as? KtFunction)?.valueParameterList
        // As in the legacy, the primary constructor that an actual class gets is actual: `actual class A` gives `actual class A actual constructor(i: Int)`.
        if (declaration.primaryConstructor == null && declaration.hasActualModifier()) {
            declaration.getOrCreatePrimaryConstructor().addModifierKeyword(KtTokens.ACTUAL_KEYWORD)
        }
        return declaration.getOrCreatePrimaryConstructorParameterList()
    }

    /**
     * Writes [arguments] into the parentheses of [call] with the delimiters, the comments and the line breaks of the current list kept, as
     * the Kotlin change signature does it, in the order that the call has to get. A kept argument takes the text that it has now, which
     * the edit of a call in it may have changed; a lambda outside the parentheses moves into them.
     *
     * For example, the call of `fun foo(a: Int, b: Int, c: Int)` with the kept arguments 0 and 2 and the new `2 + 1` (test
     * `callMultilineRemoveArgument`): the argument `2` goes, the comment and the line breaks stay:
     * ```
     * foo(                  foo(
     *     1, // one             1, // one
     *     2,          ->        3,
     *     3                     2 + 1
     * )                     )
     * ```
     */
    fun setArguments(call: KtCallElement, arguments: List<CallArgument>) {
        val psiFactory = KtPsiFactory(call.project)
        val oldArgumentTexts = call.valueArguments.map { (if (it.isSpread) "*" else "") + it.getArgumentExpression()?.text.orEmpty() }
        val oldListSize = call.valueArgumentList?.arguments?.size ?: 0
        val lambdaArguments = call.lambdaArguments
        if (lambdaArguments.isNotEmpty()) {
            if (call.valueArgumentList == null) {
                val anchor = call.typeArgumentList ?: call.calleeExpression
                call.addAfter(psiFactory.createCallArguments("()"), anchor)
            }
            val first = lambdaArguments.first().prevSibling?.takeIf { it is PsiWhiteSpace } ?: lambdaArguments.first()
            call.deleteChildRange(first, lambdaArguments.last())
        }
        val argumentList = call.valueArgumentList ?: return
        val argumentTexts = arguments.map { argument ->
            val valueText = argument.text ?: argument.oldPosition?.let { oldArgumentTexts.getOrNull(it) } ?: return
            if (argument.name == null) { valueText } else { "${argument.name} = $valueText" }
        }
        val originalIndexes = arguments.map { argument -> argument.oldPosition?.takeIf { it < oldListSize } ?: -1 }
        replaceListPsiAndKeepDelimiters(originalIndexes, argumentList, psiFactory.createCallArguments(argumentTexts.joinToString(", ", "(", ")"))) {
            this.arguments
        }
    }

    /**
     * Gives the entry [entry] of an enum class, which has no argument list, the list with [argumentText], or an empty one for `null`, as
     * the legacy `KotlinEnumEntryWithoutSuperCallUsage` writes it: `A` becomes `A(1)` or `A()`.
     */
    fun addEnumEntryArguments(entry: KtEnumEntry, argumentText: String?) {
        val psiFactory = KtPsiFactory(entry.project)
        val initializerList = entry.addAfter(psiFactory.createEnumEntryInitializerList(), entry.nameIdentifier) as? KtInitializerList ?: return
        if (argumentText == null) return
        val superCall = initializerList.initializers.firstOrNull() as? KtSuperTypeCallEntry ?: return
        superCall.valueArgumentList?.replace(psiFactory.createCallArguments("($argumentText)"))
    }

    /**
     * Removes the context parameter [index] of [declaration], and the `context(...)` list with its line break if no context parameter is
     * left.
     *
     * For example, [removeContextParameter] 0, then [addParameter] 0 `i: Int` (test `unusedContextParameter`):
     * ```
     * context(s: String)
     * fun foo()            ->   fun foo(i: Int)
     * ```
     */
    fun removeContextParameter(declaration: KtDeclaration, index: Int) {
        val modifierList = declaration.modifierList ?: return
        val contextParameterList = modifierList.contextParameterList ?: return
        val contextParameters = contextParameterList.contextParameters
        if (contextParameters.size > 1) {
            EditCommaSeparatedListHelper.removeItem(contextParameters[index])
            return
        }
        contextParameterList.delete()
        if (modifierList.text.isBlank()) {
            (modifierList.nextSibling as? PsiWhiteSpace)?.delete()
            modifierList.delete()
        }
    }

    /**
     * Adds the import of [fqName] to [file], or the star import of the package [fqName] if [allUnder], unless [file] has it: the type
     * text of several declarations and the calls of one file can need the same import.
     */
    fun addImport(file: KtFile, fqName: FqName, allUnder: Boolean) {
        val importPath = ImportPath(fqName, allUnder)
        if (file.importDirectives.none { it.importPath == importPath }) file.addImport(fqName, allUnder)
    }
}

/**
 * An argument that [KotlinSignatureEdits.setArguments] writes.
 *
 * @param oldPosition the position of the argument among the arguments of the call, those in the parentheses and then the lambdas outside
 * them; null for a new argument
 * @param name the name of a named argument; null for a positional one
 * @param text the text of the value, such as the name of a variable; null for a kept argument, which keeps its text
 */
internal class CallArgument(val oldPosition: Int?, val name: String?, val text: String?)

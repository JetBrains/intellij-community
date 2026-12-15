// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.refactoring.modplan.ModPlanEdit
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.psi.moveInsideParenthesesAndReplaceWith
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.shouldLambdaParameterBeNamed
import org.jetbrains.kotlin.idea.codeinsight.utils.NamedArgumentUtils
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.K2ExtractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.ExtractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.extractableSubstringInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.removeTemplateEntryBracesIfPossible
import org.jetbrains.kotlin.idea.refactoring.introduce.replaceWith
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * The edits of the occurrences of the selection in the body of the declaration that the selection is in: each becomes the parameter, or
 * the call of a lambda parameter of [lambdaCalls]; null if an occurrence is not a plain expression or a part of a string template.
 */
internal fun createOccurrenceEdits(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>, lambdaCalls: List<String>?): List<ModPlanEdit>? {
    val name = descriptor.newParameterName
    return descriptor.occurrencesToReplace.withIndex().map { (index, occurrence) ->
        val expression = occurrence.elements.singleOrNull() as? KtExpression ?: return null
        val substringInfo = expression.extractableSubstringInfo
        val replacement = lambdaCalls?.get(index) ?: name
        val lambdaArgument = expression.parent as? KtLambdaArgument
        when {
            substringInfo != null -> createSubstringEdit(substringInfo, replacement)
            lambdaArgument != null -> createLambdaArgumentEdit(lambdaArgument, replacement)
            expression is KtProperty && lambdaCalls == null -> ModPlanEdit.delete(expression)
            else -> ModPlanEdit.update(expression) { copy: KtExpression ->
                copy.replaced(KtPsiFactory(copy.project).createExpression(replacement)).removeTemplateEntryBracesIfPossible()
            }
        }
    }
}

/**
 * The edit that replaces the part of a string template that [substringInfo] selects with [replacement], the parameter or its call, as the
 * legacy occurrence replacer does with [replaceWith]: the entries of the part are split at the prefix and the suffix, and `${name}` loses
 * its braces where the text after it allows it. The edit keeps the indices of the entries, not the entries.
 *
 * For example, the part `cd` and its occurrence in another template, with the parameter `string` (test `singleEntrySubstring`):
 * ```
 * "ab<selection>cd</selection>ef"   ->   "ab${string}ef"
 * "xcd$a"                           ->   "x$string$a"
 * ```
 * A part of several entries (test `multipleEntriesWithSubstring`):
 * ```
 * "ab<selection>c$a:${a + 1}d</selection>ef"   ->   "ab${string}ef"
 * "_c$a:${a + 1}d_"                            ->   "_${string}_"
 * ```
 */
private fun createSubstringEdit(substringInfo: ExtractableSubstringInfo, replacement: String): ModPlanEdit {
    val entries = substringInfo.template.entries
    val startIndex = entries.indexOf(substringInfo.startEntry)
    val endIndex = entries.indexOf(substringInfo.endEntry)
    val prefix = substringInfo.prefix
    val suffix = substringInfo.suffix
    return ModPlanEdit.update(substringInfo.template) { copy: KtStringTemplateExpression ->
        val copyEntries = copy.entries
        K2ExtractableSubstringInfo(copyEntries[startIndex], copyEntries[endIndex], prefix, suffix, true)
            .replaceWith(KtPsiFactory(copy.project).createExpression(replacement))
            .removeTemplateEntryBracesIfPossible()
    }
}

/**
 * The edit that replaces the occurrence [lambdaArgument], a lambda outside the parentheses, with [replacement] inside them, as the legacy
 * occurrence replacer does: named if the other arguments need it.
 *
 * For example, the selection `{ it.length > 6 }` with a default value (test `lambdaArgument`):
 * ```
 * fun foo(list: List<String>) = list.filter { it.length > 6 }
 * ->
 * fun foo(list: List<String>, function: (String) -> Boolean = { it.length > 6 }) = list.filter(function)
 * ```
 */
private fun createLambdaArgumentEdit(lambdaArgument: KtLambdaArgument, replacement: String): ModPlanEdit {
    val argumentName = if (shouldLambdaParameterBeNamed(lambdaArgument)) {
        analyze(lambdaArgument) { NamedArgumentUtils.getStableNameFor(lambdaArgument) }
    }
    else {
        null
    }
    return ModPlanEdit.update(lambdaArgument.parent as KtCallExpression) { copy: KtCallExpression ->
        copy.lambdaArguments.first().moveInsideParenthesesAndReplaceWith(KtPsiFactory(copy.project).createExpression(replacement), argumentName)
    }
}

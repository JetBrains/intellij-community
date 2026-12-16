// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.SourcePosition
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.psi.util.parentOfType
import com.intellij.psi.util.parentsOfType
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertyAccessorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.codeinsight.utils.getFunctionSymbol
import org.jetbrains.kotlin.idea.debugger.base.util.runDumbAnalyze
import org.jetbrains.kotlin.idea.debugger.core.breakpoints.getLambdasAtLine
import org.jetbrains.kotlin.idea.debugger.core.getAccessorNameWithoutJvmName
import org.jetbrains.kotlin.idea.debugger.core.jvmName
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.containsInlineClassInParameters
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.isInlineClassType
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.isInsideInlineClass
import org.jetbrains.kotlin.name.JvmStandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPsiUtil

private val LOG = logger<KotlinStackFrame>()

/** The suffix is a hash of the signature. A member of an inline class with no other inline class in its signature has the suffix `impl`. */
private const val SUFFIX = "(?:[A-Za-z0-9_-]{7}|impl)"

/** A method name starts at the start of the text, after the name of an outer method, or after the quote of a lambda frame. */
private const val NAME_START = "(?<=^|[$'])"

/** A method name ends at the end of the text, before a part such as `\$default` or `\$lambda\$0`, or before the quote of a lambda frame. */
private const val NAME_END = "(?=$|[$'])"

/** The name of the method of a lambda has `_` in place of each `-` of the name of the enclosing method. */
private const val OUTER_NAME_END = "(?=[$])"

private val POSSIBLE_SUFFIX_REGEX = Regex("-$SUFFIX$NAME_END|_$SUFFIX$OUTER_NAME_END")

private val LAMBDA_FRAME_REGEX = Regex("lambda '([^']+)' in .*")

/**
 * Replaces the JVM names of functions in [frameName] with their source names:
 * - The name of a function with a `@JvmName` becomes the name in the source.
 * - The name of a function with an inline class in its signature loses the suffix that the compiler adds.
 *   For example, the result is `take` for `take-gSa4wCw`, the JVM name of `fun take(s: S)`.
 *
 * The declaration at [sourcePosition] gives the source name, because a source name can contain `-` too.
 * Without the source, or if the analysis fails, the name does not change.
 *
 * [frameName] can contain several names, for example `lambda 'run-gSa4wCw' in 'main'`.
 */
fun toSourceMethodNames(frameName: String, sourcePosition: () -> SourcePosition?): String =
    try {
        computeSourceMethodNames(frameName, sourcePosition())
    } catch (e: Throwable) {
        rethrowControlFlowException(e)
        // A broken analysis must not drop the frame
        LOG.warn("Cannot find the source names of the functions in the frame name: $frameName", e)
        frameName
    }

private fun computeSourceMethodNames(frameName: String, position: SourcePosition?): String {
    val file = position?.file as? KtFile ?: return frameName
    // One read action finds the element and resolves it, so the element stays valid
    return runDumbAnalyze(file, fallback = frameName) {
        val element = position.elementAt?.parentOfType<KtElement>(withSelf = true)
        if (element == null || !canHaveJvmName(frameName, element, position.line)) return@runDumbAnalyze frameName
        functionsInFrameName(element, position.line).mapNotNull { symbol(it) }.fold(frameName) { name, function -> replaceJvmName(name, function) }
    }
}

/** A fast check without resolve. Most frames need no analysis. */
private fun canHaveJvmName(frameName: String, element: KtElement, line: Int): Boolean {
    if (POSSIBLE_SUFFIX_REGEX.containsMatchIn(frameName)) return true
    val functions = functionsInFrameName(element, line)
    if (functions.any { it.hasJvmNameAnnotation() || (it as? KtPropertyAccessor)?.property?.hasJvmNameAnnotation() == true }) return true
    val lambdaOwnerName = LAMBDA_FRAME_REGEX.matchEntire(frameName)?.groupValues?.get(1) ?: return false
    return functions.filterIsInstance<KtFunctionLiteral>().none { it.calleeText() == lambdaOwnerName }
}

private fun KtElement.hasJvmNameAnnotation(): Boolean =
    this is KtAnnotated && annotationEntries.any { it.shortName == JvmStandardClassIds.Annotations.JvmName.shortClassName }

private fun KtFunctionLiteral.calleeText(): String? =
    (KtPsiUtil.getParentCallIfPresent(this) as? KtCallExpression)?.calleeExpression?.text?.removeSurrounding("`")

/**
 * Returns the functions and the lambdas around [element].
 * The [element] is the first element of the [line], so a lambda on the [line] can be around the code of the frame too.
 */
private fun functionsInFrameName(element: KtElement, line: Int): Sequence<KtElement> =
    (element.parentsOfType<KtElement>(withSelf = true) + getLambdasAtLine(element.containingKtFile, line))
        .filter { it is KtNamedFunction || it is KtPropertyAccessor || it is KtFunctionLiteral }

/** Returns the function that [element] declares, or the function that takes the lambda [element] as an argument. */
context(session: KaSession)
private fun symbol(element: KtElement): KaFunctionSymbol? = when (element) {
    is KtNamedFunction -> element.symbol as? KaFunctionSymbol
    is KtPropertyAccessor -> element.symbol
    is KtFunctionLiteral -> getFunctionSymbol(element)
    else -> null
}

context(session: KaSession)
private fun replaceJvmName(frameName: String, function: KaFunctionSymbol): String {
    val sourceName = when (function) {
        is KaNamedFunctionSymbol -> function.name.asString()
        is KaPropertyAccessorSymbol -> getAccessorNameWithoutJvmName(function)
        else -> null
    } ?: return frameName
    val jvmName = function.annotations.jvmName()
    return when {
        jvmName != null -> replaceName(frameName, jvmName, suffix = "", sourceName)
        hasInlineClassInSignature(function) -> replaceName(frameName, sourceName, SUFFIX, sourceName)
        else -> frameName
    }
}

/** The compiler adds the suffix for the parameters and the receivers. For a member of a class, it also adds the suffix for the return type. */
context(session: KaSession)
private fun hasInlineClassInSignature(function: KaFunctionSymbol): Boolean =
    containsInlineClassInParameters(function) || isInsideInlineClass(function) || isInlineClassType(function.returnType)

private fun replaceName(frameName: String, jvmName: String, suffix: String, sourceName: String): String {
    val nameSuffix = if (suffix.isEmpty()) "" else "-$suffix"
    val outerNameSuffix = if (suffix.isEmpty()) "" else "_$suffix"
    return frameName
        .replace(Regex("$NAME_START${Regex.escape(jvmName)}$nameSuffix$NAME_END")) { sourceName }
        .replace(Regex("$NAME_START${Regex.escape(jvmName.replace('-', '_'))}$outerNameSuffix$OUTER_NAME_END")) { sourceName }
}

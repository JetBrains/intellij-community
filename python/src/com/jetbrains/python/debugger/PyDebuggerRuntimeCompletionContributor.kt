// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.util.ParenthesesInsertHandler
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.util.awaitWithCheckCanceled
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.TokenSet
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.xdebugger.XDebugSession
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.console.pydev.IToken
import com.jetbrains.python.console.pydev.PyCodeCompletionImages
import com.jetbrains.python.console.pydev.PydevCompletionVariant
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Completes an expression of the debugger, such as one in the Evaluate Expression dialog, with runtime names.
 * The suspended frame of the debugger gives them through [PyDebugProcessWithConsole.getCompletions].
 *
 * The contributor works only on a fragment that [bindProcess] marks.
 * In the LSP mode, the editors provider of [PyDebuggerFacade] marks the fragments of a debug process.
 * The contributor reads the text before the caret and the type of the token at the caret.
 * It uses no Python PSI element.
 * It completes no name in a string or in a comment.
 *
 * The debugger evaluates the qualifier to find its names, so a property of the qualifier runs in the debuggee.
 * The contributor sends only a qualifier of plain names, such as `a.b.`.
 * A qualifier with a call or a subscription gets no runtime names.
 */
internal class PyDebuggerRuntimeCompletionContributor : CompletionContributor(), DumbAware {
  override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
    if (parameters.completionType != CompletionType.BASIC) return
    val binding = parameters.originalFile.getUserData(BINDING_KEY) ?: return
    val session = binding.session.get() ?: return
    val process = binding.process.get() ?: return
    if (session.isStopped || !session.isSuspended) return
    if (parameters.position.node.elementType in TEXT_TOKENS) return
    val chain = NameChain.before(parameters.editor.document.immutableCharSequence, parameters.offset) ?: return

    val variants = runtimeCompletions(process, chain.runtimePrefix)
    val names = HashSet<String>()
    val matching = result.withPrefixMatcher(chain.name)
    for (variant in variants) {
      val name = variant.name
      if (name.isNullOrEmpty() || !names.add(name)) continue
      matching.addElement(lookupElement(name, variant))
    }
  }

  private fun runtimeCompletions(process: PyDebugProcessWithConsole, prefix: String): List<PydevCompletionVariant> =
    try {
      CompletableFuture.supplyAsync({ process.getCompletions(prefix) }, AppExecutorUtil.getAppExecutorService())
        .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .awaitWithCheckCanceled()
        .filterNotNull()
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.debug(e) { "The debugger did not complete '$prefix'" }
      emptyList()
    }

  private fun lookupElement(name: String, variant: PydevCompletionVariant): LookupElement {
    val args = variant.args.orEmpty()
    var builder = LookupElementBuilder.create(name).withIcon(PyCodeCompletionImages.getImageForType(variant.type))
    if (args.isNotBlank()) {
      builder = builder.withTailText(args)
    }
    if (variant.type == IToken.TYPE_FUNCTION || args.endsWith(")")) {
      builder = builder.withInsertHandler(ParenthesesInsertHandler.WITH_PARAMETERS)
    }
    return builder
  }

  /**
   * The name chain that ends at the caret, such as `a.b.na`.
   * [qualifier] is `a.b`, or null for a chain without a dot, and [name] is `na`, the part that the user types.
   */
  internal class NameChain private constructor(val qualifier: String?, val name: String) {
    /** The text that the debugger completes: the qualifier and its dot, or an empty text for a name of the frame. */
    val runtimePrefix: String get() = qualifier?.let { "$it." } ?: ""

    companion object {
      /** Returns the name chain that ends at [offset] in [text], or null when the text before [offset] is not a chain of plain names. */
      fun before(text: CharSequence, offset: Int): NameChain? {
        var start = offset
        while (start > 0 && (isNamePart(text[start - 1]) || text[start - 1] == '.')) start--
        val parts = text.subSequence(start, offset).split('.')
        val name = parts.last()
        if (name.isNotEmpty() && !isName(name)) return null
        val qualifierParts = parts.dropLast(1)
        if (!qualifierParts.all(::isName)) return null
        return NameChain(qualifierParts.takeIf { it.isNotEmpty() }?.joinToString("."), name)
      }

      private fun isName(text: String): Boolean = text.isNotEmpty() && (text[0].isLetter() || text[0] == '_')

      private fun isNamePart(c: Char): Boolean = c.isLetterOrDigit() || c == '_'
    }
  }

  companion object {
    private val LOG = logger<PyDebuggerRuntimeCompletionContributor>()
    private const val TIMEOUT_MS = 3_000L
    private val BINDING_KEY: Key<Binding> = Key.create("PyDebuggerRuntimeCompletionContributor.binding")
    private val TEXT_TOKENS: TokenSet =
      TokenSet.orSet(PyTokenTypes.STRING_NODES, PyTokenTypes.FSTRING_TEXT_TOKENS, TokenSet.create(PyTokenTypes.END_OF_LINE_COMMENT))

    /**
     * Lets [process] complete [fragment] at runtime while [session] is suspended.
     * The fragment keeps only weak references to [session] and [process].
     */
    fun bindProcess(fragment: PsiFile, session: XDebugSession, process: PyDebugProcessWithConsole) {
      fragment.putUserData(BINDING_KEY, Binding(WeakReference(session), WeakReference(process)))
    }
  }

  private class Binding(val session: WeakReference<XDebugSession>, val process: WeakReference<PyDebugProcessWithConsole>)
}

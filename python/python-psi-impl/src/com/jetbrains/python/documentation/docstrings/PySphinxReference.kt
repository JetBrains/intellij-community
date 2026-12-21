// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation.docstrings

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.ast.docstring.SphinxMarkup
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.psi.PsiReferenceEx
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyQualifiedNameOwner
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.impl.ResolveResultList
import com.jetbrains.python.psi.impl.references.PyQualifiedNameTextReferenceBase
import com.jetbrains.python.psi.resolve.PyResolveUtil
import com.jetbrains.python.psi.resolve.QualifiedNameFinder
import com.jetbrains.python.psi.resolve.RatedResolveResult
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/**
 * A reference to a Python object referenced from a Sphinx Python-domain cross-reference role
 * (e.g. `` :py:class:`socket.socket` `` or `` :meth:`~queue.Queue.get` ``) or a Python-domain directive
 * signature (e.g. `.. py:class:: Foo`).
 *
 * Found inside a docstring or a line comment. One reference is created per dotted component of the target so that
 * renaming any symbol in the path (module, class or member) updates the markup, mirroring [DocStringTypeReference].
 *
 * @see <a href="https://www.sphinx-doc.org/en/master/usage/domains/python.html#cross-referencing-python-objects">Cross-referencing Python objects</a>
 * @see <a href="https://www.sphinx-doc.org/en/master/usage/domains/python.html#python-signatures">Python signatures</a>
 * @see SphinxReferences
 */
internal class PySphinxReference(
  element: PsiElement,
  rangeInElement: TextRange,
  prefixRange: TextRange,
  private val qualifiedName: QualifiedName,
  private val soft: Boolean,
) : PyQualifiedNameTextReferenceBase<PsiElement>(element, rangeInElement, prefixRange), PsiReferenceEx {

  /**
   * The reference to the first component of a dotted target, or `null` when the target has one component.
   * A dotted target whose head does not resolve comes from another project, so it must not produce a warning.
   */
  internal var head: PySphinxReference? = null

  private data class ResolveCacheElement(
    override val anchor: PsiElement,
    val qualifiedName: QualifiedName,
  ) : TaintTrackingCache.Anchored

  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    val host = element
    val file = host.containingFile ?: return ResolveResult.EMPTY_ARRAY
    val context = TypeEvalContext.codeAnalysis(host.project, file)
    return context.cacheReturn(RESOLVE_CACHE_KEY, ResolveCacheElement(host, qualifiedName), ResolveResult.EMPTY_ARRAY) {
      resolveInner(context)
    }
  }

  private fun resolveInner(context: TypeEvalContext): Array<ResolveResult> {
    val host = element

    val resolved = LinkedHashSet<PsiElement>()
    val scopeOwner = ScopeUtil.getScopeOwner(host)
    if (scopeOwner != null) {
      resolved.addAll(PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, scopeOwner, context))
    }
    if (resolved.isEmpty()) {
      PyResolveUtil.resolveFullyQualifiedName(qualifiedName, host, context)?.let { resolved.add(it) }
    }

    if (resolved.isEmpty()) return ResolveResult.EMPTY_ARRAY
    val results = ResolveResultList()
    for (target in resolved) {
      results.poke(target, RatedResolveResult.RATE_NORMAL)
    }
    return results.toArray(ResolveResult.EMPTY_ARRAY)
  }

  override fun isSoft(): Boolean = soft

  /**
   * Returns the path through which [target] is imported. A class that `pkg/_impl.py` defines and `pkg/__init__.py`
   * re-exports gets `pkg.Foo`, not `pkg._impl.Foo`. A class member keeps its path inside the top-level declaration.
   */
  override fun computeQualifiedName(target: PsiElement): QualifiedName? {
    if (target is PyFile) return QualifiedNameFinder.findCanonicalImportPath(target, element)
    if (target !is PyQualifiedNameOwner) return null
    val path = ArrayDeque<String>()
    var declaration: PyQualifiedNameOwner = target
    while (true) {
      val declarationName = declaration.name ?: return null
      path.addFirst(declarationName)
      val owner = ScopeUtil.getScopeOwner(declaration)
      if (owner is PyFile) break
      // A local of a function has no import path.
      if (owner !is PyClass) return null
      declaration = owner
    }
    val modulePath = QualifiedNameFinder.findCanonicalImportPath(declaration, element) ?: return null
    return modulePath.append(QualifiedName.fromComponents(path))
  }

  override fun getUnresolvedHighlightSeverity(context: TypeEvalContext?): HighlightSeverity? {
    if (soft) return null
    // Sphinx resolves a dotted target through its own inventory, which can hold objects this project does not see.
    // Warn only when the head of the path resolves, as PyCharm does for a qualified expression.
    val head = this.head ?: return HighlightSeverity.WARNING
    return if (head.multiResolve(false).isEmpty()) null else HighlightSeverity.WARNING
  }

  // The bundle template marks the name with backticks. `problemMessage` turns them into the quotes that the
  // Problems view shows, which `PyPsiBundle.message` would leave in place.
  override fun getUnresolvedDescription(): String =
    PyPsiBundle.problemMessage("INSP.unresolved.refs.unresolved.reference", value).description

  override fun getVariants(): Array<Any> = emptyArray()

  companion object {
    private val RESOLVE_CACHE_KEY = TaintTrackingCache.CacheKey.scoped<Array<ResolveResult>>(
      "sphinxReferenceResolve", TaintTrackingCache.ElementRetention.STRONG,
    )
  }
}

/**
 * Recognizes Sphinx markup inside docstrings and line comments. Turns a Python-domain target into a
 * [PySphinxReference]. [SphinxMarkup] reports the markup ranges that natural-language analysis must skip.
 * See the [Python domain documentation](https://www.sphinx-doc.org/en/master/usage/domains/python.html).
 */
@ApiStatus.Internal
object SphinxReferences {
  /** Inline cross-referencing roles of the Python domain, with or without the explicit `py:` domain prefix. */
  private const val ROLE_NAMES = "mod|func|class|meth|attr|data|const|exc|obj|type|deco"

  /** Object-describing directives of the Python domain. */
  private const val DIRECTIVE_NAMES =
    "module|currentmodule|function|decorator|decoratormethod|class|exception|attribute|data|method|staticmethod|classmethod|property|type"

  private val ROLE_PATTERN = Regex(":(?:py:)?(?:$ROLE_NAMES):`([^`\\n]+)`")

  private val DIRECTIVE_PATTERN = Regex("(?m)^[ \\t]*\\.\\.[ \\t]+(?:py:)?(?:$DIRECTIVE_NAMES)::[ \\t]+(\\S+)")

  /** Matches just the role marker (e.g. `:py:class:`) that precedes the backtick-quoted target. */
  private val ROLE_TAG_PATTERN = Regex(":(?:py:)?(?:$ROLE_NAMES):(?=`)")

  /** Matches just the directive marker (e.g. `.. py:class::`), without the leading indentation. */
  private val DIRECTIVE_TAG_PATTERN = Regex("(?m)^[ \\t]*(\\.\\.[ \\t]+(?:py:)?(?:$DIRECTIVE_NAMES)::)")

  /**
   * Returns the element-relative ranges of the Sphinx role and directive *markers* (e.g. `:py:class:`,
   * `.. py:class::`), without the referenced target, so they can be highlighted like a docstring field tag
   * (`:param:`, `:return:`).
   */
  fun findTagRanges(host: PyStringLiteralExpression): List<TextRange> =
    if (isInInjectedFragment(host)) emptyList()
    else SphinxMarkup.mapValueRanges(host) { text, offset -> tagRangesIn(text, offset) }

  /** Returns the comment-relative ranges of the Sphinx role markers. A comment holds no directive. */
  fun findTagRanges(comment: PsiComment): List<TextRange> =
    if (isInInjectedFragment(comment)) emptyList()
    else ROLE_TAG_PATTERN.findAll(comment.text).map { it.toTextRange(0) }.toList()

  private fun tagRangesIn(text: String, offset: Int): List<TextRange> {
    val result = ArrayList<TextRange>()
    for (m in ROLE_TAG_PATTERN.findAll(text)) {
      result.add(m.toTextRange(offset))
    }
    for (m in DIRECTIVE_TAG_PATTERN.findAll(text)) {
      val group = m.groups[1] ?: continue
      result.add(TextRange(group.range.first + offset, group.range.last + 1 + offset))
    }
    return result
  }

  /** A target name resolved relative to the host text, paired with its start offset. */
  private class Target(val name: String, val start: Int, val soft: Boolean)

  /** Builds references for every Sphinx Python-domain target found in the given docstring expression. */
  fun findReferences(host: PyStringLiteralExpression): List<PsiReference> =
    if (isInInjectedFragment(host)) emptyList()
    else SphinxMarkup.mapValueRanges(host) { text, offset -> collectReferences(host, offset, text) }

  /** Builds references for every Sphinx Python-domain target found in the given line comment. */
  fun findReferences(comment: PsiComment): List<PsiReference> =
    if (isInInjectedFragment(comment)) emptyList() else collectReferences(comment, 0, comment.text)

  /**
   * Sphinx reads no markup in an injected fragment, such as the body of a `.. code-block:: python` directive, because
   * it renders the fragment as literal code. The host docstring skips the same range in
   * [SphinxMarkup.mapValueRanges]. So a docstring or a comment of the fragment gets no reference and no tag highlighting.
   */
  private fun isInInjectedFragment(element: PsiElement): Boolean =
    InjectedLanguageManager.getInstance(element.project).isInjectedFragment(element.containingFile)

  private fun collectReferences(host: PsiElement, offset: Int, text: String): List<PsiReference> {
    val roleTargets = ROLE_PATTERN.findAll(text).mapNotNull { m ->
      m.groups[1]?.let { parseRoleTarget(it.value, it.range.first) }
    }
    // A directive signature gets a soft reference: navigate when possible, never warn. Sphinx qualifies the name by
    // the context, which this reference does not track. That context is the `.. py:currentmodule::` directive and an
    // enclosing directive, so `close` under `.. py:class:: Socket` means `Socket.close`. A signature can also
    // document an object that has no Python source, such as a member of a C extension.
    val signatureTargets = if (host is PsiComment) emptySequence()
    else DIRECTIVE_PATTERN.findAll(text).mapNotNull { m ->
      m.groups[1]?.let { parseSignatureTarget(it.value, it.range.first) }
    }

    val result = ArrayList<PsiReference>()
    for (target in roleTargets + signatureTargets) {
      result.addAll(buildComponentReferences(host, offset, target))
    }
    return result
  }

  private fun MatchResult.toTextRange(offset: Int): TextRange = TextRange(range.first + offset, range.last + 1 + offset)

  /** Extracts the dotted target from the content of a role, honoring `~`, `!`, `.` and the `text <target>` form. */
  private fun parseRoleTarget(content: String, contentStart: Int): Target? {
    var value = content
    var start = contentStart

    // Explicit title: `text <target>` -> reference only the target.
    val lt = value.lastIndexOf('<')
    if (lt >= 0 && value.endsWith(">")) {
      start += lt + 1
      value = value.substring(lt + 1, value.length - 1)
    }

    if (value.startsWith("!")) return null  // suppressed reference

    var isSoft = false
    if (value.startsWith("~")) {
      value = value.substring(1); start += 1
    }
    if (value.startsWith(".")) {
      // Leading dot triggers Sphinx suffix lookup; resolution is best-effort, so do not warn.
      value = value.substring(1); start += 1; isSoft = true
    }
    if (value.endsWith("()")) {
      value = value.substring(0, value.length - 2)
    }
    if (value.isEmpty()) return null
    return Target(value, start, isSoft)
  }

  /** Extracts the dotted name from a directive signature, dropping any parameter or type-parameter list. */
  private fun parseSignatureTarget(signature: String, signatureStart: Int): Target? {
    val end = signature.indexOfFirst { it == '(' || it == '[' }
    val name = if (end >= 0) signature.substring(0, end) else signature
    if (name.isEmpty()) return null
    return Target(name, signatureStart, soft = true)
  }

  private fun buildComponentReferences(host: PsiElement, offset: Int, target: Target): List<PsiReference> {
    val parts = target.name.split('.')
    val names = ArrayList<String>(parts.size)
    val references = ArrayList<PySphinxReference>(parts.size)
    var pos = target.start
    for (part in parts) {
      val start = pos
      pos += part.length + 1  // skip the '.' separator
      if (part.isEmpty() || !PyNames.isIdentifier(part)) return emptyList()
      names.add(part)
      val range = TextRange(start + offset, start + part.length + offset)
      val prefixRange = TextRange(target.start + offset, start + part.length + offset)
      references.add(PySphinxReference(host, range, prefixRange, QualifiedName.fromComponents(names.toList()), target.soft))
    }
    if (references.size > 1) {
      val head = references[0]
      references.forEach { it.head = head }
    }
    return references
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.SuppressionUtil
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStatementList
import org.jetbrains.annotations.ApiStatus
import java.util.regex.Pattern

/**
 * Shared helpers for Python `# noinspection <id>` suppression comments.
 *
 * Used by [PyInspectionsSuppressor] (whole-inspection ids such as `PyMethodOverriding` and their kebab-case
 * aliases such as `method-overriding`) and by [PyTypeCheckerProblemReporter] (the granular
 * [PyTypeCheckerSuppressionCode] ids), so the scope-scanning stays in one place. [toSuppressionCode] is also
 * reused by the `# type: ignore` suppressor to recognize the same kebab aliases inside brackets.
 */
@ApiStatus.Internal
object PySuppressionUtil {
  private val SUPPRESS_PATTERN: Pattern = Pattern.compile(SuppressionUtil.COMMON_SUPPRESS_REGEXP)

  /**
   * `PyTypeChecker` is excluded from the blanket alias mechanism: it fully manages its own granular suppression
   * codes ([PyTypeCheckerSuppressionCode]), so it gets no auto-derived `type-checker` alias and keeps the legacy
   * `PyTypeChecker` id as its catch-all.
   */
  private const val PY_TYPE_CHECKER_INSPECTION_ID = "PyTypeChecker"

  private val SCOPE_CLASSES: List<Class<out PyElement>> = listOf(PyStatement::class.java, PyFunction::class.java, PyClass::class.java)

  /**
   * Returns `true` if [element] is covered by a `# noinspection <suppressId>` comment placed above its
   * enclosing statement, function, or class. For a statement list, a comment above its first statement also counts.
   */
  fun isSuppressed(element: PsiElement, suppressId: String): Boolean =
    findSuppressionComments(element, suppressId).any()

  /**
   * Returns `true` if [comment] is one of the `# noinspection <suppressId>` comments that cover [place].
   * [isSuppressed] and this function find the comments in the same way.
   */
  fun isSuppressionFor(comment: PsiElement, place: PsiElement, suppressId: String): Boolean =
    comment in findSuppressionComments(place, suppressId)

  /**
   * `true` for inspections that fully manage their own suppression UI (currently only `PyTypeChecker`, via
   * [PyTypeCheckerSuppressableProblemGroup]). [PyInspectionsSuppressor] offers no blanket suppress actions for
   * them, leaving the per-problem `SuppressableProblemGroup` as the sole source.
   */
  fun isCustomManaged(toolId: String): Boolean = toolId == PY_TYPE_CHECKER_INSPECTION_ID

  /**
   * Maps a legacy inspection id to its industry-standard kebab-case suppression alias by dropping the `Py`
   * product prefix and converting CamelCase to `kebab-case` (e.g. `PyMethodOverriding` -> `method-overriding`,
   * `PyUnresolvedReferences` -> `unresolved-references`).
   *
   * Returns `null` for ids that are not `Py`-prefixed inspection ids (e.g. platform inspections that also run
   * on Python files), which keep their original id only, and for [PY_TYPE_CHECKER_INSPECTION_ID].
   */
  fun toSuppressionCode(toolId: String): String? {
    if (toolId == PY_TYPE_CHECKER_INSPECTION_ID) return null
    if (toolId.length < 3 || !toolId.startsWith("Py") || !toolId[2].isUpperCase()) return null
    return toolId.substring(2)
      .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1-$2")
      .replace(Regex("([a-z0-9])([A-Z])"), "$1-$2")
      .lowercase()
  }

  private fun findSuppressionComments(element: PsiElement, suppressId: String): Sequence<PsiComment> = sequence {
    if (element is PyStatementList) {
      val firstStatement = element.statements.firstOrNull()
      if (firstStatement != null) {
        findSuppressionComment(firstStatement, suppressId)?.let { yield(it) }
      }
    }
    for (scopeClass in SCOPE_CLASSES) {
      val scope = PsiTreeUtil.getParentOfType(element, scopeClass, false) ?: continue
      findSuppressionComment(scope, suppressId)?.let { yield(it) }
    }
  }

  /**
   * Finds the comment in the run of comments directly before [scope]. For the first statement of a block, this run can
   * start before the parent, because a comment after the colon of the block header is not in the [PyStatementList].
   * The search stays in the file.
   */
  private fun findSuppressionComment(scope: PyElement, suppressId: String): PsiComment? {
    var prevSibling: PsiElement? = scope.prevSibling ?: scope.parent?.takeIf { it !is PsiFile }?.prevSibling
    while (prevSibling is PsiComment || prevSibling is PsiWhiteSpace) {
      if (prevSibling is PsiComment && isSuppressedInComment(prevSibling.text.substring(1).trim(), suppressId)) {
        return prevSibling
      }
      prevSibling = prevSibling.prevSibling
    }
    return null
  }

  private fun isSuppressedInComment(commentText: String, suppressId: String): Boolean {
    val m = SUPPRESS_PATTERN.matcher(commentText)
    return m.matches() && SuppressionUtil.isInspectionToolIdMentioned(m.group(1), suppressId)
  }
}

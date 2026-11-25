// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyNamespacePackageUtil")

package com.jetbrains.python.psi.resolve

import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.lexer.PythonLexer
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyUtil
import org.jetbrains.annotations.ApiStatus
import java.util.regex.Pattern


@ApiStatus.Internal
fun isNamespacePackage(element: PsiElement): Boolean {
  if (element !is PsiDirectory) return false
  val initFile = PyUtil.turnDirIntoInit(element) as? PsiFile ?: return !LanguageLevel.forElement(element).isPython2
  return CachedValuesManager.getCachedValue(initFile) {
    CachedValueProvider.Result.create(declaresNamespacePackage(initFile.text), initFile)
  }
}

private fun declaresNamespacePackage(initFileText: String): Boolean {
  PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.NAMESPACE_PACKAGE_SCANS)
  val lexer = PythonLexer()
  lexer.start(initFileText)
  while (lexer.tokenType in TOKENS_TO_SKIP) {
    lexer.advance()
  }

  val codeStart = initFileText.substring(lexer.tokenStart)
  var nextPattern: Pattern? = null
  for (line in codeStart.lineSequence()) {
    val trimmed = line.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
    else if (nextPattern != null) return nextPattern.matcher(trimmed).matches()
    else if (ONE_LINE_NAMESPACE_DECLARATIONS.any { it.matcher(trimmed).matches() }) return true
    else {
      val matched = TWO_LINE_NAMESPACE_DECLARATIONS.find { it[0].matcher(trimmed).matches() }
      nextPattern = matched?.get(1) ?: return false
    }
  }
  return false
}

@ApiStatus.Internal
fun isInNamespacePackage(element: PsiElement): Boolean {
  val myFile = element.containingFile ?: return false
  val parentDirectory = myFile.containingDirectory
  if (parentDirectory.virtualFile in PyUtil.getSourceRoots(element)) return false
  return parentDirectory != null && isNamespacePackage(parentDirectory)
}

private val TOKENS_TO_SKIP = TokenSet.create(PyTokenTypes.DOCSTRING,
                                             PyTokenTypes.END_OF_LINE_COMMENT,
                                             PyTokenTypes.LINE_BREAK,
                                             PyTokenTypes.SPACE,
                                             PyTokenTypes.TRY_KEYWORD,
                                             PyTokenTypes.COLON)

private val TWO_LINE_NAMESPACE_DECLARATIONS = listOf(
  patterns("^from pkgutil import extend_path.*", "^__path__[ ]?=[ ]?extend_path\\(__path__,[ ]?__name__\\).*"),
  patterns("^import pkgutil.*", "^__path__[ ]?=[ ]?pkgutil\\.extend_path\\(__path__,[ ]?__name__\\).*"),
  patterns("^from pkg_resources import declare_namespace.*", "^declare_namespace\\(__name__\\).*"),
  patterns("^import pkg_resources.*", "^pkg_resources.declare_namespace\\(__name__\\).*")
)

private val ONE_LINE_NAMESPACE_DECLARATIONS = patterns(
  "^__path__[ ]?=[ ]?__import__\\(['\"]pkgutil['\"]\\).extend_path\\(__path__, __name__\\).*",
  "^__import__\\(['\"]pkg_resources['\"]\\).declare_namespace\\(__name__\\).*"
)

private fun patterns(vararg patterns: String) = patterns.map { it.toPattern() }
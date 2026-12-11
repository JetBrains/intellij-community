// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.setupPy

import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner
import com.jetbrains.python.packaging.PyPackageUtil
import com.jetbrains.python.packaging.PyRequirement
import com.intellij.python.requirements.parser.PyRequirementParser
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyDictLiteralExpression
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyRecursiveElementVisitor
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object SetupPyHelpers {
  const val SETUP_PY: String = "setup.py"
  const val REQUIRES: String = "requires"
  const val INSTALL_REQUIRES: String = "install_requires"
  private const val DEPENDENCY_LINKS: String = "dependency_links"
  private val SETUP_PY_REQUIRES_KWARGS_NAMES: Array<String> = arrayOf(REQUIRES, INSTALL_REQUIRES, "setup_requires", "tests_require")

  @JvmStatic
  fun parseSetupPy(file: PyFile): List<PyRequirement>? {
    val setupCall = findSetupCall(file) ?: return null

    val requirementsFromRequires = getSetupPyRequiresFromArguments(setupCall, *SETUP_PY_REQUIRES_KWARGS_NAMES)
    val requirementsFromLinks = getSetupPyRequiresFromArguments(setupCall, DEPENDENCY_LINKS)
    val extra = findSetupPyExtrasRequire(file)?.flatMap { it.value } ?: emptyList()

    return (requirementsFromRequires + requirementsFromLinks + extra).distinctBy { it.name }
  }

  @JvmStatic
  fun findSetupPyExtrasRequire(pyFile: PyFile): Map<String, List<PyRequirement>>? {
    val setupCall = findSetupCall(pyFile) ?: return null

    val extrasRequire = resolveValue(setupCall.getKeywordArgument("extras_require")) as? PyDictLiteralExpression
                        ?: return null

    return extrasRequire.getElements().mapNotNull { extraRequires ->
      getExtraRequires(extraRequires.key, extraRequires.value)
    }.toMap()
  }

  /**
   * @param expression expression to resolve
   * @return `expression` if it is not a reference or element that is found by following assignment chain.
   * *Note: if result is [PyExpression] then parentheses around will be flattened.*
   */
  @JvmStatic
  fun resolveValue(expression: PyExpression?): PsiElement? {
    val elementToAnalyze: PsiElement? = PyPsiUtils.flattenParens(expression)

    if (elementToAnalyze !is PyReferenceExpression) {
      return elementToAnalyze
    }

    val context = TypeEvalContext.deepCodeInsight(elementToAnalyze.getProject())
    val resolveContext = PyResolveContext.defaultContext(context)

    val resolvedElements = elementToAnalyze.multiFollowAssignmentsChain(resolveContext)
    val foundElement = resolvedElements.firstNotNullOfOrNull {
      it.element
    } ?: return null

    return if (foundElement is PyExpression)
      PyPsiUtils.flattenParens(foundElement)
    else
      foundElement
  }

  private fun resolveRequiresValue(expression: PyExpression?): List<String>? {
    val elementToAnalyze = resolveValue(expression)

    if (elementToAnalyze is PyStringLiteralExpression) {
      return listOf(elementToAnalyze.getStringValue())
    }
    if (elementToAnalyze !is PyListLiteralExpression && elementToAnalyze !is PyTupleExpression) {
      return null
    }

    return elementToAnalyze.getElements().mapNotNull {
      val literalExpression = resolveValue(it) as? PyStringLiteralExpression ?: return@mapNotNull null
      literalExpression.stringValue
    }
  }


  private fun getSetupPyRequiresFromArguments(setupCall: PyCallExpression, vararg argumentNames: String): List<PyRequirement> {
    val requirements = argumentNames.mapNotNull {
      val keywordArgument = setupCall.getKeywordArgument(it) ?: return@mapNotNull null
      resolveRequiresValue(keywordArgument)
    }.flatten()

    val parsed = requirements.mapNotNull {
      PyRequirementParser.fromLine(it)
    }

    return parsed
  }

  private fun getExtraRequires(extra: PyExpression, requires: PyExpression?): Pair<String, List<PyRequirement>>? {
    if (extra !is PyStringLiteralExpression)
      return null
    val requiresValues = resolveRequiresValue(requires) ?: return null

    val extra = extra.getStringValue()
    val pyRequirements = requiresValues.mapNotNull { PyRequirementParser.fromLine(it) }
    return extra to pyRequirements
  }

  @JvmStatic
  @RequiresReadLock
  fun findSetupCall(pyProject: PyProject): PyCallExpression? {
    val pyFile = PyPackageUtil.findSetupPy(pyProject) as? PyFile ?: return null
    return findSetupCall(pyFile)
  }

  @JvmStatic
  fun findSetupCall(file: PyFile): PyCallExpression? {
    val result = Ref<PyCallExpression?>(null)
    file.acceptChildren(object : PyRecursiveElementVisitor() {
      override fun visitPyCallExpression(node: PyCallExpression) {
        val callee = node.callee
        val name = PyUtil.getReadableRepr(callee, true)
        if ("setup" == name) {
          result.set(node)
        }
      }

      override fun visitPyElement(node: PyElement) {
        if (node !is ScopeOwner) {
          super.visitPyElement(node)
        }
      }
    })
    return result.get()
  }
}

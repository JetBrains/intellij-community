// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyAugAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyDelStatement
import com.jetbrains.python.psi.PyElementGenerator
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/** Reports `sys.modules` and `globals()` lookups whose result depends on whether a `lazy` import (PEP 810) is reified yet. */
@ApiStatus.Internal
class PyLazyImportIntrospectionInspection : PyInspection() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor =
    Visitor(holder, PyInspectionVisitor.getContext(session))

  private class Visitor(holder: ProblemsHolder, context: TypeEvalContext) : PyInspectionVisitor(holder, context) {
    override fun visitPyBinaryExpression(node: PyBinaryExpression) {
      // `not in` starts with NOT_KEYWORD, the only binary operator that does.
      val operator = node.operator
      if (operator != PyTokenTypes.IN_KEYWORD && operator != PyTokenTypes.NOT_KEYWORD) return
      val container = node.rightExpression ?: return
      checkSysModulesKey(container, node.leftExpression, node)
    }

    override fun visitPySubscriptionExpression(node: PySubscriptionExpression) {
      val operand = node.operand
      val write = writingStatement(node)
      // Putting a stub into `sys.modules` before the first use is fine; `del` still raises `KeyError` while unloaded.
      if (write !is PyAssignmentStatement) {
        checkSysModulesKey(operand, node.indexExpression, node)
      }
      if (isGlobalsCall(operand) && write == null) {
        checkGlobalsKey(node, node.indexExpression)
      }
    }

    override fun visitPyCallExpression(node: PyCallExpression) {
      val callee = node.callee as? PyReferenceExpression ?: return
      if (callee.referencedName != "get") return
      val qualifier = callee.qualifier ?: return
      val key = node.arguments.firstOrNull()
      checkSysModulesKey(qualifier, key, node)
      if (isGlobalsCall(qualifier)) {
        checkGlobalsKey(node, key)
      }
    }

    private fun checkSysModulesKey(container: PyExpression, key: PyExpression?, lookup: PyExpression) {
      if ((container as? PyReferenceExpression)?.referencedName != "modules") return
      val moduleName = (key as? PyStringLiteralExpression)?.stringValue ?: return
      val analysis = analysisOf(lookup) ?: return
      val moduleQName = QualifiedName.fromDottedString(moduleName)
      if (moduleQName !in analysis.lazyElementsByModule || !isSysModules(container)) return
      if (analysis.isModuleLoadedAt(moduleQName, lookup)) return
      registerProblem(key, PyPsiBundle.message("INSP.lazy.import.introspection.sys.modules", moduleName))
    }

    private fun checkGlobalsKey(access: PyExpression, key: PyExpression?) {
      val name = (key as? PyStringLiteralExpression)?.stringValue ?: return
      val analysis = analysisOf(access) ?: return
      val element = analysis.lazyElementsByName[name] ?: return
      if (analysis.hasNoLazyProxyAt(element, access)) return
      val message = PyPsiBundle.message("INSP.lazy.import.introspection.globals", name)
      if (canReplaceWithDirectReference(access, element, name)) {
        registerProblem(access, message, ReplaceWithNameQuickFix(name))
      }
      else {
        registerProblem(access, message)
      }
    }

    private fun analysisOf(anchor: PsiElement): PyLazyImports? {
      val file = anchor.containingFile as? PyFile ?: return null
      if (!supportsLazyImports(file)) return null
      return PyLazyImports.of(file, myTypeEvalContext).takeIf { it.lazyElementsByName.isNotEmpty() }
    }

    /**
     * Only `globals()["x"]`: `globals().get("x")` gives `None` for a missing key where `x` raises `NameError`. The name must
     * be bound unconditionally at the module level and not shadowed where the lookup is.
     */
    private fun canReplaceWithDirectReference(access: PyExpression, element: PyImportElement, name: String): Boolean {
      return access is PySubscriptionExpression &&
             element.containingImportStatement.parent is PyFile &&
             isModuleLevelBinding(access, name)
    }

    private fun isSysModules(expression: PyReferenceExpression): Boolean {
      val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)
      val target = expression.getReference(resolveContext).resolve() as? PyTargetExpression ?: return false
      return target.qualifiedName == "sys.modules"
    }

    private fun isGlobalsCall(expression: PyExpression): Boolean {
      val call = expression as? PyCallExpression ?: return false
      if (call.arguments.isNotEmpty()) return false
      val callee = call.callee as? PyReferenceExpression ?: return false
      return callee.referencedName == "globals" && PyBuiltinCache.isInBuiltins(callee)
    }

    /** The assignment, augmented assignment or `del` that writes to [expression], if it is a target. */
    private fun writingStatement(expression: PyExpression): PyStatement? {
      var target: PsiElement = expression
      while (target.parent is PyTupleExpression || target.parent is PyParenthesizedExpression || target.parent is PyListLiteralExpression) {
        target = target.parent
      }
      return when (val parent = target.parent) {
        is PyAssignmentStatement -> parent.takeIf { it.assignedValue != target }
        is PyAugAssignmentStatement -> parent.takeIf { it.target == target }
        is PyDelStatement -> parent
        else -> null
      }
    }

    private fun isModuleLevelBinding(anchor: PsiElement, name: String): Boolean {
      return generateSequence(ScopeUtil.getScopeOwner(anchor)) { ScopeUtil.getScopeOwner(it) }
        .takeWhile { it !is PyFile }
        .none { ControlFlowCache.getScope(it).containsDeclaration(name) }
    }
  }

  private class ReplaceWithNameQuickFix(private val name: String) : PsiUpdateModCommandQuickFix() {
    override fun getName(): String = PyPsiBundle.message("QFIX.lazy.import.introspection.replace.with.name", name)

    override fun getFamilyName(): String = PyPsiBundle.message("QFIX.NAME.lazy.import.introspection.replace.with.name")

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
      val languageLevel = LanguageLevel.forElement(element)
      val replacement = PyElementGenerator.getInstance(project).createExpressionFromText(languageLevel, name)
      element.replace(replacement)
    }
  }
}

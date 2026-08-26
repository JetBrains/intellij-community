// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyGlobalStatement
import com.jetbrains.python.psi.PyNonlocalStatement
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.PyYieldExpression
import org.jetbrains.annotations.ApiStatus

/**
 * Tells a body-local function from other functions.
 *
 * A change in the body of a body-local function cannot change the analysis of code outside that function. The rules are
 * simple and conservative. When a rule is not sure, the function is not body-local. A body-local function is a topmost
 * function with these properties:
 * - It has a return type annotation, and each parameter has an annotation. The first parameter of a method is an
 *   exception. A function with a type comment is not body-local, because the type comment is in the body.
 * - It is not a dunder method. Its first parameter is `self` or `cls`, unless it is a static method.
 * - Its body has no static side effect. A static side effect changes the analysis of other code also when no code calls
 *   the function: a `global` or a `nonlocal` statement, a `yield`, a call of `warn`, or an assignment that declares an
 *   instance attribute. [PyUtil.isInstanceAttribute] finds the assignments to an attribute of the first parameter of a
 *   method, also of a static method. Such an assignment declares an attribute when `__init__` and `__new__` do not
 *   assign that name, or when it is in a class method.
 */
@ApiStatus.Internal
object PyBodyLocalFunctions {

  @JvmStatic
  fun isBodyLocal(function: PyFunction): Boolean {
    if (function.annotation == null || function.typeCommentAnnotation != null) return false
    if (PsiTreeUtil.getParentOfType(function, PyFunction::class.java) != null) return false
    if (!hasAnnotatedParameters(function)) return false
    return !hasStaticSideEffects(function)
  }

  private fun hasAnnotatedParameters(function: PyFunction): Boolean {
    val method = function.containingClass != null && !hasDecorator(function, PyNames.STATICMETHOD)
    return function.parameterList.parameters.withIndex().all { (index, parameter) ->
      val named = parameter.asNamed ?: return@all true
      named.annotation != null || method && index == 0
    }
  }

  private fun hasStaticSideEffects(function: PyFunction): Boolean {
    val containingClass = function.containingClass
    if (containingClass != null) {
      val name = function.name
      if (name == null || PyNames.isDunder(name)) return true
      if (!hasDecorator(function, PyNames.STATICMETHOD) && !hasSelfParameter(function)) return true
    }
    for (element in SyntaxTraverser.psiTraverser(function.statementList)) {
      when (element) {
        is PyGlobalStatement, is PyNonlocalStatement, is PyYieldExpression -> return true
        is PyCallExpression -> if ((element.callee as? PyReferenceExpression)?.referencedName == "warn") return true
        is PyTargetExpression -> if (containingClass != null && declaresAttribute(element, function, containingClass)) return true
      }
    }
    return false
  }

  private fun declaresAttribute(target: PyTargetExpression, function: PyFunction, containingClass: PyClass): Boolean {
    if (!PyUtil.isInstanceAttribute(target)) return false
    if (hasDecorator(function, PyNames.CLASSMETHOD)) return true
    val name = target.name ?: return false
    return !isAssignedInConstructor(containingClass, name)
  }

  /**
   * Reads the decorator names and not [PyFunction.getModifier], which can build a type evaluation context. The listener of
   * the context cache calls this code inside a PSI change. A dunder method with an implicit modifier is never body-local.
   */
  private fun hasDecorator(function: PyFunction, name: String): Boolean =
    function.decoratorList?.decorators?.any { it.name == name } == true

  private fun hasSelfParameter(function: PyFunction): Boolean =
    function.parameterList.parameters.firstOrNull()?.asNamed?.let { !it.isPositionalContainer && !it.isKeywordContainer } == true

  private fun isAssignedInConstructor(containingClass: PyClass, name: String): Boolean =
    containingClass.methods.any { constructor ->
      PyUtil.isInitOrNewMethod(constructor) &&
      SyntaxTraverser.psiTraverser(constructor.statementList).filter(PyTargetExpression::class.java).any { target ->
        name == target.name && PyUtil.isInstanceAttribute(target)
      }
    }
}

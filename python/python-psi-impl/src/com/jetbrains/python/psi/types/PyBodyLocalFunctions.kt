// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyNames
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpressionCodeFragment
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyGlobalStatement
import com.jetbrains.python.psi.PyNonlocalStatement
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.PyYieldExpression
import com.jetbrains.python.psi.types.PyBodyLocalFunctions.hasStaticSideEffects
import org.jetbrains.annotations.ApiStatus
import java.util.function.Supplier

/**
 * Defines the body-local functions and the reuse of the type evaluation contexts after a change in such a function.
 *
 * **Body-local function.** A change in the body of a body-local function cannot change the analysis of code outside that
 * function. [isBodyLocal] holds the conditions. The body of a function is its statement list, with all nested functions
 * and classes. The signature and the decorators are not in the body.
 *
 * **Invalidation.** The context cache has two tiers:
 * - A change outside the body of a body-local function invalidates all user contexts.
 * - A change in the body of a body-local function `F` keeps the user contexts. [dropValuesOfChangedBody] drops only the
 *   values of the scope owner `F` and the values of the static keys.
 *
 * **Scope owner.** A context stores each cached value under a key. Only a scoped key uses the scope owner of a [PsiElement]
 * or a [TaintTrackingCache.Anchored] element to qualify the key. See [getCacheScopeOwner]. Other keys are static.
 *
 * **Body-dependent value.** A value is body-dependent on a body-local function `F` if its computation reads PSI in the
 * body of `F`, or if the value holds such PSI. This includes each read through another cached value that is
 * body-dependent on `F`.
 *
 * **Rule.** The second tier is sound only if each cached value obeys this rule. Let `Q` be the scope owner of the value.
 * - The value can depend on all code and all cached values outside the bodies of body-local functions. This code includes
 *   the module level, the class bodies, each signature, and the bodies of the functions that are not body-local.
 * - If `Q` is a body-local function, the value can also depend on the body of `Q`.
 * - The value must not be body-dependent on a body-local function other than `Q`.
 * - A value with a static key has no restriction, because each change in a body-local function drops it.
 *
 * Thus, a value that is body-dependent on `F` has the scope owner `F` or a static key. A value that is body-dependent
 * on two body-local functions must have a static key. A value in the body of `F` can read the return type of another
 * body-local function `G`, because the signature of `G` gives that type.
 *
 * The cache API does not check the rule. Callers must obey it when they use [TaintTrackingCache.CacheKey.scoped].
 *
 * Note: the term *body-local* is pending and might be subject to change.
 */
@ApiStatus.Internal
object PyBodyLocalFunctions {

  /**
   * The registry key that turns the second tier of the invalidation on. When it is off, each PSI change invalidates all
   * user contexts.
   */
  const val BODY_LOCAL_FUNCTION_REUSE_REGISTRY_KEY: String = "python.type.eval.context.reuse.for.body.local.function.changes"

  /**
   * Returns whether [function] is body-local. The conditions are simple and conservative. When a condition is not sure,
   * the function is not body-local.
   * - The function is a topmost function.
   * - It has a return type annotation, and each parameter has an annotation. The first parameter of a method that is not
   *   static is an exception.
   * - It has no type comment, because the type comment is in the body.
   * - Its body has no static side effect, see [hasStaticSideEffects].
   *
   * The answer comes from the current PSI. A change in the body can change it, so the cache listener asks before and
   * after each change.
   */
  @JvmStatic
  fun isBodyLocal(function: PyFunction): Boolean {
    if (function.annotation == null || function.typeCommentAnnotation != null) return false
    if (PsiTreeUtil.getParentOfType(function, PyFunction::class.java) != null) return false
    if (!hasAnnotatedParameters(function)) return false
    return !hasStaticSideEffects(function)
  }

  /**
   * Returns the scope owner of the values that a context caches for [element]. The scope owner is the topmost function that
   * holds [element], else the file, else [element] itself. An element of an expression code fragment, such as a debugger
   * watch, has the scope owner of the context of the fragment.
   *
   * A function is its own scope owner. Thus, the values for its signature and its decorators have the same scope owner as
   * the values for its body. The function can be body-local or not. Only the values of a body-local function are dropped
   * selectively.
   */
  @JvmStatic
  fun getCacheScopeOwner(element: PsiElement): PsiElement {
    val file = element.containingFile
    val host = (file as? PyExpressionCodeFragment)?.context
    if (host != null) return getCacheScopeOwner(host)
    return getTopmostFunction(element) ?: file ?: element
  }

  private fun getTopmostFunction(element: PsiElement): PyFunction? {
    var topmost: PyFunction? = element as? PyFunction
    var current: PsiElement = element
    while (true) {
      val function = PsiTreeUtil.getStubOrPsiParentOfType(current, PyFunction::class.java)
                   ?: return topmost
      topmost = function
      current = function
    }
  }

  /**
   * Does the second tier of the invalidation for [event]. It removes the non-physical contexts from [contexts]. In each
   * other context, it drops the values of the changed scope owner and the values of the static keys.
   *
   * Returns false if the change is not in the body of a body-local function, or if
   * [BODY_LOCAL_FUNCTION_REUSE_REGISTRY_KEY] is off. It then does not call [contexts], and the caller must invalidate all
   * contexts. The caller must do the same when this function throws an exception.
   */
  @JvmStatic
  fun dropValuesOfChangedBody(
    event: PsiTreeChangeEvent,
    contexts: Supplier<out MutableMap<TypeEvalConstraints, TypeEvalContext>>,
  ): Boolean {
    val scopeOwner = findChangedCacheScopeOwner(event) ?: return false

    val contextMap = contexts.get()
    PyCodeInsightCounters.inc(Counter.CONTEXT_SCOPED_INVALIDATIONS)
    // A completion context has a copy of the file as its origin, so each completion adds one. They are not reused.
    contextMap.keys.removeIf { constraints -> constraints.myOrigin?.isPhysical == false }
    for (context in contextMap.values) {
      val dropCount = (context as TypeEvalContextImpl).dropCachedValues(scopeOwner)
      PyCodeInsightCounters.add(Counter.CONTEXT_DROPPED_ENTRIES, dropCount.toLong())
    }
    return true
  }

  private fun findChangedCacheScopeOwner(event: PsiTreeChangeEvent): PsiElement? {
    if (!Registry.`is`(BODY_LOCAL_FUNCTION_REUSE_REGISTRY_KEY)) return null
    val function = findChangedBodyLocalFunction(event.parent) ?: return null
    return getCacheScopeOwner(function.statementList)
  }

  private fun findChangedBodyLocalFunction(changedParent: PsiElement?): PyFunction? {
    if (changedParent == null || changedParent.containingFile !is PyFile) return null

    var function = PsiTreeUtil.getParentOfType(changedParent, PyFunction::class.java, false) ?: return null
    val topmostFunction = PsiTreeUtil.getTopmostParentOfType(function, PyFunction::class.java)
    if (topmostFunction != null) {
      function = topmostFunction
    }
    if (!PsiTreeUtil.isAncestor(function.statementList, changedParent, false)) return null
    return function.takeIf(::isBodyLocal)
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
    // FIXME: A function body can change `__all__` of the file, for example with `__all__.append(name)`.
    //  `PyFileImpl.DunderAllBuilder` visits function bodies, and `__all__` controls name resolution in other files.
    //  Return true for each reference or target with the name `__all__`, or make the builder skip function bodies.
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
    // FIXME: An assignment in a constructor does not make this target invisible to other methods.
    //  `PyClassImpl.getFallbackInstanceAttributes` skips the constructor and takes the first other method that assigns the name.
    //  Thus, this target can change the result of `processInstanceLevelDeclarations` for a location in another method.
    //  Return true for each instance attribute target, or make the fallback targets depend only on the method of the location.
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

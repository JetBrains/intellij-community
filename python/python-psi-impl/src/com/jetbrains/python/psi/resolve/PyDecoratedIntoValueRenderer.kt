// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupElementRenderer
import com.intellij.psi.PsiFile
import com.intellij.ui.IconManager
import com.intellij.ui.PlatformIcons
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyReferenceExpressionImpl
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyDescriptorTypeUtil
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/**
 * Shows a function as a variable when its decorators make it a non-callable object, as in `@SomeClass def f(): ...`.
 * The check can infer the return type from the body, so it runs only for the shown items.
 */
@ApiStatus.Internal
class PyDecoratedIntoValueRenderer(private val originFile: PsiFile?) : LookupElementRenderer<LookupElement>() {

  override fun renderElement(element: LookupElement, presentation: LookupElementPresentation) {
    element.renderElement(presentation)
    val function = element.psiElement as? PyFunction ?: return
    if (isDecoratedIntoValue(function)) {
      presentation.icon = IconManager.getInstance().getPlatformIcon(PlatformIcons.Variable)
      presentation.tailText = null
    }
  }

  /** For a method, the check applies `__get__` of the decorated object for an access through an instance. */
  private fun isDecoratedIntoValue(function: PyFunction): Boolean {
    // Unlike the completion context, the analysis context loads no tree of another file
    val context = TypeEvalContext.codeAnalysis(function.project, originFile)
    if (!PyKnownDecoratorUtil.hasUnknownDecorator(function, context)) return false
    var type = PyReferenceExpressionImpl.getReferenceTypeFromProviders(function, context, null)?.get()
    val containingClass = function.containingClass
    if (containingClass != null && type != null) {
      val noneType = PyBuiltinCache.getInstance(function).noneType ?: return false
      type = PyDescriptorTypeUtil.applyDescriptorGet(PyClassTypeImpl(containingClass, false), type, noneType, context)
    }
    return type is PyClassLikeType && !type.isCallable
  }
}

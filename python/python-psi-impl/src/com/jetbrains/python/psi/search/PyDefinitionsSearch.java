// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.search;

import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.PsiSearchScopeUtil;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.searches.DefinitionsScopedSearch;
import com.intellij.util.Processor;
import com.intellij.util.QueryExecutor;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.pyi.PyiUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;


/**
 * Finds the definitions of Go to Implementation: the original element of a stub element, the inheritors of a class at
 * all depths, the overriding methods of a method at all depths, and the assignment of a target.
 * The searcher reports only the definitions in the search scope.
 * For a stub element with an original element, the searcher uses the use scope of the original element.
 */
@ApiStatus.Internal
public final class PyDefinitionsSearch implements QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
  @Override
  public boolean execute(@NotNull DefinitionsScopedSearch.SearchParameters parameters, @NotNull Processor<? super PsiElement> consumer) {
    PsiElement element = parameters.getElement();
    if (!(element instanceof PyElement)) return true;
    SearchScope scope = parameters.getScope();

    PsiElement finalElement = element;
    boolean isInsideStub = ReadAction.computeBlocking(() -> PyiUtil.isInsideStub(finalElement));
    if (isInsideStub) {
      var originalElement = ReadAction.computeBlocking(() -> PyiUtil.getOriginalElement((PyElement)finalElement));
      if (originalElement != null) {
        element = originalElement;
        // The original element can be in another root, for example in the interpreter paths for a stub in the project.
        scope = new DefinitionsScopedSearch.SearchParameters(originalElement).getScope();
        if (!consumer.process(element)) return false;
      }
    }
    Processor<PsiElement> scopedConsumer = scopedConsumer(scope, consumer);
    if (element instanceof PyClass pyClass) {
      return ReadAction.computeBlocking(() -> PyClassInheritorsSearch.search(pyClass, true)).forEach(scopedConsumer);
    }
    else if (element instanceof PyFunction pyFunction) {
      return ReadAction.computeBlocking(() -> PyOverridingMethodsSearch.search(pyFunction, true)).forEach(scopedConsumer);
    }
    else if (element instanceof PyTargetExpression) {
      PsiElement parent = ReadAction.computeBlocking(element::getParent);
      return !(parent instanceof PyAssignmentStatement) || scopedConsumer.process(parent);
    }
    return true;
  }

  private static @NotNull Processor<PsiElement> scopedConsumer(@NotNull SearchScope scope, @NotNull Processor<? super PsiElement> consumer) {
    return definition -> !ReadAction.computeBlocking(() -> PsiSearchScopeUtil.isInScope(scope, definition)) || consumer.process(definition);
  }
}

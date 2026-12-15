// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.refactoring.introduceParameter;

import com.intellij.codeInsight.generation.GenerateMembersUtil;
import com.intellij.java.JavaBundle;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiQualifiedExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.ArrayUtil;
import com.intellij.util.containers.ContainerUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public final class Util {

  public static void analyzeExpression(PsiExpression expr,
                                       List<? super UsageInfo> localVars,
                                       List<? super UsageInfo> classMemberRefs,
                                       List<? super UsageInfo> params) {

    if (expr instanceof PsiQualifiedExpression) {
      classMemberRefs.add(new ClassMemberInExprUsageInfo(expr));
    }
    else if (expr instanceof PsiReferenceExpression refExpr) {
      PsiElement subj = refExpr.resolve();

      if (subj instanceof PsiParameter) {
        params.add(new ParameterInExprUsageInfo(refExpr));
      }
      else if (subj instanceof PsiLocalVariable) {
        localVars.add(new LocalVariableInExprUsageInfo(refExpr));
      }
      else if (subj instanceof PsiField || subj instanceof PsiMethod) {
        classMemberRefs.add(new ClassMemberInExprUsageInfo(refExpr));
      }

    }

    PsiElement[] children = expr.getChildren();

    for (PsiElement child : children) {
      if (child instanceof PsiExpression) {
        analyzeExpression((PsiExpression)child, localVars, classMemberRefs, params);
      }
    }
  }

  private static @NotNull PsiElement getPhysical(@NotNull PsiElement expr) {
    PsiElement physicalElement = expr.getUserData(ElementToWorkOn.PARENT);
    if (physicalElement != null) expr = physicalElement;
    return expr;
  }

  public static PsiMethod getContainingMethod(PsiElement expr) {
    return PsiTreeUtil.getParentOfType(getPhysical(expr), PsiMethod.class);
  }
  public static boolean isAncestor(PsiElement ancestor, PsiElement element, boolean strict) {
    final TextRange exprRange = ancestor.getUserData(ElementToWorkOn.EXPR_RANGE);
    if (exprRange != null) {
      return exprRange.contains(element.getTextRange());
    }
    return PsiTreeUtil.isAncestor(getPhysical(ancestor), getPhysical(element), strict);
  }

  public static boolean anyFieldsWithGettersPresent(List<? extends UsageInfo> classMemberRefs) {
    for (UsageInfo usageInfo : classMemberRefs) {
      if (usageInfo.getElement() instanceof PsiReferenceExpression ref && ref.resolve() instanceof PsiField psiField) {
        PsiMethod getterPrototype = GenerateMembersUtil.generateGetterPrototype(psiField);
        PsiMethod getter = psiField.getContainingClass().findMethodBySignature(getterPrototype, true);
        if (getter != null) return true;
      }
    }

    return false;
  }

  // returns parameters that are used solely in specified expression, and not in methodToSearchFor or any overrider of it
  public static @NotNull IntList findParametersToRemove(@NotNull PsiMethod method,
                                               @NotNull PsiMethod methodToSearchFor,
                                               final @NotNull PsiExpression expr,
                                               final PsiExpression @Nullable [] occurences) {
    return findParametersToRemove(method, methodToSearchFor, expr, occurences, true);
  }

  /**
   * @return whether the parameter must be final: an occurrence or the place of {@code expression} is in a local class or a lambda of
   * {@code method}, as the handler checks. For example, {@code s} of {@code final String s = ""; new Runnable() { public void run() { System.out.println(s); } }.run();}
   * is read in the anonymous class, so the parameter is {@code final String anObject}.
   */
  static boolean isFinalRequired(@NotNull PsiMethod method, @Nullable PsiExpression expression, PsiExpression @NotNull [] occurrences) {
    PsiElement parent = expression == null ? null : expression.getUserData(ElementToWorkOn.PARENT);
    if (parent != null && PsiTreeUtil.getParentOfType(parent, PsiClass.class, PsiMethod.class) != method) return true;
    return ContainerUtil.exists(occurrences, occurrence ->
      occurrence.isPhysical() && PsiTreeUtil.getParentOfType(occurrence, PsiClass.class, PsiMethod.class) != method);
  }

  /**
   * @return the parameters that the dialog removes at the start: those that only {@code expression} uses, or the initializer of
   * {@code localVariable} without an expression; empty if there is neither. For example, for {@code p+1} in
   * {@code void subject(int p) { System.out.println(p+1); }} it is {@code p}, index 0.
   */
  static @NotNull IntList findParametersToRemove(@NotNull PsiMethod method, @NotNull PsiMethod methodToSearchFor,
                                                 @Nullable PsiExpression expression,
                                                 @Nullable PsiLocalVariable localVariable, PsiExpression @NotNull [] occurrences,
                                                 boolean showProgress) {
    PsiExpression usingExpression = expression != null ? expression : localVariable != null ? localVariable.getInitializer() : null;
    return usingExpression == null
           ? new IntArrayList()
           : findParametersToRemove(method, methodToSearchFor, usingExpression, occurrences, showProgress);
  }

  /** @param showProgress false for a caller in a background read action: the search in the overriding methods shows no modal progress */
  static @NotNull IntList findParametersToRemove(@NotNull PsiMethod method,
                                                 @NotNull PsiMethod methodToSearchFor,
                                                 final @NotNull PsiExpression expr,
                                                 final PsiExpression @Nullable [] occurences,
                                                 boolean showProgress) {
    final PsiParameter[] parameters = method.getParameterList().getParameters();
    if (parameters.length == 0) {
      return new IntArrayList();
    }

    IntSet suspects = new IntOpenHashSet();
    expr.accept(new JavaRecursiveElementWalkingVisitor() {
      @Override public void visitReferenceExpression(final @NotNull PsiReferenceExpression expression) {
        super.visitReferenceExpression(expression);
        PsiElement resolved = expression.resolve();
        if (resolved instanceof PsiParameter) {
          int i = ArrayUtil.find(parameters, resolved);
          if (i != -1) {
            suspects.add(i);
          }
        }
      }
    });

    //just fast exit
    removeUsed(method, expr, occurences, suspects);
    if (methodToSearchFor != method) {
      removeUsed(methodToSearchFor, expr, occurences, suspects);
    }

    if (suspects.isEmpty()) {
      return new IntArrayList();
    }

    Runnable removeUsedInOverriders = () -> {
      OverridingMethodsSearch.search(methodToSearchFor).forEach(psiMethod -> {
        ReadAction.run(() -> removeUsed(psiMethod, expr, occurences, suspects));
        return !suspects.isEmpty();
      });
    };
    if (!showProgress) {
      removeUsedInOverriders.run();
    }
    else if (!ProgressManager.getInstance().runProcessWithProgressSynchronously(removeUsedInOverriders,
                                                                                JavaBundle.message("progress.title.search.for.overriding.methods"),
                                                                                true, method.getProject())) {
      return new IntArrayList();
    }

    return new IntArrayList(suspects);
  }

  private static void removeUsed(PsiMethod containingMethod, @NotNull PsiExpression expr,
                                 PsiExpression @Nullable [] occurences,
                                 IntSet suspects) {
    final IntIterator iterator = suspects.iterator();
    while (iterator.hasNext()) {
      final int paramNum = iterator.nextInt();
      PsiParameter[] psiParameters = containingMethod.getParameterList().getParameters();
      if (paramNum >= psiParameters.length) continue;
      PsiParameter parameter = psiParameters[paramNum];
      ReferencesSearch.search(parameter, parameter.getResolveScope(), false).forEach(reference -> {
        PsiElement element = reference.getElement();
        boolean stillCanBeRemoved = isAncestor(expr, element, false) || PsiUtil.isInsideJavadocComment(getPhysical(element));
        if (!stillCanBeRemoved && occurences != null) {
          for (PsiExpression occurence : occurences) {
            if (isAncestor(occurence, element, false)) {
              stillCanBeRemoved = true;
              break;
            }
          }
        }
        if (!stillCanBeRemoved) {
          iterator.remove();
          return false;
        }
        return true;
      });
    }
  }
}

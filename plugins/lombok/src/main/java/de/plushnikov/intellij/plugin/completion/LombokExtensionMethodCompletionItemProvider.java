// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.completion;

import com.intellij.codeInsight.ExpectedTypeInfo;
import com.intellij.codeInsight.completion.JavaSmartCompletionContributor;
import com.intellij.java.completion.modcommand.JavaModCompletionItemProvider;
import com.intellij.java.completion.modcommand.MethodCallCompletionItem;
import com.intellij.modcompletion.ModCompletionResult;
import com.intellij.openapi.project.DumbService;
import com.intellij.patterns.PsiJavaPatterns;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodReferenceExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.augment.PsiExtensionMethod;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.containers.ContainerUtil;
import de.plushnikov.intellij.plugin.processor.method.ExtensionMethodsHelper;
import de.plushnikov.intellij.plugin.util.LombokLibraryUtil;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/// Completion provider for Lombok extension methods.
/// [Lombok's Extension methods documentation](https://projectlombok.org/features/experimental/ExtensionMethod)
@NotNullByDefault
public final class LombokExtensionMethodCompletionItemProvider extends JavaModCompletionItemProvider {
  @Override
  public boolean isEnabled() {
    return true;
  }

  @Override
  public void provideItems(CompletionContext context, ModCompletionResult sink) {
    addExtensionMethodCompletions(context, sink);
  }

  private static void addExtensionMethodCompletions(CompletionContext context, ModCompletionResult sink) {
    if (!PsiJavaPatterns.psiElement().inside(PsiReferenceExpression.class).accepts(context.element())) {
      return;
    }

    PsiElement position = context.element();
    var psiReferenceExpression = PsiTreeUtil.getParentOfType(position, PsiReferenceExpression.class, false);
    if (psiReferenceExpression == null ||
        psiReferenceExpression instanceof PsiMethodReferenceExpression ||
        psiReferenceExpression.getQualifierExpression() == null ||
        DumbService.isDumb(position.getProject()) ||
        !LombokLibraryUtil.hasLombokLibrary(position.getProject())) {
      return;
    }

    List<PsiExtensionMethod> methods = ExtensionMethodsHelper.getExtensionMethodsForCompletion(
      psiReferenceExpression,
      context.matcher()::prefixMatches);
    if (methods.isEmpty()) return;

    if (context.isSmart()) {
      Set<ExpectedTypeInfo> expectedTypeInfos =
        ContainerUtil.newHashSet(JavaSmartCompletionContributor.getExpectedTypes(context));
      for (PsiMethod psiMethod : methods) {
        MethodCallCompletionItem item = prepareMethodCallForExpectedTypes(new MethodCallCompletionItem(psiMethod), position,
                                                                          expectedTypeInfos);
        if (item != null) {
          sink.accept(item);
        }
      }
    }
    else {
      for (PsiMethod psiMethod : methods) {
        sink.accept(new MethodCallCompletionItem(psiMethod));
      }
    }
  }

  /// Variant of [com.intellij.codeInsight.completion.JavaCompletionContributor#prepareMethodCallForExpectedTypes] for [com.intellij.modcommand.ModCommand]
  /// @return the item with the inferred type arguments of the first expected type it matches, or null if it matches no expected type
  private static @Nullable MethodCallCompletionItem prepareMethodCallForExpectedTypes(MethodCallCompletionItem item,
                                                                                    PsiElement place,
                                                                                    Collection<ExpectedTypeInfo> expectedTypes) {
    for (ExpectedTypeInfo expectedType : expectedTypes) {
      MethodCallCompletionItem itemWithExpectedType = item.withExpectedType(place, expectedType.getDefaultType());
      if (matchesExpectedType(itemWithExpectedType, expectedTypes)) {
        return itemWithExpectedType;
      }
    }
    return null;
  }

  private static boolean matchesExpectedType(MethodCallCompletionItem item, Collection<ExpectedTypeInfo> expectedTypes) {
    PsiType itemType = item.getType();
    for (ExpectedTypeInfo expectedType : expectedTypes) {
      PsiType type = expectedType.getType();
      if (PsiTypes.voidType().equals(type) || itemType != null && type.isAssignableFrom(itemType)) {
        return true;
      }
    }
    return false;
  }
}

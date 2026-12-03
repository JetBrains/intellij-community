// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension;

import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.codeInsight.template.impl.ConstantNode;
import com.intellij.lombok.shared.LombokBundle;
import com.intellij.modcommand.ModTemplateBuilder;
import com.intellij.modcompletion.CommonCompletionItem;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.ModCompletionItemProvider;
import com.intellij.modcompletion.ModCompletionResult;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Predicates;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.util.PsiTreeUtil;
import de.plushnikov.intellij.plugin.processor.handler.BuilderHandler;
import de.plushnikov.intellij.plugin.processor.handler.BuilderHelper;
import de.plushnikov.intellij.plugin.psi.LombokLightMethodBuilder;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.util.text.MarkupText.Kind.STRONG;

@NotNullByDefault
final class LombokBuilderCompletionItemProvider implements ModCompletionItemProvider {

  @Override
  public void provideItems(CompletionContext context, ModCompletionResult sink) {
    if (context.isBasic()) {
      addBuilderCompletions(context, sink);
    }
  }

  private static void addBuilderCompletions(CompletionContext context, ModCompletionResult sink) {
    final PsiMethodCallExpression methodCallExpression =
      PsiTreeUtil.getPrevSiblingOfType(context.getPosition(), PsiMethodCallExpression.class);

    if (null == methodCallExpression ||
        !(methodCallExpression.resolveMethod() instanceof LombokLightMethodBuilder lombokMethodBuilder)) {
      return;
    }
    final @Nullable Pair<PsiAnnotation, PsiNamedElement> elementPair = BuilderHelper.findBuilderAnnotation(lombokMethodBuilder);
    if (null == elementPair) return;

    final List<String> allBuilderMethods = BuilderHelper.getAllBuilderMethodNames(
      (PsiModifierListOwner)elementPair.getSecond(), elementPair.getFirst(),
      Predicates.alwaysTrue());
    final String chainedMethods = BuilderHelper.renderChainedMethods(allBuilderMethods, elementPair.getFirst());

    sink.accept(
      new CommonCompletionItem(elementPair.second.getName())
        .withAdditionalUpdater(createInsertHandler(elementPair.second))
        .withAutoCompletionPolicy(AutoCompletionPolicy.GIVE_CHANCE_TO_OVERWRITE)
        .withPresentation(
          new ModCompletionItemPresentation(
            MarkupText.plainText(LombokBundle.message("complete.all.builder.methods.lombok.completion")).highlightAll(STRONG))
            .withMainIcon(() -> elementPair.second.getIcon(0))
            .withDetailText(MarkupText.plainText(StringUtil.trimMiddle(chainedMethods, 50)))
        )
    );
  }

  private static CommonCompletionItem.InsertionAwareUpdateHandler createInsertHandler(PsiElement element) {
    return (completionStart, updater, _) -> {
      if (!(element instanceof PsiModifierListOwner psiModifierListOwner)) return;
      final PsiAnnotation psiAnnotation = BuilderHelper.getBuilderAnnotation(psiModifierListOwner);
      if (null == psiAnnotation) {
        return;
      }
      final List<String> remainingBuilderMethods = BuilderHelper.getAllBuilderMethodNames(psiModifierListOwner, psiAnnotation,
                                                                                          Predicates.alwaysTrue());

      final PsiElement elementAtCaret = updater.getPsiFile().findElementAt(completionStart);
      final PsiMethodCallExpression methodCallExpression =
        PsiTreeUtil.getPrevSiblingOfType(elementAtCaret, PsiMethodCallExpression.class);
      final List<String> existingMethodCalls = BuilderHelper.getAllMethodsInChainFromMiddle(methodCallExpression);
      // remove existing methods if any
      remainingBuilderMethods.removeAll(existingMethodCalls);

      if (remainingBuilderMethods.isEmpty()) {
        // If there are no remaining methods, just add the build() method
        final String buildMethodName = BuilderHandler.getBuildMethodName(psiAnnotation);
        updater.getDocument().replaceString(completionStart, updater.getCaretOffset(), buildMethodName + "()");
        return;
      }

      StringBuilder templateTextBuilder = new StringBuilder();
      List<Integer> templateOffsets = new ArrayList<>(remainingBuilderMethods.size());
      for (String methodName : remainingBuilderMethods) {
        templateTextBuilder.append(methodName).append("(");
        templateOffsets.add(templateTextBuilder.length());
        templateTextBuilder.append(").");
      }
      // Add the build method at the end
      templateTextBuilder.append(BuilderHandler.getBuildMethodName(psiAnnotation)).append("()");
      updater.getDocument().replaceString(completionStart, updater.getCaretOffset(), templateTextBuilder.toString());

      // Create a template with tab stops for each parameter
      // This allows the user to jump between parameter positions using a tab key
      // Add each builder method with a variable for its parameter
      // Using addVariable with isAlwaysStopAt=true ensures the cursor will stop at each parameter
      ModTemplateBuilder templateBuilder = updater.templateBuilder();
      PsiFile file = updater.getPsiFile();
      for (Integer templateOffset : templateOffsets) {
        templateBuilder.field(file, TextRange.from(templateOffset, 0).shiftRight(completionStart), "param" + templateOffset,
                              new ConstantNode(""));
      }
      templateBuilder.finishAt(completionStart + templateTextBuilder.length());
    };
  }

  @Override
  public boolean isEnabled() {
    return true;
  }
}
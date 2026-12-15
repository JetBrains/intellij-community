// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceVariable;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLambdaExpression;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.codeStyle.VariableKind;
import com.intellij.refactoring.IntroduceHandlerBase;
import com.intellij.refactoring.IntroduceSite;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.chainCall.ChainCallExtractor;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase.IntroduceVariableResult;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase.JavaReplaceChoice;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.ToVariableContext.OccurrenceChoice;
import com.intellij.refactoring.rename.JavaTemplateRenameUtil;
import com.intellij.util.containers.MultiMap;
import com.siyeh.ig.psiutils.VariableAccessUtils;
import com.siyeh.ig.psiutils.VariableNameGenerator;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;

public final class JavaIntroduceVariableModCommandServiceImpl extends JavaIntroduceVariableModCommandService {
  @Override
  public @Nullable TextRange adjustSelection(@NotNull PsiFile psiFile, int offset, @NotNull TextRange selection) {
    if (!IntroduceHandlerBase.isAvailableForQuickList(psiFile, selection)) return null;
    return super.adjustSelection(psiFile, offset, selection);
  }

  @Override
  public @NotNull ToVariableContext getContext(@Nullable PsiExpression expression) {
    if (expression == null) return new ToVariableContext.Error(null);
    IntroduceVariableResult result = IntroduceVariableBase.getIntroduceVariableContext(expression.getProject(), expression, null);
    if (!(result instanceof IntroduceVariableResult.Context context)) {
      return new ToVariableContext.Error(((IntroduceVariableResult.Error)result).message);
    }
    MultiMap<PsiElement, String> conflicts = new MultiMap<>();
    IntroduceVariableBase.checkInLoopCondition(context.expression(), conflicts);
    if (!conflicts.isEmpty()) {
      return new ToVariableContext.Error(StringUtil.join(new TreeSet<>(conflicts.values()), "<br>"));
    }
    List<OccurrenceChoice> choices =
      IntroduceVariableBase.createOccurrenceChoices(context.occurrencesInfo().buildOccurrencesMap(context.expression()));
    if (choices.isEmpty()) return new ToVariableContext.Error(null);
    return new ToVariableContext.Available(chooserTitle(context), choices);
  }

  @Override
  public @NotNull ModCommand introduceVariableCommand(@NotNull ActionContext context,
                                                      @NotNull IntroduceSite site,
                                                      @NotNull ToVariableContext analysis,
                                                      @Nls @Nullable String familyName,
                                                      @NotNull RenameMode renameMode,
                                                      @Nullable String declaredTypeFqn) {
    if (!(analysis instanceof ToVariableContext.Available(@Nls String title, List<OccurrenceChoice> choices))) {
      return errorCommand(analysis);
    }
    return IntroduceVariableBase.chooseOccurrences(
      context, title != null ? title : RefactoringBundle.message("replace.multiple.occurrences.found"), choices, familyName,
      (pickedContext, choice) -> introduceVariableCommand(pickedContext, site, choice.index(), renameMode, declaredTypeFqn));
  }

  /**
   * A command introducing a variable at {@code site} replacing the occurrences of the choice at {@code choiceIndex} of
   * {@link ToVariableContext.Available#choices()}, and starting a rename of it afterwards.
   *
   * @param declaredTypeFqn the qualified name of the type to declare the variable with, {@code null} to keep the type
   *                        of the expression
   */
  private static @NotNull ModCommand introduceVariableCommand(@NotNull ActionContext context,
                                                              @NotNull IntroduceSite site,
                                                              int choiceIndex,
                                                              @NotNull RenameMode renameMode,
                                                              @Nullable String declaredTypeFqn) {
    Consumer<@NotNull ModPsiUpdater> action = updater -> {
      PsiExpression expression = site.locate(updater);
      if (expression != null) {
        introduceVariable(updater, expression, choiceIndex, renameMode, declaredTypeFqn);
      }
    };
    return site.psiUpdate(context, action);
  }

  /**
   * Introduces a variable for {@code expression}, replacing the occurrences of the choice at {@code choiceIndex} of
   * {@link ToVariableContext.Available#choices()}, and starts a rename of it. A chain choice then moves the variable out of
   * its lambda into a new step of the stream chain, as {@link ChainCallInplaceIntroducer} does, and the parameter of the
   * lambda of that step is renamed instead. Does nothing if the refactoring cannot be performed.
   *
   * @param declaredTypeFqn the qualified name of the type to declare the variable with, {@code null} to keep the type
   *                        of the expression
   */
  private static void introduceVariable(@NotNull ModPsiUpdater updater,
                                        @NotNull PsiExpression expression,
                                        int choiceIndex,
                                        @NotNull RenameMode renameMode,
                                        @Nullable String declaredTypeFqn) {
    Project project = expression.getProject();
    IntroduceVariableResult result = IntroduceVariableBase.getIntroduceVariableContext(project, expression, null);
    if (!(result instanceof IntroduceVariableResult.Context context)) return;

    List<JavaReplaceChoice> choices = List.copyOf(context.occurrencesInfo().buildOccurrencesMap(context.expression()).keySet());
    if (choiceIndex < 0 || choiceIndex >= choices.size()) return;
    JavaReplaceChoice choice = choices.get(choiceIndex);

    PsiExpression[] occurrences = choice.filter(context.occurrenceManager());
    if (occurrences.length == 0) return;
    PsiElement anchor = IntroduceVariableBase.getAnchor(occurrences);
    if (anchor == null) anchor = context.anchorStatement();

    if (expression.getUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL) == Boolean.TRUE) {
      ElementToWorkOn.REPLACE_NON_PHYSICAL.set(anchor, true);
      Arrays.stream(occurrences).forEach(occurrence -> ElementToWorkOn.REPLACE_NON_PHYSICAL.set(occurrence, true));
    }
    IntroduceVariableSettings settings =
      IntroduceVariableBase.headlessSettings(context, choice, anchor, occurrences, declaredTypeFqn);
    // Extracts without a write action of its own, as the file being modified is already under one.
    PsiVariable variable = VariableExtractor.introduceInReadAction(project, context.expression(), anchor, occurrences, settings);
    if (variable == null) return;
    List<String> names = new VariableNameGenerator(variable, VariableKind.LOCAL_VARIABLE)
      .byExpression(variable.getInitializer())
      .byType(variable.getType())
      .generateAll(true);
    PsiLambdaExpression mappingLambda = choice.isChain() && variable instanceof PsiLocalVariable local
                                        ? ChainCallExtractor.extractMappingStep(project, local)
                                        : null;
    PsiVariable renamed = mappingLambda == null ? variable : mappingLambda.getParameterList().getParameters()[0];
    if (!renamed.isValid()) return;
    switch (renameMode) {
      case INLINE -> updater.rename(renamed, names);
      case TEMPLATE -> JavaTemplateRenameUtil.renameInTemplate(updater, renamed, VariableAccessUtils.getVariableReferences(renamed), names);
    }
  }

  /** The title of the occurrences chooser, as {@link IntroduceVariableBase} shows it. */
  private static @Nls @NotNull String chooserTitle(@NotNull IntroduceVariableResult.Context context) {
    return context.occurrencesInfo().myChainMethodName != null && context.occurrenceManager().getOccurrences().length == 1
           ? JavaRefactoringBundle.message("replace.lambda.chain.detected")
           : RefactoringBundle.message("replace.multiple.occurrences.found");
  }
}

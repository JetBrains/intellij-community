// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp.modplan;

import com.intellij.java.JavaBundle;
import com.intellij.lang.findUsages.DescriptiveNameUtil;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.impl.ModPlanFlow;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import kotlin.Unit;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * The interactive pull up on the ModPlan engine: the request of {@link ModPlanFlow}; the question comes from the provider of the language
 * of the source class, and the texts from the refactoring. It is on only if the registry key {@code refactoring.pullUp.modPlan} is, and
 * only for a source class that {@link ModPlanPullUpRefactoring#isSupported} accepts. The legacy handler keeps its checks and runs the
 * legacy dialog for everything else.
 * <p>
 * The members that the user selected are the start selection of the question, see {@link ModPlanPullUpOptions#PRESELECTED_MEMBERS}. The
 * conflicts are shown after the question. If the user cancels them, the question is asked again, as {@link ModPlanFlow} does: it starts
 * with the selection of the caret again, and not with the last answer of the user.
 */
@ApiStatus.Internal
public final class ModPlanPullUpFlow {
  private static final String REGISTRY_KEY = "refactoring.pullUp.modPlan";

  private static volatile @Nullable UnaryOperator<ModPlanOptionValues> ourAnswersInTests;
  private static volatile boolean ourFailsOnLegacyInTests;

  private ModPlanPullUpFlow() {
  }

  /**
   * A unit test asks nothing. The {@code answers} stand for the user: they get the options of a run with no question and return them
   * with the target class and the members.
   */
  @TestOnly
  public static void answerInTests(@NotNull UnaryOperator<ModPlanOptionValues> answers, @NotNull Disposable disposable) {
    ourAnswersInTests = answers;
    Disposer.register(disposable, () -> ourAnswersInTests = null);
  }

  /**
   * A test that runs the data of a legacy test on the ModPlan engine fails with an {@link AssertionError} if the legacy flow has to run
   * instead. Else the legacy flow passes the test, and the test does not show that the engine cannot pull the members up.
   */
  @TestOnly
  public static void failOnLegacyInTests(@NotNull Disposable disposable) {
    ourFailsOnLegacyInTests = true;
    Disposer.register(disposable, () -> ourFailsOnLegacyInTests = false);
  }

  /**
   * Runs the pull up from {@code sourceClass} if the flow handles it. The user is asked in an interactive run only, not in a unit test.
   *
   * @param selectedMembers the members that the dialog starts with selected, such as the members at the caret
   * @return true if the flow handled the pull up, also if the user cancelled it or it failed; false if the legacy flow has to run. False
   * can also come after the question was asked, see {@link ModPlanFlow}
   */
  @RequiresEdt
  public static boolean run(@NotNull Project project,
                            @NotNull PsiElement sourceClass,
                            @NotNull Collection<? extends PsiElement> selectedMembers) {
    if (!Registry.is(REGISTRY_KEY)) return false;
    return start(project, sourceClass, selectedMembers, !ApplicationManager.getApplication().isUnitTestMode());
  }

  /** Like {@link #run}, with {@code ask} chosen by the caller and without the registry key. */
  @VisibleForTesting
  @RequiresEdt
  public static boolean start(@NotNull Project project,
                              @NotNull PsiElement sourceClass,
                              @NotNull Collection<? extends PsiElement> selectedMembers,
                              boolean ask) {
    ModPlanRequest request = ReadAction.computeBlocking(() -> createRequest(project, sourceClass, selectedMembers, ask));
    ModPlanFlow.Result result = new PullUpFlow().run(request, ask, () -> Unit.INSTANCE);
    if (result == ModPlanFlow.Result.LEGACY) {
      failIfLegacyRunsInTests(sourceClass);
    }
    return result != ModPlanFlow.Result.LEGACY;
  }

  /**
   * A handler calls this where it is about to run the legacy flow, so that a test that runs the data of a legacy test on the engine also
   * fails when the handler never calls the flow.
   *
   * @see #failOnLegacyInTests
   */
  public static void failIfLegacyRunsInTests(@NotNull PsiElement sourceClass) {
    if (ourFailsOnLegacyInTests) {
      throw new AssertionError("The legacy pull up runs for " + sourceClass);
    }
  }

  private static @NotNull ModPlanRequest createRequest(@NotNull Project project,
                                                       @NotNull PsiElement sourceClass,
                                                       @NotNull Collection<? extends PsiElement> selectedMembers,
                                                       boolean ask) {
    // The start options of the request:
    // 1. The duplicates are on, because the legacy processor always runs the step "Replace Code Duplicates".
    // 2. An interactive run gives the selected members as the start selection of the dialog. With the caret on foo of
    //      class Source extends Base { void foo() {} }
    //    the option is "foo /src/Source.java:1:34", and the question is still asked.
    // 3. A unit test asks nothing: the answers of answerInTests give the target class and the members.
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY.with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    if (ask) {
      List<String> keys = new ArrayList<>();
      for (PsiElement member : selectedMembers) {
        String key = ModPlanPullUpOptions.createMemberKey(member);
        if (key != null) keys.add(key);
      }
      optionValues = optionValues.with(ModPlanPullUpOptions.PRESELECTED_MEMBERS, String.join("\n", keys));
    }
    else {
      UnaryOperator<ModPlanOptionValues> answers = ourAnswersInTests;
      if (answers != null) optionValues = answers.apply(optionValues);
    }
    return new ModPlanRequest(project, List.of(SymbolPointer.of(sourceClass)), optionValues);
  }

  /**
   * The flow of the engine, with the texts of the legacy preview: the moved members under the source class. For example, the pull up of
   * {@code foo} from {@code Source} shows the node "Pull up members from class Source", with {@code foo} under it.
   */
  private static final class PullUpFlow extends ModPlanFlow {
    private PullUpFlow() {
      super(ModPlanPullUpRefactoring.getInstance());
    }

    @Override
    protected @NotNull PreviewTargets previewTargets(@NotNull ModPlan.AcceptedPlan plan, @NotNull ModPlanRequest request) {
      RefactoringEventData beforeData = plan.getWriteEvents().get().beforeData();
      PsiElement source = beforeData == null ? null : beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY);
      PsiElement[] members = beforeData == null ? null : beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_ARRAY_KEY);
      if (source == null || members == null || members.length == 0) return super.previewTargets(plan, request);
      return new PreviewTargets(List.of(members), JavaBundle.message("pull.up.members.usage.view.description.processed.elements.node",
                                                                     DescriptiveNameUtil.getDescriptiveName(source)));
    }
  }
}

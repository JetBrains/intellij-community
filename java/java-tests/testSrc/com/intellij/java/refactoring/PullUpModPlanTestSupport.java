// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPackage;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.memberPullUp.PullUpConflictsUtil;
import com.intellij.refactoring.memberPullUp.PullUpProcessor;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanConflict;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * What the twins of the pull up tests do instead of {@code new PullUpProcessor(...).run()}: the members of the legacy test become the
 * options of a request, the engine plans the pull up, and the plan runs.
 * <p>
 * The plan must have the conflicts that the legacy check of the same members has. The write runs through {@link ModPlanPullUpFlow}, and
 * the flow fails the test if the legacy pull up would run instead.
 */
final class PullUpModPlanTestSupport {
  private PullUpModPlanTestSupport() {
  }

  /** The conflicts of the plan, then the write of the flow; a refused plan fails the test, as a conflict of the legacy check does. */
  static void pullUp(@NotNull PsiClass sourceClass, @NotNull PsiClass targetClass, MemberInfo @NotNull [] infos) {
    ModPlanRequest request = answerDuplicates(ReadAction.computeBlocking(() -> createRequest(sourceClass, targetClass, infos)));
    ModPlan plan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(
      () -> ReadAction.computeBlocking(() -> ModPlanPullUpRefactoring.getInstance().plan(request))));
    if (!(plan instanceof ModPlan.AcceptedPlan acceptedPlan)) {
      fail("refused: " + ((ModPlan.RefusedPlan)plan).getReason());
      return;
    }
    assertEquals(ReadAction.computeBlocking(() -> findLegacyConflictMessages(sourceClass, targetClass, infos)),
                 findConflictMessages(acceptedPlan));
    Disposable disposable = Disposer.newDisposable();
    try {
      ModPlanPullUpFlow.failOnLegacyInTests(disposable);
      ModPlanPullUpFlow.answerInTests(_ -> request.optionValues(), disposable);
      BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts(
        () -> assertTrue(ModPlanPullUpFlow.start(request.project(), sourceClass, List.of(), false)));
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  /**
   * The legacy processor replaces every duplicate in a unit test, and the engine replaces none that the answer does not name. So the
   * twin answers the question of the duplicates as the start values of its form do: every match chosen.
   */
  private static @NotNull ModPlanRequest answerDuplicates(@NotNull ModPlanRequest request) {
    AtomicReference<ModPlanOptionValues> answeredValues = new AtomicReference<>(request.optionValues());
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(
      () -> ReadAction.computeBlocking(() -> ModPlanTestUtil.runAnswering(
        request, ModPlanPullUpRefactoring.getInstance()::chain, (question, values) -> {
          ModPlanQuestion.Form form =
            question instanceof ModPlanQuestion.Custom custom && custom.fallback() instanceof ModPlanQuestion.Form fallback ? fallback : null;
          ModPlanQuestion.Storage storage = form == null ? null : form.storage();
          ModPlanOptionValues answers = storage == null ? values : storage.load(values);
          answeredValues.set(answers);
          return answers;
        }))));
    return new ModPlanRequest(request.project(), request.subjects(), answeredValues.get());
  }

  private static @NotNull ModPlanRequest createRequest(@NotNull PsiClass sourceClass,
                                                       @NotNull PsiClass targetClass,
                                                       MemberInfo @NotNull [] infos) {
    String targetName = targetClass.getQualifiedName();
    assertNotNull(targetName, "The target class has no qualified name: " + targetClass);
    StringBuilder members = new StringBuilder();
    StringBuilder abstractMembers = new StringBuilder();
    for (MemberInfo info : infos) {
      String key = ModPlanJavaPullUpOptions.createMemberInfoKey(info);
      assertNotNull(key, "The member has no key: " + info.getMember());
      members.append(key).append('\n');
      if (info.isToAbstract()) abstractMembers.append(key).append('\n');
    }
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, targetName)
      .with(ModPlanPullUpOptions.MEMBERS, members.toString())
      .with(ModPlanPullUpOptions.ABSTRACT_MEMBERS, abstractMembers.toString())
      .with(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY, ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS)
      .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    return new ModPlanRequest(sourceClass.getProject(), List.of(SymbolPointer.of(sourceClass)), optionValues);
  }

  private static @NotNull Set<String> findLegacyConflictMessages(@NotNull PsiClass sourceClass,
                                                                 @NotNull PsiClass targetClass,
                                                                 MemberInfo @NotNull [] infos) {
    PsiDirectory targetDirectory = targetClass.getContainingFile().getContainingDirectory();
    PsiPackage targetPackage = targetDirectory != null ? JavaDirectoryService.getInstance().getPackage(targetDirectory) : null;
    if (targetDirectory == null || targetPackage == null) return Set.of();
    MultiMap<PsiElement, String> conflicts =
      PullUpConflictsUtil.checkConflicts(infos, sourceClass, targetClass, targetPackage, targetDirectory,
                                         method -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(infos), method));
    return new TreeSet<>(conflicts.values());
  }

  private static @NotNull Set<String> findConflictMessages(@NotNull ModPlan.AcceptedPlan plan) {
    Set<String> messages = new TreeSet<>();
    for (ModPlanConflict conflict : plan.getConflicts().getConflicts()) {
      messages.addAll(conflict.getMessages());
    }
    return messages;
  }
}

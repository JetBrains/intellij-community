// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp.modplan;

import com.intellij.lang.findUsages.DescriptiveNameUtil;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.listeners.JavaRefactoringListenerManager;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.impl.JavaRefactoringListenerManagerImpl;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanCommandAction;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/**
 * The pull up on the ModPlan engine. The subject is the source class. {@link ModPlanPullUpOptions#TARGET_CLASS} holds the target and
 * {@link ModPlanPullUpOptions#MEMBERS} the members. A language joins through {@link ModPlanPullUpProvider}.
 * <p>
 * The chain of a run is: {@link ModPlanPullUpProvider#prepare} of the owner, which asks the questions; then the final step, which runs
 * {@link ModPlanPullUpProvider#analyze} and creates the plan. The write tells the listeners what the legacy {@code PullUpProcessor}
 * tells them: the source class and the members before the write, the target class after it, and {@code fireMemberMoved} for each moved
 * member. The legacy processor fires it for each member after the moves, between the post processing of the members; the plan fires it
 * after all writes. A listener sees the moved members in both.
 * <p>
 * The flow of the engine: {@link com.intellij.refactoring.memberPullUp.modplan}.
 */
@ApiStatus.Experimental
@Service(Service.Level.APP)
public final class ModPlanPullUpRefactoring implements ModPlanRefactoring {
  /** The id of the legacy {@code PullUpProcessor}. */
  private static final String REFACTORING_ID = "refactoring.pull.up";

  public static @NotNull ModPlanPullUpRefactoring getInstance() {
    return ApplicationManager.getApplication().getService(ModPlanPullUpRefactoring.class);
  }

  @Override
  public @NotNull String id() {
    return REFACTORING_ID;
  }

  @Override
  public @NotNull String title() {
    return RefactoringBundle.message("pull.members.up.title");
  }

  /**
   * The only subject is a valid source class, and it has an owner, see
   * {@link ModPlanPullUpProvider#isOwner}. In dumb mode, the owner is {@link com.intellij.openapi.project.DumbAware}, as the legacy
   * processor needs a dumb-aware helper. It searches nothing.
   */
  @Override
  public boolean isSupported(@NotNull ModPlanRequest request) {
    if (!ModPlanRefactoring.super.isSupported(request) || request.subjects().size() != 1) return false;
    SymbolPointer sourceClass = request.subjects().getFirst();
    ModPlanPullUpProvider owner = findOwner(sourceClass);
    return owner != null && DumbService.getInstance(request.project()).isUsableInCurrentContext(owner);
  }

  /**
   * For an entry that has no dialog to check the source class first, such as LSP.
   *
   * @return whether the pull up is {@linkplain #isSupported supported} and the source class has a class that the members can go to
   */
  @RequiresReadLock
  public boolean canPullUp(@NotNull ModPlanRequest request) {
    if (!isSupported(request)) return false;
    SymbolPointer sourceClass = request.subjects().getFirst();
    ModPlanPullUpProvider owner = findOwner(sourceClass);
    return owner != null && owner.hasTargetClass(sourceClass);
  }

  /**
   * Creates the action of the pull up for an entry that has no dialog, such as LSP. The member starts selected in the form.
   * <p>
   * For example, the caret is on {@code void foo()} in {@code class B extends A}. The source class is {@code B} and the member is
   * {@code foo}. The action asks for the target class and the members, and {@code foo} starts selected.
   *
   * @param sourceClass the class of the caret, or the class of the member at the caret
   * @param member the member at the caret, or null if the caret is on the class itself
   * @return the action, or null if the source class has no class that the members can go to
   */
  @RequiresReadLock
  public static @Nullable ModCommandAction createAction(@NotNull Project project,
                                                        @NotNull PsiElement sourceClass,
                                                        @Nullable PsiElement member) {
    String memberKey = member == null ? null : ModPlanPullUpOptions.createMemberKey(member);
    ModPlanOptionValues startValues = ModPlanOptionValues.EMPTY.with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanOptionValues optionValues = memberKey == null
                                       ? startValues
                                       : startValues.with(ModPlanPullUpOptions.PRESELECTED_MEMBERS, memberKey);
    ModPlanRequest request = new ModPlanRequest(project, List.of(SymbolPointer.of(sourceClass)), optionValues);
    ModPlanPullUpRefactoring refactoring = getInstance();
    if (!refactoring.canPullUp(request)) return null;
    @SuppressWarnings("DialogTitleCapitalization")
    ModPlanCommandAction action = new ModPlanCommandAction(refactoring, request, sourceClass, refactoring.title(), false);
    return action;
  }

  @Override
  public @NotNull ModPlanChain<ModPlanFinalStep<ModPlan>> chain(@NotNull ModPlanChainBuilder chainBuilder) {
    List<SymbolPointer> subjects = chainBuilder.getRequest().subjects();
    if (subjects.size() != 1) {
      return refuse(chainBuilder, ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, null);
    }
    SymbolPointer sourceClass = subjects.getFirst();
    ModPlanPullUpProvider owner = findOwner(sourceClass);
    if (owner == null) {
      return refuse(chainBuilder, ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, sourceClass);
    }
    // The preparation of the owner ends in one of two values:
    // 1. Refused: the plan is refused at the source class, and no analysis runs. For example, a pointer that is no class.
    // 2. Ready: the analysis runs once, with the request that holds every answer. Ready holds the duplicates that the user chose:
    //      Source.foo() { four println } and First.bar() { the same four }    // Ready(duplicates = [the match in First.bar()])
    return owner.prepare(chainBuilder, sourceClass).andThen((afterPreparation, preparation) -> switch (preparation) {
      case ModPlanPullUpProvider.Preparation.Refused refused -> refuse(afterPreparation, refused.reason(), sourceClass);
      case ModPlanPullUpProvider.Preparation.Ready ready ->
        afterPreparation.finish(request -> createPlan(owner, sourceClass, request, ready));
    });
  }

  private static @Nullable ModPlanPullUpProvider findOwner(@NotNull SymbolPointer sourceClass) {
    return ModPlanPullUpProvider.EP_NAME.findFirstSafe(provider -> provider.isOwner(sourceClass));
  }

  /** Runs the analysis of the owner and turns it into the plan; a refused analysis refuses the plan at the source class. */
  private static @NotNull ModPlan createPlan(@NotNull ModPlanPullUpProvider owner,
                                             @NotNull SymbolPointer sourceClass,
                                             @NotNull ModPlanRequest request,
                                             @NotNull ModPlanPullUpProvider.Preparation.Ready ready) {
    PsiElement sourceElement = sourceClass.element();
    if (sourceElement == null) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, (PsiElement)null, null);
    }
    ModPlanPullUpProvider.Analysis analysis = owner.analyze(sourceClass, request, ready);
    if (analysis.result() instanceof ModPlanAnalysisResult.Refused refusal) {
      return new ModPlan.RefusedPlan(refusal.reason(), sourceElement, null);
    }
    ModPlanAnalysisResult.Found found = (ModPlanAnalysisResult.Found)analysis.result();
    @SuppressWarnings("DialogTitleCapitalization")
    String commandName = RefactoringBundle.message("pullUp.command", DescriptiveNameUtil.getDescriptiveName(sourceElement));
    return ModPlan.createPlan(found.edits(), found.conflicts(), commandName, REFACTORING_ID, sourceElement, false, analysis.usages(),
                              createWriteEvents(request, sourceElement, analysis.events()));
  }

  /**
   * The events of the write, as the legacy {@code PullUpProcessor} gives them: the source class and the members before the write, the
   * target class after it, and {@code fireMemberMoved} for each moved member. They keep smart pointers, not PSI. The source class is
   * {@link ModPlanPullUpProvider.WriteEvents#sourceClass}, or the subject if the provider gives none. With none, no
   * {@code fireMemberMoved} is sent.
   */
  @RequiresReadLock
  private static @NotNull Supplier<ModPlanRefactoring.WriteEvent> createWriteEvents(@NotNull ModPlanRequest request,
                                                                                    @NotNull PsiElement sourceElement,
                                                                                    @NotNull ModPlanPullUpProvider.WriteEvents events) {
    // The write events need the elements before and after the write, so they keep pointers that the analysis makes now:
    // 1. The source class and the members to move, for the data before the write. A moved member is gone after the write.
    // 2. The target class, for the data after the write.
    // 3. The lookup of the moved members in the target class, for fireMemberMoved. For example, the Kotlin provider gives the light
    //    class of a Kotlin source class as the source class of the events, and the listeners get the light members of the target class.
    Project project = request.project();
    PsiClass eventSourceClass = events.sourceClass();
    SmartPsiElementPointer<PsiElement> sourcePointer =
      SmartPointerManager.createPointer(eventSourceClass == null ? sourceElement : eventSourceClass);
    boolean hasEventSourceClass = eventSourceClass != null;
    List<SmartPsiElementPointer<PsiMember>> memberPointers =
      ContainerUtil.map(events.membersToMove(), SmartPointerManager::createPointer);
    PsiElement targetClass = events.targetClass();
    SmartPsiElementPointer<PsiElement> targetPointer = targetClass == null ? null : SmartPointerManager.createPointer(targetClass);
    Supplier<List<PsiMember>> movedMembersSupplier = events.movedMembers();
    return () -> {
      RefactoringEventData beforeData = new RefactoringEventData();
      beforeData.addElement(sourcePointer.getElement());
      beforeData.addElements(ContainerUtil.mapNotNull(memberPointers, SmartPsiElementPointer::getElement));
      Runnable fireMemberMoved = () -> {
        if (!hasEventSourceClass) return;
        PsiElement source = sourcePointer.getElement();
        if (!(source instanceof PsiClass sourceClass)) return;
        JavaRefactoringListenerManagerImpl listenerManager =
          (JavaRefactoringListenerManagerImpl)JavaRefactoringListenerManager.getInstance(project);
        for (PsiMember member : movedMembersSupplier.get()) {
          listenerManager.fireMemberMoved(sourceClass, member);
        }
      };
      Supplier<RefactoringEventData> afterData = () -> {
        PsiElement target = targetPointer == null ? null : targetPointer.getElement();
        if (target == null) return null;
        RefactoringEventData data = new RefactoringEventData();
        data.addElement(target);
        return data;
      };
      return new ModPlanRefactoring.WriteEvent(beforeData, List.of(), afterData, fireMemberMoved);
    };
  }

  /** @param sourceClass the subject that causes the refusal, null if there is none. The step reads its element when it runs. */
  private static @NotNull ModPlanChain<ModPlanFinalStep<ModPlan>> refuse(@NotNull ModPlanChainBuilder chainBuilder,
                                                                         @NotNull ModPlanAnalysisResult.RefusedReason reason,
                                                                         @Nullable SymbolPointer sourceClass) {
    ModPlanFinalStep<ModPlan> step = _ -> {
      PsiElement sourceElement = sourceClass == null ? null : sourceClass.element();
      return new ModPlan.RefusedPlan(reason, sourceElement, null);
    };
    return chainBuilder.passValue(step);
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.util.NlsContexts.DialogMessage;
import com.intellij.pom.PomTargetPsiElement;
import com.intellij.pom.PsiDeclaredTarget;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointersKt;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRenameableElement;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.rename.RenameUtilBase;
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo;
import com.intellij.refactoring.util.NonCodeUsageInfo;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The steps of a {@link ModPlanRenameProvider} that the providers that work with the legacy {@link UsageInfo}s share. A subclass gives the
 * hooks: what is prepared, how the usages are found, and what the declaration gets.
 * <p>
 * A subclass must override {@link #findUsagesOf}. It may override {@link #findNameConflicts(PsiElement, String, Map)},
 * {@link #createQuestionsBeforeSubstitute}, {@link #substitute}, {@link #searchStorage}, {@link #shouldPrepareWith},
 * {@link #createQuestionsBeforePrepare}, {@link #prepareRenaming}, {@link #analyze(PsiElement, String, List, Map)},
 * {@link #createReferenceEdits} and {@link #createDeclarationEdits}.
 * <p>
 * A hook is synchronous and never returns a chain. A subclass asks the user only through {@link #createQuestionsBeforeSubstitute} and
 * {@link #createQuestionsBeforePrepare}. The base asks these questions, then calls the hook that computes the result. The engine asks the
 * options that {@link #searchStorage} keeps.
 */
@ApiStatus.Experimental
public abstract class ModPlanRenameProviderBase implements ModPlanRenameProvider {
  /**
   * As the legacy rename handler: the target is the value of {@link #substitute} after {@link #createQuestionsBeforeSubstitute} if
   * {@link ModPlanRenameOptions#SUBSTITUTE_TARGET} is on, else the subject.
   * <p>
   * For example, the rename starts at {@code Sub.run}, which overrides {@code Worker.run}. With
   * {@link ModPlanRenameOptions#SUBSTITUTE_TARGET} on, the provider asks about the base method and the target is {@code Worker.run}.
   * With the option off, the caller chose already, and the target is {@code Sub.run}. If {@link #substitute} gives null, the
   * rename is refused.
   */
  @Override
  public @NotNull ModPlanChain<@Nullable Substitution> substituteRequest(@NotNull ModPlanChainBuilder chainBuilder,
                                                                         @NotNull SymbolPointer subject,
                                                                         @NotNull String newName) {
    PsiElement element = subject.element();
    if (element == null) return chainBuilder.passValue(null);
    boolean substitutes = chainBuilder.getRequest().optionValues().get(ModPlanRenameOptions.SUBSTITUTE_TARGET);
    // With SUBSTITUTE_TARGET off the caller chose the element already: no question, no substitution.
    //   SUBSTITUTE_TARGET on,  Sub.run  -> a question, the target is Worker.run or Sub.run
    //   SUBSTITUTE_TARGET off, Sub.run  -> no question, the target is Sub.run
    List<ModPlanQuestion> substitutionQuestions = substitutes ? createQuestionsBeforeSubstitute(subject, element) : List.of();
    return chainBuilder.askAll(substitutionQuestions, afterSubstitution -> {
      // PSI can change while the user answers.
      PsiElement current = subject.element();
      if (current == null) return afterSubstitution.passValue(null);
      PsiElement renamed = substitutes ? substitute(current, afterSubstitution.getRequest().optionValues()) : current;
      if (renamed == null) return afterSubstitution.passValue(null);
      // The same element keeps the pointer of the request: the engine compares pointers by identity, and then keeps the owner.
      SymbolPointer target = renamed == current ? subject : SymbolPointer.of(renamed);
      return afterSubstitution.passValue(new Substitution(target, newName));
    });
  }

  /** @return the questions to ask before {@link #substitute}, such as the one about the base method of an override */
  @RequiresReadLock
  protected @NotNull @Unmodifiable List<ModPlanQuestion> createQuestionsBeforeSubstitute(@NotNull SymbolPointer subject,
                                                                                         @NotNull PsiElement element) {
    return List.of();
  }

  /**
   * @param answers the answers of the request, with the ones of {@link #createQuestionsBeforeSubstitute}
   * @return the element to rename instead of {@code element}, as {@code substituteElementToRename} of the processor with no editor;
   * null refuses the rename
   */
  @RequiresReadLock
  protected @Nullable PsiElement substitute(@NotNull PsiElement element, @NotNull ModPlanOptionValues answers) {
    return element;
  }

  /** @return what keeps the search options of {@code target} between the runs, as the rename dialog does; null if nothing keeps them */
  @Override
  @RequiresReadLock
  public @Nullable ModPlanQuestion.Storage searchStorage(@NotNull SymbolPointer target) {
    return null;
  }

  /**
   * Adds what {@link #prepareRenaming} renames with {@code subject}, after the questions of {@link #createQuestionsBeforePrepare}.
   * It passes if the subject is gone, is not renamed, or {@link #shouldPrepareWith} says no.
   * <p>
   * For example, the accessor {@code getFirst} of the Kotlin property {@code first} becomes {@code getSecond}: the question asks
   * whether the other accessor is renamed too, and with "yes" {@code prepareRenaming} adds {@code setFirst} with {@code setSecond}.
   * The result is the given elements and the setter. An element that is renamed already keeps its name.
   */
  @Override
  public @NotNull ModPlanChain<ElementsForRename> prepare(@NotNull ModPlanChainBuilder chainBuilder,
                                                          @NotNull SymbolPointer subject,
                                                          @NotNull ModPlanRenameProvider owner,
                                                          @NotNull ElementsForRename elementsForRename) {
    PsiElement element = subject.element();
    String newName = elementsForRename.newNameOf(subject);
    // Nothing to add: the subject is gone, it is not renamed, or this provider does not add to its rename.
    if (element == null || newName == null || !shouldPrepareWith(subject, owner)) return chainBuilder.passValue(elementsForRename);
    return chainBuilder.askAll(createQuestionsBeforePrepare(element, newName), afterQuestions -> {
      PsiElement current = subject.element();
      if (current == null) return afterQuestions.passValue(elementsForRename);
      ModPlanOptionValues answers = afterQuestions.getRequest().optionValues();
      Map<PsiElement, String> renamed = new LinkedHashMap<>();
      // The hook gets the map of the legacy prepareRenaming: the element itself, and it adds the others.
      //   before: {getFirst -> getSecond}
      //   after:  {getFirst -> getSecond, setFirst -> setSecond}  -> setFirst is added
      renamed.put(current, newName);
      prepareRenaming(current, newName, renamed, answers);
      ElementsForRename result = elementsForRename;
      for (Map.Entry<PsiElement, String> entry : renamed.entrySet()) {
        // The element itself is in the result already. plus does not change the name of an element that is renamed already.
        //   setFirst is renamed to setOther already  -> it stays setOther
        if (entry.getKey() != current) {
          result = result.plus(SymbolPointer.of(entry.getKey()), entry.getValue());
        }
      }
      return afterQuestions.passValue(result);
    });
  }

  /**
   * @return whether {@link #prepareRenaming} adds to the rename of {@code subject}, as the legacy rename lets every processor that can
   * process an element add to its rename; by default, if this provider is {@code owner}
   *
   * @param owner the owner of {@code subject}, see {@link #isOwner}
   */
  @RequiresReadLock
  protected boolean shouldPrepareWith(@NotNull SymbolPointer subject, @NotNull ModPlanRenameProvider owner) {
    return owner == this;
  }

  /** @return the questions to ask before {@link #prepareRenaming}, as the dialogs of {@code prepareRenaming} of the processor */
  @RequiresReadLock
  protected @NotNull @Unmodifiable List<ModPlanQuestion> createQuestionsBeforePrepare(@NotNull PsiElement element,
                                                                                      @NotNull String newName) {
    return List.of();
  }

  /**
   * Adds what {@code prepareRenaming} of the processor renames with {@code element} to {@code renamed}.
   *
   * @param answers the answers of the request, with the ones of {@link #createQuestionsBeforePrepare}
   */
  protected void prepareRenaming(@NotNull PsiElement element,
                                 @NotNull String newName,
                                 @NotNull Map<PsiElement, String> renamed,
                                 @NotNull ModPlanOptionValues answers) {
  }

  /** @return the usages of {@code element}, as the legacy rename finds them with the processor, see {@link ModPlanRenameEditsUtil#filterOwnUsages} */
  protected abstract @NotNull List<UsageInfo> findUsagesOf(@NotNull PsiElement element,
                                                           @NotNull String newName,
                                                           @NotNull ModPlanRequest request,
                                                           @NotNull Map<PsiElement, String> renamed);

  /**
   * @return the conflicts of the new names that the legacy rename finds for the element it starts from: the ones of {@code element}, the
   * target. {@link #analyze(SymbolPointer, ElementsForRename, List)} adds them as broken conflicts. By default, none.
   */
  @RequiresBackgroundThread
  protected @NotNull MultiMap<PsiElement, @DialogMessage String> findNameConflicts(@NotNull PsiElement element,
                                                                                  @NotNull String newName,
                                                                                  @NotNull Map<PsiElement, String> renamed) {
    return new MultiMap<>();
  }

  /** The search of the usages of a subject: the usages of {@code findUsagesOf}. */
  @Override
  public @NotNull @Unmodifiable List<UsageInfo> findUsages(@NotNull SymbolPointer subject,
                                                           @NotNull ElementsForRename elementsForRename,
                                                           @NotNull ModPlanRequest request) {
    PsiElement element = subject.element();
    String newName = elementsForRename.newNameOf(subject);
    Map<PsiElement, String> renamed = elementsForRename.elements();
    if (element == null || newName == null || renamed == null) return List.of();
    return findUsagesOf(element, newName, request, renamed);
  }

  /**
   * The edits of {@link #analyze(PsiElement, String, List, Map)}. The target also gets the conflicts of
   * {@link #findNameConflicts(PsiElement, String, Map)}.
   * <p>
   * Only the target, the first subject, gets the conflicts of the names: the legacy rename asks for them once, for the element it
   * starts from. For example, {@code target.txt} is renamed with {@code other.txt}, and a file with the new name of
   * {@code target.txt} exists: the conflict is in the analysis of {@code target.txt}, not in the one of {@code other.txt}.
   */
  @Override
  @RequiresBackgroundThread
  public @NotNull ModPlanAnalysisResult analyze(@NotNull SymbolPointer subject,
                                                @NotNull ElementsForRename elementsForRename,
                                                @NotNull List<UsageInfo> keptUsages) {
    PsiElement element = subject.element();
    String newName = elementsForRename.newNameOf(subject);
    Map<PsiElement, String> renamed = elementsForRename.elements();
    if (element == null || newName == null || renamed == null) {
      return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
    }
    ModPlanAnalysisResult result = analyze(element, newName, keptUsages, renamed);
    // A refusal, or not the target: nothing to add. Only the target gets the conflicts of the names.
    //   target.txt -> x.txt, other.txt -> y.txt, a file x.txt exists
    //   analyze(target.txt)  -> the conflict of the names
    //   analyze(other.txt)   -> no conflict of names
    if (!(result instanceof ModPlanAnalysisResult.Found(List<ModPlanEdit> edits, ModPlanConflicts conflicts)) ||
        !subject.isSameSymbol(elementsForRename.subjects().getFirst())) {
      return result;
    }
    ModPlanConflicts.Builder conflictsOfNames = ModPlanConflicts.builder();
    for (Map.Entry<PsiElement, Collection<@DialogMessage String>> entry : findNameConflicts(element, newName, renamed).entrySet()) {
      for (@DialogMessage String message : entry.getValue()) {
        conflictsOfNames.broken(entry.getKey(), message);
      }
    }
    // The conflicts of the names come first in the list, then the ones of the usages.
    return new ModPlanAnalysisResult.Found(edits, conflictsOfNames.build().merge(conflicts));
  }

  /**
   * The edits of the rename of {@code element} and of its {@code usages}, as {@code renameElement} of the processor writes them: the
   * edits of the references, then of the declaration, then of each {@link ModPlanWritableUsageInfo}, as the legacy rename resolves the
   * collisions after the rename. A non-code usage gets its new text after every PSI edit. A collision that cannot be resolved is a broken
   * conflict. {@code usages} are the ones that the user did not exclude.
   * <p>
   * What each usage gives:
   * <ul>
   *   <li>a reference, see {@link #filterReferences}: an edit that gives it the new name;</li>
   *   <li>a {@link ModPlanWritableUsageInfo}: its own edits; a broken conflict if it cannot be written on a copy;</li>
   *   <li>a non-code usage: a text replacement, and a place that the preview shows;</li>
   *   <li>a collision that cannot be resolved: a broken conflict with its description, and no edit.</li>
   * </ul>
   * For example, the parameter {@code param} of {@code m} becomes {@code myInnerField}, and the class has the field
   * {@code myInnerField}. The usages are the read {@code param}, the read {@code myInnerField} of the field, which the new name of
   * the parameter hides, and the word {@code param} in a comment. The edits, in order: the read {@code param} becomes
   * {@code myInnerField}; the declaration becomes {@code myInnerField}; the read of the field becomes {@code this.myInnerField}, the
   * edit of its usage; the comment gets the new word.
   *
   * @return the edits and the conflicts; a {@code NOT_SUPPORTED} refusal if a reference cannot get the new name
   */
  @RequiresReadLock
  protected @NotNull ModPlanAnalysisResult analyze(@NotNull PsiElement element,
                                                   @NotNull String newName,
                                                   @NotNull List<UsageInfo> usages,
                                                   @NotNull Map<PsiElement, String> renamed) {
    // The references get the new name. Null: a reference that cannot be written by name.
    //   the read param  -> myInnerField
    List<ModPlanEdit> referenceEdits = createReferenceEdits(element, newName, filterReferences(usages, renamed), renamed);
    if (referenceEdits == null) return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED);
    List<ModPlanEdit> edits = new ArrayList<>(referenceEdits);
    // The declaration, after its references, as renameElement does.
    //   the parameter param of m  -> myInnerField
    edits.addAll(createDeclarationEdits(element, newName));
    ModPlanConflicts.Builder conflicts = ModPlanConflicts.builder();
    // The usages with their own edits, such as a qualifier that resolves a collision. They go after the rename.
    //   the read myInnerField of the field, hidden now  -> this.myInnerField
    for (UsageInfo usage : usages) {
      PsiElement usageElement = usage.getElement();
      if (usageElement == null) continue;
      if (usage instanceof ModPlanWritableUsageInfo editable) {
        List<ModPlanEdit> usageEdits = editable.asModPlanEdits(newName, renamed);
        if (usageEdits == null) {
          conflicts.broken(usageElement, RefactoringBundle.message("rename.usage.unmodifiable"));
        }
        else {
          edits.addAll(usageEdits);
        }
      }
    }
    // The text of comments and strings, after every PSI edit. A collision that cannot be resolved gives a conflict, no edit.
    //   the word param in a comment  -> the word myInnerField
    for (UsageInfo usage : usages) {
      PsiElement usageElement = usage.getElement();
      if (usageElement == null) continue;
      if (usage instanceof NonCodeUsageInfo nonCode) {
        SmartPsiFileRange place = SmartPointersKt.createSmartFileRange(usageElement, nonCode.getRangeInElement());
        if (place != null) edits.add(new ModPlanEdit.ReplaceText(place, nonCode.newText));
        // A record of a place in a comment, a string or a non-code file that the plan changes: the preview shows it,
        // and it needs no confirmation.
        conflicts.changedNonCodeUsage(usageElement, nonCode.getRangeInElement());
      }
      else if (usage instanceof UnresolvableCollisionUsageInfo collision) {
        conflicts.broken(usageElement, collision.getDescription());
      }
    }
    return new ModPlanAnalysisResult.Found(edits, conflicts.build());
  }

  /**
   * @return the edits of {@code references}, the references among the usages, see {@link #filterReferences}: by default each one gets
   * the new name, see {@link ModPlanRenameEditsUtil#createReferenceEdits}; null to refuse the plan with {@code NOT_SUPPORTED}
   */
  @RequiresReadLock
  protected @Nullable List<ModPlanEdit> createReferenceEdits(@NotNull PsiElement element,
                                                             @NotNull String newName,
                                                             @NotNull List<UsageInfo> references,
                                                             @NotNull Map<PsiElement, String> renamed) {
    return ModPlanRenameEditsUtil.createReferenceEdits(references, newName);
  }

  /**
   * @return the usages of {@code usages} that refer to the renamed element: no non-code usage, no collision that cannot be resolved, no
   * {@link ModPlanWritableUsageInfo}, no renamed element. Every other usage is a reference, as {@link RenameUtilBase#rename} writes it
   * <p>
   * For example, for the rename of the parameter {@code param} to {@code myInnerField}: the read {@code param} is a reference. The word
   * {@code param} in a comment is not, it is a non-code usage. The read of the field {@code myInnerField} that the new name hides is
   * not, it has its own edit. A usage at an element that the run renames too, such as a getter, is not: that element is a subject of
   * its own.
   */
  @RequiresReadLock
  protected static @NotNull List<UsageInfo> filterReferences(@NotNull List<UsageInfo> usages, @NotNull Map<PsiElement, String> renamed) {
    List<UsageInfo> result = new ArrayList<>();
    for (UsageInfo usage : usages) {
      PsiElement usageElement = usage.getElement();
      // What is left is a reference: not a text occurrence, not a collision, not a usage with its own edit, not a renamed element.
      //   the read param                -> a reference
      //   the word param in a comment   -> not, a text occurrence
      //   the read of the hidden field  -> not, it has its own edit
      if (usageElement != null && !(usage instanceof NonCodeUsageInfo) && !(usage instanceof UnresolvableCollisionUsageInfo) &&
          !(usage instanceof ModPlanWritableUsageInfo) && !renamed.containsKey(usageElement)) {
        result.add(usage);
      }
    }
    return result;
  }

  /**
   * @return the edits that rename the declaration of {@code element}.
   */
  protected @NotNull List<ModPlanEdit> createDeclarationEdits(@NotNull PsiElement element, @NotNull String newName) {
    // The element writes its own edits.
    if (element instanceof ModPlanRenameableElement renameable) return renameable.createNameEdits(newName);
    // A model target that declares its name range, such as a DOM element.
    //   a DOM element with a name range  -> the range of the name gets the new text
    if (element instanceof PomTargetPsiElement pomElement && pomElement.getTarget() instanceof PsiDeclaredTarget declaredTarget) {
      ModPlanEdit edit = ModPlanRenameEditsUtil.createDeclaredTargetEdit(declaredTarget, newName);
      if (edit != null) return List.of(edit);
    }
    // A model target of no file has no text of its own: no edit. This follows case 2 on purpose: a declared target whose edit is null
    // comes here, and falls to the next cases if it has a file.
    if (element instanceof PomTargetPsiElement && element.getContainingFile() == null) return List.of();
    // A light element whose source has another name has no text of its own: the subject of the source renames the source.
    //   the Lombok getter getName of the field name  -> no edit, the field is renamed by its own subject
    PsiElement source = element.getNavigationElement();
    if (!element.isPhysical() && source != element && source instanceof PsiNamedElement namedSource &&
        element instanceof PsiNamedElement named && !Objects.equals(namedSource.getName(), named.getName())) {
      return List.of();
    }
    // Any other element.
    //   a Java field  -> setName
    return List.of(ModPlanRenameEditsUtil.createDeclarationEdit(element, newName));
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename;

import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.PsiDeclaredTarget;
import com.intellij.psi.ElementManipulators;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.impl.source.resolve.reference.impl.PsiMultiReference;
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference;
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.rename.BindablePsiReference;
import com.intellij.refactoring.rename.FragmentaryPsiReference;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo;
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory;
import com.intellij.refactoring.util.TextOccurrencesUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Static helpers for the providers that edit with the legacy {@code UsageInfo}s, which the search of the legacy rename or move finds, see
 * {@link #ownUsages}. Every edit here carries out a decision of the analysis.
 * <p>
 * An edit resolves nothing in the copy it writes, with two exceptions. {@link #createReferenceEdits} computes the path of a file reference
 * to its target. {@link #bindingEdits} calls {@link PsiReference#bindToElement}, which resolves in the copy.
 */
@ApiStatus.Internal
public final class ModPlanRenameUtil {
  private ModPlanRenameUtil() {
  }

  /**
   * @param searchStorage keeps the answers about the search in comments and in text occurrences, as the rename dialog does; null if no
   *                      setting keeps them
   * @return the standard questions of the rename of {@code target}, as the rename dialog shows them: one form of the search in comments,
   * and in text occurrences where they can be searched; then, if a factory with a checkbox renames something with the target, one form
   * that chooses the factories, see {@link ModPlanRenameOptions#RENAMERS}, kept in their settings. Which elements a renamer renames, the
   * engine asks later, with one {@code RelatedRenamesQuestion} for each renamer
   */
  @RequiresReadLock
  public static @NotNull @Unmodifiable List<ModPlanQuestion> renameQuestions(@NotNull PsiElement target,
                                                                            @Nullable ModPlanQuestion.Storage searchStorage) {
    List<ModPlanQuestion> questions = new ArrayList<>();
    List<ModPlanOption<?>> searchOptions = TextOccurrencesUtil.isSearchTextOccurrencesEnabled(target)
                                           ? List.of(ModPlanRenameOptions.SEARCH_IN_COMMENTS, ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES)
                                           : List.of(ModPlanRenameOptions.SEARCH_IN_COMMENTS);
    questions.add(ModPlanQuestion.Form.of(searchOptions, searchStorage));
    DumbService dumbService = DumbService.getInstance(target.getProject());
    List<AutomaticRenamerFactory> factoriesWithCheckbox = ContainerUtil.filter(
      AutomaticRenamerFactory.EP_NAME.getExtensionList(),
      factory -> factory.getOptionId() != null && factory.getOptionName() != null && dumbService.isUsableInCurrentContext(factory) &&
                 factory.isApplicable(target));
    if (factoriesWithCheckbox.isEmpty()) return List.copyOf(questions);
    Map<String, ModPlanQuestion.Choice> choicesById = new LinkedHashMap<>();
    for (AutomaticRenamerFactory factory : factoriesWithCheckbox) {
      String id = Objects.requireNonNull(factory.getOptionId());
      choicesById.putIfAbsent(id, new ModPlanQuestion.Choice(id, Objects.requireNonNull(factory.getOptionName()), null));
    }
    OptPane pane = OptPane.pane(OptPane.multiSelector(ModPlanRenameOptions.RENAMERS.getId(), List.copyOf(choicesById.values()),
                                                      OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY));
    questions.add(new ModPlanQuestion.Form(pane, List.of(ModPlanRenameOptions.RENAMERS),
                                           new RenamersStorage(List.copyOf(choicesById.keySet()), factoriesWithCheckbox)));
    return List.copyOf(questions);
  }

  /**
   * @return the edit that renames a named element; a file or a directory is moved to its new name
   */
  @RequiresReadLock
  public static @NotNull ModPlanEdit createDeclarationEdit(@NotNull PsiElement element, @NotNull String newName) {
    if (element instanceof PsiFileSystemItem item) {
      VirtualFile file = item.getVirtualFile();
      VirtualFile parent = file == null ? null : file.getParent();
      if (file != null && parent != null) {
        return new ModPlanEdit.Move(file, parent, newName);
      }
    }
    // A light element, such as the field of a Kotlin enum entry, is renamed through its source, as its setName renames the source.
    PsiElement source = element.getNavigationElement();
    PsiElement written = !element.isPhysical() && source != element && source.isPhysical() && source instanceof PsiNamedElement ? source : element;
    return ModPlanEdit.update(written, copy -> ((PsiNamedElement)copy).setName(newName));
  }

  /**
   * A model target, such as a DOM element, writes its name through its model in the legacy rename. A copy has no model, so the edit
   * replaces the name range of the target in its navigation element, with the manipulator of that element.
   *
   * @return the edit that renames {@code target}, or null if its navigation element has no name range or no manipulator
   */
  @RequiresReadLock
  public static @Nullable ModPlanEdit createDeclaredTargetEdit(@NotNull PsiDeclaredTarget target, @NotNull String newName) {
    PsiElement navigationElement = target.getNavigationElement();
    TextRange range = target.getNameIdentifierRange();
    if (range == null || !navigationElement.isPhysical() || ElementManipulators.getManipulator(navigationElement) == null) return null;
    return ModPlanEdit.update(navigationElement, copy -> ElementManipulators.getManipulator(copy).handleContentChange(copy, range, newName));
  }

  /**
   * @return the edits that give {@code references} the new name: one {@link ModPlanEdit.UpdateRange} for each range of a reference in
   * its file, so an earlier edit can move the reference or build its element again. The write finds every reference of the range before
   * it renames the first one, as the rename changes the range: the getter and the setter of {@code a.size++}.
   * <p>
   * A {@link FileReference} to a file or a directory is bound to it, which still has the old name, and then its segment gets the new
   * name. The legacy rename binds it after the rename, and a rename keeps the directory, so the two paths differ only in that segment.
   * The bind can change the count of the segments before the target, so the segment is counted from the end of the path.
   * <p>
   * Null if a reference cannot get the new name, see {@link #isRenamedByName}
   */
  @RequiresReadLock
  public static @Nullable List<ModPlanEdit> createReferenceEdits(@NotNull List<UsageInfo> references, @NotNull String newName) {
    return editsAtPlaces(
      references, ModPlanRenameUtil::isRenamedByName,
      usage -> {
        PsiReference reference = Objects.requireNonNull(usage.getReference());
        return reference instanceof FileReference && reference.resolve() instanceof PsiFileSystemItem target
               ? SmartPointerManager.getInstance(reference.getElement().getProject()).createSmartPsiElementPointer(target)
               : null;
      },
      (reference, boundTarget) -> {
        PsiFileSystemItem target = boundTarget == null ? null : boundTarget.getElement();
        if (target != null && reference instanceof FileReference fileReference) {
          bindAndRename(fileReference, target, newName);
        }
        else {
          reference.handleElementRename(newName);
        }
      });
  }

  /**
   * @return the edits that write {@code references} with {@code write}, placed as {@link #createReferenceEdits(List, String)} places them:
   * one {@link ModPlanEdit.UpdateRange} for each range. The caller writes the whole reference, so it is not bound, and only the copy must
   * find it again, see {@link #indexAt}. Null if the copy cannot find a reference.
   * <pre>{@code
   * // Kotlin: bean.count = bean.count + 1; getCount is renamed to getHit, setCount keeps its name
   * createReferenceEdits(accesses, reference -> renameJavaPropertyAccess(reference, "getHit", null))
   * // after: bean.setCount(bean.hit + 1)
   * }</pre>
   */
  @ApiStatus.Internal
  @RequiresReadLock
  public static @Nullable List<ModPlanEdit> createReferenceEdits(@NotNull List<UsageInfo> references,
                                                                 @NotNull Consumer<? super PsiReference> write) {
    return editsAtPlaces(references, reference -> indexAt(reference) >= 0, usage -> null, (reference, ignored) -> write.accept(reference));
  }

  private static <T> @Nullable List<ModPlanEdit> editsAtPlaces(@NotNull List<UsageInfo> references,
                                                               @NotNull Predicate<? super PsiReference> isWritable,
                                                               @NotNull Function<? super UsageInfo, ? extends T> payloadOf,
                                                               @NotNull BiConsumer<? super PsiReference, ? super T> write) {
    Map<Pair<PsiFile, TextRange>, Map<Integer, T>> boundTargetsByPlace = new LinkedHashMap<>();
    for (UsageInfo usage : references) {
      PsiReference reference = usage.getReference();
      if (reference == null || !isWritable.test(reference)) return null;
      PsiFile file = reference.getElement().getContainingFile();
      Pair<PsiFile, TextRange> place = Pair.create(file, rangeInFile(reference));
      T boundTarget = payloadOf.apply(usage);
      boundTargetsByPlace.computeIfAbsent(place, _ -> new LinkedHashMap<>()).put(indexAt(reference), boundTarget);
    }
    List<ModPlanEdit> result = new ArrayList<>();
    for (Map.Entry<Pair<PsiFile, TextRange>, Map<Integer, T>> entry : boundTargetsByPlace.entrySet()) {
      PsiFile file = entry.getKey().getFirst();
      SmartPsiFileRange place =
        SmartPointerManager.getInstance(file.getProject()).createSmartPsiFileRangePointer(file, entry.getKey().getSecond());
      Map<Integer, T> boundTargets = new LinkedHashMap<>(entry.getValue());
      result.add(new ModPlanEdit.UpdateRange(place, (copy, range) -> {
        List<PsiReference> referencesOfRange = referencesAt(copy, range);
        Map<PsiReference, T> renamedReferences = new LinkedHashMap<>();
        for (Map.Entry<Integer, T> indexEntry : boundTargets.entrySet()) {
          int index = indexEntry.getKey();
          if (index >= referencesOfRange.size()) {
            throw new IncorrectOperationException("No reference at " + range + " in " + copy);
          }
          renamedReferences.put(referencesOfRange.get(index), indexEntry.getValue());
        }
        renamedReferences.forEach(write);
      }));
    }
    return result;
  }

  /**
   * The edits bind each reference to the element that {@code targetOf} gives for its usage. The bind resolves in the copy of the file.
   * <p>
   * The edit of a place finds every reference of the place again in the copy before it binds the first, as
   * {@link #createReferenceEdits} does.
   *
   * @param targetOf gives the element that a reference of the usage refers to after the edit
   * @return one {@link ModPlanEdit.UpdateRange} for each place; null if a usage has no reference or the write cannot find it again,
   * see {@link #indexAt}
   */
  @RequiresReadLock
  public static @Nullable List<ModPlanEdit> bindingEdits(@NotNull List<UsageInfo> references,
                                                         @NotNull Function<? super UsageInfo, ? extends PsiElement> targetOf) {
    return editsAtPlaces(references, reference -> indexAt(reference) >= 0, usage -> usage,
                         (reference, usage) -> reference.bindToElement(targetOf.apply(usage)));
  }

  private static void bindAndRename(@NotNull FileReference reference, @NotNull PsiFileSystemItem target, @NotNull String newName) {
    FileReferenceSet referenceSet = reference.getFileReferenceSet();
    int segmentsAfter = referenceSet.getAllReferences().length - 1 - reference.getIndex();
    int setStart = referenceSet.getStartInElement();
    PsiElement bound;
    try {
      bound = reference.bindToElement(target);
    }
    catch (IncorrectOperationException e) {
      // As RenameUtilBase.renameReference: a reference that cannot be bound gets the new name.
      reference.handleElementRename(newName);
      return;
    }
    for (PsiReference boundReference : bound.getReferences()) {
      if (boundReference.getClass() == reference.getClass()) {
        FileReference boundFileReference = (FileReference)boundReference;
        if (boundFileReference.getFileReferenceSet().getStartInElement() == setStart) {
          FileReference[] boundSegments = boundFileReference.getFileReferenceSet().getAllReferences();
          int targetIndex = boundSegments.length - 1 - segmentsAfter;
          if (targetIndex < 0) break;
          boundSegments[targetIndex].handleElementRename(newName);
          return;
        }
      }
    }
    throw new IncorrectOperationException("No segment of " + target + " in " + bound);
  }

  /**
   * @return whether {@link #createReferenceEdits} writes {@code reference} as the legacy rename does. The legacy rename binds a
   * {@link BindablePsiReference} to the renamed element after the write, see {@code RenameUtilBase.renameReference}. A fragment-only
   * reference gets the new name there too. A {@link FileReference} to a file or a directory is bound, then renamed. False for another
   * bindable reference, and if the write cannot find the reference again in the copy, see {@link #indexAt}.
   */
  @RequiresReadLock
  public static boolean isRenamedByName(@NotNull PsiReference reference) {
    if (indexAt(reference) < 0) return false;
    if (!(reference instanceof BindablePsiReference)) return true;
    if (reference instanceof FragmentaryPsiReference fragmentary && fragmentary.isFragmentOnlyRename()) return true;
    return reference instanceof FileReference && reference.resolve() != null;
  }

  /**
   * @return the references at exactly {@code range} of {@code file}, as {@code MoveRenameUsageInfo.getReference} finds a reference again:
   * the ones of the elements at the range, from the leaf to the root and in the order of their providers, or else the ones that
   * {@code findReferenceAt} gives at the range. The copy of a file has the same text, so it gives the same references in the same order.
   */
  private static @NotNull List<PsiReference> referencesAt(@NotNull PsiFile file, @NotNull TextRange range) {
    List<PsiReference> references = new ArrayList<>();
    for (PsiElement element = file.findElementAt(range.getStartOffset());
         element != null && !(element instanceof PsiFile);
         element = element.getParent()) {
      int elementStart = element.getTextRange().getStartOffset();
      references.addAll(ContainerUtil.filter(element.getReferences(),
                                             reference -> reference.getRangeInElement().shiftRight(elementStart).equals(range)));
    }
    if (!references.isEmpty()) return references;
    PsiReference found = file.findReferenceAt(range.getStartOffset());
    PsiReference[] foundReferences = found instanceof PsiMultiReference multiReference ? multiReference.getReferences()
                                                                                        : found == null ? PsiReference.EMPTY_ARRAY
                                                                                                        : new PsiReference[]{found};
    return ContainerUtil.filter(foundReferences, reference -> rangeInFile(reference).equals(range));
  }

  private static @NotNull TextRange rangeInFile(@NotNull PsiReference reference) {
    return reference.getRangeInElement().shiftRight(reference.getElement().getTextRange().getStartOffset());
  }

  /**
   * A search can make its own reference object. Then the index is the one of the first reference of the same class at the range.
   *
   * @return the index of {@code reference} among the references at its range, see {@link #referencesAt}; -1 if the range has no
   * reference, or if several references have the range and none of them is {@code reference} or has its class
   */
  private static int indexAt(@NotNull PsiReference reference) {
    PsiFile file = reference.getElement().getContainingFile();
    if (file == null) return -1;
    List<PsiReference> references = referencesAt(file, rangeInFile(reference));
    if (references.size() <= 1) return references.size() - 1;
    int index = ContainerUtil.indexOfIdentity(references, reference);
    return index >= 0 ? index : ContainerUtil.indexOf(references, other -> other.getClass() == reference.getClass());
  }

  /**
   * @return whether {@code RenamePsiElementProcessor.forElement} gives {@code element} to a processor of the class of {@code processor}.
   * It asks {@code processor} first, so the provider of another processor runs no scan of the processors. In dumb mode a processor that is
   * not dumb-aware is not asked, as {@code forElement} does not ask it either.
   */
  @RequiresReadLock
  public static boolean isGivenToProcessor(@NotNull PsiElement element, @NotNull RenamePsiElementProcessor processor) {
    if (DumbService.getInstance(element.getProject()).isUsableInCurrentContext(processor) && !processor.canProcessElement(element)) {
      return false;
    }
    return RenamePsiElementProcessor.forElement(element).getClass() == processor.getClass();
  }

  /**
   * @param usages what the search of {@code element} found, as {@code RenameUtil.findUsages} finds them
   * @return the usages of {@code usages} that belong to {@code element}: as in the legacy rename, a usage belongs to the element it refers
   * to, so the calls of an overrider that the search of a method also finds are the overrider's; and the collisions that the search found
   * that refer to no renamed element, such as the declaration that the new name redeclares, which the legacy rename takes as conflicts too
   */
  @RequiresReadLock
  public static @NotNull @Unmodifiable List<UsageInfo> ownUsages(@NotNull PsiElement element,
                                                                 @NotNull Map<PsiElement, String> renamed,
                                                                 @NotNull List<UsageInfo> usages) {
    MultiMap<PsiElement, UsageInfo> classified = RenameProcessor.classifyUsages(renamed.keySet(), usages);
    List<UsageInfo> result = new ArrayList<>(classified.get(element));
    Set<UsageInfo> classifiedUsages = new HashSet<>(classified.values());
    for (UsageInfo usage : usages) {
      if (usage instanceof UnresolvableCollisionUsageInfo && !classifiedUsages.contains(usage)) {
        result.add(usage);
      }
    }
    return List.copyOf(result);
  }

  /**
   * Keeps the choice of the factories in their settings, as the checkboxes of the rename dialog do. The start value also turns on the
   * factories with no checkbox, which the form does not show.
   *
   * @param askedIds  the ids that the form shows
   * @param factories the factories with a checkbox of the form
   */
  private record RenamersStorage(@NotNull List<String> askedIds, @NotNull List<AutomaticRenamerFactory> factories)
    implements ModPlanQuestion.Storage {
    @Override
    public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues options) {
      Set<String> enabledIds = ModPlanRenameOptions.renamerIds(AutomaticRenamerFactory::isEnabled);
      ModPlanOptionValues withEnabledIds = ModPlanRenameOptions.withRenamers(options, enabledIds);
      return withEnabledIds.withChosenKeys(ModPlanRenameOptions.RENAMERS, askedIds, ContainerUtil.filter(askedIds, enabledIds::contains));
    }

    @Override
    public void store(@NotNull ModPlanOptionValues answers) {
      Set<String> chosenIds = ModPlanRenameOptions.renamerIds(answers);
      for (AutomaticRenamerFactory factory : factories) {
        factory.setEnabled(chosenIds.contains(factory.getOptionId()));
      }
    }
  }
}

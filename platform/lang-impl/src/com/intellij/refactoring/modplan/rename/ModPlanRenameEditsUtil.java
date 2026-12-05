// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename;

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
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.impl.source.resolve.reference.impl.PsiMultiReference;
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference;
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.rename.BindablePsiReference;
import com.intellij.refactoring.rename.FragmentaryPsiReference;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo;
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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Static helpers for the providers of the ModPlan rename: the edits of the references and of the declaration, and what a provider checks
 * before it makes them. The engine does not use them; its own helpers are in {@code ModPlanRenameEngineUtil.kt}. Every edit here carries
 * out a decision of the analysis.
 * <p>
 * An edit resolves nothing in the copy it writes, with two exceptions. {@link #createReferenceEdits} computes the path of a file reference
 * to its target. {@link #createBindingEdits} calls {@link PsiReference#bindToElement}, which resolves in the copy.
 */
@ApiStatus.Internal
public final class ModPlanRenameEditsUtil {
  private ModPlanRenameEditsUtil() {
  }

  /**
   * @return the edit that renames a named element; a file or a directory is moved to its new name
   * <p>
   * For example: the file {@code a.txt} gets {@code Move(a.txt, its directory, "b.txt")}; a Java field gets an edit that calls
   * {@code setName} on its copy; a light element with a physical source, such as the field of a Kotlin enum entry, gets the edit of
   * the source.
   */
  @RequiresReadLock
  public static @NotNull ModPlanEdit createDeclarationEdit(@NotNull PsiElement element, @NotNull String newName) {
    // A file or a directory is renamed in the file system, not in PSI.
    //   a.txt -> b.txt  -> Move(a.txt, its directory, "b.txt")
    if (element instanceof PsiFileSystemItem item) {
      VirtualFile file = item.getVirtualFile();
      VirtualFile parent = file == null ? null : file.getParent();
      if (file != null && parent != null) {
        return new ModPlanEdit.Move(file, parent, newName);
      }
    }
    // A light element, such as the field of a Kotlin enum entry, is renamed through its source, as its setName renames the source.
    //   the light field of a Kotlin enum entry  -> setName on the enum entry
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
    // An identity map: UsageInfo.equals calls two usage objects equal if they point to one element and range.
    Map<UsageInfo, SmartPsiElementPointer<PsiFileSystemItem>> fileTargets = new IdentityHashMap<>();
    // Before the write: each reference must be writable by name, see isRenamedByName. The target of a file reference
    // is resolved here, in the real file, as an edit resolves nothing in the copy.
    //   "./a.txt" in dir/near.xml  -> remembers the pointer to dir/a.txt
    //   w.run()                    -> nothing to remember
    for (UsageInfo usage : references) {
      PsiReference reference = usage.getReference();
      if (reference == null || !isRenamedByName(reference)) return null;
      if (reference instanceof FileReference && reference.resolve() instanceof PsiFileSystemItem target) {
        fileTargets.put(usage, SmartPointerManager.getInstance(reference.getElement().getProject()).createSmartPsiElementPointer(target));
      }
    }
    return createEditsAtPlaces(references, (usage, reference) -> {
      SmartPsiElementPointer<PsiFileSystemItem> targetPointer = fileTargets.get(usage);
      PsiFileSystemItem target = targetPointer == null ? null : targetPointer.getElement();
      // In the write: a file reference is bound to its target, then renamed; any other reference gets the new name.
      //   "./a.txt"  -> bound to dir/a.txt, then the segment becomes b.txt
      //   w.run()    -> handleElementRename("execute")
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
   * find it again, see {@link #findIndexAt}. Null if the copy cannot find a reference.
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
    return createEditsAtPlaces(references, (usage, reference) -> write.accept(reference));
  }

  /**
   * Several references can have one range, and a write changes the range. So the usages are grouped by the range of their reference,
   * and each range gets one edit that writes all its references.
   * <p>
   * For example, {@code a.size++} has two references at the range of {@code size}, to the getter and to the setter. They get one edit.
   * The edit finds both references in the copy and then calls {@code write} twice.
   *
   * @param write writes the reference of the copy that stands where the reference of the usage stood
   * @return one {@link ModPlanEdit.UpdateRange} for each range; null if a usage has no reference or the copy cannot find the reference
   * again, see {@link #findIndexAt}
   */
  private static @Nullable List<ModPlanEdit> createEditsAtPlaces(@NotNull List<UsageInfo> references,
                                                                 @NotNull BiConsumer<? super UsageInfo, ? super PsiReference> write) {
    Map<Pair<PsiFile, TextRange>, Map<Integer, UsageInfo>> usagesByPlace = new LinkedHashMap<>();
    for (UsageInfo usage : references) {
      PsiReference reference = usage.getReference();
      // The reference object does not live in the copy. Its index among the references at its range does.
      //   a.size++, the references at size: [getter, setter]  -> the setter has the index 1
      int index = reference == null ? -1 : findIndexAt(reference);
      if (index < 0) return null;
      // One edit for a range: the first write changes the range, and the next reference would not be found there.
      //   a.size++, a new name of another length than size: the first write moves the end of the range
      //   -> the setter is found before the first write
      Pair<PsiFile, TextRange> place = Pair.create(reference.getElement().getContainingFile(), getRangeInFile(reference));
      usagesByPlace.computeIfAbsent(place, _ -> new LinkedHashMap<>()).put(index, usage);
    }
    List<ModPlanEdit> result = new ArrayList<>();
    usagesByPlace.forEach(
      (place, usagesByIndex) -> result.add(createEditAtPlace(place.getFirst(), place.getSecond(), usagesByIndex, write)));
    return result;
  }

  /**
   * @param usagesByIndex the usages of the place, each by the index of its reference among the references at the place
   * @return the edit that finds every reference of {@code usagesByIndex} in the copy, and then writes them one by one
   */
  private static @NotNull ModPlanEdit createEditAtPlace(@NotNull PsiFile file,
                                                        @NotNull TextRange range,
                                                        @NotNull Map<Integer, UsageInfo> usagesByIndex,
                                                        @NotNull BiConsumer<? super UsageInfo, ? super PsiReference> write) {
    SmartPsiFileRange place = SmartPointerManager.getInstance(file.getProject()).createSmartPsiFileRangePointer(file, range);
    return new ModPlanEdit.UpdateRange(place, (copy, rangeInCopy) -> {
      // Find every reference of the place in the copy, while the range is still right.
      List<PsiReference> referencesOfCopy = findReferencesAt(copy, rangeInCopy);
      Map<PsiReference, UsageInfo> usagesByReference = new LinkedHashMap<>();
      usagesByIndex.forEach((index, usage) -> {
        if (index >= referencesOfCopy.size()) {
          // The copy has fewer references at the range than the file had: the plan cannot be written.
          throw new IncorrectOperationException("No reference at " + rangeInCopy + " in " + copy);
        }
        usagesByReference.put(referencesOfCopy.get(index), usage);
      });
      // Write them one by one.
      usagesByReference.forEach((reference, usage) -> write.accept(usage, reference));
    });
  }

  /**
   * The edits bind each reference to the element that {@code targetOf} gives for its usage. The bind resolves in the copy of the file.
   * <p>
   * The edit of a place finds every reference of the place again in the copy before it binds the first, as
   * {@link #createReferenceEdits} does.
   *
   * @param targetOf gives the element that a reference of the usage refers to after the edit
   * @return one {@link ModPlanEdit.UpdateRange} for each place; null if a usage has no reference or the write cannot find it again,
   * see {@link #findIndexAt}
   */
  @RequiresReadLock
  public static @Nullable List<ModPlanEdit> createBindingEdits(@NotNull List<UsageInfo> references,
                                                               @NotNull Function<? super UsageInfo, ? extends PsiElement> targetOf) {
    return createEditsAtPlaces(references, (usage, reference) -> reference.bindToElement(targetOf.apply(usage)));
  }

  /**
   * Binds {@code reference} to {@code target}, which still has the old name, and then gives the segment of the target the new name.
   * The bind can change how many segments stand before the target, so the segment is found by the count of the segments after it.
   * <p>
   * For example, the path {@code "./a.txt"} in {@code dir/near.xml} and the file {@code dir/a.txt}, which becomes {@code b.txt}. The
   * reference of {@code a.txt} is the last of 2 segments: 0 segments follow it. The bind writes {@code "a.txt"}, 1 segment. The segment
   * with 0 segments after it is {@code a.txt} again, and it gets the new name: {@code "b.txt"}.
   * <p>
   * A reference that cannot be bound gets the new name with no bind, as the legacy rename does.
   */
  private static void bindAndRename(@NotNull FileReference reference, @NotNull PsiFileSystemItem target, @NotNull String newName) {
    FileReferenceSet referenceSet = reference.getFileReferenceSet();
    // The segments that follow the target are counted before the bind.
    //   "./a.txt" is [., a.txt], the target is a.txt  -> 0 segments after it
    int segmentsAfter = referenceSet.getAllReferences().length - 1 - reference.getIndex();
    // An element can have several reference sets. The one that starts at the same offset is ours after the bind.
    int setStart = referenceSet.getStartInElement();
    PsiElement bound;
    try {
      // The bind writes the path to the target, which still has the old name.
      //   "./a.txt"  -> "a.txt"
      bound = reference.bindToElement(target);
    }
    catch (IncorrectOperationException e) {
      // As RenameUtilBase.renameReference: a reference that cannot be bound gets the new name.
      reference.handleElementRename(newName);
      return;
    }
    // The bind gives a new element with new references: find the same set in it.
    for (PsiReference boundReference : bound.getReferences()) {
      if (boundReference.getClass() == reference.getClass()) {
        FileReference boundFileReference = (FileReference)boundReference;
        if (boundFileReference.getFileReferenceSet().getStartInElement() == setStart) {
          FileReference[] boundSegments = boundFileReference.getFileReferenceSet().getAllReferences();
          // The segment of the target is counted from the end: the bind can change how many segments stand before it.
          //   "./a.txt"  before the bind: [., a.txt]  -> 0 segments after a.txt
          //   "a.txt"    after the bind:  [a.txt]     -> index 1 - 1 - 0 = 0
          int targetIndex = boundSegments.length - 1 - segmentsAfter;
          // The bound path is shorter than the segments after the target: nothing to rename, and the plan fails below.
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
   * bindable reference, and if the write cannot find the reference again in the copy, see {@link #findIndexAt}.
   * <p>
   * For example:
   * <ul>
   *   <li>a Java reference to a method: it is not bindable, true;</li>
   *   <li>the file reference {@code "target.txt"} that resolves to the file: true, it is bound and then renamed;</li>
   *   <li>a bindable reference that is not a file reference, such as {@code AntDomTargetReference} to an Ant target: false, and the
   *   plan is refused as not supported.</li>
   * </ul>
   */
  @RequiresReadLock
  public static boolean isRenamedByName(@NotNull PsiReference reference) {
    // The copy cannot find the reference again: it cannot be written.
    if (findIndexAt(reference) < 0) return false;
    // Not bindable: the legacy rename gives it the new name.
    //   w.run()  -> true, not bindable
    if (!(reference instanceof BindablePsiReference)) return true;
    // A fragment-only reference gets the new name too.
    if (reference instanceof FragmentaryPsiReference fragmentary && fragmentary.isFragmentOnlyRename()) return true;
    // Of the bindable references only a file reference that resolves is written: it is bound, then renamed.
    //   "target.txt" that resolves           -> true, bind and rename
    //   "missing.txt" that does not resolve  -> false
    //   AntDomTargetReference                -> false
    return reference instanceof FileReference && reference.resolve() != null;
  }

  /**
   * @return the references at exactly {@code range} of {@code file}, as {@code MoveRenameUsageInfo.getReference} finds a reference again:
   * the ones of the elements at the range, from the leaf to the root and in the order of their providers, or else the ones that
   * {@code findReferenceAt} gives at the range. The copy of a file has the same text, so it gives the same references in the same order.
   * <p>
   * For example, {@code <root files="target.txt other.txt target.txt"/>}: if a reference provider gives a reference for each file name,
   * the attribute value has three references, each with its own range. For the range of the first {@code target.txt} the result is that
   * one reference. In Kotlin {@code a.size++} the range of {@code size} has two references, to the getter and to the setter, and the
   * result has both, in the order of their providers.
   */
  private static @NotNull List<PsiReference> findReferencesAt(@NotNull PsiFile file, @NotNull TextRange range) {
    List<PsiReference> references = new ArrayList<>();
    // The references of the elements at the offset, from the leaf up, that have exactly this range.
    //   <root files="target.txt other.txt target.txt"/>, a reference for each name, the first target.txt  -> [its reference]
    for (PsiElement element = file.findElementAt(range.getStartOffset());
         element != null && !(element instanceof PsiFile);
         element = element.getParent()) {
      int elementStart = element.getTextRange().getStartOffset();
      references.addAll(ContainerUtil.filter(element.getReferences(),
                                             reference -> reference.getRangeInElement().shiftRight(elementStart).equals(range)));
    }
    if (!references.isEmpty()) return references;
    // Else what findReferenceAt gives, as MoveRenameUsageInfo.getReference finds a reference again: one reference, or the parts of a
    // PsiMultiReference. Only the ones with exactly this range stay.
    PsiReference found = file.findReferenceAt(range.getStartOffset());
    PsiReference[] foundReferences = found instanceof PsiMultiReference multiReference ? multiReference.getReferences()
                                                                                        : found == null ? PsiReference.EMPTY_ARRAY
                                                                                                        : new PsiReference[]{found};
    return ContainerUtil.filter(foundReferences, reference -> getRangeInFile(reference).equals(range));
  }

  private static @NotNull TextRange getRangeInFile(@NotNull PsiReference reference) {
    return reference.getRangeInElement().shiftRight(reference.getElement().getTextRange().getStartOffset());
  }

  /**
   * A search can make its own reference object. Then the index is the one of the first reference of the same class at the range.
   *
   * @return the index of {@code reference} among the references at its range, see {@link #findReferencesAt}; -1 if the range has no
   * reference, or if several references have the range and none of them is {@code reference} or has its class
   * <p>
   * For example:
   * <ul>
   *   <li>one reference at the range: 0, whatever object the search gave;</li>
   *   <li>two references at the range, and the search gave the second object: 1;</li>
   *   <li>two references at the range, and the search made its own object of a class that only the second one has: 1. If both have
   *   the class, the result is 0, the first one;</li>
   *   <li>two references at the range, and the object of the search is none of them and has another class: -1. The caller gives
   *   null, and the plan is refused.</li>
   * </ul>
   */
  private static int findIndexAt(@NotNull PsiReference reference) {
    PsiFile file = reference.getElement().getContainingFile();
    if (file == null) return -1;
    List<PsiReference> references = findReferencesAt(file, getRangeInFile(reference));
    // No reference: -1. One reference: 0, also if the search gave its own object.
    //   []                                   -> -1
    //   [r], the search gave another object  -> 0
    if (references.size() <= 1) return references.size() - 1;
    // Several: the same object, else the first one of the same class.
    //   [getter, setter], the object setter   -> 1
    //   [A, B], an own object of the class B  -> 1
    //   [A, B], an own object of the class C  -> -1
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
    // The cheap check first: most elements are not of this processor, and forElement scans every processor.
    //   the file processor, a Java class  -> false at once
    if (DumbService.getInstance(element.getProject()).isUsableInCurrentContext(processor) && !processor.canProcessElement(element)) {
      return false;
    }
    // Another processor that goes earlier in forElement may take the element.
    //   the file processor, a file that a more specific processor renames  -> canProcessElement is true, forElement gives the other: false
    return RenamePsiElementProcessor.forElement(element).getClass() == processor.getClass();
  }

  /**
   * @param usages what the search of {@code element} found, as {@code RenameUtil.findUsages} finds them
   * @return the usages of {@code usages} that belong to {@code element}: as in the legacy rename, a reference usage belongs to the element
   * whose search found it, as {@code RenameUtil.processUsages} makes the usage with that element as the referenced one, and
   * {@code RenameProcessor.classifyUsages} sorts the usages by it; and the collisions that the search found that refer to no renamed
   * element, such as the declaration that the new name redeclares, which the legacy rename takes as conflicts too. The result lacks a
   * usage that {@code findCollisions} added about another renamed element: the usage belongs to that element.
   */
  @RequiresReadLock
  public static @NotNull @Unmodifiable List<UsageInfo> filterOwnUsages(@NotNull PsiElement element,
                                                                       @NotNull Map<PsiElement, String> renamed,
                                                                       @NotNull List<UsageInfo> usages) {
    // A usage goes to its referenced element: for a reference, the element whose search found it.
    //   the search of Worker.run: [w.run(), s.run()]  -> both are of Worker.run
    MultiMap<PsiElement, UsageInfo> classified = RenameProcessor.classifyUsages(renamed.keySet(), usages);
    List<UsageInfo> result = new ArrayList<>(classified.get(element));
    Set<UsageInfo> classifiedUsages = new HashSet<>(classified.values());
    // A collision that cannot be resolved and is in no group stays: it is a conflict of this search.
    //   old.name -> other.name, a collision about the existing module  -> in no group, added by the loop
    for (UsageInfo usage : usages) {
      if (usage instanceof UnresolvableCollisionUsageInfo && !classifiedUsages.contains(usage)) {
        result.add(usage);
      }
    }
    return List.copyOf(result);
  }
}

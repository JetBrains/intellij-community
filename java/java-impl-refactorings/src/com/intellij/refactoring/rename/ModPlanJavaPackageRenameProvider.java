// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.rename;

import com.intellij.java.JavaBundle;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.util.NlsContexts.DialogMessage;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.rename.ModPlanRenameEditsUtil;
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions;
import com.intellij.refactoring.modplan.rename.ModPlanRenameProviderBase;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The rename of a package on the ModPlan engine, as {@link RenamePsiPackageProcessor} renames it. The directories of the package are
 * renamed with it, each by the provider of a directory. The references to the package get the new name. A package that is the prefix of
 * a source root is not supported, as its rename changes the module model.
 * <p>
 * For example, the package {@code pack1} is renamed to {@code pack2}: the {@code package} statement and the references change, and the
 * directory {@code pack1} is renamed to {@code pack2} by its own subject.
 * <pre>{@code
 * // pack1/Widget.java
 * package pack1; public class Widget {}
 * // rename the package pack1 to pack2: pack2/Widget.java
 * package pack2; public class Widget {}
 * }</pre>
 */
@ApiStatus.Internal
public final class ModPlanJavaPackageRenameProvider extends ModPlanRenameProviderBase {
  /** The legacy rename gives {@code subject}, a package, to {@link RenamePsiPackageProcessor}. */
  @Override
  public boolean isOwner(@NotNull SymbolPointer subject) {
    return subject.element() instanceof PsiPackage psiPackage &&
           RenamePsiElementProcessor.forElement(psiPackage) instanceof RenamePsiPackageProcessor;
  }

  /**
   * A package that is the package prefix of a source root, or a parent of that prefix: its rename changes the module model. So the owner
   * is legacy only for it, the ModPlan rename refuses the run, and the interactive rename runs the legacy one.
   * <pre>{@code
   * // the source root srcPrefix has the package prefix p
   * srcPrefix/foo/A.java: package p.foo; class A {}
   * // rename the package p to p1   -> refused, NOT_SUPPORTED
   * }</pre>
   */
  @Override
  public boolean isLegacyOnly(@NotNull SymbolPointer subject) {
    return subject.element() instanceof PsiPackage psiPackage && RenamePsiPackageProcessor.isPackagePrefixChange(psiPackage);
  }

  @Override
  public ModPlanQuestion.@NotNull Storage searchStorage(@NotNull SymbolPointer target) {
    return new PackageSearchStorage();
  }

  /**
   * The directories of the package, as {@link RenamePsiPackageProcessor#preparePackageRenaming} renames them: each one that is no source
   * root gets the short name. A name that moves the package renames no directory, see {@link #analyze}.
   * <pre>{@code
   * // rename the package pack1 to pack2, and the package has the directory pack1
   * the package pack1    -> pack2   // the request
   * the directory pack1  -> pack2   // added here
   * }</pre>
   */
  @Override
  protected void prepareRenaming(@NotNull PsiElement element,
                                 @NotNull String newName,
                                 @NotNull Map<PsiElement, String> renamed,
                                 @NotNull ModPlanOptionValues answers) {
    if (element instanceof PsiPackage psiPackage && !parentPackageIsChanged(psiPackage, newName)) {
      RenamePsiPackageProcessor.preparePackageRenaming(psiPackage, newName, renamed);
    }
  }

  /**
   * The references get the new name; the package itself has no declaration to write, as its directories are renamed by their own edits. A
   * qualified name with the parent of the package renames it to the short name, as the rename dialog does. A qualified name with another
   * parent asks for a move, which the rename dialog does with a move, not with a rename: it is a conflict, and nothing is edited.
   * <pre>{@code
   * outer.inner -> outer.renamed   // the same parent: the package gets the short name renamed
   * pack8 -> other.pack9           // another parent: a broken conflict, no edit
   * }</pre>
   */
  @Override
  protected @NotNull ModPlanAnalysisResult analyze(@NotNull PsiElement element,
                                                   @NotNull String requestedName,
                                                   @NotNull List<UsageInfo> usages,
                                                   @NotNull Map<PsiElement, String> renamed) {
    if (!(element instanceof PsiPackage psiPackage)) {
      return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
    }
    // A name with another parent asks for a move: a broken conflict, and nothing is edited.
    //   pack8 -> other.pack9  -> a conflict, no edit
    if (parentPackageIsChanged(psiPackage, requestedName)) {
      ModPlanConflicts conflicts = ModPlanConflicts.builder()
        .broken(psiPackage, JavaBundle.message("rename.package.move.not.supported.conflict", requestedName)).build();
      return new ModPlanAnalysisResult.Found(List.of(), conflicts);
    }
    // The same parent, or a short name: the references get the short name.
    //   outer.inner -> outer.renamed  -> renamed
    return super.analyze(element, StringUtil.getShortName(requestedName), usages, renamed);
  }

  /** None: a package has no text, and its directories are renamed by their own edits, see {@link #prepareRenaming}. */
  @Override
  protected @NotNull List<ModPlanEdit> createDeclarationEdits(@NotNull PsiElement element, @NotNull String newName) {
    return List.of();
  }

  /** As the legacy rename, a name that moves the package has no conflicts of the new name, see {@link #analyze}. */
  @Override
  protected @NotNull MultiMap<PsiElement, @DialogMessage String> findNameConflicts(@NotNull PsiElement element,
                                                                                  @NotNull String requestedName,
                                                                                  @NotNull Map<PsiElement, String> renamed) {
    MultiMap<PsiElement, @DialogMessage String> conflicts = new MultiMap<>();
    if (element instanceof PsiPackage psiPackage && !parentPackageIsChanged(psiPackage, requestedName)) {
      RenamePsiPackageProcessor.findExistingPackageNameConflicts(psiPackage, StringUtil.getShortName(requestedName), conflicts);
    }
    return conflicts;
  }

  /**
   * @return whether {@code newName} is a qualified name with another parent than the one of {@code psiPackage}, as the rename dialog
   * decides
   *
   * <pre>{@code
   * // the package a.b.c
   * parentPackageIsChanged(a.b.c, "x.y")     // true: the parent changes from a.b to x
   * parentPackageIsChanged(a.b.c, "a.b.d")   // false: the parent stays a.b
   * parentPackageIsChanged(a.b.c, "d")       // false: a name with no parent is a short name
   * }</pre>
   */
  private static boolean parentPackageIsChanged(@NotNull PsiPackage psiPackage, @NotNull String newName) {
    String parentName = StringUtil.getPackageName(newName);
    return !parentName.isEmpty() && !parentName.equals(StringUtil.getPackageName(psiPackage.getQualifiedName()));
  }

  /**
   * @return the usages of {@code element}, as {@code RenameUtil.findUsages} finds them with {@link RenamePsiPackageProcessor}
   * <p>
   * For example, {@code outer.inner} is renamed to {@code renamed} with the search in comments and in text on: the word {@code inner}
   * in a comment becomes {@code renamed}, and the text {@code outer.inner} of a file that is no Java becomes {@code outer.renamed}.
   */
  @Override
  protected @NotNull List<UsageInfo> findUsagesOf(@NotNull PsiElement element,
                                                  @NotNull String requestedName,
                                                  @NotNull ModPlanRequest request,
                                                  @NotNull Map<PsiElement, String> renamed) {
    // A name that moves the package: nothing is found, the plan is the conflict of analyze.
    if (element instanceof PsiPackage psiPackage && parentPackageIsChanged(psiPackage, requestedName)) return List.of();
    String newName = StringUtil.getShortName(requestedName);
    boolean inComments = request.optionValues().get(ModPlanRenameOptions.SEARCH_IN_COMMENTS);
    boolean textOccurrences = request.optionValues().get(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES);
    SearchScope searchScope = request.searchScope().get();
    List<UsageInfo> usages = new ArrayList<>();
    if (element instanceof PsiPackage psiPackage) {
      RenameUtil.addReferenceUsages(element, ReferencesSearch.search(element, RenameUtil.useScopeOf(element, searchScope)).findAll(),
                                    textOccurrences,
                                    reference -> RenameUtilBase.createMoveRenameUsageInfo(element, reference, reference.getElement()), usages);
      // The text in comments has the short name of the package, the text of other files the qualified one: a comment says inner,
      // a file says outer.inner.
      //   rename outer.inner to renamed  -> the word inner becomes renamed; outer.inner becomes outer.renamed
      RenameUtil.addNonCodeUsages(element, element, newName, searchScope, inComments, textOccurrences,
                                  RenamePsiPackageProcessor.getPackageQualifiedNameAfterRename(psiPackage, newName, false),
                                  RenamePsiPackageProcessor.getPackageQualifiedNameAfterRename(psiPackage, newName, true), null, usages);
    }
    return ModPlanRenameEditsUtil.filterOwnUsages(element, renamed, usages);
  }

  /** Keeps the search options in the settings of a package, as the rename dialog does. */
  private record PackageSearchStorage() implements ModPlanQuestion.Storage {
    @Override
    public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues options) {
      JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
      return options.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, settings.RENAME_SEARCH_IN_COMMENTS_FOR_PACKAGE)
        .with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, settings.RENAME_SEARCH_FOR_TEXT_FOR_PACKAGE);
    }

    @Override
    public void store(@NotNull ModPlanOptionValues answers) {
      JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
      settings.RENAME_SEARCH_IN_COMMENTS_FOR_PACKAGE = answers.get(ModPlanRenameOptions.SEARCH_IN_COMMENTS);
      settings.RENAME_SEARCH_FOR_TEXT_FOR_PACKAGE = answers.get(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES);
    }
  }
}

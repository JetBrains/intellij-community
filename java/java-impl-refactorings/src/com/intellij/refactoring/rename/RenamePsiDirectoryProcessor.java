// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.rename;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNameHelper;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.refactoring.HelpID;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.RefactoringSettings;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.rename.ModPlanBridgeRenameProvider;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;


public class RenamePsiDirectoryProcessor extends RenamePsiElementProcessor
  implements DelegatingHeadlessRenamePsiElementProcessor {
  @Override
  public boolean canProcessElement(final @NotNull PsiElement element) {
    return element instanceof PsiDirectory;
  }

  @Override
  public @Nullable PsiElement substituteElementToRenameHeadless(@NotNull PsiElement element) {
    return directoryOrItsPackage((PsiDirectory)element);
  }

  /**
   * @return what a caller with no UI renames instead of {@code directory}: the package, if the directory is the only one of it;
   * the directory, if it is not a package; null, which refuses the rename, if the package has more directories or a package prefix
   */
  private static @Nullable PsiElement directoryOrItsPackage(@NotNull PsiDirectory directory) {
    PsiPackage aPackage = JavaDirectoryService.getInstance().getPackageInSources(directory);
    if (aPackage == null || aPackage.getQualifiedName().isEmpty()) {
      return directory;
    }
    if (!PsiNameHelper.getInstance(directory.getProject()).isIdentifier(directory.getName())) {
      return directory;
    }
    if (aPackage.occursInPackagePrefixes().length > 0) {
      return null;
    }
    return aPackage.getDirectories().length == 1 ? aPackage : null;
  }

  @Override
  public @NotNull RenameDialog createRenameDialog(@NotNull Project project, @NotNull PsiElement element, PsiElement nameSuggestionContext, Editor editor) {
    return new RenameWithOptionalReferencesDialog(project, element, nameSuggestionContext, editor) {
      @Override
      protected boolean getSearchForReferences() {
        return RefactoringSettings.getInstance().RENAME_SEARCH_FOR_REFERENCES_FOR_DIRECTORY;
      }

      @Override
      protected void setSearchForReferences(boolean value) {
        RefactoringSettings.getInstance().RENAME_SEARCH_FOR_REFERENCES_FOR_DIRECTORY = value;
      }
    };
  }

  @Override
  public String getQualifiedNameAfterRename(final @NotNull PsiElement element, final @NotNull String newName, final boolean nonJava) {
    PsiPackage psiPackage = JavaDirectoryService.getInstance().getPackage(((PsiDirectory)element));
    if (psiPackage != null) {
      return RenamePsiPackageProcessor.getPackageQualifiedNameAfterRename(psiPackage, newName, nonJava);
    }
    return newName;
  }

  @Override
  public @NotNull Collection<PsiReference> findReferences(@NotNull PsiElement element,
                                                          @NotNull SearchScope searchScope,
                                                          boolean searchInCommentsAndStrings) {
    if (!RefactoringSettings.getInstance().RENAME_SEARCH_FOR_REFERENCES_FOR_DIRECTORY) {
      return Collections.emptyList();
    }
    return ReferencesSearch.search(element, searchScope).findAll();
  }

  @Override
  public @Nullable PsiElement getElementToSearchInStringsAndComments(@NotNull PsiElement element) {
    final PsiPackage aPackage = JavaDirectoryService.getInstance().getPackage((PsiDirectory) element);
    if (aPackage != null) return aPackage;
    return null;
  }

  @Override
  public @Nullable @NonNls String getHelpID(final PsiElement element) {
    return HelpID.RENAME_DIRECTORY;
  }

  @Override
  public boolean isToSearchInComments(@NotNull PsiElement element) {
    element = JavaDirectoryService.getInstance().getPackage(((PsiDirectory)element));
    if (element == null) return false;
    return JavaRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_PACKAGE;
  }

  @Override
  public void setToSearchInComments(@NotNull PsiElement element, final boolean enabled) {
    element = JavaDirectoryService.getInstance().getPackage(((PsiDirectory)element));
    if (element != null) {
      JavaRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_PACKAGE = enabled;
    }
  }

  @Override
  public boolean isToSearchForTextOccurrences(@NotNull PsiElement element) {
    element = JavaDirectoryService.getInstance().getPackage(((PsiDirectory)element));
    if (element == null) return false;
    return JavaRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_PACKAGE;
  }

  @Override
  public void setToSearchForTextOccurrences(@NotNull PsiElement element, final boolean enabled) {
    element = JavaDirectoryService.getInstance().getPackage(((PsiDirectory)element));
    if (element != null) {
      JavaRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_PACKAGE = enabled;
    }
  }

  /**
   * Renames a directory on the ModPlan engine with this processor, see {@link ModPlanBridgeRenameProvider}. A directory of a package is
   * renamed as the package, see {@code directoryOrItsPackage}.
   * <pre>{@code
   * // the directory p has the package p, and Main.java has import p.A;
   * // rename the directory p to q: the package p is renamed to q
   * import q.A;
   * }</pre>
   */
  @ApiStatus.Internal
  public static final class ModPlanRenamePsiDirectoryProvider extends ModPlanBridgeRenameProvider {
    public ModPlanRenamePsiDirectoryProvider() {
      super(new RenamePsiDirectoryProcessor());
    }

    /**
     * The package instead of the directory, if the directory is the only one of the package, see {@code directoryOrItsPackage}.
     * <pre>{@code
     * pack6/Wheel.java: package pack6;   // rename the directory pack6 to pack7
     * // the target is the package pack6: Wheel.java is in the package pack7 and in the directory pack7
     * }</pre>
     */
    @Override
    protected @Nullable PsiElement substitute(@NotNull PsiElement element, @NotNull ModPlanOptionValues answers) {
      return directoryOrItsPackage((PsiDirectory)element);
    }
  }
}

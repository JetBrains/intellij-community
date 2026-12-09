// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp.modplan;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlanOption;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;


/**
 * The options of the pull up that every language may read, with the key of a member.
 * <p>
 * The key of a member is the name of the member, a blank, and the place of its declaration, such as {@code foo /src/p/A.java:12:17}.
 * The line and the column are 1-based. The key of a super interface is the key of its entry in the {@code extends} or {@code implements}
 * list. The name has no white space, so that the first blank ends it.
 * <p>
 * For example, the members {@code foo} and {@code bar} of {@code p.A} are chosen with this value of {@link #MEMBERS}:
 * <pre>
 * foo /src/p/A.java:12:17
 * bar /src/p/A.java:15:10
 * </pre>
 */
@ApiStatus.Experimental
public final class ModPlanPullUpOptions {
  /**
   * The qualified name of the class that the members go to, such as {@code p.A}. A target with no qualified name is given by its place,
   * in the form of a member key.
   */
  public static final @NotNull ModPlanOption<String> TARGET_CLASS =
    ModPlanOption.text("targetClass", "", JavaRefactoringBundle.messagePointer("pull.up.target.class"));

  /** The keys of the members to pull up, one per line. A dialog answers it. */
  public static final @NotNull ModPlanOption<String> MEMBERS =
    ModPlanOption.text("members", "", RefactoringBundle.messagePointer("members.to.be.pulled.up"));

  /** The keys of the members to make abstract in the target, one per line: a subset of {@link #MEMBERS}. */
  @SuppressWarnings("DialogTitleCapitalization")
  public static final @NotNull ModPlanOption<String> ABSTRACT_MEMBERS =
    ModPlanOption.text("abstractMembers", "", RefactoringBundle.messagePointer("make.abstract"));

  /**
   * The keys of the members that the dialog starts with selected, such as the members at the caret. Only the interactive flow sets it:
   * unlike {@link #MEMBERS}, it does not answer the question.
   */
  @ApiStatus.Internal
  public static final @NotNull ModPlanOption<String> PRESELECTED_MEMBERS =
    ModPlanOption.text("preselectedMembers", "", RefactoringBundle.messagePointer("members.to.be.pulled.up"));

  private ModPlanPullUpOptions() {
  }

  /**
   * @param member a member, or the entry of a super interface in the {@code extends} or {@code implements} list
   * @return the key of {@code member}, see the description of the class; null for an element that has no file, no document or no text
   * offset
   */
  public static @Nullable @NonNls String createMemberKey(@NotNull PsiElement member) {
    String name = member instanceof PsiNamedElement namedElement && namedElement.getName() != null
                  ? namedElement.getName()
                  : member.getText();
    return createPlaceKey(name, member);
  }

  /**
   * @param name  the name that the key starts with, such as the name of a moved method for the code that equals its body
   * @param place an element; the key holds the place of its start
   * @return the key of {@code place} in the form of a member key; null for an element that has no file, no document or no text offset
   */
  public static @Nullable @NonNls String createPlaceKey(@NotNull String name, @NotNull PsiElement place) {
    PsiFile file = place.getContainingFile();
    VirtualFile virtualFile = file == null ? null : file.getVirtualFile();
    Document document = file == null ? null : PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
    int offset = place.getTextOffset();
    if (virtualFile == null || document == null || offset < 0 || offset > document.getTextLength()) return null;
    int line = document.getLineNumber(offset);
    int column = offset - document.getLineStartOffset(line);
    return name.replaceAll("\\s+", "") + " " + virtualFile.getPath() + ":" + (line + 1) + ":" + (column + 1);
  }
}

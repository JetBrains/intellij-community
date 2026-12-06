// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy;

import com.intellij.modcommand.FutureVirtualFile;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;
import java.util.Map;

/**
 * The language side of the copy on the ModPlan engine: it decides where the copy of one class or declaration goes, and describes the text
 * of each copy. It writes no PSI, shows no UI and opens no modal progress. The engine calls {@link #prepareRequest} on the owner of the
 * request, then {@link #analyze} for every copy, see {@link com.intellij.refactoring.modplan.copy}. Read the options from
 * {@code chainBuilder.getRequest()}: only it holds the answers so far.
 * <p>
 * <b>A new language.</b>
 * <ol>
 *   <li>Implement this interface and register it as {@code <refactoring.modPlanCopyProvider implementation="..."/>}. A file that no
 *   provider owns goes to {@code ModPlanGenericCopyProvider}, which copies the text as it is.</li>
 *   <li>{@link #isOwner}: a cheap check of the file, such as its language or its class.</li>
 *   <li>{@link com.intellij.openapi.project.DumbAware}: only if the questions and the analysis work without indexes, as the legacy copy
 *   handler of the language does. Otherwise the legacy copy runs in dumb mode.</li>
 *   <li>{@link #prepareRequest}: only if the language has its own dialogs, such as for one class or declaration. Make a dialog a
 *   {@link com.intellij.refactoring.modplan.ModPlanQuestion.Custom} with a {@code fallback()} form, so that a headless caller answers it
 *   with options. Keep the options of the language in one class, as {@link ModPlanCopyOptions} keeps the common ones.</li>
 *   <li>{@link #analyze}: build the text of the copy on a non-physical copy of the original, and end the chain with
 *   {@code chainBuilder.finish(...)}: its step returns {@code new ModPlanAnalysisResult.Found(List.of(edit), conflicts)} with the edit of
 *   {@link Copy#writeText}, or a {@link ModPlanAnalysisResult.Refused} if that edit is null, because the overwritten file is gone.</li>
 *   <li>{@link #getCopiedQualifiedNames}: only if the language has qualified names. Use the map of {@link #analyze} to point each reference
 *   to a copied class at its copy.</li>
 *   <li>Test the headless run with {@code ModPlanCopyRefactoring.getInstance().plan(request)}, and the questions with
 *   {@code ModPlanTestUtil.runAnswering}.</li>
 * </ol>
 */
public interface ModPlanCopyProvider {
  ExtensionPointName<ModPlanCopyProvider> EP_NAME = ExtensionPointName.create("com.intellij.refactoring.modPlanCopyProvider");

  /** Cheap ownership check. The first provider in the extension order that answers true owns the file, and its classes or declarations. */
  @RequiresReadLock
  boolean isOwner(@NotNull PsiFile file);

  /** Whether only the legacy copy can copy {@code file}, which this provider owns. True runs the legacy copy. */
  @ApiStatus.Internal
  @RequiresReadLock
  default boolean isLegacyOnly(@NotNull PsiFile file) {
    return false;
  }

  /**
   * Decides where the copy of the requested subjects goes. The engine calls it on the owner of the request: the first provider in the
   * extension order that owns a file of the subjects, also a file of a copied directory, as the legacy copy takes the first handler that
   * can copy them. The chain asks the questions of the language. Null refuses the run.
   * The default asks the question of the files.
   * <p>
   * The chain ends with a value, not with the options of the request: the answers name the target in the terms of the language, such as
   * a package, and the provider resolves them.
   */
  @RequiresReadLock
  default @NotNull ModPlanChain<@Nullable Target> prepareRequest(@NotNull ModPlanChainBuilder chainBuilder) {
    return ModPlanCopyRefactoring.askTarget(chainBuilder);
  }

  /**
   * The new qualified names of what {@code copy} copies, by the qualified names of the originals. Example: the class {@code a.Foo} is
   * copied into the package {@code b} as {@code Bar}, so the map is {@code a.Foo -> b.Bar}.
   * <p>
   * Why: a copy is not indexed, so a reference to it does not resolve. The engine joins the maps of all copies, of every provider, and
   * gives the result to {@link #analyze}. A provider rewrites by text each reference of its copy to a copied class. So if {@code a.Foo}
   * and {@code a.User} are copied together, the copy of {@code User} refers to {@code b.Bar}, not to {@code a.Foo}; also if one file is
   * Java and the other is Kotlin. A language without qualified names keeps the default.
   */
  @RequiresReadLock
  default @NotNull Map<String, String> getCopiedQualifiedNames(@NotNull Copy copy) {
    return Map.of();
  }

  /**
   * Whether {@code copy} can add its declarations to the existing file of its target instead of overwriting it, as the legacy copy of
   * Kotlin declarations appends to a Kotlin file. True adds the file to the question of {@link ModPlanCopyOptions#APPENDED_FILES}; the
   * answer comes to {@link #analyze} as {@link Copy#isAppendedToTarget}.
   * <p>
   * The engine asks it, not the provider: the answer changes the package of the copy, so it comes before the
   * {@link #getCopiedQualifiedNames} of all copies, and one form asks about all existing files.
   */
  @RequiresReadLock
  default boolean canAppendTo(@NotNull Copy copy) {
    return false;
  }

  /** The edits and the conflicts of one copy. {@code newQualifiedNames}: the {@link #getCopiedQualifiedNames} of all copies of the run. */
  @RequiresReadLock
  @RequiresBackgroundThread
  @NotNull ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> analyze(@NotNull ModPlanChainBuilder chainBuilder,
                                                                          @NotNull Copy copy,
                                                                          @NotNull @Unmodifiable Map<String, String> newQualifiedNames);

  /**
   * Both names apply only if the request has one subject.
   * <p>
   * For example, {@code new Target(targetUrl, null, "c.txt")} copies the directory {@code source/nested/a.txt} into {@code target} as
   * {@code target/source/nested/c.txt}: the only file is renamed, the directory keeps its name. A directory with two files keeps both names.
   *
   * @param directoryUrl     URL of the target directory, which may not exist
   * @param newDirectoryName new name of the only subject, if it is a directory; null keeps it
   * @param newFileName      new name of the only copied file: of the only subject, or of the only file of the copied directory, as the
   *                         legacy copy of classes names it; a name without an extension also names the only class or declaration of the
   *                         file; null keeps it
   */
  record Target(@NotNull String directoryUrl, @Nullable String newDirectoryName, @Nullable String newFileName) {
  }

  /**
   * @param original     the copied file
   * @param declarations the copied classes or declarations of it; empty copies the whole file
   * @param target       the file of the copy: a {@link FutureVirtualFile} if the copy creates it, else the existing file that it overwrites or appends to
   * @param newName      the new name of the only copied class or declaration; null keeps the names
   * @param isAppendedToTarget whether the declarations are added to the existing {@code target}, see {@link #canAppendTo}; the text of the
   *                           copy then starts with the text of {@code target}
   */
  record Copy(@NotNull SmartPsiElementPointer<PsiFile> original,
              @NotNull @Unmodifiable List<SymbolPointer> declarations,
              @NotNull VirtualFile target,
              @Nullable String newName,
              boolean isAppendedToTarget) {
    /**
     * For example, the text {@code "b"}:
     * <pre>{@code
     * target is a FutureVirtualFile target/a.txt  -> Create(target, "a.txt", "b")
     * target is the existing file target/a.txt    -> ReplaceText of its whole text with "b"
     * the existing file is gone                   -> null
     * }</pre>
     *
     * @return the edit that writes {@code text} into the copy; null if the overwritten file is gone
     */
    @RequiresReadLock
    public @Nullable ModPlanEdit writeText(@NotNull String text) {
      if (target instanceof FutureVirtualFile) return new ModPlanEdit.Create(target.getParent(), target.getName(), text);
      PsiFile existingFile = PsiManager.getInstance(original.getProject()).findFile(target);
      if (existingFile == null) return null;
      TextRange wholeText = TextRange.from(0, existingFile.getTextLength());
      return new ModPlanEdit.ReplaceText(SmartPointerManager.getInstance(existingFile.getProject())
                                           .createSmartPsiFileRangePointer(existingFile, wholeText), text);
    }
  }
}

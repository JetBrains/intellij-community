// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi;

import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.model.psi.PsiExternalReferenceHost;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;
import java.util.Objects;

/**
 * Marks PSI element as (potentially) containing text in another language.
 * Injected language PSI does not embed into the PSI tree of the hosting element,
 * but is used by the IDE for highlighting, completion and other code insight actions.
 * <p>
 * In order to do the injection, you have to
 * <ul>
 * <li>Implement {@link com.intellij.psi.LanguageInjector} to describe exact place where injection should occur.</li>
 * <li>Register injection in {@link com.intellij.psi.LanguageInjector#EXTENSION_POINT_NAME} extension point.</li>
 * </ul>
 * Currently, language can be injected into string literals, XML tag contents and XML attributes.
 * <p>
 * You don't have to implement {@code PsiLanguageInjectionHost} by yourself, unless you want to inject something into your own custom PSI.
 * For all returned injected PSI elements, {@link InjectedLanguageManager#getInjectionHost(PsiElement)} returns {@code PsiLanguageInjectionHost} they were injected into.
 */
public interface PsiLanguageInjectionHost extends PsiExternalReferenceHost {

  /**
   * @return {@code true} if this instance can accept injections, {@code false} otherwise
   */
  boolean isValidHost();

  /**
   * Update the host element using the provided text of the injected file. It may be required to escape characters from {@code text}
   * in accordance with the host language syntax. The implementation may delegate to {@link ElementManipulators#handleContentChange(PsiElement, String)}
   * if {@link ElementManipulator} implementation is registered for this element class.
   * The default implementation throws {@link UnsupportedOperationException}.
   *
   * @param text text of the injected file
   * @return the updated instance
   * @deprecated The passed text includes host fragments guessed (sometimes incorrectly) by platform. Use {@link #updateInjectedText(List)} for injected edits.
   */
  @Deprecated
  default PsiLanguageInjectionHost updateText(@NotNull String text) {
    throw new UnsupportedOperationException("Implement updateInjectedText instead");
  }

  /**
   * Applies changes from injected PSI to this host.
   * Each fragment must be valid and belong to this host when the method starts.
   * Fragments must not overlap.
   * The default implementation calls {@link #updateText(String)} once per change, in the supplied order.
   * It reads each fragment's host and range before applying that change.
   * If a fragment cannot track a replaced host, the result of {@link #updateText(String)} is the updated host.
   * Overrides can apply all changes together and restore host syntax, such as line prefixes.
   * They must read all fragment ranges before they change this host.
   * The update can replace this host with one valid host in the same file.
   * It must preserve other hosts.
   * Splitting or merging hosts is outside this contract.
   * The framework refreshes the injection after this call when needed.
   * This can invalidate the injected PSI and its document window.
   *
   * @param changes the fragments and their replacement text, in any order
   * @return the valid updated host in the original file, which can be {@code this} or its replacement
   */
  default @NotNull PsiLanguageInjectionHost updateInjectedText(@NotNull @Unmodifiable List<InjectedTextChange> changes) {
    for (InjectedTextChange change : changes) {
      Shred shred = change.getShred();
      if (shred.getHost() != this || !shred.isValid()) {
        throw new IllegalArgumentException("The fragment does not belong to this host or is invalid");
      }
    }
    PsiLanguageInjectionHost updatedHost = this;
    for (InjectedTextChange change : changes) {
      Shred shred = change.getShred();
      if (!shred.isValid()) {
        throw new IllegalStateException("The fragment became invalid during the update");
      }
      PsiLanguageInjectionHost host = Objects.requireNonNull(shred.getHost());
      PsiLanguageInjectionHost replacementHost =
        host.updateText(shred.getRangeInsideHost().replace(host.getText(), change.getReplacement()));
      PsiLanguageInjectionHost trackedHost = shred.getHost();
      updatedHost = trackedHost != null ? trackedHost : replacementHost;
      if (updatedHost == null) {
        throw new IllegalStateException("updateText must return the host that replaces this host");
      }
    }
    return updatedHost;
  }

  /**
   * A replacement for one editable fragment of an injection host.
   * The shred tracks the fragment's host and range as other changes in the same call are applied.
   * The replacement includes host escapes and excludes the injection prefix and suffix.
   */
  final class InjectedTextChange {
    private final @NotNull Shred shred;
    private final @NotNull String replacement;

    public InjectedTextChange(@NotNull Shred shred, @NotNull String replacement) {
      this.shred = shred;
      this.replacement = replacement;
    }

    public @NotNull Shred getShred() {
      return shred;
    }

    public @NotNull String getReplacement() {
      return replacement;
    }
  }

  /**
   * @return {@link LiteralTextEscaper} instance which will be used to convert the content of this host element to the content of injected file
   */
  @NotNull
  LiteralTextEscaper<? extends PsiLanguageInjectionHost> createLiteralTextEscaper();


  @FunctionalInterface
  interface InjectedPsiVisitor {
    void visit(@NotNull PsiFile injectedPsi, @NotNull List<? extends Shred> places);
  }

  @ApiStatus.NonExtendable
  interface Shred {
    @Nullable("returns null when the host document marker is invalid")
    Segment getHostRangeMarker();

    @NotNull
    TextRange getRangeInsideHost();

    boolean isValid();

    void dispose();

    @Nullable
    PsiLanguageInjectionHost getHost();

    /**
     * @return range in decoded PSI
     */
    @NotNull
    TextRange getRange();

    @NotNull
    String getPrefix();

    @NotNull
    String getSuffix();
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.rename;

import com.intellij.codeInsight.template.impl.ConstantNode;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.ModTemplateBuilder;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNameIdentifierOwner;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A rename of a declaration in a template of the editor, as an alternative to {@link ModPsiUpdater#rename(PsiNameIdentifierOwner, List)}.
 */
@ApiStatus.Internal
public final class JavaTemplateRenameUtil {
  public static final String FIELD_NAME = "var";

  private JavaTemplateRenameUtil() {
  }

  /**
   * Starts a template that renames {@code element} in the editor.
   * The name of {@code element} and each of {@code references} are the fields of the template, so that every reference follows the
   * name while the user types.
   * The current name of {@code element} is the first choice, before {@code suggestedNames}.
   *
   * @param element    the declaration to rename; it must have a name identifier
   * @param references the references to {@code element} in the files of {@code updater}; the caller finds them
   */
  public static void renameInTemplate(@NotNull ModPsiUpdater updater,
                                      @NotNull PsiNameIdentifierOwner element,
                                      @NotNull Collection<? extends PsiElement> references,
                                      @NotNull List<@NotNull String> suggestedNames) {
    String name = Objects.requireNonNull(element.getName());
    Set<String> choices = new LinkedHashSet<>();
    choices.add(name);
    choices.addAll(suggestedNames);
    ModTemplateBuilder builder = updater.templateBuilder();
    builder.field(Objects.requireNonNull(element.getNameIdentifier()), FIELD_NAME, new ConstantNode(name).withLookupStrings(choices));
    for (PsiElement reference : references) {
      builder.field(reference, FIELD_NAME, FIELD_NAME, false);
    }
  }
}
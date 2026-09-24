// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand.javadoc;

import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.PsiUpdateCompletionItem;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiField;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Set;
import java.util.stream.Collectors;

/// Wrapper that adds a `{@link object }` or `[object]` link around the output of the `delegate` completion item
@NotNullByDefault
public final class JavadocLinkCompletionItem<T> extends PsiUpdateCompletionItem<T> {
  private final PsiUpdateCompletionItem<T> delegate;
  private final JavadocModCompletionItemProvider.LinkFormat linkFormat;

  /// Funny prefix to work around the inability to change the prefix of the [com.intellij.codeInsight.completion.CompletionResultSet]
  /// from the [com.intellij.modcompletion.ModCompletionItemProvider] side.
  private final String prefix;

  public JavadocLinkCompletionItem(PsiUpdateCompletionItem<T> delegate, JavadocModCompletionItemProvider.LinkFormat format, String prefix) {
    super(delegate.mainLookupString(), delegate.contextObject());
    this.delegate = delegate;
    linkFormat = format;
    this.prefix = prefix;
  }

  @Override
  public @Unmodifiable Set<@NlsSafe String> additionalLookupStrings() {
    return delegate.additionalLookupStrings().stream().map(s -> prefix + s).collect(Collectors.toSet());
  }

  @Override
  public boolean isValid() {
    return delegate.isValid();
  }

  @Override
  public double priority() {
    return delegate.priority();
  }

  @Override
  public AutoCompletionPolicy autoCompletionPolicy() {
    return delegate.autoCompletionPolicy();
  }

  @Override
  public String mainLookupString() {
    return prefix + delegate.mainLookupString();
  }

  @Override
  public T contextObject() {
    return delegate.contextObject();
  }

  @Override
  public ModCompletionItemPresentation presentation() {
    return delegate.presentation();
  }

  @Override
  public String toString() {
    return delegate.toString();
  }

  @Override
  public void update(ActionContext actionContext, InsertionContext insertionContext, ModPsiUpdater updater) {
    Document document = updater.getDocument();

    int startOffset = actionContext.selection().getStartOffset() + prefix.length();
    int qualifierStart = document.getCharsSequence().charAt(startOffset - 1) == '#'
                         ? JavadocModCompletionItemProvider.findClassNameStart(document.getCharsSequence(), startOffset - 1) 
                         : startOffset;

    document.insertString(updater.getCaretOffset(), linkFormat.suffix());
    document.insertString(qualifierStart, linkFormat.prefix());

    var newSelection = actionContext.selection();
    newSelection = TextRange.create(newSelection.getStartOffset() + prefix.length() + linkFormat.prefix().length(),
                                    newSelection.getEndOffset() + linkFormat.prefix().length());

    actionContext = actionContext.withOffset(startOffset + linkFormat.prefix().length())
      .withSelection(newSelection);

    PsiDocumentManager.getInstance(updater.getProject()).commitDocument(document);
    RangeMarker linkMarker =
      document.createRangeMarker(TextRange.create(qualifierStart, updater.getCaretOffset() + linkFormat.suffix().length()));

    delegate.update(actionContext, insertionContext, updater);
    if (contextObject() instanceof PsiField) {
      updater.moveCaretTo(linkMarker.getEndOffset());
    }
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand.javadoc;

import com.intellij.codeInsight.editorActions.CodeDocumentationUtil;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInsight.lookup.LookupElementCustomPreviewHolder;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.lang.documentation.CodeDocumentationProvider;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.PsiUpdateCompletionItem;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiJavaDocumentedElement;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.RefactorJBundle;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// [com.intellij.modcompletion.ModCompletionItem] to handle Markdown Javadoc template preview and insertion
@NotNullByDefault
public final class JavadocMarkdownTemplateCompletionItem extends PsiUpdateCompletionItem<PsiJavaDocumentedElement>
  implements LookupElementCustomPreviewHolder {
  private @Nullable String cachedTemplate = null;

  public JavadocMarkdownTemplateCompletionItem(PsiJavaDocumentedElement context) {
    super(RefactorJBundle.message("insert.javadoc.template"), context);
  }

  @Override
  public void update(ActionContext actionContext, InsertionContext insertionContext, ModPsiUpdater updater) {
    String docs = "\n" + getTemplate();
    updater.getDocument().replaceString(actionContext.selection().getStartOffset(), actionContext.selection().getEndOffset(), docs);
    PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());

    PsiComment comment =
      PsiTreeUtil.getParentOfType(updater.getPsiFile().findElementAt(actionContext.selection().getStartOffset() - 1), PsiComment.class);
    if (comment == null) return;

    CodeStyleManager codeStyleManager = CodeStyleManager.getInstance(updater.getProject());
    CodeDocumentationUtil.formatComment(updater.getPsiFile(), comment, codeStyleManager);

    PsiDocumentManager.getInstance(updater.getProject()).doPostponedOperationsAndUnblockDocument(updater.getDocument());

    updater.getDocument().insertString(comment.getTextRange().getStartOffset() + 3, " ");
    updater.moveCaretTo(comment.getTextRange().getStartOffset() + 4);
  }


  public boolean isAvailable() {
    return !StringUtil.isEmptyOrSpaces(getTemplate());
  }

  private String getTemplate() {
    if (cachedTemplate == null) {
      final CodeDocumentationProvider langDocumentationProvider = CodeDocumentationUtil.getCodeProvider(JavaLanguage.INSTANCE);
      assert langDocumentationProvider != null;

      String potentialDocs = langDocumentationProvider.generateDocumentationContentStub(contextObject().getDocComment());
      cachedTemplate = potentialDocs == null ? "" : potentialDocs.stripTrailing().stripIndent();
    }
    return cachedTemplate;
  }

  @Override
  public ModCompletionItemPresentation presentation() {
    return new ModCompletionItemPresentation(MarkupText.plainText(mainLookupString()));
  }

  @Override
  public IntentionPreviewInfo preview(ActionContext ctx) {
    return new IntentionPreviewInfo.Snippet(JavaFileType.INSTANCE, "/// \n" + getTemplate(),
                                            contextObject().getContainingFile().getFileDocument().getLineNumber(ctx.offset()));
  }
}

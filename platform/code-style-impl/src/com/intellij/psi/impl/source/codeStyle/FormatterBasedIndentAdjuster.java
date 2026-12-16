// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.codeStyle;

import com.intellij.formatting.FormattingMode;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtilBase;
import com.intellij.psi.text.BlockSupport;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
final class FormatterBasedIndentAdjuster  {
  private static final int MAX_SYNCHRONOUS_ADJUSTMENT_DOC_SIZE = 100000;

  private FormatterBasedIndentAdjuster() {
  }

  static void scheduleIndentAdjustment(@NotNull Project project,
                                       @NotNull Document document,
                                       int offset) {
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
    PsiFile file = documentManager.getPsiFile(document);
    if (file == null) return;
    if (isSynchronousAdjustment(document, file)) {
      if (document instanceof DocumentWindow window) {
        int hostOffset = window.injectedToHost(offset);
        documentManager.commitDocument(document);
        if (!window.isValid() || !file.isValid()) {
          adjustInNewInjection(project, window.getDelegate(), hostOffset);
          return;
        }
      }
      else {
        documentManager.commitDocument(document);
      }
    }
    new IndentAdjusterRunnable(project, document, file, offset).run();
  }

  private static void adjustInNewInjection(@NotNull Project project, @NotNull Document hostDocument, int hostOffset) {
    PsiFile hostFile = PsiDocumentManager.getInstance(project).getPsiFile(hostDocument);
    if (hostFile == null) return;
    PsiFile injectedFile = InjectedLanguageUtilBase.findInjectedPsiNoCommit(hostFile, hostOffset);
    if (injectedFile == null || !(injectedFile.getViewProvider().getDocument() instanceof DocumentWindow newWindow)) return;
    new IndentAdjusterRunnable(project, newWindow, injectedFile, newWindow.hostToInjected(hostOffset)).run();
  }

  private static boolean isSynchronousAdjustment(@NotNull Document document, @NotNull PsiFile file) {
    return ApplicationManager.getApplication().isUnitTestMode() ||
           document.getTextLength() <= MAX_SYNCHRONOUS_ADJUSTMENT_DOC_SIZE && !BlockSupport.isTooDeep(file);
  }

  static final class IndentAdjusterRunnable implements Runnable {
    private final Project myProject;
    private final int myLine;
    private final Document myDocument;
    private final PsiFile myPsiFile;

    IndentAdjusterRunnable(@NotNull Project project,
                           @NotNull Document document,
                           @NotNull PsiFile psiFile,
                           int offset) {
      myProject = project;
      myDocument = document;
      myLine = myDocument.getLineNumber(offset);
      myPsiFile = psiFile;
    }

    @Override
    public void run() {
      int lineStart = myDocument.getLineStartOffset(myLine);
      int indentEnd = CharArrayUtil.shiftForward(myDocument.getCharsSequence(), lineStart, " \t");
      RangeMarker indentMarker = myDocument.createRangeMarker(lineStart, indentEnd);
      CodeStyleManager codeStyleManager = CodeStyleManager.getInstance(myProject);
      if (isSynchronousAdjustment(myDocument, myPsiFile)) {
        updateIndent(indentMarker,
                     codeStyleManager.getLineIndent(myPsiFile, lineStart, FormattingMode.ADJUST_INDENT_ON_ENTER));
      }
      else {
        ReadAction
          .nonBlocking(() -> codeStyleManager.getLineIndent(myPsiFile, lineStart, FormattingMode.ADJUST_INDENT_ON_ENTER))
          .withDocumentsCommitted(myProject)
          .finishOnUiThread(ModalityState.nonModal(), indentString -> updateIndent(indentMarker, indentString))
          .submit(AppExecutorUtil.getAppExecutorService());
      }
    }

    private void updateIndent(@NotNull RangeMarker indentMarker, @Nullable String newIndent) {
      if (newIndent != null) {
        CommandProcessor.getInstance().runUndoTransparentAction(
          () ->
            ApplicationManager.getApplication().runWriteAction(() -> {
              myDocument.replaceString(indentMarker.getStartOffset(), indentMarker.getEndOffset(), newIndent);
              indentMarker.dispose();
            }));
      }
    }
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.PsiUpdateModCommandQuickFix;
import com.intellij.openapi.editor.ConvertIndentsUtil;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PythonCodeStyleService;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;


@ApiStatus.Internal
public class ConvertIndentsFix extends PsiUpdateModCommandQuickFix {
  private final boolean myToSpaces;

  public ConvertIndentsFix(boolean toSpaces) {
    myToSpaces = toSpaces;
  }

  @Override
  public @NotNull String getName() {
    return myToSpaces ? PyPsiBundle.message("QFIX.convert.indents.to.spaces") : PyPsiBundle.message("QFIX.convert.indents.to.tabs");
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.convert.indents");
  }

  @Override
  protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
    PsiFile file = element.getContainingFile();
    Document document = file.getFileDocument();
    int tabSize = PythonCodeStyleService.getInstance().getIndentSize(file);
    TextRange allDoc = new TextRange(0, document.getTextLength());
    if (myToSpaces) {
      ConvertIndentsUtil.convertIndentsToSpaces(document, tabSize, allDoc);
    }
    else {
      ConvertIndentsUtil.convertIndentsToTabs(document, tabSize, allDoc);
    }
  }
}

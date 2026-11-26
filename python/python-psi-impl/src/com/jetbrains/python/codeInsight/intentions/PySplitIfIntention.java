// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.intentions;

import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.modcommand.PsiUpdateModCommandAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyBinaryExpression;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyIfPart;
import com.jetbrains.python.psi.PyIfStatement;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public final class PySplitIfIntention extends PsiUpdateModCommandAction<PsiElement> {
  public PySplitIfIntention() {
    super(PsiElement.class);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("INTN.NAME.split.if");
  }

  @Override
  protected @Nullable Presentation getPresentation(@NotNull ActionContext context, @NotNull PsiElement element) {
    if (!(element.getContainingFile() instanceof PyFile) || findCondition(element) == null) {
      return null;
    }
    return Presentation.of(PyPsiBundle.message("INTN.split.if"));
  }

  private static @Nullable PyBinaryExpression findCondition(@NotNull PsiElement elementAtOffset) {
    if (elementAtOffset.getNode() == null) {
      return null;
    }

    // PY-745
    final IElementType elementType = elementAtOffset.getNode().getElementType();
    if (elementType == PyTokenTypes.COLON) {
      elementAtOffset = elementAtOffset.getPrevSibling();
      elementAtOffset = PyPsiUtils.getPrevNonCommentSibling(elementAtOffset, false);
    }
    else if (elementType == PyTokenTypes.IF_KEYWORD) {
      elementAtOffset = elementAtOffset.getNextSibling();
      elementAtOffset = PyPsiUtils.getNextNonCommentSibling(elementAtOffset, false);
    }

    PyBinaryExpression element = PsiTreeUtil.getParentOfType(elementAtOffset, PyBinaryExpression.class, false);
    if (element == null) {
      return null;
    }

    while (element.getParent() instanceof PyBinaryExpression parent) {
      element = parent;
    }
    if (element.getOperator() != PyTokenTypes.AND_KEYWORD || element.getRightExpression() == null) {
      return null;
    }
    if (!(element.getParent() instanceof PyIfPart)) {
      return null;
    }
    return element;
  }

  @Override
  protected void invoke(@NotNull ActionContext context, @NotNull PsiElement elementAtOffset, @NotNull ModPsiUpdater updater) {
    PyBinaryExpression element = findCondition(elementAtOffset);
    if (element == null) return;
    PyIfStatement ifStatement = PsiTreeUtil.getParentOfType(element, PyIfStatement.class);
    if (ifStatement == null) return;
    PyElementGenerator elementGenerator = PyElementGenerator.getInstance(context.project());

    PyIfStatement subIf = (PyIfStatement)ifStatement.copy();

    subIf.getIfPart().getCondition().replace(element.getRightExpression());
    ifStatement.getIfPart().getCondition().replace(element.getLeftExpression());
    PyStatementList statementList =
      elementGenerator.createFromText(LanguageLevel.getDefault(), PyIfStatement.class, "if a:\n    a = 1").getIfPart().getStatementList();
    statementList.getStatements()[0].replace(subIf);
    PyIfStatement newIf = elementGenerator.createFromText(LanguageLevel.getDefault(), PyIfStatement.class, "if a:\n    a = 1");
    newIf.getIfPart().getCondition().replace(ifStatement.getIfPart().getCondition());
    newIf.getIfPart().getStatementList().replace(statementList);
    for (PyIfPart elif : ifStatement.getElifParts()) {
      newIf.add(elif);
    }
    if (ifStatement.getElsePart() != null) {
      newIf.add(ifStatement.getElsePart());
    }
    ifStatement.replace(newIf);
  }
}

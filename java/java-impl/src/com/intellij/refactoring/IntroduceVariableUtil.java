// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring;

import com.intellij.codeInsight.CodeInsightFrontbackUtil;
import com.intellij.codeInsight.daemon.impl.quickfix.AddNewArrayExpressionFix;
import com.intellij.codeInsight.intention.impl.TypeExpression;
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.PsiTypeLookupItem;
import com.intellij.codeInsight.template.Expression;
import com.intellij.codeInsight.template.ExpressionContext;
import com.intellij.codeInsight.template.Result;
import com.intellij.codeInsight.template.TextResult;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaResolveResult;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiArrayInitializerExpression;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiCallExpression;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassObjectAccessExpression;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDiamondType;
import com.intellij.psi.PsiDiamondTypeImpl;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiEllipsisType;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFunctionalExpression;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiLambdaExpression;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiPatternVariable;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiReturnStatement;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiSuperExpression;
import com.intellij.psi.PsiSwitchStatement;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.impl.PsiDiamondTypeUtil;
import com.intellij.psi.impl.source.tree.java.ReplaceExpressionUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.util.ArrayUtil;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.psiutils.CodeBlockSurrounder;
import com.siyeh.ig.psiutils.CommentTracker;
import com.siyeh.ig.psiutils.ExpressionUtils;
import com.siyeh.ig.psiutils.VariableAccessUtils;
import com.siyeh.ipp.psiutils.ErrorUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class IntroduceVariableUtil {

  private static final Logger LOG = Logger.getInstance(IntroduceVariableUtil.class);
  public static final Key<Boolean> NEED_PARENTHESIS = Key.create("NEED_PARENTHESIS");
  private static final @NonNls String PREFER_STATEMENTS_OPTION = "introduce.variable.prefer.statements";

  public static boolean selectLineAtCaret(int offset, PsiElement[] statementsInRange) {
    TextRange range = statementsInRange[0].getTextRange();
    if (statementsInRange[0] instanceof PsiExpressionStatement) {
      range = ((PsiExpressionStatement)statementsInRange[0]).getExpression().getTextRange();
    }

    return range.getStartOffset() > offset || range.getEndOffset() <= offset || isPreferStatements();
  }

  public static int preferredSelection(PsiElement[] statementsInRange, List<? extends PsiExpression> expressions) {
    int selection;
    if (statementsInRange.length == 1 &&
        statementsInRange[0] instanceof PsiExpressionStatement &&
        PsiUtilCore.hasErrorElementChild(statementsInRange[0])) {
      selection = expressions.indexOf(((PsiExpressionStatement)statementsInRange[0]).getExpression());
    } else {
      selection = (expressions.getFirst() instanceof PsiReferenceExpression ref && ref.resolve() instanceof PsiLocalVariable) ? 1 : -1;
    }
    return selection;
  }

  public static boolean isPreferStatements() {
    return PropertiesComponent.getInstance().getBoolean(PREFER_STATEMENTS_OPTION) || Registry.is(PREFER_STATEMENTS_OPTION, false);
  }

  /**
   * @see IntroduceVariableUtil#getIntroduceVariableCandidates(Project, Document, PsiFile, int)
   */
  public static @NotNull IntroduceVariableCandidates getIntroduceVariableCandidates(
    @NotNull Project project,
    @NotNull Editor editor,
    @NotNull PsiFile file,
    int offset) {
    return getIntroduceVariableCandidates(project, editor.getDocument(), file, offset);
  }

  /**
   * @return the expressions that can be extracted into the variable near the given {@code offset}
   * and the recommended {@link TextRange} to select the expression from (could be null).
   * @see IntroduceVariableCandidates
   */
  public static @NotNull IntroduceVariableCandidates getIntroduceVariableCandidates(
    @NotNull Project project,
    @NotNull Document document,
    @NotNull PsiFile file,
    int offset) {
    final PsiElement[] statementsInRange = findStatementsAtOffset(document, file, offset);
    int line = document.getLineNumber(offset);
    TextRange lineRange =
      TextRange.create(document.getLineStartOffset(line), Math.min(document.getLineEndOffset(line) + 1, document.getTextLength()));

    //try line selection
    if (statementsInRange.length == 1 && selectLineAtCaret(offset, statementsInRange)) {
      final PsiExpression expressionInRange =
        findExpressionInRange(project, file, lineRange.getStartOffset(), lineRange.getEndOffset());
      if (expressionInRange != null && getErrorMessage(expressionInRange) == null) {
        return new IntroduceVariableCandidates(lineRange, Collections.singletonList(expressionInRange));
      }
    }

    final List<PsiExpression> expressions = ContainerUtil
      .filter(CommonJavaRefactoringUtil.collectExpressions(file, document, offset, false), expression ->
        CommonJavaRefactoringUtil.getParentStatement(expression, false) != null ||
        PsiTreeUtil.getParentOfType(expression, PsiField.class, true, PsiStatement.class) != null);
    if (expressions.isEmpty()) {
      return new IntroduceVariableCandidates(lineRange, Collections.emptyList());
    }
    else if (!isChooserNeeded(expressions)) {
      return new IntroduceVariableCandidates(expressions.getFirst().getTextRange(), expressions);
    }
    else {
      return new IntroduceVariableCandidates(null, expressions);
    }
  }


  /**
   * @return single expression that can be extracted into the variable.
   */
  public static PsiExpression findExpressionInRange(@NotNull Project project, @NotNull PsiFile file, int startOffset, int endOffset) {
    PsiExpression tempExpr = CodeInsightFrontbackUtil.findExpressionInRange(file, startOffset, endOffset);
    if (tempExpr == null) {
      PsiElement[] statements = CodeInsightFrontbackUtil.findStatementsInRange(file, startOffset, endOffset);
      if (statements.length == 1) {
        PsiElement statement = statements[0];
        if (statement instanceof PsiExpressionStatement expressionStatement) {
          tempExpr = expressionStatement.getExpression();
        }
        else if (statement instanceof PsiReturnStatement returnStatement) {
          tempExpr = returnStatement.getReturnValue();
        }
        else if (statement instanceof PsiSwitchStatement) {
          PsiExpression expr = JavaPsiFacade.getElementFactory(project).createExpressionFromText(statement.getText(), statement);
          TextRange range = statement.getTextRange();
          final RangeMarker rangeMarker = file.getViewProvider().getDocument().createRangeMarker(range);
          expr.putUserData(ElementToWorkOn.TEXT_RANGE, rangeMarker);
          expr.putUserData(ElementToWorkOn.PARENT, statement);
          return expr;
        }
      }
    }

    if (tempExpr == null) {
      tempExpr = getSelectedExpression(project, file, startOffset, endOffset);
    }
    return CommonJavaRefactoringUtil.isExtractable(tempExpr) ? tempExpr : null;
  }

  public static PsiElement[] findStatementsAtOffset(@NotNull Editor editor, @NotNull PsiFile file, int offset) {
    final Document document = editor.getDocument();
    return findStatementsAtOffset(document, file, offset);
  }

  @ApiStatus.Internal
  public static PsiElement[] findStatementsAtOffset(@NotNull Document document, @NotNull PsiFile file, int offset) {
    final int lineNumber = document.getLineNumber(offset);
    final int lineStart = document.getLineStartOffset(lineNumber);
    final int lineEnd = document.getLineEndOffset(lineNumber);

    return CodeInsightFrontbackUtil.findStatementsInRange(file, lineStart, lineEnd);
  }

  /**
   * @return can return NotNull value although extraction will fail: reason could be retrieved from {@link #getErrorMessage(PsiExpression)}
   */
  public static PsiExpression getSelectedExpression(Project project, PsiFile file, int startOffset, int endOffset) {
    final InjectedLanguageManager injectedLanguageManager = InjectedLanguageManager.getInstance(project);
    PsiElement elementAtStart = file.findElementAt(startOffset);
    if (elementAtStart != null && isStringLiteral(elementAtStart) && elementAtStart.getTextRange().getEndOffset() - 1 == startOffset) {
      PsiLiteralExpression expressionAtStart = PsiTreeUtil.getParentOfType(elementAtStart, PsiLiteralExpression.class);
      PsiExpression nextExpression = PsiTreeUtil.getNextSiblingOfType(expressionAtStart, PsiExpression.class);
      if (nextExpression != null) {
        elementAtStart = nextExpression;
        startOffset = nextExpression.getTextRange().getStartOffset();
      }
    }
    if (elementAtStart == null || elementAtStart instanceof PsiWhiteSpace || elementAtStart instanceof PsiComment) {
      final PsiElement element = PsiTreeUtil.skipWhitespacesAndCommentsForward(elementAtStart);
      if (element != null) {
        startOffset = element.getTextOffset();
        elementAtStart = file.findElementAt(startOffset);
      }
      if (elementAtStart == null) {
        if (injectedLanguageManager.isInjectedFragment(file)) {
          return getSelectionFromInjectedHost(project, file, injectedLanguageManager, startOffset, endOffset);
        } else {
          return null;
        }
      }
      startOffset = elementAtStart.getTextOffset();
    }
    PsiElement elementAtEnd = file.findElementAt(endOffset - 1);
    if (elementAtEnd != null && isStringLiteral(elementAtEnd) && elementAtEnd.getTextRange().getStartOffset() + 1 == endOffset) {
      PsiLiteralExpression expressionAtEnd = PsiTreeUtil.getParentOfType(elementAtEnd, PsiLiteralExpression.class);
      PsiExpression prevExpression = PsiTreeUtil.getPrevSiblingOfType(expressionAtEnd, PsiExpression.class);
      if (prevExpression != null) {
        elementAtEnd = prevExpression;
        endOffset = prevExpression.getTextRange().getEndOffset();
      }
    }
    if (elementAtEnd == null || elementAtEnd instanceof PsiWhiteSpace || elementAtEnd instanceof PsiComment) {
      elementAtEnd = PsiTreeUtil.skipWhitespacesAndCommentsBackward(elementAtEnd);
      if (elementAtEnd == null) return null;
      endOffset = elementAtEnd.getTextRange().getEndOffset();
    }

    if (endOffset <= startOffset) return null;

    PsiElement elementAt = PsiTreeUtil.findCommonParent(elementAtStart, elementAtEnd);
    if (elementAt instanceof PsiExpressionStatement statement) {
      return statement.getExpression();
    }
    final PsiExpression containingExpression = PsiTreeUtil.getParentOfType(elementAt, PsiExpression.class, false);

    if (containingExpression != null && containingExpression == elementAtEnd && startOffset == containingExpression.getTextOffset()) {
      return containingExpression;
    }

    if (containingExpression == null || containingExpression instanceof PsiLambdaExpression) {
      if (injectedLanguageManager.isInjectedFragment(file)) {
        return getSelectionFromInjectedHost(project, file, injectedLanguageManager, startOffset, endOffset);
      }
      elementAt = null;
    }
    final PsiLiteralExpression literalExpression = PsiTreeUtil.getParentOfType(elementAt, PsiLiteralExpression.class);

    final PsiLiteralExpression startLiteralExpression = PsiTreeUtil.getParentOfType(elementAtStart, PsiLiteralExpression.class);
    final PsiLiteralExpression endLiteralExpression = PsiTreeUtil.getParentOfType(file.findElementAt(endOffset), PsiLiteralExpression.class);

    String text = null;
    PsiExpression tempExpr;
    try {
      text = file.getText().subSequence(startOffset, endOffset).toString();
      String prefix = null;
      if (startLiteralExpression != null) {
        final int startExpressionOffset = startLiteralExpression.getTextOffset();
        if (startOffset == startExpressionOffset + 1) {
          text = "\"" + text;
        } else if (startOffset > startExpressionOffset + 1){
          prefix = "\" + ";
          text = "\"" + text;
        }
      }

      String suffix = null;
      if (endLiteralExpression != null) {
        final int endExpressionOffset = endLiteralExpression.getTextOffset() + endLiteralExpression.getTextLength();
        if (endOffset == endExpressionOffset - 1) {
          text += "\"";
        } else if (endOffset < endExpressionOffset - 1) {
          suffix = " + \"";
          text += "\"";
        }
      }

      if (startLiteralExpression == null && endLiteralExpression == null && StringUtil.endsWithChar(text, ';')) {
        text = text.substring(0, text.length() - 1);
      }

      if (literalExpression != null && text.equals(literalExpression.getText())) return literalExpression;

      final PsiElement parent = literalExpression != null ? literalExpression : elementAt;
      PsiElement commonParent = PsiTreeUtil.findCommonParent(elementAtStart, elementAtEnd);
      PsiElement context = Objects.requireNonNullElse(parent, commonParent);
      if (TextRange.create(startOffset, endOffset).contains(context.getTextRange())){
        context = context.getParent();
      }
      final PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(project);
      tempExpr = elementFactory.createExpressionFromText(text, context);

      if (ErrorUtil.containsDeepError(tempExpr)) return null;

      tempExpr.putUserData(ElementToWorkOn.PREFIX, prefix);
      tempExpr.putUserData(ElementToWorkOn.SUFFIX, suffix);

      // The document of the analysed file itself: the offsets are its own, and it may be a non-physical copy, which
      // PsiDocumentManager does not know, e.g. the copy a ModCommand updates.
      tempExpr.putUserData(ElementToWorkOn.TEXT_RANGE, file.getFileDocument().createRangeMarker(startOffset, endOffset));

      if (parent != null) {
        tempExpr.putUserData(ElementToWorkOn.PARENT, parent);
      }
      else {
        PsiElement errorElement = elementAtStart instanceof PsiErrorElement element
                                  ? element
                                  : PsiTreeUtil.getNextSiblingOfType(elementAtStart, PsiErrorElement.class);
        if (errorElement == null) {
          errorElement = PsiTreeUtil.getParentOfType(elementAtStart, PsiErrorElement.class);
        }
        if (commonParent instanceof PsiMethod method && isIncompleteMethod(method)) {
          errorElement = method;
        }
        if (errorElement == null) return null;
        if (errorElement.getParent() instanceof PsiMethod method && isIncompleteMethod(method)) {
          errorElement = method;
        }
        if (!(errorElement.getParent() instanceof PsiClass)) return null;
        tempExpr.putUserData(ElementToWorkOn.PARENT, errorElement);
        tempExpr.putUserData(ElementToWorkOn.OUT_OF_CODE_BLOCK, Boolean.TRUE);
      }

      final String fakeInitializer = "intellijidearulezzz";
      final int[] refIdx = new int[1];
      final PsiElement toBeExpression =
        createReplacement(fakeInitializer, project, prefix, suffix, parent, TextRange.create(startOffset, endOffset), refIdx);
      if (ErrorUtil.containsDeepError(toBeExpression)) return null;
      if (literalExpression != null && toBeExpression instanceof PsiExpression expression) {
        PsiType type = expression.getType();
        if (type != null && !type.equals(literalExpression.getType())) {
          return null;
        }
      }
      else if (containingExpression != null) {
        PsiType containingExpressionType = containingExpression.getType();
        PsiType tempExprType = tempExpr.getType();
        if (containingExpressionType != null &&
            (tempExprType == null || !TypeConversionUtil.isAssignable(containingExpressionType, tempExprType))) {
          return null;
        }
      }

      final PsiReferenceExpression refExpr =
        PsiTreeUtil.getParentOfType(toBeExpression.findElementAt(refIdx[0]), PsiReferenceExpression.class);
      if (refExpr == null) return null;
      if (toBeExpression == refExpr && refIdx[0] > 0) {
        return null;
      }
      if (ReplaceExpressionUtil.isNeedParenthesis(refExpr.getNode(), tempExpr.getNode())) {
        tempExpr.putCopyableUserData(NEED_PARENTHESIS, Boolean.TRUE);
        return tempExpr;
      }
    }
    catch (IncorrectOperationException e) {
      if (elementAt instanceof PsiExpressionList) {
        return elementAt.getParent() instanceof PsiCallExpression expression
               ? createArrayCreationExpression(text, startOffset, endOffset, expression)
               : null;
      }
      return null;
    }

    return tempExpr;
  }

  private static boolean isStringLiteral(PsiElement elementAtEnd) {
    return elementAtEnd.getNode().getElementType().equals(JavaTokenType.STRING_LITERAL);
  }

  private static boolean isIncompleteMethod(@Nullable PsiMethod incompleteMethod) {
    return incompleteMethod != null && incompleteMethod.getReturnTypeElement() == null && incompleteMethod.getBody() == null;
  }

  private static PsiExpression getSelectionFromInjectedHost(Project project,
                                                            PsiFile file,
                                                            InjectedLanguageManager injectedLanguageManager,
                                                            int startOffset,
                                                            int endOffset) {
    final PsiLanguageInjectionHost injectionHost = injectedLanguageManager.getInjectionHost(file);
    if (injectionHost == null) return null;
    return getSelectedExpression(project, injectionHost.getContainingFile(), injectedLanguageManager.injectedToHost(file, startOffset),
                                 injectedLanguageManager.injectedToHost(file, endOffset));
  }

  public static @NlsContexts.DialogMessage @Nullable String getErrorMessage(PsiExpression expr) {
    final Boolean needParenthesis = expr.getCopyableUserData(NEED_PARENTHESIS);
    if (needParenthesis != null && needParenthesis.booleanValue()) {
      return JavaRefactoringBundle.message("introduce.variable.message.change.semantics.warning");
    }
    if (expr instanceof PsiClassObjectAccessExpression && PsiUtilCore.hasErrorElementChild(expr)) {
      return JavaRefactoringBundle.message("selected.block.should.represent.an.expression");
    }
    if (expr instanceof PsiSuperExpression) {
      return JavaRefactoringBundle.message("selected.expression.cannot.be.extracted");
    }
    if (!CodeBlockSurrounder.canSurround(expr)) {
      PsiExpression topLevelExpression = ExpressionUtils.getTopLevelExpression(expr);
      if (topLevelExpression != expr) {
        for (PsiVariable variable : VariableAccessUtils.collectUsedVariables(expr)) {
          if (variable instanceof PsiPatternVariable && PsiTreeUtil.isAncestor(topLevelExpression, variable, true) &&
              !PsiTreeUtil.isAncestor(expr, variable, true)) {
            return JavaRefactoringBundle.message("introduce.variable.message.expression.refers.to.pattern.variable.declared.outside", variable.getName());
          }
        }
      }
      if (topLevelExpression.getParent() instanceof PsiField f && f.getParent() instanceof PsiImplicitClass) {
        return JavaRefactoringBundle.message("introduce.variable.message.cannot.extract.in.implicit.class");
      }
    }
    return null;
  }

  private static PsiExpression createArrayCreationExpression(String text, int startOffset, int endOffset, PsiCallExpression parent) {
    if (text == null || parent == null) return null;
    if (text.contains(",")) {
      PsiExpressionList argumentList = parent.getArgumentList();
      assert argumentList != null; // checked at call site
      final PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(parent.getProject());
      final JavaResolveResult resolveResult = parent.resolveMethodGenerics();
      final PsiMethod psiMethod = (PsiMethod)resolveResult.getElement();
      if (psiMethod == null || !psiMethod.isVarArgs()) return null;
      final PsiParameter[] parameters = psiMethod.getParameterList().getParameters();
      final PsiParameter varargParameter = parameters[parameters.length - 1];
      final PsiType type = varargParameter.getType();
      LOG.assertTrue(type instanceof PsiEllipsisType);
      final PsiArrayType psiType = (PsiArrayType)((PsiEllipsisType)type).toArrayType();
      final PsiExpression[] args = argumentList.getExpressions();
      final PsiSubstitutor psiSubstitutor = resolveResult.getSubstitutor();

      if (args.length < parameters.length || startOffset < args[parameters.length - 1].getTextRange().getStartOffset()) return null;

      final PsiFile containingFile = parent.getContainingFile();

      PsiElement startElement = containingFile.findElementAt(startOffset);
      while (startElement != null && startElement.getParent() != argumentList) {
        startElement = startElement.getParent();
      }
      if (!(startElement instanceof PsiExpression) || startOffset > startElement.getTextOffset()) return null;

      PsiElement endElement = containingFile.findElementAt(endOffset - 1);
      while (endElement != null && endElement.getParent() != argumentList) {
        endElement = endElement.getParent();
      }
      if (!(endElement instanceof PsiExpression) || endOffset < endElement.getTextRange().getEndOffset()) return null;

      final PsiType componentType = TypeConversionUtil.erasure(psiSubstitutor.substitute(psiType.getComponentType()));
      try {
        int start = ArrayUtil.indexOf(args, startElement);
        int end = ArrayUtil.indexOf(args, endElement);
        if (start != parameters.length - 1 || end != args.length - 1) return null;
        final PsiExpression expressionFromText =
          elementFactory.createExpressionFromText("new " + componentType.getCanonicalText() + "[]{" + text + "}", parent);
        // The document of the analysed file itself, not of its original, see the marker of a partial selection above.
        final RangeMarker rangeMarker = containingFile.getFileDocument().createRangeMarker(startOffset, endOffset);
        expressionFromText.putUserData(ElementToWorkOn.TEXT_RANGE, rangeMarker);
        expressionFromText.putUserData(ElementToWorkOn.PARENT, parent);
        return expressionFromText;
      }
      catch (IncorrectOperationException e) {
        return null;
      }
    }
    return null;
  }

  /**
   * Builds the code that replaces {@code parent}: its text before {@code textRange}, {@code prefix}, {@code refText}, {@code suffix} and
   * its text after {@code textRange}. The text of {@code parent} before or after the range is dropped if it is blank or only quotes and
   * the prefix or the suffix there is null.
   * <p>
   * For example, for the selected statements of {@code static void foo() { System.out.println(""); System.out.println(""); }}
   * ({@code IntroduceFunctionalParameterTest#testSampleRunnable}), the parent and the range are the body of {@code foo}, the prefix is
   * the text of the body before the statements and the suffix is {@code .run();} with the text after them, so {@code anObject} gives the
   * body {@code { anObject.run(); }}.
   *
   * @param refText   the text that replaces the range, such as the name of the new variable or parameter
   * @param parent    the code that holds {@code textRange}; null gives an expression of {@code refText} alone
   * @param textRange the range of the file of {@code parent} that {@code refText} replaces
   * @param refIdx    gets the offset of {@code refText} in the result, if {@code parent} is not null
   * @return a statement, a code block or an expression, as {@code parent} is
   */
  public static @NotNull PsiElement createReplacement(@NonNls @NotNull String refText,
                                                      @NotNull Project project,
                                                      @Nullable String prefix,
                                                      @Nullable String suffix,
                                                      @Nullable PsiElement parent,
                                                      @NotNull TextRange textRange,
                                                      int @NotNull [] refIdx) {
    String text = refText;
    if (parent != null) {
      final String allText = parent.getContainingFile().getText();
      final TextRange parentRange = parent.getTextRange();

      LOG.assertTrue(parentRange.getStartOffset() <= textRange.getStartOffset(), parent + "; prefix:" + prefix + "; suffix:" + suffix);
      String beg = allText.substring(parentRange.getStartOffset(), textRange.getStartOffset());
      //noinspection SSBasedInspection (suggested replacement breaks behavior)
      if (StringUtil.stripQuotesAroundValue(beg).trim().isEmpty() && prefix == null) beg = "";

      LOG.assertTrue(textRange.getEndOffset() <= parentRange.getEndOffset(), parent + "; prefix:" + prefix + "; suffix:" + suffix);
      String end = allText.substring(textRange.getEndOffset(), parentRange.getEndOffset());
      //noinspection SSBasedInspection (suggested replacement breaks behavior)
      if (StringUtil.stripQuotesAroundValue(end).trim().isEmpty() && suffix == null) end = "";

      final String start = beg + (prefix != null ? prefix : "");
      refIdx[0] = start.length();
      text = start + refText + (suffix != null ? suffix : "") + end;
    }
    final PsiElementFactory factory = JavaPsiFacade.getElementFactory(project);
    return parent instanceof PsiStatement ? factory.createStatementFromText(text, parent) :
                                            parent instanceof PsiCodeBlock ? factory.createCodeBlockFromText(text, parent)
                                                                           : factory.createExpressionFromText(text, parent);
  }

  public static boolean isChooserNeeded(List<? extends PsiExpression> expressions) {
    if (expressions.size() == 1) {
      final PsiExpression expression = expressions.getFirst();
      return expression instanceof PsiNewExpression newExpression && newExpression.getAnonymousClass() != null;
    }
    return true;
  }

  public static Expression createExpression(TypeExpression expression, String defaultType) {
    return new Expression() {
      @Override
      public Result calculateResult(ExpressionContext context) {
        return new TextResult(defaultType);
      }

      @Override
      public LookupElement[] calculateLookupItems(ExpressionContext context) {
        final LookupElement[] elements = expression.calculateLookupItems(context);
        if (elements != null) {
          LookupElement toBeSelected = null;
          for (LookupElement element : elements) {
            if (element instanceof PsiTypeLookupItem item && item.getType().getPresentableText().equals(defaultType)) {
              toBeSelected = element;
              break;
            }
          }
          if (toBeSelected != null) {
            final int idx = ArrayUtil.find(elements, toBeSelected);
            if (idx > 0) {
              return ArrayUtil.prepend(toBeSelected, ArrayUtil.remove(elements, idx));
            }
          }
        }
        return elements;
      }

      @Override
      public String getAdvertisingText() {
        return null;
      }
    };
  }

  /**
   * Ensure that diamond inside initializer is expanded, then replace variable type with var
   */
  public static PsiElement expandDiamondsAndReplaceExplicitTypeWithVar(PsiTypeElement typeElement, PsiElement context) {
    PsiElement parent = typeElement.getParent();
    if (parent instanceof PsiVariable var) {
      PsiExpression initializer = var.getInitializer();
      if (initializer instanceof PsiNewExpression expression) {
        final PsiDiamondType.DiamondInferenceResult diamondResolveResult =
          PsiDiamondTypeImpl.resolveInferredTypesNoCheck(expression, initializer);
        if (!diamondResolveResult.getInferredTypes().isEmpty()) {
          PsiDiamondTypeUtil.expandTopLevelDiamondsInside(initializer);
        }
      }
      else if (initializer instanceof PsiArrayInitializerExpression i) {
        AddNewArrayExpressionFix.doFix(i);
      }
      else if (initializer instanceof PsiFunctionalExpression) {
        PsiElementFactory factory = JavaPsiFacade.getElementFactory(initializer.getProject());
        PsiTypeCastExpression castExpression =
          (PsiTypeCastExpression)factory.createExpressionFromText("(" + typeElement.getText() + ")a", initializer);
        Objects.requireNonNull(castExpression.getOperand()).replace(initializer);
        initializer.replace(castExpression);
      }
    }

    PsiTypeElement varTypeElement = JavaPsiFacade.getElementFactory(context.getProject()).createTypeElementFromText("var", context);
    return new CommentTracker().replaceAndRestoreComments(typeElement, varTypeElement);
  }

  /**
   * @return the expression that {@link #replace} replaces for {@code expression}: the {@code new} expression of an array initializer, else
   * the outermost parentheses around it. For example, {@code {1, 2}} of {@code new int[]{1, 2}} gives the {@code new} expression.
   */
  public static @NotNull PsiExpression findReplacedExpression(@NotNull PsiExpression expression) {
    return expression instanceof PsiArrayInitializerExpression && expression.getParent() instanceof PsiNewExpression newExpression
           ? newExpression
           : CommonJavaRefactoringUtil.outermostParenthesizedExpression(expression);
  }

  public static PsiElement replace(PsiExpression expr1, PsiExpression ref, Project project) {
    final PsiExpression expr2 = findReplacedExpression(expr1);
    if (expr2.isPhysical() || expr1.getUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL) != null
        || IntentionPreviewUtils.isPreviewElement(expr2)) {
      PsiElement replaced = expr2.replace(ref);
      if (expr1.getUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL) != null) {
        ElementToWorkOn.REPLACE_NON_PHYSICAL.set(replaced, expr1.getUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL));
      }
      return replaced;
    }
    else {
      final String prefix  = expr1.getUserData(ElementToWorkOn.PREFIX);
      final String suffix  = expr1.getUserData(ElementToWorkOn.SUFFIX);
      final PsiElement parent = expr1.getUserData(ElementToWorkOn.PARENT);
      final RangeMarker rangeMarker = expr1.getUserData(ElementToWorkOn.TEXT_RANGE);

      LOG.assertTrue(parent != null, expr1);
      LOG.assertTrue(rangeMarker != null, expr1);
      // The marker is compared against the text of the parent below, so the document has to have caught up with the
      // changes made to the PSI so far, like a field added above the parent.
      PsiDocumentManager.getInstance(project).doPostponedOperationsAndUnblockDocument(rangeMarker.getDocument());
      final TextRange textRange = rangeMarker.getTextRange();
      return parent.replace(createReplacement(ref.getText(), project, prefix, suffix, parent, textRange, new int[1]));
    }
  }

  /**
   * Stores information about expressions that can be extracted into the variable near the cursor position.
   * @param bestRangeToExtractFrom {@link TextRange} in which the most appropriate expression for extraction should be searched.
   *                               It is null when there are multiple expressions to extract within the given selection.
   *                               Also, it can be used as a range in the editor to highlight in case an error has been found.
   * @param expressions list of expressions that can be extracted into variable.
   */
  public record IntroduceVariableCandidates(@Nullable TextRange bestRangeToExtractFrom, @NotNull List<@NotNull PsiExpression> expressions) {}
}

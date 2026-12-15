// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceField;

import com.intellij.codeInsight.CodeInsightFrontbackUtil;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.unwrap.ScopeHighlighter;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Pass;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiArrayInitializerExpression;
import com.intellij.psi.PsiDeclarationStatement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.util.PsiExpressionTrimRenderer;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.IntroduceTargetChooser;
import com.intellij.refactoring.IntroduceVariableUtil;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.util.CommonJavaRefactoringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class ElementToWorkOn {
  public static final Key<PsiElement> PARENT = Key.create("PARENT");
  private final PsiExpression myExpression;
  private final PsiLocalVariable myLocalVariable;
  public static final Key<String> PREFIX = Key.create("prefix");
  public static final Key<String> SUFFIX = Key.create("suffix");
  public static final Key<RangeMarker> TEXT_RANGE = Key.create("range");
  public static final Key<TextRange> EXPR_RANGE = Key.create("expr_range");
  public static final Key<Boolean> REPLACE_NON_PHYSICAL = Key.create("replace_non_physical");
  public static final Key<Boolean> OUT_OF_CODE_BLOCK= Key.create("out_of_code_block");

  private ElementToWorkOn(PsiLocalVariable localVariable, PsiExpression expr) {
    myLocalVariable = localVariable;
    myExpression = expr;
  }

  public static @Nullable ElementToWorkOn tryToCreate(@Nullable PsiElement element) {
    if (element == null) return null;
    if (element instanceof PsiExpression psiExpression) {
      if (psiExpression instanceof PsiReferenceExpression referenceExpression &&
          referenceExpression.getParent() instanceof PsiMethodCallExpression methodCallExpression &&
          methodCallExpression.getMethodExpression() == referenceExpression) {
        psiExpression = methodCallExpression;
      }
      return new ElementToWorkOn(null, psiExpression);
    }
    if (element instanceof PsiIdentifier psiIdentifier && psiIdentifier.getParent() instanceof PsiLocalVariable localVariable) {
      return new ElementToWorkOn(localVariable, null);
    }
    if (element instanceof PsiLocalVariable localVariable) {
      return new ElementToWorkOn(localVariable, null);
    }
    if (element.getParent() != null && element.getParent().getTextRange()!=null && element.getParent().getTextRange().equals(element.getTextRange())) {
      return tryToCreate(element.getParent());
    }
    return null;
  }

  public static ElementToWorkOn adjustElements(PsiExpression expr, PsiElement anchorElement) {
    PsiLocalVariable localVariable = null;
    if (anchorElement instanceof PsiLocalVariable variable) {
      localVariable = variable;
    }
    else if (expr instanceof PsiReferenceExpression expression) {
      PsiElement ref = expression.resolve();
      if (ref instanceof PsiLocalVariable variable) {
        localVariable = variable;
      }
    }
    else if (expr instanceof PsiArrayInitializerExpression && expr.getParent() instanceof PsiNewExpression) {
      expr = (PsiExpression)expr.getParent();
    }
    return new ElementToWorkOn(localVariable, expr);
  }

  public PsiExpression getExpression() {
    return myExpression;
  }

  public PsiLocalVariable getLocalVariable() {
    return myLocalVariable;
  }

  public boolean isInvokedOnDeclaration() {
    return myExpression == null;
  }

  public static void processElementToWorkOn(final @NotNull Editor editor,
                                            final PsiFile file,
                                            final @NlsContexts.DialogTitle String refactoringName,
                                            final String helpId,
                                            final ElementsProcessor<? super ElementToWorkOn> processor) {
    if (editor.getSelectionModel().hasSelection()) {
      processor.pass(findSelectedInEditor(editor, file, refactoringName, helpId));
      return;
    }
    Caret caret = editor.getCaretModel().getCurrentCaret();
    TextRange lineRange = EditorUtil.calcSurroundingTextRange(editor, caret.getVisualPosition(), caret.getVisualPosition());
    PsiElement targetElement = TargetElementUtil.findTargetElement(editor, TargetElementUtil.ELEMENT_NAME_ACCEPTED |
                                                                           TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED |
                                                                           TargetElementUtil.LOOKUP_ITEM_ACCEPTED);
    int offset = caret.getOffset();
    PsiLocalVariable localVar = targetElement instanceof PsiLocalVariable variable ? variable : null;
    PsiExpression expr = null;
    if (localVar != null) {
      PsiElement elementAt = file.findElementAt(offset);
      if (elementAt instanceof PsiIdentifier && elementAt.getParent() instanceof PsiReferenceExpression) {
        expr = (PsiExpression)elementAt.getParent();
      }
      else {
        final PsiReference reference = TargetElementUtil.findReference(editor);
        if (reference != null && reference.getElement() instanceof PsiReferenceExpression expression) {
          expr = expression;
        }
      }
    }
    switch (findCaretTarget(file, offset, lineRange, localVar, expr, processor::accept, error -> CommonRefactoringUtil.showErrorHint(
      file.getProject(), editor, RefactoringBundle.getCannotRefactorMessage(error), refactoringName, helpId))) {
      case CaretTarget.Found found -> {
        ElementToWorkOn element = found.element();
        processor.pass(element == null ? null : checkInEditor(editor, element, refactoringName, helpId));
      }
      case CaretTarget.Line ignored -> {
        editor.getSelectionModel().selectLineAtCaret();
        processor.pass(findSelectedInEditor(editor, file, refactoringName, helpId));
      }
      case CaretTarget.Expressions expressions -> IntroduceTargetChooser.showChooser(editor, expressions.expressions(), new Pass<>() {
        @Override
        public void pass(final PsiExpression selectedValue) {
          PsiLocalVariable variable = expressions.variable();
          //replace var if selected expression == var initializer
          PsiLocalVariable var = variable != null && variable.getInitializer() == selectedValue ? variable : null;
          processor.pass(checkInEditor(editor, new ElementToWorkOn(var, selectedValue), refactoringName, helpId));
        }
      }, new PsiExpressionTrimRenderer.RenderFunction(), RefactoringBundle.message("introduce.target.chooser.expressions.title"),
                                                                                      expressions.preferredIndex(), ScopeHighlighter.NATURAL_RANGER);
    }
  }

  /**
   * What the caret selects when nothing is selected, as {@link #processElementToWorkOn} takes it from an editor: the element at the caret,
   * the line of the caret, or the expressions around the caret to choose from.
   */
  @ApiStatus.Internal
  public sealed interface CaretTarget {
    /**
     * The local variable of the name or of the reference at the caret, with the reference; or the only expression around the caret.
     * For example, the caret before {@code 42} in {@code System.out.println(42);} gives {@code 42}, the only expression that Introduce
     * Parameter accepts there ({@code LspJavaIntroduceParameterRequestTest#caretSingleExpression}).
     *
     * @param element null if the expression cannot be refactored
     */
    record Found(@Nullable ElementToWorkOn element) implements CaretTarget {
    }

    /**
     * The line of the caret, which is taken as the selection. For example, the caret before the indent of {@code s.trim();}, the only
     * statement of its line, gives the line, so Introduce Parameter takes {@code s.trim()} ({@code LspJavaIntroduceParameterRequestTest#caretLine}).
     */
    record Line(@NotNull TextRange range) implements CaretTarget {
    }

    /**
     * The expressions around the caret, innermost first, of which the user chooses one. For example, the caret before {@code 1} in
     * {@code System.out.println(a + 1);} gives {@code 1} and {@code a + 1} for Introduce Parameter
     * ({@code LspJavaIntroduceParameterRequestTest#caretChooser}).
     *
     * @param preferredIndex the index of the expression that the chooser selects first, see {@link IntroduceVariableUtil#preferredSelection}
     * @param variable       the local variable at the caret, which is replaced too if the chosen expression is its initializer
     */
    record Expressions(@NotNull List<PsiExpression> expressions, int preferredIndex, @Nullable PsiLocalVariable variable)
      implements CaretTarget {
    }
  }

  /**
   * What the caret at {@code offset} of {@code file} selects, for a caller without an editor, such as LSP: no lookup item, no error is
   * shown. The local variable at the caret is the variable of the name identifier there, or the one that the reference there resolves to,
   * as {@link TargetElementUtil} finds it in Java; the leaf is taken at the offset that {@link TargetElementUtil#adjustOffset} gives, so the
   * caret right after a name takes that name.
   * <p>
   * For example, the caret before {@code 1} in {@code System.out.println(a + 1);} gives the expressions {@code 1} and {@code a + 1}
   * ({@code LspJavaIntroduceParameterRequestTest#caretChooser}); the caret in the name of {@code int value = 1;} gives the local variable
   * {@code value} ({@code LspJavaIntroduceParameterRequestTest#caretOnLocalDeclaration}).
   */
  @ApiStatus.Internal
  public static @NotNull CaretTarget findCaretTarget(@NotNull PsiFile file, int offset, @NotNull Predicate<? super ElementToWorkOn> accept) {
    Document document = file.getFileDocument();
    int line = document.getLineNumber(offset);
    TextRange lineRange = TextRange.create(document.getLineStartOffset(line),
                                           Math.min(document.getLineEndOffset(line) + 1, document.getTextLength()));
    PsiLocalVariable localVar = null;
    PsiExpression expr = null;
    PsiElement leaf = file.findElementAt(TargetElementUtil.adjustOffset(file, document, offset));
    if (leaf instanceof PsiIdentifier) {
      if (leaf.getParent() instanceof PsiLocalVariable variable && leaf.equals(variable.getNameIdentifier())) {
        localVar = variable;
      }
      else if (leaf.getParent() instanceof PsiReferenceExpression reference && reference.resolve() instanceof PsiLocalVariable variable) {
        localVar = variable;
        expr = reference;
      }
    }
    CaretTarget target = findCaretTarget(file, offset, lineRange, localVar, expr, accept, null);
    return target instanceof CaretTarget.Found(ElementToWorkOn element) && element != null && findError(element) != null
           ? new CaretTarget.Found(null)
           : target;
  }

  /**
   * What the caret selects, for {@link #processElementToWorkOn} and LSP: the local variable at the caret with its reference if there is
   * one, else the line or the expressions around the caret. The element of {@link CaretTarget.Found} is not checked: it is never null and
   * may be an expression that cannot be refactored, see {@link #findError}.
   *
   * @param lineRange   the line of the caret, as the editor selects it
   * @param localVar    the local variable of the name or of the reference at the caret
   * @param expr        the reference to {@code localVar} at the caret
   * @param showLineError shows the error of an expression of the line that cannot be refactored, before the expressions around the caret
   *                      are taken; null shows nothing
   */
  private static @NotNull CaretTarget findCaretTarget(@NotNull PsiFile file,
                                                      int offset,
                                                      @NotNull TextRange lineRange,
                                                      @Nullable PsiLocalVariable localVar,
                                                      @Nullable PsiExpression expr,
                                                      @NotNull Predicate<? super ElementToWorkOn> accept,
                                                      @Nullable Consumer<@NlsContexts.DialogMessage String> showLineError) {
    Document document = file.getFileDocument();
    if (localVar != null) {
      return new CaretTarget.Found(new ElementToWorkOn(localVar, expr));
    }
    final PsiLocalVariable variable = PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiLocalVariable.class);
    final PsiElement[] statementsInRange = IntroduceVariableUtil.findStatementsAtOffset(document, file, offset);

    if (statementsInRange.length == 1 && IntroduceVariableUtil.selectLineAtCaret(offset, statementsInRange)) {
      final ElementToWorkOn elementToWorkOn = findElementInRange(file, lineRange);
      String error = findError(elementToWorkOn);
      if (error != null && showLineError != null) {
        showLineError.accept(error);
      }
      if (error == null &&
          (elementToWorkOn.getLocalVariable() != null || elementToWorkOn.getExpression() != null) &&
          accept.test(elementToWorkOn)) {
        return new CaretTarget.Line(lineRange);
      }
    }

    final List<PsiExpression> expressions = CommonJavaRefactoringUtil.collectExpressions(file, document, offset, false);
    expressions.removeIf(expression -> !accept.test(new ElementToWorkOn(null, expression)));
    if (expressions.isEmpty()) {
      return new CaretTarget.Line(lineRange);
    }
    if (!IntroduceVariableUtil.isChooserNeeded(expressions)) {
      return new CaretTarget.Found(new ElementToWorkOn(null, expressions.getFirst()));
    }
    return new CaretTarget.Expressions(expressions, IntroduceVariableUtil.preferredSelection(statementsInRange, expressions), variable);
  }

  /** @return the element of the selection of {@code editor}; null, with the error shown, if it is an expression that cannot be refactored */
  private static @Nullable ElementToWorkOn findSelectedInEditor(@NotNull Editor editor,
                                                                @NotNull PsiFile file,
                                                                @NlsContexts.DialogTitle String refactoringName,
                                                                @Nullable String helpId) {
    TextRange selection = TextRange.create(editor.getSelectionModel().getSelectionStart(), editor.getSelectionModel().getSelectionEnd());
    return checkInEditor(editor, findElementInRange(file, selection), refactoringName, helpId);
  }

  /** @return {@code element}; null, with the error shown in {@code editor}, if it is an expression that cannot be refactored */
  private static @Nullable ElementToWorkOn checkInEditor(@NotNull Editor editor,
                                                         @NotNull ElementToWorkOn element,
                                                         @NlsContexts.DialogTitle String refactoringName,
                                                         @Nullable String helpId) {
    String error = findError(element);
    if (error == null) return element;
    CommonRefactoringUtil.showErrorHint(element.getExpression().getProject(), editor, RefactoringBundle.getCannotRefactorMessage(error),
                                        refactoringName, helpId);
    return null;
  }

  /** @return why the expression of {@code element} cannot be refactored; null if it can or if the element is a local variable */
  private static @Nullable @NlsContexts.DialogMessage String findError(@NotNull ElementToWorkOn element) {
    PsiExpression expression = element.getExpression();
    return element.getLocalVariable() == null && expression != null ? IntroduceVariableUtil.getErrorMessage(expression) : null;
  }

  /**
   * @return the expression or the local variable of the selection {@code range} of {@code file}, as the introduce refactorings take the
   * selection of an editor; null if the selection is an expression that cannot be refactored
   */
  @ApiStatus.Internal
  public static @Nullable ElementToWorkOn findSelectedElement(@NotNull PsiFile file, @NotNull TextRange range) {
    ElementToWorkOn element = findElementInRange(file, range);
    return findError(element) == null ? element : null;
  }

  /** @return the expression or the local variable of the selection {@code range} of {@code file}; neither if the selection holds none */
  private static @NotNull ElementToWorkOn findElementInRange(@NotNull PsiFile file, @NotNull TextRange range) {
    PsiLocalVariable localVar = null;
    PsiExpression expr = CodeInsightFrontbackUtil.findExpressionInRange(file, range.getStartOffset(), range.getEndOffset());
    if (expr == null) {
      PsiIdentifier ident = CodeInsightFrontbackUtil.findElementInRange(file, range.getStartOffset(), range.getEndOffset(), PsiIdentifier.class);
      if (ident != null) {
        localVar = PsiTreeUtil.getParentOfType(ident, PsiLocalVariable.class);
      }
    }
    else if (expr instanceof PsiArrayInitializerExpression && expr.getParent() instanceof PsiNewExpression) {
      expr = (PsiExpression)expr.getParent();
    }

    if (expr == null && localVar == null) {
      PsiElement[] statements = CodeInsightFrontbackUtil.findStatementsInRange(file, range.getStartOffset(), range.getEndOffset());
      if (statements.length == 1 && statements[0] instanceof PsiExpressionStatement) {
        expr = ((PsiExpressionStatement)statements[0]).getExpression();
      }
      else if (statements.length == 1 && statements[0] instanceof PsiDeclarationStatement decl) {
        PsiElement[] declaredElements = decl.getDeclaredElements();
        if (declaredElements.length == 1 && declaredElements[0] instanceof PsiLocalVariable) {
          localVar = (PsiLocalVariable)declaredElements[0];
        }
      }
    }
    if (localVar == null && expr == null) {
      expr = IntroduceVariableUtil.getSelectedExpression(file.getProject(), file, range.getStartOffset(), range.getEndOffset());
    }

    return new ElementToWorkOn(localVar, expr);
  }

  public static void showNothingSelectedErrorMessage(final Editor editor,
                                                     final @NlsContexts.DialogTitle String refactoringName,
                                                     final String helpId,
                                                     final Project project) {
    String message = RefactoringBundle.getCannotRefactorMessage(JavaRefactoringBundle.message("error.wrong.caret.position.local.or.expression.name"));
    CommonRefactoringUtil.showErrorHint(project, editor, message, refactoringName, helpId);
  }

  /**
   * @param <E> type of the element
   * @param element either a physical element, or a non-physical copy returned from
   * {@link IntroduceVariableUtil#getSelectedExpression(Project, PsiFile, int, int)} or a similar method
   *                (with ElementToWorkOn metadata set).
   * @param updater an updater for current {@link com.intellij.modcommand.ModCommand} session
   * @return a copy of the original element suitable for subsequent processing within the ModCommand.
   */
  public static <E extends PsiElement> @NotNull E getWritable(@NotNull E element, @NotNull ModPsiUpdater updater) {
    PsiElement parent = element.getUserData(PARENT);
    if (parent != null) {
      PsiElement writableParent = updater.getWritable(parent);
      @SuppressWarnings("unchecked") E copy = (E)element.copy();
      copy.putUserData(PARENT, writableParent);
      copy.putUserData(PREFIX, element.getUserData(PREFIX));
      copy.putUserData(SUFFIX, element.getUserData(SUFFIX));
      copy.putUserData(EXPR_RANGE, element.getUserData(EXPR_RANGE));
      RangeMarker marker = element.getUserData(TEXT_RANGE);
      if (marker != null) {
        copy.putUserData(TEXT_RANGE, writableParent.getContainingFile().getFileDocument().createRangeMarker(marker.getTextRange()));
      }
      return copy;
    }
    E writable = updater.getWritable(element);
    writable.putUserData(REPLACE_NON_PHYSICAL, true);
    return writable;
  }

  public interface ElementsProcessor<T> {
    boolean accept(ElementToWorkOn el);
    void pass(T t);
  }
}

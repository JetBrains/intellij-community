// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceVariable;

import com.intellij.codeInsight.BlockUtils;
import com.intellij.codeInsight.NullabilityAnnotationInfo;
import com.intellij.codeInsight.NullableNotNullManager;
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils;
import com.intellij.codeInspection.dataFlow.DfaPsiUtil;
import com.intellij.core.JavaPsiBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaRecursiveElementWalkingVisitor;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassInitializer;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDeclarationStatement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInstanceOfExpression;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiPatternVariable;
import com.intellij.psi.PsiPolyadicExpression;
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiResourceExpression;
import com.intellij.psi.PsiResourceList;
import com.intellij.psi.PsiResourceListElement;
import com.intellij.psi.PsiResourceVariable;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.PsiSwitchBlock;
import com.intellij.psi.PsiSwitchLabelStatementBase;
import com.intellij.psi.PsiSwitchLabeledRuleStatement;
import com.intellij.psi.PsiTryStatement;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypeTestPattern;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.PsiWhileStatement;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartTypePointer;
import com.intellij.psi.SmartTypePointerManager;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.TypeAnnotationProvider;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.impl.light.LightJavaToken;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.IntroduceVariableUtil;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.util.FieldConflictsResolver;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ObjectUtils;
import com.intellij.util.ThreeState;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.psiutils.CodeBlockSurrounder;
import com.siyeh.ig.psiutils.CommentTracker;
import com.siyeh.ig.psiutils.ExpressionUtils;
import com.siyeh.ig.psiutils.InstanceOfUtils;
import com.siyeh.ig.psiutils.ReorderingUtils;
import com.siyeh.ig.psiutils.TypeUtils;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Performs actual write action (see {@link #extractVariable()}) which introduces new variable and replaces all occurrences.
 * No user interaction is performed here.
 */
public final class VariableExtractor {
  private static final Logger LOG = Logger.getInstance(VariableExtractor.class);

  private final @NotNull Project myProject;
  private final @Nullable Editor myEditor;
  private final @NotNull IntroduceVariableSettings mySettings;
  private final @NotNull PsiExpression myExpression;
  private @NotNull PsiElement myAnchor;
  private final PsiElement myContainer;
  private final PsiExpression @NotNull [] myOccurrences;
  private final boolean myReplaceSelf;
  private final @NotNull FieldConflictsResolver myFieldConflictsResolver;
  private final @Nullable LogicalPosition myPosition;
  private boolean myAllowReadAction = false;

  VariableExtractor(final @NotNull Project project,
                    final @NotNull PsiExpression expression,
                    final @Nullable Editor editor,
                    final @NotNull PsiElement anchorStatement,
                    final PsiExpression @NotNull [] occurrences,
                    final @NotNull IntroduceVariableSettings settings) {
    myProject = project;
    myExpression = expression;
    myEditor = editor;
    myOccurrences = occurrences;
    mySettings = settings;
    myContainer = anchorStatement.getParent();
    myAnchor = correctAnchor(expression, anchorStatement, occurrences);
    myReplaceSelf = settings.isReplaceLValues() || !RefactoringUtil.isAssignmentLHS(expression);
    PsiCodeBlock newDeclarationScope = PsiTreeUtil.getParentOfType(myContainer, PsiCodeBlock.class, false);
    myFieldConflictsResolver = new FieldConflictsResolver(settings.getEnteredName(), newDeclarationScope);
    myPosition = editor != null ? editor.getCaretModel().getLogicalPosition() : null;
  }

  @NotNull VariableExtractor.ExtractionResultPointers extractVariable() {
    if (!IntentionPreviewUtils.isPreviewElement(myExpression) && !myAllowReadAction) {
      ApplicationManager.getApplication().assertWriteAccessAllowed();
    }
    final PsiExpression newExpr = myFieldConflictsResolver.fixInitializer(myExpression);
    if (myAnchor == myExpression) {
      myAnchor = newExpr;
    }
    PsiExpression initializer = RefactoringUtil.unparenthesizeExpression(newExpr);
    final SmartTypePointer selectedType = SmartTypePointerManager.getInstance(myProject).createSmartTypePointer(
      PsiTypesUtil.removeExternalAnnotations(mySettings.getSelectedType()));
    initializer = IntroduceVariableBase.simplifyVariableInitializer(initializer, selectedType.getType());
    CommentTracker commentTracker = new CommentTracker();
    commentTracker.markUnchanged(initializer);
    initializer = (PsiExpression)initializer.copy();

    PsiType type = stripNullabilityAnnotationsFromTargetType(selectedType, newExpr);
    PsiElement declaration = createDeclaration(type, mySettings.getEnteredName(), initializer);

    PsiElement replacedExpr = replaceOccurrences(newExpr);
    SmartPsiElementPointer<PsiElement> replacedExprPointer = replacedExpr == null ? null : SmartPointerManager.createPointer(replacedExpr);

    ensureCodeBlock(type);

    PsiVariable var = addVariable(declaration, initializer);

    if (myAnchor instanceof PsiExpressionStatement &&
        ExpressionUtils.isReferenceTo(((PsiExpressionStatement)myAnchor).getExpression(), var)) {
      commentTracker.deleteAndRestoreComments(myAnchor);
      if (myEditor != null) {
        assert myPosition != null;
        myEditor.getCaretModel().moveToLogicalPosition(myPosition);
        myEditor.getCaretModel().moveToOffset(var.getTextRange().getEndOffset());
        myEditor.getScrollingModel().scrollToCaret(ScrollType.RELATIVE);
        myEditor.getSelectionModel().removeSelection();
      }
    }

    highlight(var);

    PsiUtil.setModifierProperty(var, PsiModifier.FINAL, mySettings.isDeclareFinal());
    if (!(var instanceof PsiPatternVariable)) {
      if (mySettings.isDeclareVarType()) {
        PsiTypeElement typeElement = var.getTypeElement();
        LOG.assertTrue(typeElement != null);
        IntroduceVariableUtil.expandDiamondsAndReplaceExplicitTypeWithVar(typeElement, var);
      }
    }
    myFieldConflictsResolver.fix();
    return new ExtractionResultPointers(SmartPointerManager.createPointer(var), replacedExprPointer);
  }

  private void ensureCodeBlock(PsiType type) {
    if (myAnchor instanceof PsiStatement && CommonJavaRefactoringUtil.isLoopOrIf(myAnchor.getParent())) {
      myAnchor = BlockUtils.expandSingleStatementToBlockStatement((PsiStatement)myAnchor);
    }
    if (myAnchor instanceof PsiInstanceOfExpression && PsiUtil.skipParenthesizedExprDown(myExpression) instanceof PsiTypeCastExpression) {
      return;
    }
    if (myAnchor instanceof PsiExpression) {
      CodeBlockSurrounder surrounder = CodeBlockSurrounder.forExpression((PsiExpression)myAnchor);
      boolean addedCast = false;
      if (surrounder == null) {
        PsiExpression typedAnchor = JavaPsiFacade.getElementFactory(myProject)
          .createExpressionFromText("(" + type.getCanonicalText() + ")" + myAnchor.getText(), null);
        myAnchor = myAnchor.replace(typedAnchor);
        addedCast = true;
        surrounder = CodeBlockSurrounder.forExpression((PsiExpression)myAnchor);
      }
      if (surrounder == null) {
        throw new RuntimeExceptionWithAttachments(
          "Cannot ensure code block: myAnchor type is " + myAnchor.getClass() + "; parent type is " + myAnchor.getParent().getClass(),
          new Attachment("context.txt", myContainer.getText()));
      }
      CodeBlockSurrounder.SurroundResult result = surrounder.surround();
      myAnchor = result.getAnchor();
      PsiExpression expression = result.getExpression();
      if (addedCast && expression instanceof PsiTypeCastExpression) {
        expression.replace(Objects.requireNonNull(((PsiTypeCastExpression)expression).getOperand()));
      }
    }
  }

  private void highlight(@NotNull PsiVariable var) {
    if (myEditor != null) {
      PsiElement[] occurrences = findIntroducedVariableReferences(var).toArray(PsiElement.EMPTY_ARRAY);
      IntroduceVariableBase.highlightReplacedOccurrences(myProject, myEditor, occurrences);
    }
  }

  /**
   * Finds the references to a variable this refactoring has just introduced. Only the Java code of the variable's scope is searched:
   * injected fragments and string literals can't refer to the new variable, but {@code ReferencesSearch} resolves the references in them,
   * which may take long under a write action.
   * <p>
   * In incomplete code a reference to the variable may be parsed as a type. For example, {@code x} in {@code x.foo bar = baz;} is
   * a reference to the variable {@code x} too.
   */
  static @NotNull List<PsiJavaCodeReferenceElement> findIntroducedVariableReferences(@NotNull PsiVariable variable) {
    PsiElement codeBlock = PsiUtil.getVariableCodeBlock(variable, null);
    PsiElement scope = codeBlock != null ? codeBlock : variable.getContainingFile();
    return SyntaxTraverser.psiTraverser(scope)
      .filter(PsiJavaCodeReferenceElement.class)
      .filter(reference -> !(reference.getParent() instanceof PsiMethodCallExpression) &&
                           Objects.equals(reference.getReferenceName(), variable.getName()) &&
                           variable.getManager().areElementsEquivalent(reference.advancedResolve(true).getElement(), variable))
      .toList();
  }

  /**
   * replaced selected expression
   */
  private @Nullable PsiElement replaceOccurrences(PsiExpression newExpr) {
    assert myAnchor.isValid();
    PsiElement replacedExpression = null;
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(myProject);
    PsiExpression ref = elementFactory.createExpressionFromText(mySettings.getEnteredName(), null);
    boolean needReplaceSelf = myReplaceSelf;
    if (mySettings.isReplaceAllOccurrences()) {
      for (PsiExpression occurrence : myOccurrences) {
        boolean isOccurenceEqualsToSelectedExpression = occurrence.equals(myExpression);
        PsiExpression correctedOccurrence = isOccurenceEqualsToSelectedExpression ? newExpr : occurrence;
        correctedOccurrence = CommonJavaRefactoringUtil.outermostParenthesizedExpression(correctedOccurrence);
        if (mySettings.isReplaceLValues() || !RefactoringUtil.isAssignmentLHS(correctedOccurrence)) {
          PsiElement replacement = IntroduceVariableUtil.replace(correctedOccurrence, ref, myProject);

          if (isOccurenceEqualsToSelectedExpression) replacedExpression = replacement;

          if (!myAnchor.isValid()) {
            myAnchor = replacement;
          }
        }
      }

      needReplaceSelf &= newExpr instanceof PsiPolyadicExpression && newExpr.isValid() && !newExpr.isPhysical();
    }
    if (needReplaceSelf) {
      replacedExpression = IntroduceVariableUtil.replace(newExpr, ref, myProject);
      if (!myAnchor.isValid()) {
        myAnchor = replacedExpression;
      }
    }
    return replacedExpression;
  }

  private @NotNull PsiVariable addVariable(PsiElement declaration, @NotNull PsiExpression initializer) {
    declaration = addDeclaration(declaration, initializer, myAnchor);
    declaration = JavaCodeStyleManager.getInstance(myProject).shortenClassReferences(declaration);
    return (PsiVariable)(declaration instanceof PsiDeclarationStatement
                         ? ((PsiDeclarationStatement)declaration).getDeclaredElements()[0]
                         : declaration);
  }

  private @NotNull PsiElement createDeclaration(@NotNull PsiType type, @NotNull String name, PsiExpression initializer) {
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(myProject);
    if (myAnchor instanceof PsiInstanceOfExpression && initializer instanceof PsiTypeCastExpression) {
      PsiTypeElement castType = Objects.requireNonNull(((PsiTypeCastExpression)initializer).getCastType());
      return elementFactory.createExpressionFromText(
        ((PsiInstanceOfExpression)myAnchor).getOperand().getText() + " instanceof " + castType.getText() + " " + name, myContainer);
    }
    if (myContainer instanceof PsiClass) {
      PsiField declaration = elementFactory.createField(name, type);
      declaration.setInitializer(initializer);
      return declaration;
    }
    return elementFactory.createVariableDeclarationStatement(name, type, initializer, myContainer);
  }

  private static PsiElement addDeclaration(PsiElement declaration, PsiExpression initializer, @NotNull PsiElement anchor) {
    if (anchor instanceof PsiDeclarationStatement) {
      final PsiElement[] declaredElements = ((PsiDeclarationStatement)anchor).getDeclaredElements();
      if (declaredElements.length > 1) {
        final int[] usedFirstVar = new int[]{-1};
        initializer.accept(new JavaRecursiveElementWalkingVisitor() {
          @Override
          public void visitReferenceExpression(@NotNull PsiReferenceExpression expression) {
            final int i = ArrayUtilRt.find(declaredElements, expression.resolve());
            if (i > -1) {
              usedFirstVar[0] = Math.max(i, usedFirstVar[0]);
            }
            super.visitReferenceExpression(expression);
          }
        });
        if (usedFirstVar[0] > -1) {
          final PsiVariable psiVariable = (PsiVariable)declaredElements[usedFirstVar[0]];
          psiVariable.normalizeDeclaration();
          final PsiDeclarationStatement parDeclarationStatement = PsiTreeUtil.getParentOfType(psiVariable, PsiDeclarationStatement.class);
          return anchor.getParent().addAfter(declaration, parDeclarationStatement);
        }
      }
    }
    if (anchor instanceof PsiInstanceOfExpression && declaration instanceof PsiInstanceOfExpression) {
      PsiInstanceOfExpression newInstanceOf = (PsiInstanceOfExpression)anchor.replace(declaration);
      return ((PsiTypeTestPattern)Objects.requireNonNull(newInstanceOf.getPattern())).getPatternVariable();
    }
    if (anchor instanceof PsiResourceListElement) {
      PsiDeclarationStatement declarationStatement = (PsiDeclarationStatement)declaration;
      PsiLocalVariable localVariable = (PsiLocalVariable)declarationStatement.getDeclaredElements()[0];
      PsiResourceVariable resourceVariable = JavaPsiFacade.getElementFactory(anchor.getProject())
        .createResourceVariable(localVariable.getName(), localVariable.getType(), initializer, anchor);
      return anchor.replace(resourceVariable);
    }
    PsiElement parent = anchor.getParent();
    if (parent == null) {
      throw new IllegalStateException("Unexpectedly anchor has no parent. Anchor class: " + anchor.getClass());
    }
    tryFixSurroundContext(anchor);
    return parent.addBefore(declaration, anchor);
  }

  /**
   * Try to fix the surrounding PSI before inserting the new declaration.
   * Otherwise, the reparsed PSI may not contain the inserted declaration.
   *
   * @param anchor anchor to insert the declaration before
   */
  private static void tryFixSurroundContext(@NotNull PsiElement anchor) {
    if (anchor.getParent() instanceof PsiCodeBlock && anchor.getParent().getParent() instanceof PsiClassInitializer) {
      PsiElement element = anchor.getParent().getParent();
      while (element != null) {
        element = element.getPrevSibling();
        if (element instanceof PsiErrorElement &&
            ((PsiErrorElement)element).getErrorDescription().equals(JavaPsiBundle.message("expected.class.or.interface"))) {
          PsiElement prev = PsiTreeUtil.skipWhitespacesAndCommentsBackward(element);
          if (PsiUtil.isJavaToken(prev, JavaTokenType.RBRACE)) {
            prev.delete();
          }
          if (prev instanceof PsiErrorElement &&
              ((PsiErrorElement)prev).getErrorDescription().equals(JavaPsiBundle.message("expected.lbrace"))) {
            prev.replace(new LightJavaToken(anchor.getManager(), "{"));
          }
        }
      }
    }
  }

  private static @NotNull PsiType stripNullabilityAnnotationsFromTargetType(@NotNull SmartTypePointer selectedType,
                                                                            @NotNull PsiExpression expression) {
    PsiType type = selectedType.getType();
    if (type == null) {
      throw new IncorrectOperationException("Unexpected empty type pointer");
    }
    if (!DumbService.isDumb(expression.getProject())) {
      // NullableNotNullManager doesn't work well in dumb mode
      PsiDeclarationStatement probe = JavaPsiFacade.getElementFactory(expression.getProject())
        .createVariableDeclarationStatement("x", TypeUtils.getObjectType(expression), null, expression);
      Project project = expression.getProject();
      NullabilityAnnotationInfo nullabilityAnnotationInfo =
        NullableNotNullManager.getInstance(project).findExplicitNullability((PsiLocalVariable)probe.getDeclaredElements()[0]);
      NullabilityAnnotationInfo info = DfaPsiUtil.getTypeNullabilityInfo(type);
      if (info != null && nullabilityAnnotationInfo != null && info.getNullability() != nullabilityAnnotationInfo.getNullability() &&
          // The type nullability could be inherited from hierarchy. E.g. if the type is type parameter T,
          // which is defined as <T extends @NotNull Foo>. In this case we should not add @NotNull explicitly
          ArrayUtil.contains(info.getAnnotation(), type.getAnnotations())) {
        return type.annotate(TypeAnnotationProvider.Static.create(new PsiAnnotation[]{info.getAnnotation()}));
      }
    }
    return type.annotate(TypeAnnotationProvider.EMPTY);
  }

  private static @NotNull PsiElement correctAnchor(@NotNull PsiExpression expr,
                                                   @NotNull PsiElement anchor,
                                                   PsiExpression @NotNull [] occurrences) {
    if (!expr.isPhysical()) {
      PsiExpression parent = ObjectUtils.tryCast(expr.getUserData(ElementToWorkOn.PARENT), PsiExpression.class);
      if (parent != null) {
        expr = parent;
      }
      // Not being physical does not mean living outside the tree being modified: that tree may be a non-physical copy of
      // the file, like the one a ModCommand updates, and an expression of it the caller marked is corrected as usual.
      else if (expr.getUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL) == null) {
        return anchor;
      }
    }
    if (anchor instanceof PsiSwitchLabelStatementBase) {
      PsiSwitchBlock block = ((PsiSwitchLabelStatementBase)anchor).getEnclosingSwitchBlock();
      if (block == null) return anchor;
      anchor = block;
      if (anchor instanceof PsiExpression) {
        expr = (PsiExpression)anchor;
      }
    }
    if (anchor instanceof PsiStatement) {
      anchor = correctDueToSyntaxErrors(anchor);
    }
    Set<PsiExpression> allOccurrences = StreamEx.of(occurrences).filter(PsiElement::isPhysical).append(expr).toSet();
    PsiExpression firstOccurrence = Collections.min(allOccurrences, Comparator.comparing(e -> e.getTextRange().getStartOffset()));
    if (PsiUtil.isAvailable(JavaFeature.PATTERNS, anchor)) {
      PsiTypeCastExpression cast = ObjectUtils.tryCast(PsiUtil.skipParenthesizedExprDown(firstOccurrence), PsiTypeCastExpression.class);
      if (cast != null) {
        PsiType castType = cast.getType();
        PsiExpression operand = cast.getOperand();
        if (castType != null && !(castType instanceof PsiPrimitiveType) && operand != null && operand.getType() != null &&
            !(castType.isAssignableFrom(operand.getType())) &&
            !(PsiUtil.skipParenthesizedExprUp(firstOccurrence.getParent()) instanceof PsiExpressionStatement)) {
          PsiInstanceOfExpression candidate = InstanceOfUtils.findPatternCandidate(cast);
          if (candidate != null && allOccurrences.stream()
            .map(occ -> ObjectUtils.tryCast(PsiUtil.skipParenthesizedExprDown(occ), PsiTypeCastExpression.class))
            .allMatch(occ -> occ != null && (occ == firstOccurrence || InstanceOfUtils.findPatternCandidate(occ) == candidate))) {
            return candidate;
          }
        }
      }
    }
    if (anchor instanceof PsiWhileStatement whileStatement) {
      PsiExpression condition = whileStatement.getCondition();
      if (condition != null && ContainerUtil.and(allOccurrences, occurrence -> PsiTreeUtil.isAncestor(whileStatement, occurrence, true))) {
        if (firstOccurrence != null && PsiTreeUtil.isAncestor(condition, firstOccurrence, false) &&
            !ExpressionUtils.isLoopInvariant(firstOccurrence, whileStatement)) {
          PsiPolyadicExpression polyadic = ObjectUtils.tryCast(PsiUtil.skipParenthesizedExprDown(condition), PsiPolyadicExpression.class);
          if (polyadic != null && !PsiTreeUtil.isAncestor(firstOccurrence, polyadic, false) &&
              JavaTokenType.ANDAND.equals(polyadic.getOperationTokenType())) {
            PsiExpression operand = ContainerUtil.find(polyadic.getOperands(), op -> PsiTreeUtil.isAncestor(op, firstOccurrence, false));
            operand = PsiUtil.skipParenthesizedExprDown(operand);
            LOG.assertTrue(operand != null);
            return operand;
          }
          return condition;
        }
      }
    }
    if (firstOccurrence != null && CodeBlockSurrounder.canSurround(firstOccurrence) &&
        !PsiUtil.isAccessedForWriting(firstOccurrence)) {
      PsiExpression ancestorCandidate = ExpressionUtils.getTopLevelExpression(firstOccurrence);
      if (PsiTreeUtil.isAncestor(anchor, ancestorCandidate, false)) {
        PsiElement statement = CommonJavaRefactoringUtil.getParentStatement(ancestorCandidate, false);
        PsiElement extractable = statement == null ? PsiTreeUtil.getParentOfType(ancestorCandidate, PsiField.class) : statement;
        if (ContainerUtil.and(allOccurrences, occurrence ->
          PsiTreeUtil.isAncestor(extractable, occurrence, false) &&
          (!PsiTreeUtil.isAncestor(ancestorCandidate, occurrence, false) ||
           ReorderingUtils.canExtract(ancestorCandidate, occurrence) == ThreeState.NO))) {
          return firstOccurrence;
        }
      }
    }
    if (anchor instanceof PsiTryStatement && firstOccurrence != null) {
      PsiResourceList resourceList = ((PsiTryStatement)anchor).getResourceList();
      PsiElement parent = firstOccurrence.getParent();
      if (resourceList != null && parent instanceof PsiResourceExpression && parent.getParent() == resourceList
          && InheritanceUtil.isInheritor(firstOccurrence.getType(), CommonClassNames.JAVA_LANG_AUTO_CLOSEABLE)) {
        return parent;
      }
    }
    if (anchor.getParent() instanceof PsiSwitchLabeledRuleStatement) {
      return ExpressionUtils.getTopLevelExpression(expr);
    }
    if (CommonJavaRefactoringUtil.isLoopOrIf(anchor.getParent())) return anchor;
    PsiElement child = locateAnchor(anchor);
    return child == null ? anchor : child;
  }

  private static @NotNull PsiElement correctDueToSyntaxErrors(@NotNull PsiElement anchor) {
    while (true) {
      PsiElement prevSibling = PsiTreeUtil.skipWhitespacesAndCommentsBackward(anchor);
      PsiElement prevStatement = null;
      if (prevSibling instanceof PsiErrorElement) {
        prevStatement = PsiTreeUtil.getPrevSiblingOfType(prevSibling, PsiStatement.class);
      }
      else if (prevSibling instanceof PsiStatement) {
        PsiElement lastChild = prevSibling;
        while (lastChild != null && !(lastChild instanceof PsiErrorElement)) {
          lastChild = lastChild.getLastChild();
        }
        if (lastChild != null) {
          prevStatement = prevSibling;
        }
      }
      if (prevStatement == null) break;
      // Let's try to find more valid context to be able to reparse
      anchor = prevStatement;
    }
    return anchor;
  }

  private static PsiElement locateAnchor(PsiElement child) {
    while (child != null) {
      PsiElement prev = child.getPrevSibling();
      if (prev instanceof PsiStatement) break;
      if (PsiUtil.isJavaToken(prev, JavaTokenType.LBRACE)) break;
      child = prev;
    }

    while (child instanceof PsiWhiteSpace || child instanceof PsiComment) {
      child = child.getNextSibling();
    }
    return child;
  }

  /**
   * Performs the non-interactive variable extraction without acquiring a write action of its own, unlike
   * {@link #introduceVariableWithExpression}. Intended for extracting inside a non-physical copy of a file, which
   * the caller is already allowed to modify, e.g. from inside
   * {@link com.intellij.modcommand.ModCommand#psiUpdate(com.intellij.modcommand.ActionContext, java.util.function.Consumer)}.
   * Non-physical {@code expr}, {@code anchorStatement} and {@code occurrences} are replaced only when they are
   * marked with {@link ElementToWorkOn#REPLACE_NON_PHYSICAL}.
   *
   * @return created variable or null if the refactoring cannot be performed
   */
  public static @Nullable PsiVariable introduceInReadAction(final @NotNull Project project,
                                                            final @NotNull PsiExpression expr,
                                                            final @NotNull PsiElement anchorStatement,
                                                            final PsiExpression @NotNull [] occurrences,
                                                            final @NotNull IntroduceVariableSettings settings) {
    SmartPsiElementPointer<PsiVariable> pointer =
      new VariableExtractor(project, expr, null, anchorStatement, occurrences, settings)
        .allowReadAction()
        .extractVariable().variablePointer();
    PsiVariable var = pointer.getElement();
    return var;
  }

  public VariableExtractor allowReadAction() {
    myAllowReadAction = true;
    return this;
  }

  /**
   * @see VariableExtractor#introduceVariableWithExpression(Project, PsiExpression, Editor, PsiElement, PsiExpression[], IntroduceVariableSettings)
   */
  public static @NotNull PsiVariable introduce(final @NotNull Project project,
                                                final @NotNull PsiExpression expr,
                                                final @Nullable Editor editor,
                                                final @NotNull PsiElement anchorStatement,
                                                final PsiExpression @NotNull [] occurrences,
                                                final @NotNull IntroduceVariableSettings settings) {
    return introduceVariableWithExpression(project, expr, editor, anchorStatement, occurrences, settings).variable();
  }

  /**
   * Performs the non-interactive variable extraction.
   *
   * @param expr expression to replace by variable
   * @param anchorStatement place where to put the introduced variable.
   * @param occurrences occurrences of {@code expr} to be replaced by variable.
   * @param settings settings configuration for variable extraction.
   * @return variable that was extracted and replaced by variable {@code expr}.
   */
  public static @NotNull VariableWithExpression introduceVariableWithExpression(final @NotNull Project project,
                                                                                final @NotNull PsiExpression expr,
                                                                                final @Nullable Editor editor,
                                                                                final @NotNull PsiElement anchorStatement,
                                                                                final PsiExpression @NotNull [] occurrences,
                                                                                final @NotNull IntroduceVariableSettings settings) {
    Computable<ExtractionResultPointers> computation =
      new VariableExtractor(project, expr, editor, anchorStatement, occurrences, settings)::extractVariable;
    PsiFile file = expr.getContainingFile();
    ExtractionResultPointers result = ApplicationManager.getApplication().runWriteAction(computation);

    return result.toVariableWithExpression(file, expr);
  }

  private record ExtractionResultPointers(
    @NotNull SmartPsiElementPointer<PsiVariable> variablePointer,
    @Nullable SmartPsiElementPointer<PsiElement> initialExprPointer) {

    private @NotNull VariableWithExpression toVariableWithExpression(@NotNull PsiFile file, @NotNull PsiExpression expression) {
      PsiElement initialExpr = initialExprPointer() != null ? initialExprPointer().dereference() : null;
      PsiVariable var = variablePointer().dereference();
      if (var == null) {
        throw new RuntimeExceptionWithAttachments("Refactoring is interrupted due to syntax errors in the file",
                                                  new Attachment("expression.txt", expression.getText()),
                                                  new Attachment("source.java", file.getText()));
      }
      return new VariableWithExpression(var, initialExpr);
    }
  }

  /**
   * @param variable pointer to the variable that was introduced
   * @param replacedExpression expression that was selected to be replaced by the introduced variable refactoring
   */
  public record VariableWithExpression(@NotNull PsiVariable variable, @Nullable PsiElement replacedExpression) {
  }
}

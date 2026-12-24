// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter;

import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.codeInsight.FunctionalInterfaceSuggester;
import com.intellij.codeInsight.completion.JavaCompletionUtil;
import com.intellij.codeInsight.navigation.PsiTargetNavigator;
import com.intellij.ide.util.PsiClassRenderingInfo;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.ide.util.PsiMethodRenderingInfo;
import com.intellij.ide.util.SuperMethodWarningUtil;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.TextRange;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.LambdaUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiDeclarationStatement;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.codeStyle.SuggestedNameInfo;
import com.intellij.psi.codeStyle.VariableKind;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiFormatUtilBase;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.HelpID;
import com.intellij.refactoring.IntroduceHandlerBase;
import com.intellij.refactoring.IntroduceParameterRefactoring;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.extractMethod.AbstractExtractDialog;
import com.intellij.refactoring.extractMethod.ExtractMethodProcessor;
import com.intellij.refactoring.extractMethod.InputVariables;
import com.intellij.refactoring.extractMethod.PrepareFailedException;
import com.intellij.refactoring.introduce.inplace.AbstractInplaceIntroducer;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.ui.NameSuggestionsGenerator;
import com.intellij.refactoring.ui.TypeSelectorManagerImpl;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.refactoring.util.JavaNameSuggestionUtil;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.refactoring.util.VariableData;
import com.intellij.refactoring.util.occurrences.ExpressionOccurrenceManager;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.ui.list.TargetPopup;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.ArrayUtil;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PairConsumer;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.ContainerUtil;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.ListSelectionModel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class IntroduceParameterHandler extends IntroduceHandlerBase {
  private static final Logger LOG = Logger.getInstance(IntroduceParameterHandler.class);
  private InplaceIntroduceParameterPopup myInplaceIntroduceParameterPopup;

  @Override
  public void invoke(@NotNull Project project, Editor editor, PsiFile file, DataContext dataContext) {
    PsiDocumentManager.getInstance(project).commitAllDocuments();
    editor.getScrollingModel().scrollToCaret(ScrollType.MAKE_VISIBLE);
    ElementToWorkOn.processElementToWorkOn(editor, file, getRefactoringName(), HelpID.INTRODUCE_PARAMETER,
                                           new ElementToWorkOn.ElementsProcessor<>() {
                                             @Override
                                             public boolean accept(ElementToWorkOn el) {
                                               return true;
                                             }

                                             @Override
                                             public void pass(ElementToWorkOn elementToWorkOn) {
                                               if (elementToWorkOn == null) {
                                                 return;
                                               }

                                               if (elementToWorkOn.getLocalVariable() == null && elementToWorkOn.getExpression() == null) {
                                                 if (!introduceStrategy(project, editor, file)) {
                                                   ElementToWorkOn.showNothingSelectedErrorMessage(editor, getRefactoringName(),
                                                                                                   HelpID.INTRODUCE_PARAMETER, project);
                                                 }
                                                 return;
                                               }

                                               final PsiExpression expr = elementToWorkOn.getExpression();
                                               final PsiLocalVariable localVar = elementToWorkOn.getLocalVariable();
                                               final boolean isInvokedOnDeclaration = elementToWorkOn.isInvokedOnDeclaration();

                                               invoke(editor, project, expr, localVar, isInvokedOnDeclaration);
                                             }
                                           });
  }

  @Override
  protected boolean invokeImpl(Project project, PsiExpression tempExpr, Editor editor) {
    return invoke(editor, project, tempExpr, null, false);
  }

  @Override
  protected boolean invokeImpl(Project project, PsiLocalVariable localVariable, Editor editor) {
    return invoke(editor, project, null, localVariable, true);
  }

  private boolean invoke(Editor editor, Project project, PsiExpression expr, PsiLocalVariable localVar, boolean invokedOnDeclaration) {
    LOG.assertTrue(!PsiDocumentManager.getInstance(project).hasEventSystemEnabledUncommittedDocuments());
    PsiMethod method;
    if (expr != null) {
      method = Util.getContainingMethod(expr);
    }
    else {
      method = Util.getContainingMethod(localVar);
    }

    if (LOG.isDebugEnabled()) {
      LOG.debug("expression:" + expr);
    }

    String message = findErrorReason(expr, localVar, method, invokedOnDeclaration);
    if (message != null) {
      showErrorMessage(project, RefactoringBundle.getCannotRefactorMessage(message), editor);
      return false;
    }

    final List<PsiMethod> validEnclosingMethods = CommonJavaRefactoringUtil.getEnclosingMethods(method);
    if (validEnclosingMethods.isEmpty()) {
      return false;
    }

    if (!CommonRefactoringUtil.checkReadOnlyStatus(project, method)) return false;

    final Introducer introducer = new Introducer(project, expr, localVar, editor);
    final AbstractInplaceIntroducer<?, ?> inplaceIntroducer = AbstractInplaceIntroducer.getActiveIntroducer(editor);
    if (inplaceIntroducer instanceof InplaceIntroduceParameterPopup introduceParameterPopup) {
      introducer.introduceParameter(introduceParameterPopup.getMethodToIntroduceParameter(),
                                    introduceParameterPopup.getMethodToSearchFor());
      return true;
    }
    if (ModPlanIntroduceParameterFlow.introduce(project, editor, expr, localVar)) return true;

    chooseMethodToIntroduceParameter(editor, validEnclosingMethods,
                                     (methodToSearchIn, methodToSearchFor) -> introducer.introduceParameter(methodToSearchIn, methodToSearchFor));

    return true;
  }

  /**
   * @param method the method that contains {@code expr} or {@code localVar}
   * @return the error that the handler shows for {@code expr} or {@code localVar} of the selection after "Cannot perform refactoring.";
   * null if the parameter can be introduced
   */
  @ApiStatus.Internal
  public static @Nullable @NlsContexts.DialogMessage String findErrorReason(@Nullable PsiExpression expr,
                                                                            @Nullable PsiLocalVariable localVar,
                                                                            @Nullable PsiMethod method,
                                                                            boolean invokedOnDeclaration) {
    if (expr == null && localVar == null) {
      return JavaRefactoringBundle.message("selected.block.should.represent.an.expression");
    }

    if (localVar != null) {
      final PsiElement parent = localVar.getParent();
      if (!(parent instanceof PsiDeclarationStatement)) {
        return JavaRefactoringBundle.message("error.wrong.caret.position.local.or.expression.name");
      }
    }

    if (method == null) {
      return RefactoringBundle.message("is.not.supported.in.the.current.context", getRefactoringName());
    }

    final PsiType typeByExpression = invokedOnDeclaration || expr == null ? null : CommonJavaRefactoringUtil.getTypeByExpressionWithExpectedType(expr);
    if (!invokedOnDeclaration && (typeByExpression == null || LambdaUtil.notInferredType(typeByExpression))) {
      return JavaRefactoringBundle.message("type.of.the.selected.expression.cannot.be.determined");
    }

    if (!invokedOnDeclaration && PsiTypes.voidType().equals(typeByExpression)) {
      return JavaRefactoringBundle.message("selected.expression.has.void.type");
    }
    return null;
  }

  private static void chooseMethodToIntroduceParameter(@NotNull Editor editor,
                                                       @NotNull List<? extends PsiMethod> validEnclosingMethods,
                                                       @NotNull PairConsumer<? super PsiMethod, ? super PsiMethod> consumer) {
    if (ApplicationManager.getApplication().isUnitTestMode()) {
      final PsiMethod methodToIntroduceParameterTo = validEnclosingMethods.getFirst();
      consumer.consume(methodToIntroduceParameterTo, methodToIntroduceParameterTo);
      return;
    }
    ReadAction.nonBlocking(() -> ContainerUtil.map(validEnclosingMethods, MethodRow::create))
      .expireWhen(() -> editor.isDisposed() || !ContainerUtil.and(validEnclosingMethods, PsiElement::isValid))
      .finishOnUiThread(ModalityState.defaultModalityState(), rows -> {
        if (rows.size() == 1) {
          chooseMethodToSearchFor(editor, rows.getFirst(), consumer);
        }
        else {
          showEnclosingMethodsPopup(editor, rows, consumer);
        }
      })
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private static void showEnclosingMethodsPopup(@NotNull Editor editor,
                                                @NotNull List<MethodRow> rows,
                                                @NotNull PairConsumer<? super PsiMethod, ? super PsiMethod> consumer) {
    final List<RangeHighlighter> highlighters = new ArrayList<>();
    highlightName(rows.getFirst(), editor, highlighters);
    TargetPopup.buildTargetPopup(rows, MethodRow::presentation, row -> chooseMethodToSearchFor(editor, row, consumer))
      .setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
      .setSelectedValue(rows.getFirst(), true)
      .setTitle(RefactoringBundle.message("refactoring.introduce.parameter.popup.title"))
      .setMovable(false)
      .setResizable(false)
      .setRequestFocus(true)
      .setItemSelectedCallback(row -> {
        dropHighlighters(highlighters);
        if (row != null) highlightName(row, editor, highlighters);
      })
      .addListener(new JBPopupListener() {
        @Override
        public void onClosed(@NotNull LightweightWindowEvent event) {
          dropHighlighters(highlighters);
        }
      })
      .createPopup()
      .showInBestPositionFor(editor);
  }

  private static void chooseMethodToSearchFor(@NotNull Editor editor,
                                              @NotNull MethodRow row,
                                              @NotNull PairConsumer<? super PsiMethod, ? super PsiMethod> consumer) {
    final PsiMethod methodToSearchIn = row.method();
    SuperMethodWarningUtil.checkSuperMethod(methodToSearchIn, row.deepestSuperMethods(), methodToSearchFor -> {
      consumer.consume(methodToSearchIn, methodToSearchFor);
      return true;
    }, editor);
  }

  private static void highlightName(@NotNull MethodRow row, @NotNull Editor editor, @NotNull List<? super RangeHighlighter> highlighters) {
    final TextRange nameRange = row.nameRange();
    if (nameRange == null) return;
    highlighters.add(editor.getMarkupModel().addRangeHighlighter(
      EditorColors.SEARCH_RESULT_ATTRIBUTES, nameRange.getStartOffset(), nameRange.getEndOffset(), HighlighterLayer.SELECTION - 1,
      HighlighterTargetArea.EXACT_RANGE));
  }

  /**
   * An enclosing method in the popup.
   * A background read action computes the name range, the deepest super methods and the presentation.
   */
  private record MethodRow(@NotNull PsiMethod method,
                           @Nullable TextRange nameRange,
                           PsiMethod @NotNull [] deepestSuperMethods,
                           @NotNull TargetPresentation presentation) {
    private static final PsiMethodRenderingInfo RENDERING_INFO = new PsiMethodRenderingInfo(true);

    private static @NotNull MethodRow create(@NotNull PsiMethod method) {
      final PsiIdentifier nameIdentifier = method.getNameIdentifier();
      return new MethodRow(method,
                           nameIdentifier == null ? null : nameIdentifier.getTextRange(),
                           method.findDeepestSuperMethods(),
                           PsiElementRenderingInfo.targetPresentation(method, RENDERING_INFO));
    }
  }

  private static void dropHighlighters(List<? extends RangeHighlighter> highlighters) {
    for (RangeHighlighter highlighter : highlighters) {
      highlighter.dispose();
    }
    highlighters.clear();
  }

  /** @return the name suggestions of the handler for {@code expr} or {@code localVar}, {@code enteredName} first if it is not null */
  static @NotNull NameSuggestionsGenerator createNameSuggestionGenerator(@Nullable PsiExpression expr,
                                                                         @Nullable PsiLocalVariable localVar,
                                                                         @NotNull Project project,
                                                                         @Nullable String enteredName) {
    String propName = localVar == null
                      ? null
                      : JavaCodeStyleManager.getInstance(project).variableNameToPropertyName(localVar.getName(), VariableKind.LOCAL_VARIABLE);
    return createNameSuggestionGenerator(expr, propName, project, enteredName);
  }

  static @NotNull NameSuggestionsGenerator createNameSuggestionGenerator(PsiExpression expr,
                                                                         String propName,
                                                                         Project project,
                                                                         String enteredName) {
    return type -> {
      final JavaCodeStyleManager codeStyleManager = JavaCodeStyleManager.getInstance(project);
      SuggestedNameInfo info = codeStyleManager.suggestVariableName(VariableKind.PARAMETER, propName, expr != null && expr.isValid() ? expr : null, type);
      if (expr != null && expr.isValid()) {
        info = codeStyleManager.suggestUniqueVariableName(info, expr, true);
      }
      final String[] strings = JavaNameSuggestionUtil.appendUnresolvedExprName(JavaCompletionUtil
        .completeVariableNameForRefactoring(codeStyleManager, type, VariableKind.LOCAL_VARIABLE, info), expr);
      return new SuggestedNameInfo.Delegate(enteredName != null ? ArrayUtil.mergeArrays(new String[]{enteredName}, strings): strings, info);
    };
  }

  private static void showErrorMessage(Project project, @NlsContexts.DialogMessage String message, Editor editor) {
    CommonRefactoringUtil.showErrorHint(project, editor, message, getRefactoringName(), HelpID.INTRODUCE_PARAMETER);
  }


  @Override
  public void invoke(@NotNull Project project, PsiElement @NotNull [] elements, DataContext dataContext) {
    // Never called
    /* do nothing */
  }

  private class Introducer {

    private final Project myProject;
    private PsiExpression myExpr;
    private PsiLocalVariable myLocalVar;
    private final Editor myEditor;

    Introducer(Project project, PsiExpression expr, PsiLocalVariable localVar, Editor editor) {
      myProject = project;
      myExpr = expr;
      myLocalVar = localVar;
      myEditor = editor;
    }

    public void introduceParameter(PsiMethod method, PsiMethod methodToSearchFor) {
      ExpressionOccurrenceManager occurrenceManager = myExpr != null ? new ExpressionOccurrenceManager(myExpr, method, null) : null;
      PsiExpression[] occurrences;
      if (myExpr != null) {
        occurrences = occurrenceManager.findExpressionOccurrences();
      }
      else { // local variable
        occurrences = CodeInsightUtil.findReferenceExpressions(method, myLocalVar);
      }

      if (myExpr != null && AbstractInplaceIntroducer.getActiveIntroducer(myEditor) == null) {
        IntroduceVariableBase.OccurrencesInfo occurrencesInfo = new IntroduceVariableBase.OccurrencesInfo(occurrences, false);
        LinkedHashMap<IntroduceVariableBase.JavaReplaceChoice, List<PsiExpression>> occurrencesMap = 
          occurrencesInfo.buildOccurrencesMap(myExpr);
        IntroduceVariableBase.createOccurrencesChooser(myEditor)
          .showChooser(occurrencesMap,
                       RefactoringBundle.message("replace.multiple.occurrences.found"),
                       choice -> introduceParameter(method, methodToSearchFor, choice.filter(occurrenceManager), choice));
      }
      else {
        introduceParameter(method, methodToSearchFor, occurrences, IntroduceVariableBase.JavaReplaceChoice.ALL);
      }
    }

    private void introduceParameter(PsiMethod method,
                                    PsiMethod methodToSearchFor,
                                    PsiExpression[] occurrences,
                                    @NotNull IntroduceVariableBase.JavaReplaceChoice replaceChoice) {
      String enteredName = null;
      boolean delegate = false;
      PsiType initializerType = IntroduceParameterProcessor.getInitializerType(null, myExpr, myLocalVar);

      final var activeIntroducer = (InplaceIntroduceParameterPopup)AbstractInplaceIntroducer.getActiveIntroducer(myEditor);
      if (activeIntroducer != null) {
        activeIntroducer.stopIntroduce(myEditor);
        myExpr = activeIntroducer.getExpr();
        myLocalVar = (PsiLocalVariable)activeIntroducer.getLocalVariable();
        occurrences = activeIntroducer.getOccurrences();
        enteredName = activeIntroducer.getInputName();
        replaceChoice = activeIntroducer.getReplaceChoice();
        delegate = activeIntroducer.isGenerateDelegate();
        initializerType = activeIntroducer.getType();
      }

      boolean mustBeFinal = Util.isFinalRequired(method, myExpr, occurrences);

      boolean isInplaceAvailableOnDataContext = myEditor != null && myEditor.getSettings().isVariableInplaceRenameEnabled();

      if (myExpr != null) {
        isInplaceAvailableOnDataContext &= myExpr.isPhysical();
      }

      if (isInplaceAvailableOnDataContext && activeIntroducer == null) {
        myInplaceIntroduceParameterPopup =
          new InplaceIntroduceParameterPopup(myProject, myEditor, createTypeSelectorManager(myProject, myExpr, occurrences, initializerType),
                                             myExpr, myLocalVar, method, methodToSearchFor, occurrences,
                                             Util.findParametersToRemove(method, methodToSearchFor, myExpr, myLocalVar, occurrences, true),
                                             mustBeFinal, replaceChoice);
        if (myInplaceIntroduceParameterPopup.startInplaceIntroduceTemplate()) {
          return;
        }
      }
      if (ApplicationManager.getApplication().isUnitTestMode()) {
        @NonNls String parameterName = "anObject";
        PsiExpression initializer = myLocalVar != null && myExpr == null ? myLocalVar.getInitializer() : myExpr;
        new IntroduceParameterProcessor(myProject, method, methodToSearchFor, initializer, myExpr, myLocalVar, true, parameterName,
                                        replaceChoice, IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, mustBeFinal,
                                        false, false, null,
                                        Util.findParametersToRemove(method, methodToSearchFor, myExpr, myLocalVar, occurrences, true)).run();
      }
      else {
        if (activeIntroducer != null &&
            ModPlanIntroduceParameterFlow.showMoreOptions(methodToSearchFor, myExpr, myLocalVar, replaceChoice, enteredName, delegate)) {
          return;
        }
        if (myEditor != null) {
          RefactoringUtil.highlightAllOccurrences(myProject, occurrences, myEditor);
        }

        IntroduceParameterDialog dialog =
          createDialog(method, methodToSearchFor, myExpr, myLocalVar, occurrences, replaceChoice, initializerType, enteredName,
                       Util.findParametersToRemove(method, methodToSearchFor, myExpr, myLocalVar, occurrences, true), delegate, null);
        if (dialog.showAndGet()) {
          final Runnable cleanSelectionRunnable = () -> {
            if (myEditor != null && !myEditor.isDisposed()) {
              myEditor.getSelectionModel().removeSelection();
            }
          };
          ApplicationManager.getApplication().invokeLater(cleanSelectionRunnable, ModalityState.any());
        }
      }
    }
  }

  /**
   * @return the dialog of the handler for {@code expr} or {@code localVar}, which replaces {@code occurrences}, the occurrences of
   * {@code replaceChoice}; the parameter must be final if an occurrence is in a local class or a lambda, see {@link Util#isFinalRequired}
   * @param okAction null runs the processor of the dialog at OK; else it gets the dialog at OK instead, and the dialog closes
   */
  static @NotNull IntroduceParameterDialog createDialog(@NotNull PsiMethod method,
                                                        @NotNull PsiMethod methodToSearchFor,
                                                        @Nullable PsiExpression expr,
                                                        @Nullable PsiLocalVariable localVar,
                                                        PsiExpression @NotNull [] occurrences,
                                                        @NotNull IntroduceVariableBase.JavaReplaceChoice replaceChoice,
                                                        @NotNull PsiType initializerType,
                                                        @Nullable String enteredName,
                                                        @NotNull IntList parametersToRemove,
                                                        boolean generatesDelegate,
                                                        @Nullable Consumer<? super IntroduceParameterDialog> okAction) {
    Project project = method.getProject();
    List<UsageInfo> classMemberRefs = new ArrayList<>();
    if (expr != null) {
      Util.analyzeExpression(expr, new ArrayList<>(), classMemberRefs, new ArrayList<>());
    }
    IntroduceParameterDialog dialog = new IntroduceParameterDialog(
      project, classMemberRefs, occurrences, localVar, expr, createNameSuggestionGenerator(expr, localVar, project, enteredName),
      createTypeSelectorManager(project, expr, occurrences, initializerType), methodToSearchFor, method, parametersToRemove,
      Util.isFinalRequired(method, expr, occurrences)) {
      @Override
      protected void invokeRefactoring(BaseRefactoringProcessor processor) {
        if (okAction == null) {
          super.invokeRefactoring(processor);
          return;
        }
        okAction.accept(this);
        close(OK_EXIT_CODE);
      }
    };
    dialog.setReplaceAllOccurrences(replaceChoice);
    dialog.setGenerateDelegate(generatesDelegate);
    return dialog;
  }

  private static @NotNull TypeSelectorManagerImpl createTypeSelectorManager(@NotNull Project project, @Nullable PsiExpression expr,
                                                                            PsiExpression @NotNull [] occurrences,
                                                                            @NotNull PsiType initializerType) {
    return expr != null ? new TypeSelectorManagerImpl(project, initializerType, expr, occurrences)
                        : new TypeSelectorManagerImpl(project, initializerType, occurrences);
  }

  @Override
  public InplaceIntroduceParameterPopup getInplaceIntroducer() {
    return myInplaceIntroduceParameterPopup;
  }

  @VisibleForTesting
  private boolean introduceStrategy(Project project, Editor editor, PsiFile file) {
    final SelectionModel selectionModel = editor.getSelectionModel();
    if (selectionModel.hasSelection()) {
      final PsiElement[] elements = CodeInsightUtil.findStatementsInRange(file, selectionModel.getSelectionStart(), selectionModel.getSelectionEnd());
      return introduceStrategy(project, editor, file, elements);
    }
    return false;
  }

  @VisibleForTesting
  public boolean introduceStrategy(@NotNull Project project, Editor editor, @NotNull PsiFile file, PsiElement @NotNull [] elements) {
    if (elements.length > 0) {
      final AbstractInplaceIntroducer<?, ?> inplaceIntroducer = AbstractInplaceIntroducer.getActiveIntroducer(editor);
      if (inplaceIntroducer instanceof InplaceIntroduceParameterPopup) {
        return false;
      }
      final PsiMethod containingMethod = Util.getContainingMethod(elements[0]);
      if (containingMethod == null) {
        return false;
      }
      final List<PsiMethod> enclosingMethods = CommonJavaRefactoringUtil.getEnclosingMethods(containingMethod);
      if (enclosingMethods.isEmpty()) {
        return false;
      }

      if (ModPlanIntroduceParameterFlow.introduceFunctional(editor, file, elements)) return true;
      try {
        final ExtractMethodProcessor processor = prepareFunctionalParameter(project, editor, file, elements, null);
        if (processor == null) return false;

        //provide context for generated method to check exceptions compatibility
        final PsiMethod emptyMethod = processor.generateEmptyMethod("name", elements[0]);
        final Collection<? extends PsiType> types = FunctionalInterfaceSuggester.suggestFunctionalInterfaces(emptyMethod);
        if (types.isEmpty()) {
          return false;
        }

        if (types.size() == 1 || ApplicationManager.getApplication().isUnitTestMode()) {
          final PsiType next = types.iterator().next();
          functionalInterfaceSelected(next, enclosingMethods, project, editor, processor, elements);
        }
        else {
          final Map<PsiClass, PsiType> classes = groupByClass(types);
          final PsiClass[] psiClasses = classes.keySet().toArray(PsiClass.EMPTY_ARRAY);
          final String title = getInterfaceChooserTitle(emptyMethod);
          new PsiTargetNavigator<>(psiClasses).createPopup(project, title, new PsiElementProcessor<>() {
            @Override
            public boolean execute(@NotNull PsiClass psiClass) {
              functionalInterfaceSelected(classes.get(psiClass), enclosingMethods, project, editor, processor, elements);
              return true;
            }
          }).showInBestPositionFor(editor);
          return true;
        }

        return true;
      }
      catch (IncorrectOperationException | PrepareFailedException ignore) {}
    }
    return false;
  }

  /**
   * The extract method of {@code elements} that the functional parameter wraps, prepared on a copy of {@code file} with the answers that
   * the handler gives instead of the dialog.
   * <p>
   * For example, the selected statements of
   * <pre>{@code
   * while (true) {
   *   if (a > 0) break;
   *   if (a < 0) continue;
   *   System.out.println(a);
   * }
   * }</pre>
   * without an editor throw "Cannot perform refactoring. There are multiple exit points in the selected code fragment".
   *
   * @param editor the editor of the handler, which shows the errors and the chooser of the target class; null shows nothing: an error is
   *               a {@link PrepareFailedException} with its text, and the target class is {@code targetClassRange}
   * @param targetClassRange the range of the class that the method goes to, one of {@link #getTargetClassChoices}; null takes the first one
   * @return the prepared processor; null if the elements cannot be extracted
   */
  @ApiStatus.Internal
  public static @Nullable ExtractMethodProcessor prepareFunctionalParameter(@NotNull Project project, @Nullable Editor editor,
                                                                            @NotNull PsiFile file, PsiElement @NotNull [] elements,
                                                                            @Nullable TextRange targetClassRange) throws PrepareFailedException {
    final PsiElement[] elementsCopy = getElementsInCopy(project, file, elements);
    final PsiMethod containingMethodCopy = Util.getContainingMethod(elementsCopy[0]);
    LOG.assertTrue(containingMethodCopy != null);
    final List<PsiMethod> enclosingMethodsInCopy = CommonJavaRefactoringUtil.getEnclosingMethods(containingMethodCopy);
    final MyExtractMethodProcessor processor = editor == null
                                               ? new HeadlessExtractMethodProcessor(project, elementsCopy, enclosingMethodsInCopy.getLast(),
                                                                                    targetClassRange)
                                               : new MyExtractMethodProcessor(project, editor, elementsCopy, enclosingMethodsInCopy.getLast());
    processor.setShowErrorDialogs(editor != null);
    if (!processor.prepare()) return null;
    // No dialog is shown: the dialog of the processor is the stub of MyExtractMethodProcessor, which chooses the parameters.
    processor.showDialog();
    return processor;
  }

  /**
   * @return the classes that the popup "Choose destination class" of the extract method shows for the elements of {@code processor}, which
   * {@link #prepareFunctionalParameter} prepared without an editor, in the order of the popup; empty if the popup is not shown.
   * <p>
   * For example, for {@code System.out.println(field);} in
   * <pre>{@code
   * class A {
   *   Object outer = new Object() {
   *     int field;
   *     Object inner = new Object() { void work() { System.out.println(field); } };
   *   };
   * }
   * }</pre>
   * they are the anonymous class of {@code inner}, then the anonymous class of {@code outer}.
   */
  static @NotNull List<PsiClass> getTargetClassChoices(@NotNull ExtractMethodProcessor processor) {
    return processor instanceof HeadlessExtractMethodProcessor headlessProcessor ? headlessProcessor.myTargetClassChoices : List.of();
  }

  /**
   * @return the chooser of the interfaces whose method is {@code emptyMethod}, one per class, as the popup shows them; null if there are
   * fewer than 2. The value of an answer is the canonical text of the type.
   * <p>
   * For example, for {@code System.out.println(i);} in {@code void foo() { int i = 1; System.out.println(i); }} the chooser is
   * <pre>
   * Choose Applicable Functional Interface: (int) -> void
   *   Consumer (java.util.function)
   *   IntConsumer (java.util.function)
   * </pre>
   */
  @ApiStatus.Internal
  public static @Nullable ModPlanQuestion.Chooser<String> createInterfaceChooser(@NotNull PsiMethod emptyMethod,
                                                                                @NotNull Collection<? extends PsiType> types) {
    Map<PsiClass, PsiType> typesByClass = groupByClass(types);
    if (typesByClass.size() < 2) return null;
    return new ModPlanQuestion.Chooser<>(ModPlanIntroduceParameterOptions.FUNCTIONAL_INTERFACE, getInterfaceChooserTitle(emptyMethod),
                                         ContainerUtil.map(typesByClass.entrySet(), entry -> new ModPlanQuestion.Chooser.Answer<>(
                                           entry.getValue().getCanonicalText(), formatClass(entry.getKey()))));
  }

  /**
   * @return one type of each class among {@code types}, the last one, in the order of the classes, as the interface choosers show them;
   * a type of no class is left out, as no object of it can be created
   */
  @ApiStatus.Internal
  public static @NotNull Map<PsiClass, PsiType> groupByClass(@NotNull Collection<? extends PsiType> types) {
    Map<PsiClass, PsiType> typesByClass = new LinkedHashMap<>();
    for (PsiType type : types) {
      PsiClass aClass = PsiUtil.resolveClassInType(type);
      if (aClass != null) {
        typesByClass.put(aClass, type);
      }
    }
    return typesByClass;
  }

  /** @return the class as the popups show it: {@code Supplier (java.util.function)} */
  static @NotNull @NlsSafe String formatClass(@NotNull PsiClass aClass) {
    String name = PsiClassRenderingInfo.INSTANCE.getPresentableText(aClass);
    String container = PsiClassRenderingInfo.getContainerTextStatic(aClass);
    return container == null ? name : name + " " + container;
  }

  /** @return the title of the chooser of the functional interfaces whose method is {@code emptyMethod} */
  @ApiStatus.Internal
  public static @NotNull @NlsContexts.PopupTitle String getInterfaceChooserTitle(@NotNull PsiMethod emptyMethod) {
    final String methodSignature =
      PsiFormatUtil.formatMethod(emptyMethod, PsiSubstitutor.EMPTY, PsiFormatUtilBase.SHOW_PARAMETERS, PsiFormatUtilBase.SHOW_TYPE);
    final PsiType returnType = emptyMethod.getReturnType();
    LOG.assertTrue(returnType != null);
    return RefactoringBundle.message("refactoring.introduce.parameter.interface.chooser.popup.title",
                                     methodSignature, returnType.getPresentableText());
  }

  public static PsiElement @NotNull [] getElementsInCopy(@NotNull Project project, @NotNull PsiFile file, PsiElement @NotNull [] elements) {
    return getElementsInCopy(project, file, elements, true);
  }

  public static PsiElement @NotNull [] getElementsInCopy(@NotNull Project project, @NotNull PsiFile file, PsiElement @NotNull [] elements, boolean reuseNonPhysical) {
    final PsiElement[] elementsCopy;
    if (reuseNonPhysical && !elements[0].isPhysical()) {
      elementsCopy = elements;
    }
    else {
      final PsiFile copy = PsiFileFactory.getInstance(project)
        .createFileFromText(file.getName(), file.getFileType(), file.getText(), file.getModificationStamp(), false);
      ((PsiFileImpl)copy).setOriginalFile(file);
      if (copy.getViewProvider().getVirtualFile() instanceof LightVirtualFile lightFile) {
        lightFile.setOriginalFile(file.getViewProvider().getVirtualFile());
      }
      final TextRange range = new TextRange(elements[0].getTextRange().getStartOffset(),
                                            elements[elements.length - 1].getTextRange().getEndOffset());
      final PsiExpression exprInRange = CodeInsightUtil.findExpressionInRange(copy, range.getStartOffset(), range.getEndOffset());
      elementsCopy = exprInRange != null
                     ? new PsiElement[]{exprInRange}
                     : CodeInsightUtil.findStatementsInRange(copy, range.getStartOffset(), range.getEndOffset());
    }
    if (elementsCopy.length == 1 && elementsCopy[0].getUserData(ElementToWorkOn.PARENT) == null) {
        elementsCopy[0].putUserData(ElementToWorkOn.REPLACE_NON_PHYSICAL, true);
      }

    return elementsCopy;
  }

  private void functionalInterfaceSelected(PsiType selectedType,
                                           List<? extends PsiMethod> enclosingMethods,
                                           Project project,
                                           Editor editor,
                                           ExtractMethodProcessor processor,
                                           PsiElement[] elements) {
    final PairConsumer<PsiMethod, PsiMethod> consumer =
      (methodToIntroduceParameter, methodToSearchFor) -> introduceWrappedCodeBlockParameter(methodToIntroduceParameter, methodToSearchFor, editor, project, selectedType, processor, elements);
    chooseMethodToIntroduceParameter(editor, enclosingMethods, consumer);
  }

  private void introduceWrappedCodeBlockParameter(PsiMethod methodToIntroduceParameter,
                                                  PsiMethod methodToSearchFor, Editor editor,
                                                  Project project,
                                                  PsiType selectedType,
                                                  ExtractMethodProcessor processor,
                                                  PsiElement[] elements) {
    if (!elements[0].isValid()) {
      return;
    }
    final PsiExpression expression = WriteCommandAction.writeCommandAction(project)
      .compute(() -> createWrappedCodeBlock(project, selectedType, processor, elements));
    if (expression == null) {
      return;
    }

    new Introducer(project, expression, null, editor)
      .introduceParameter(methodToIntroduceParameter, methodToSearchFor);
  }

  /**
   * Extracts the elements of {@code processor} into the method of {@code selectedType}, in the copy where the processor prepared them.
   * <p>
   * For example, the selected statements of
   * <pre>{@code
   * static void foo() {
   *   System.out.println("");
   *   System.out.println("");
   * }
   * }</pre>
   * with {@code Runnable} give {@code new Runnable() { public void run() { System.out.println(""); System.out.println(""); } }}, whose
   * data tells which code of the file it stands for, the body of {@code foo}, and how it is called there, {@code .run();}; the parameter
   * {@code anObject} then gives the body {@code { anObject.run(); }}.
   *
   * @return the object of the functional interface, which is in no file, with the data of {@link ElementToWorkOn#PARENT} and the others;
   * null if the elements have no common parent
   */
  @ApiStatus.Internal
  public static @Nullable PsiExpression createWrappedCodeBlock(@NotNull Project project,
                                                               @NotNull PsiType selectedType,
                                                               @NotNull ExtractMethodProcessor processor,
                                                               PsiElement @NotNull [] elements) {
    final PsiElement commonParent = findCommonParent(elements);
    if (commonParent == null) {
      LOG.error("Should have common parent:" + Arrays.toString(elements));
      return null;
    }
    final Document document = PsiDocumentManager.getInstance(project).getDocument(commonParent.getContainingFile());
    if (document == null) return null;
    final RangeMarker marker = document.createRangeMarker(commonParent.getTextRange());

    final PsiElement[] copyElements = processor.getElements();
    final PsiElement containerCopy = findCommonParent(copyElements);
    if (containerCopy == null) {
      LOG.error("Should have common parent:" + Arrays.toString(copyElements));
      return null;
    }

    final PsiClassType.ClassResolveResult resolveResult = PsiUtil.resolveGenericsClassInType(selectedType);
    final PsiClass wrapperClass = resolveResult.getElement();
    LOG.assertTrue(wrapperClass != null);

    final PsiElementFactory factory = JavaPsiFacade.getElementFactory(project);
    final PsiMethod method = LambdaUtil.getFunctionalInterfaceMethod(wrapperClass);
    LOG.assertTrue(method != null);
    final String interfaceMethodName = method.getName();
    processor.setMethodName(interfaceMethodName);
    processor.doExtract();

    final PsiMethod extractedMethod = processor.getExtractedMethod();
    final PsiParameter[] parameters = extractedMethod.getParameterList().getParameters();
    final PsiParameter[] interfaceParameters = method.getParameterList().getParameters();
    final PsiSubstitutor substitutor = resolveResult.getSubstitutor();
    for (int i = 0; i < interfaceParameters.length; i++) {
      final PsiTypeElement typeAfterInterface = factory.createTypeElement(substitutor.substitute(interfaceParameters[i].getType()));
      final PsiTypeElement typeElement = parameters[i].getTypeElement();
      if (typeElement != null) {
        typeElement.replace(typeAfterInterface);
      }
    }
    final String methodText = extractedMethod.getText();

    final PsiMethodCallExpression methodCall = processor.getMethodCall();
    final String prefixText = containerCopy.getText().substring(0, methodCall.getTextRange().getStartOffset() - containerCopy.getTextRange().getStartOffset());
    final String suffixText = "." + methodCall.getText() + containerCopy.getText().substring(methodCall.getTextRange().getEndOffset() - containerCopy.getTextRange().getStartOffset());

    PsiExpression expression = factory
      .createExpressionFromText("new " + selectedType.getCanonicalText() + "() {" + methodText + "}",
                                elements[0]);
    expression = (PsiExpression)JavaCodeStyleManager.getInstance(project).shortenClassReferences(expression);

    expression.putUserData(ElementToWorkOn.PARENT, commonParent);
    expression.putUserData(ElementToWorkOn.PREFIX, prefixText);
    expression.putUserData(ElementToWorkOn.SUFFIX, suffixText);
    expression.putUserData(ElementToWorkOn.TEXT_RANGE, marker);
    expression.putUserData(ElementToWorkOn.EXPR_RANGE, elements.length == 1 ? elements[0].getTextRange() : null);
    return expression;
  }

  private static @Nullable PsiElement findCommonParent(PsiElement[] copyElements) {
    if (copyElements.length > 1) {
      return PsiTreeUtil.findCommonParent(copyElements);
    }
    else {
      PsiElement parent = copyElements[0].getUserData(ElementToWorkOn.PARENT);
      if (parent == null) {
        parent = copyElements[0].getParent();
      }
      return PsiTreeUtil.getParentOfType(parent, PsiCodeBlock.class, false);
    }
  }

  /**
   * The processor of {@link #prepareFunctionalParameter} without an editor: it shows nothing. An error is a {@link PrepareFailedException}
   * with its text, and the target class is the one of its range, as the chooser of the engine answers it. With an editor null, the processor
   * reaches no editor call: {@code prepare} shows its errors and popups only through these three methods, and {@code doExtract} does not
   * read the editor.
   */
  private static final class HeadlessExtractMethodProcessor extends MyExtractMethodProcessor {
    private final @Nullable TextRange myTargetClassRange;
    private @NotNull List<PsiClass> myTargetClassChoices = List.of();

    HeadlessExtractMethodProcessor(Project project, PsiElement[] elements, @NotNull PsiMethod topEnclosing,
                                   @Nullable TextRange targetClassRange) {
      super(project, null, elements, topEnclosing);
      myTargetClassRange = targetClassRange;
    }

    @Override
    protected @Nullable PsiClass findTargetClassWithoutPopup(PsiClass @NotNull [] targetClasses) {
      myTargetClassChoices = List.of(targetClasses);
      PsiClass targetClass = ContainerUtil.find(targetClasses, aClass -> aClass.getTextRange().equals(myTargetClassRange));
      return targetClass != null ? targetClass : targetClasses[0];
    }

    @Override
    protected void showMultipleExitPointsMessage() throws PrepareFailedException {
      throw new PrepareFailedException(RefactoringBundle.getCannotRefactorMessage(
        JavaRefactoringBundle.message("there.are.multiple.exit.points.in.the.selected.code.fragment")), getElements()[0]);
    }

    @Override
    protected void showMultipleOutputMessage(PsiType expressionType) throws PrepareFailedException {
      throw new PrepareFailedException(buildMultipleOutputMessageError(expressionType), getElements()[0]);
    }
  }

  private static class MyExtractMethodProcessor extends ExtractMethodProcessor {
    private final PsiMethod myTopEnclosingMethod;

    MyExtractMethodProcessor(Project project, Editor editor, PsiElement[] elements, @NotNull PsiMethod topEnclosing) {
      super(project, editor, elements, null, getRefactoringName(), null, null);
      myTopEnclosingMethod = topEnclosing;
    }

    @Override
    protected AbstractExtractDialog createExtractMethodDialog(boolean direct) {
      return new MyAbstractExtractDialog();
    }

    @Override
    protected boolean isNeedToChangeCallContext() {
      return false;
    }

    @Override
    public Boolean hasDuplicates() {
      return false;
    }

    @Override
    public boolean isStatic() {
      return false;
    }

    @Override
    protected boolean isFoldingApplicable() {
      return false;
    }

    @Override
    protected PsiMethod addExtractedMethod(PsiMethod newMethod) {
      return newMethod;
    }

    @Override
    public boolean prepare(@Nullable Consumer<? super ExtractMethodProcessor> pass) throws PrepareFailedException {
      final boolean prepare = super.prepare(pass);
      if (prepare) {
        if (myNotNullConditionalCheck || myNullConditionalCheck) {
          return false;
        }
      }
      return prepare;
    }

    private class MyAbstractExtractDialog implements AbstractExtractDialog {
      @Override
      public @NotNull String getChosenMethodName() {
        return "name";
      }

      @Override
      public VariableData[] getChosenParameters() {
        final InputVariables inputVariables = getInputVariables();
        List<VariableData> datas = new ArrayList<>();
        for (VariableData data : inputVariables.getInputVariables()) {
          final PsiVariable variable = data.variable;
          if (variable instanceof PsiParameter parameter && myTopEnclosingMethod.equals(parameter.getDeclarationScope())) {
            continue;
          }
          datas.add(data);
        }
        return datas.toArray(new VariableData[0]);
      }

      @Override
      public @NotNull String getVisibility() {
        return PsiModifier.PUBLIC;
      }

      @Override
      public boolean isMakeStatic() {
        return false;
      }

      @Override
      public boolean isChainedConstructor() {
        return false;
      }

      @Override
      public PsiType getReturnType() {
        return null;
      }

      @Override
      public void show() {}

      @Override
      public boolean isOK() {
        return true;
      }
    }
  }

  static @NlsContexts.DialogTitle String getRefactoringName() {
    return RefactoringBundle.message("introduce.parameter.title");
  }
}

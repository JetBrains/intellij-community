// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceVariable;

import com.intellij.codeInsight.ChangeContextUtil;
import com.intellij.codeInsight.FunctionalInterfaceSuggester;
import com.intellij.codeInsight.navigation.PsiTargetNavigator;
import com.intellij.codeInspection.AnonymousCanBeLambdaInspection;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.java.JavaBundle;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.LambdaUtil;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.controlFlow.ControlFlowUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.HelpID;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.actions.IntroduceFunctionalVariableAction;
import com.intellij.refactoring.extractMethod.AbstractExtractDialog;
import com.intellij.refactoring.extractMethod.ExtractMethodDialog;
import com.intellij.refactoring.extractMethod.ExtractMethodHandler;
import com.intellij.refactoring.extractMethod.ExtractMethodProcessor;
import com.intellij.refactoring.extractMethod.InputVariables;
import com.intellij.refactoring.extractMethod.PrepareFailedException;
import com.intellij.refactoring.introduceParameter.IntroduceParameterHandler;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.refactoring.util.RefactoringChangeUtil;
import com.intellij.refactoring.util.VariableData;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public class IntroduceFunctionalVariableHandler extends IntroduceVariableHandler {
  private static final @NonNls String MOD_COMMAND_REGISTRY_KEY = "refactoring.introduceFunctionalVariable.modCommand";

  @Override
  public void invoke(final @NotNull Project project, final Editor editor, final PsiFile file, DataContext dataContext) {
    ExtractMethodHandler.selectAndPass(project, editor, file, elements-> {
        if (elements.length == 0) {
          String message = RefactoringBundle
            .getCannotRefactorMessage(RefactoringBundle.message("selected.block.should.represent.a.set.of.statements.or.an.expression"));
          showErrorMessage(project, editor, message);
          return;
        }
        if (Registry.is(MOD_COMMAND_REGISTRY_KEY)) {
          introduceOnModCommand(editor, file, elements);
          return;
        }
        PsiElement anchorStatement =
          elements[0] instanceof PsiComment ? elements[0] : CommonJavaRefactoringUtil.getParentStatement(elements[0], false);
        ErrorOrContainer errorOrContainer = getTempContainer(anchorStatement);


        if (errorOrContainer instanceof ErrorOrContainer.Error(@NlsContexts.DialogMessage String message)) {
          showErrorMessage(project, editor, message);
          return;
        }

        MyExtractMethodProcessor processor;
        try {
          processor = prepareInCopy(editor, file, elements);
        }
        catch (PrepareFailedException e) {
          showErrorMessage(project, editor, e.getMessage());
          return;
        }
        if (!processor.showDialog()) return;

        final PsiMethod emptyMethod = processor.generateEmptyMethod("name", elements[0]);
        Collection<? extends PsiType> types = suggestFunctionalInterfaces(emptyMethod);

        if (types.isEmpty()) {
          showErrorMessage(project, editor, JavaBundle.message("introduce.functional.variable.nothing.found.message"));
          return;
        }
        if (types.size() == 1 || ApplicationManager.getApplication().isUnitTestMode()) {
          functionalInterfaceSelected(ContainerUtil.getFirstItem(types), project, editor, processor, elements);
        }
        else {
          final Map<PsiClass, PsiType> classes = IntroduceParameterHandler.groupByClass(types);
          final PsiClass[] psiClasses = classes.keySet().toArray(PsiClass.EMPTY_ARRAY);
          final String title = IntroduceParameterHandler.getInterfaceChooserTitle(emptyMethod);
          new PsiTargetNavigator<>(psiClasses).createPopup(project, title,
                                               psiClass -> {
                                                 functionalInterfaceSelected(classes.get(psiClass), project, editor, processor, elements);
                                                 return true;
                                               }).showInBestPositionFor(editor);
        }
      }
    );
  }

  @Override
  public boolean isAvailableForQuickList(@NotNull Editor editor, @NotNull PsiFile file, @NotNull DataContext dataContext) {
    if (editor.getSelectionModel().hasSelection()) {
      return super.isAvailableForQuickList(editor, file, dataContext);
    } else {
      return false;
    }
  }

  private  void functionalInterfaceSelected(PsiType type,
                                            Project project,
                                            Editor editor,
                                            MyExtractMethodProcessor processor,
                                            PsiElement[] elements) {
    if (!elements[0].isValid()) return;
    if (!CommonRefactoringUtil.checkReadOnlyStatus(project, elements[0])) return;
    MyExtractMethodProcessor physicalProcessor = new MyExtractMethodProcessor(editor, elements);
    try {
      physicalProcessor.prepare();
    }
    catch (PrepareFailedException e) {
      showErrorMessage(project, editor, getNotSupportedMessage());
    }

    physicalProcessor.applyAnswers(processor.getInputVariables().isPassFields(), processor.findChosenParameters());
    CommandProcessor.getInstance().executeCommand(project, () -> {
      PsiMethodCallExpression expression = WriteAction.compute(() -> createReplacement(project, type, physicalProcessor));
      invokeImpl(project, expression.getMethodExpression().getQualifierExpression(), editor);
    }, IntroduceFunctionalVariableAction.getRefactoringName(), null);
  }

  static Collection<? extends PsiType> suggestFunctionalInterfaces(PsiMethod emptyMethod) {
    Collection<? extends PsiType> types = FunctionalInterfaceSuggester.suggestFunctionalInterfaces(emptyMethod);
    return types.isEmpty() ? FunctionalInterfaceSuggester.suggestFunctionalInterfaces(emptyMethod, true) : types;
  }

  /**
   * Runs {@link IntroduceFunctionalVariableModCommandAction} of {@code elements} in the editor; the dialog of the parameters is its
   * question. A unit test shows no dialog: the action gets the answers that the dialog starts with, and the first interface of the chooser.
   */
  private void introduceOnModCommand(@NotNull Editor editor, @NotNull PsiFile file, PsiElement @NotNull [] elements) {
    ActionContext context = ActionContext.from(editor, file);
    TextRange range = new TextRange(elements[0].getTextRange().getStartOffset(), elements[elements.length - 1].getTextRange().getEndOffset());
    IntroduceFunctionalVariableModCommandAction action = new IntroduceFunctionalVariableModCommandAction(range, false, null, null);
    boolean isUnitTestMode = ApplicationManager.getApplication().isUnitTestMode();
    if (isUnitTestMode) {
      try {
        MyExtractMethodProcessor processor = prepareInCopy(editor, file, elements);
        processor.showDialog();
        action = new IntroduceFunctionalVariableModCommandAction(range, processor.getInputVariables().isPassFields(),
                                                                 processor.findChosenParameters(), null);
      }
      catch (PrepareFailedException ignored) {
        // The action reports the error.
      }
    }
    ModCommand command = action.perform(context);
    if (isUnitTestMode && command instanceof ModChooseAction chooser) {
      command = chooser.actions().getFirst().perform(context);
    }
    ModCommandExecutor.getInstance().executeInteractively(context, command, editor);
  }

  /**
   * The extract method dialog of the elements of {@code range} as a question; null if the dialog shows nothing, see
   * {@link MyExtractMethodProcessor#showDialog}. A client without its Swing UI gets a form: the checkbox of the fields and the passed
   * variables, all chosen at the start. The checkbox of the fields is shown only if the elements use an instance field.
   * <p>
   * For example, for {@code a + 1} in {@code void f(int a) { int x = a + 1; }} the form is
   * <pre>
   * Parameters
   *   [x] a    int
   * </pre>
   */
  static @Nullable ModPlanQuestion createParametersQuestion(@NotNull PsiFile file, @NotNull TextRange range,
                                                            @NotNull InputVariables inputVariables) {
    List<VariableData> variables = inputVariables.getInputVariables();
    if (!inputVariables.hasInstanceFields() && variables.isEmpty()) return null;
    List<ModPlanQuestion.Choice> choices = new ArrayList<>();
    for (VariableData variable : variables) {
      @NlsSafe String name = variable.name;
      choices.add(new ModPlanQuestion.Choice(getVariableName(variable), name, variable.type.getPresentableText()));
    }
    ModPlanOption<String> parametersOption = IntroduceFunctionalVariableModCommandAction.PARAMETERS;
    OptRegularComponent parametersControl = OptPane.group(parametersOption.getDescription().get(),
      OptPane.multiSelector(parametersOption.getId(), choices, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY));
    ModPlanOption<Boolean> passFieldsOption = IntroduceFunctionalVariableModCommandAction.PASS_FIELDS;
    OptPane pane = inputVariables.hasInstanceFields()
                   ? OptPane.pane(OptPane.checkbox(passFieldsOption.getId(), passFieldsOption.getDescription().get()), parametersControl)
                   : OptPane.pane(parametersControl);
    List<ModPlanOption<?>> options = inputVariables.hasInstanceFields() ? List.of(passFieldsOption, parametersOption) : List.of(parametersOption);
    ModPlanQuestion.Form fallback = new ModPlanQuestion.Form(pane, options,
      ModPlanQuestion.Storage.chooseAll(parametersOption, ContainerUtil.map(choices, ModPlanQuestion.Choice::key)));
    return new ParametersQuestion(SmartPointerManager.createPointer(file), range, fallback);
  }

  /** The extract method dialog of the elements of {@code range}, prepared again when it is asked: no PSI lives across the question. */
  private record ParametersQuestion(@NotNull SmartPsiElementPointer<PsiFile> filePointer, @NotNull TextRange range,
                                    @NotNull ModPlanQuestion.Form fallback) implements ModPlanQuestion.Custom {
    @Override
    public @NotNull List<ModPlanOption<?>> options() {
      return fallback.options();
    }

    @Override
    public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
      PsiFile file = filePointer.getElement();
      if (file == null) return null;
      PsiElement[] elements = ExtractMethodHandler.getElements(project, file, range);
      if (elements.length == 0) return null;
      try {
        MyExtractMethodProcessor processor = new IntroduceFunctionalVariableHandler().prepareInCopy(null, file, elements);
        if (!processor.showDialog()) return null;
        return IntroduceFunctionalVariableModCommandAction.writeParameters(
          currentValues, processor.getInputVariables().isPassFields(), processor.findChosenParameters());
      }
      catch (PrepareFailedException e) {
        return null;
      }
    }
  }

  /**
   * @return the processor of {@code elements} of {@code file}, prepared on a copy of the file, without the answers of the dialog, see
   * {@link MyExtractMethodProcessor#applyAnswers}
   * @throws PrepareFailedException with the error that the handler shows, such as "Cannot perform refactoring. There are multiple exit
   *                                points in the selected code fragment"
   */
  static @NotNull MyExtractMethodProcessor prepareProcessor(@NotNull PsiFile file, PsiElement @NotNull [] elements)
    throws PrepareFailedException {
    PsiElement anchorStatement =
      elements[0] instanceof PsiComment ? elements[0] : CommonJavaRefactoringUtil.getParentStatement(elements[0], false);
    if (getTempContainer(anchorStatement) instanceof ErrorOrContainer.Error(@NlsContexts.DialogMessage String message)) {
      throw new PrepareFailedException(message, elements[0]);
    }
    return new IntroduceFunctionalVariableHandler().prepareInCopy(null, file, elements);
  }

  private @NotNull MyExtractMethodProcessor prepareInCopy(@Nullable Editor editor, @NotNull PsiFile file, PsiElement @NotNull [] elements)
    throws PrepareFailedException {
    MyExtractMethodProcessor processor =
      new MyExtractMethodProcessor(editor, IntroduceParameterHandler.getElementsInCopy(file.getProject(), file, elements));
    processor.setShowErrorDialogs(false);
    if (!processor.prepare()) {
      throw new PrepareFailedException(getNotSupportedMessage(), elements[0]);
    }
    return processor;
  }

  /**
   * @return the conflict of {@code data} that the dialog shows: the functional expression captures a variable that it does not get as a
   * parameter, so the variable must be effectively final; null if there is none
   */
  private static @Nullable @NlsContexts.DialogMessage String findCaptureConflict(@NotNull VariableData data) {
    if (data.passAsParameter) return null;
    PsiElement scope = PsiUtil.getVariableCodeBlock(data.variable, null);
    boolean isConflict = PsiUtil.isAvailable(JavaFeature.EFFECTIVELY_FINAL, data.variable)
                         ? scope != null && !ControlFlowUtil.isEffectivelyFinal(data.variable, scope)
                         : data.variable.hasModifierProperty(PsiModifier.FINAL);
    return isConflict ? JavaBundle.message("introduce.functional.variable.accessibility.conflict", data.name) : null;
  }

  private static @NotNull String getVariableName(@NotNull VariableData data) {
    return Objects.requireNonNull(data.variable.getName());
  }

  private static @NotNull @NlsContexts.DialogMessage String getNotSupportedMessage() {
    return RefactoringBundle.getCannotRefactorMessage(
      RefactoringBundle.message("is.not.supported.in.the.current.context", IntroduceFunctionalVariableAction.getRefactoringName()));
  }

  static PsiMethodCallExpression createReplacement(Project project,
                                                           PsiType selectedType,
                                                           ExtractMethodProcessor processor) {
    final PsiClassType.ClassResolveResult resolveResult = PsiUtil.resolveGenericsClassInType(selectedType);
    final PsiClass wrapperClass = resolveResult.getElement();

    final PsiElementFactory factory = JavaPsiFacade.getElementFactory(project);
    final PsiMethod method = LambdaUtil.getFunctionalInterfaceMethod(wrapperClass);
    assert method != null : "not functional class";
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
    final PsiMethodCallExpression methodCall = processor.getMethodCall();
    PsiMethodCallExpression psiExpression = (PsiMethodCallExpression)factory
      .createExpressionFromText("new " + selectedType.getCanonicalText() + "() {" + "}." + methodCall.getText(),
                                methodCall);

    PsiExpression qualifierExpression = psiExpression.getMethodExpression().getQualifierExpression();
    assert qualifierExpression != null;
    PsiAnonymousClass anonymousClass = ((PsiNewExpression)qualifierExpression).getAnonymousClass();
    assert anonymousClass != null;
    ChangeContextUtil.encodeContextInfo(extractedMethod, true);
    PsiClass aClass = extractedMethod.getContainingClass();
    ChangeContextUtil.decodeContextInfo(anonymousClass.add(extractedMethod), aClass,
                                        RefactoringChangeUtil.createThisExpression(anonymousClass.getManager(), aClass));
    if (AnonymousCanBeLambdaInspection.canBeConvertedToLambda(anonymousClass, false, Collections.emptySet())) {
      PsiExpression castExpression = JavaPsiFacade.getElementFactory(project)
        .createExpressionFromText("((" +
                                  selectedType.getCanonicalText() + ")" +
                                  AnonymousCanBeLambdaInspection.replaceAnonymousWithLambda(qualifierExpression, selectedType).getText() +
                                  ")", qualifierExpression);
      qualifierExpression.replace(castExpression);
    }

    extractedMethod.delete();
    return (PsiMethodCallExpression)JavaCodeStyleManager.getInstance(project).shortenClassReferences(methodCall.replace(psiExpression));
  }


  @Override
  protected void showErrorMessage(@NotNull Project project, Editor editor, @NlsContexts.DialogMessage @NotNull String message) {
    CommonRefactoringUtil
      .showErrorHint(project, editor, message, IntroduceFunctionalVariableAction.getRefactoringName(), HelpID.INTRODUCE_VARIABLE);
  }

  protected void setupProcessorWithoutDialog(ExtractMethodProcessor processor, InputVariables inputVariables) {
    processor.setDataFromInputVariables();
    processor.setMethodVisibility(PsiModifier.PUBLIC);
  }

  class MyExtractMethodProcessor extends ExtractMethodProcessor {

    MyExtractMethodProcessor(@Nullable Editor editor, PsiElement @NotNull [] elements) {
      super(elements[0].getProject(), editor, elements, null, IntroduceFunctionalVariableAction.getRefactoringName(), null,
            HelpID.INTRODUCE_VARIABLE);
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
    protected void showMultipleOutputMessage(PsiType expressionType) throws PrepareFailedException {
      throw new PrepareFailedException(buildMultipleOutputMessageError(expressionType), myElements[0]);
    }

    @Override
    protected AbstractExtractDialog createExtractMethodDialog(boolean direct) {
      setDataFromInputVariables();
      return new ExtractMethodDialog(myProject, myTargetClass, myInputVariables, null, getTypeParameterList(),
                                     getThrownExceptions(), isStatic(), isCanBeStatic(), false,
                                     IntroduceFunctionalVariableAction.getRefactoringName(), HelpID.INTRODUCE_VARIABLE, null, myElements, null) {
        @Override
        protected JComponent createNorthPanel() {
          if (!myInputVariables.hasInstanceFields()) {
            return null;
          }
          JPanel optionsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 5));
          createStaticOptions(optionsPanel, JavaRefactoringBundle.message("introduce.functional.variable.pass.fields.checkbox"));
          return optionsPanel;
        }

        @Override
        public JComponent getPreferredFocusedComponent() {
          return myParamTable;
        }

        @Override
        protected String getSignature() {
          String parametersList =
            Arrays.stream(getChosenParameters())
              .filter(data -> data.passAsParameter)
              .map(data -> data.type.getPresentableText())
              .reduce((result, item) -> result + ", " + item)
              .orElse("");
          String returnTypeString = myReturnType == null || PsiTypes.voidType().equals(myReturnType)
                                    ? "{}" : myReturnType.getPresentableText();
          return "(" + parametersList + ") -> " + returnTypeString;
        }

        @Override
        protected void checkMethodConflicts(MultiMap<PsiElement, @NlsContexts.DialogMessage String> conflicts) {
          checkParametersConflicts(conflicts);
          // The action checks it after the answers, see findCaptureConflicts.
          if (Registry.is(MOD_COMMAND_REGISTRY_KEY)) return;
          for (VariableData data : getChosenParameters()) {
            String conflict = findCaptureConflict(data);
            if (conflict != null) {
              conflicts.putValue(null, conflict);
            }
          }
        }

        @Override
        public @NotNull String getVisibility() {
          return PsiModifier.PUBLIC;
        }
      };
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

    @Override
    public boolean showDialog() {
      if (!myInputVariables.hasInstanceFields() && myInputVariables.getInputVariables().isEmpty() ||
           ApplicationManager.getApplication().isUnitTestMode()) {
        setupProcessorWithoutDialog(this, myInputVariables);
        return true;
      }
      return super.showDialog();
    }

    @Override
    protected boolean defineVariablesForUnselectedParameters() {
      return false;
    }

    List<IntroduceFunctionalVariableModCommandAction.Parameter> findChosenParameters() {
      return ContainerUtil.map(myVariableDatum, data -> new IntroduceFunctionalVariableModCommandAction.Parameter(
        getVariableName(data), data.name, data.passAsParameter));
    }

    /**
     * Applies the answers of the dialog: whether the fields are passed, and the parameters in their order, with their names, see
     * {@link #findChosenParameters}. A parameter of no input variable is left out.
     */
    void applyAnswers(boolean passFields, @NotNull List<IntroduceFunctionalVariableModCommandAction.Parameter> parameters) {
      myInputVariables.setPassFields(passFields);
      setMethodVisibility(PsiModifier.PUBLIC);
      List<VariableData> chosenVariables = new ArrayList<>();
      for (IntroduceFunctionalVariableModCommandAction.Parameter parameter : parameters) {
        VariableData data = ContainerUtil.find(myInputVariables.getInputVariables(),
                                               variable -> parameter.variableName().equals(variable.variable.getName()));
        if (data != null) {
          data.passAsParameter = parameter.passAsParameter();
          data.name = parameter.name();
          chosenVariables.add(data);
        }
      }
      myVariableDatum = chosenVariables.toArray(new VariableData[0]);
    }

    /**
     * @return the conflicts of the variables that the extracted code uses and does not get as parameters, see
     * {@link #findCaptureConflict}, each at its variable in {@code file}, the original of the copy of the processor.
     * <p>
     * For example, for {@code a + 1} in {@code void f(int a) { a++; int r = a + 1; }} with {@code a} not passed, the parameter {@code a}
     * has the conflict "Variable a is not effectively final and won't be accessible inside functional expression".
     */
    @NotNull Map<PsiElement, ModShowConflicts.Conflict> findCaptureConflicts(@NotNull PsiFile file) {
      Map<PsiElement, ModShowConflicts.Conflict> conflicts = new LinkedHashMap<>();
      for (VariableData data : myVariableDatum) {
        String conflict = findCaptureConflict(data);
        if (conflict != null) {
          conflicts.put(PsiTreeUtil.findSameElementInCopy(data.variable, file), new ModShowConflicts.Conflict(List.of(conflict)));
        }
      }
      return conflicts;
    }
  }
}

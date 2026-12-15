// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceParameter;

import com.intellij.codeInsight.AnnotationUtil;
import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.codeInsight.FunctionalInterfaceSuggester;
import com.intellij.codeInspection.AnonymousCanBeLambdaInspection;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.lang.findUsages.DescriptiveNameUtil;
import com.intellij.modcommand.ModStartRename;
import com.intellij.modcommand.ModUpdateFileText;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDiamondType;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReferenceParameterList;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.impl.PsiDiamondTypeUtil;
import com.intellij.psi.util.PsiExpressionTrimRenderer;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiFormatUtilBase;
import com.intellij.psi.util.PsiSuperMethodUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.IntroduceVariableUtil;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.actions.IntroduceFunctionalParameterAction;
import com.intellij.refactoring.extractMethod.ExtractMethodHandler;
import com.intellij.refactoring.extractMethod.ExtractMethodProcessor;
import com.intellij.refactoring.extractMethod.PrepareFailedException;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.FieldConflictsResolver;
import com.intellij.refactoring.util.duplicates.Match;
import com.intellij.refactoring.util.duplicates.MethodDuplicatesHandler;
import com.intellij.refactoring.util.occurrences.ExpressionOccurrenceManager;
import com.intellij.refactoring.util.usageInfo.DefaultConstructorImplicitUsageInfo;
import com.intellij.refactoring.util.usageInfo.NoConstructorClassUsageInfo;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.ArrayUtil;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.ALL_DUPLICATES;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.CARET;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.DECLARE_FINAL;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.DUPLICATES;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.ENCLOSING_METHOD;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.EXPRESSION;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.FUNCTIONAL;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.FUNCTIONAL_INTERFACE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.FUNCTIONAL_TARGET_CLASS;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.GENERATE_DELEGATE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.LOCAL_VARIABLE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.PARAMETER_NAME;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.PARAMETER_TYPE;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.USE_INITIALIZER;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.findReplaceChoice;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.formatParametersToRemove;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.formatReplaceChoice;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.locationOf;
import static com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions.parseParametersToRemove;

/**
 * Introduce Parameter on the ModPlan engine, for the callers of the method in Java, Kotlin and Groovy: the subject of the request is the
 * method whose usages change ({@code methodToSearchFor} of {@link IntroduceParameterProcessor}); the expression or the local variable
 * that becomes the parameter is an option, see {@link ModPlanIntroduceParameterOptions}. The chain asks the popups of
 * {@link IntroduceParameterHandler}, then the dialog, see {@link ModPlanIntroduceParameterQuestion}. The final step finds the usages with
 * the legacy processor on the physical PSI and writes on the copies what its {@code performRefactoring} writes.
 * <p>
 * For example, for {@code a + 1} in
 * <pre>{@code
 * void foo(int a) { System.out.println(a + 1); System.out.println(a); }
 * void bar() { foo(2); }
 * }</pre>
 * with the name {@code sum}, the plan gives
 * <pre>{@code
 * void foo(int a, int sum) { System.out.println(sum); System.out.println(a); }
 * void bar() { foo(2, 2 + 1); }
 * }</pre>
 */
@ApiStatus.Internal
public final class ModPlanIntroduceParameterRefactoring implements ModPlanRefactoring {
  private static final @NotNull String REFACTORING_ID = "refactoring.introduceParameter";
  private static final @NotNull String LAMBDA_PROPERTY = "introduce.parameter.lambda";

  @Override
  public @NotNull String id() {
    return REFACTORING_ID;
  }

  @Override
  public @NotNull String title() {
    return RefactoringBundle.message("introduce.parameter.title");
  }

  @Override
  public boolean isSupported(@NotNull ModPlanRequest request) {
    return ModPlanRefactoring.super.isSupported(request) && request.subjects().size() == 1 &&
           request.subjects().getFirst().element() instanceof PsiMethod && Located.findMethods(request) != null;
  }

  @Override
  public @NotNull ModPlanChain<ModPlanFinalStep<ModPlan>> chain(@NotNull ModPlanChainBuilder chainBuilder) {
    return askTarget(chainBuilder, afterTarget -> afterTarget.ask(ModPlanIntroduceParameterQuestion.create(afterTarget.getRequest()), answered ->
      answered.ask(findDuplicatesQuestion(answered.getRequest()), afterDuplicates -> afterDuplicates.finish(
        finalRequest -> buildPlan(finalRequest, null)))));
  }

  /**
   * Asks what the popups of {@link IntroduceParameterHandler} ask before its dialog: the expression around the caret, the functional
   * target, the method around the expression or its super method, and the occurrences of an expression. The IDE asks them before its
   * inplace template, see {@link ModPlanIntroduceParameterFlow#introduce}.
   */
  static <T> @NotNull ModPlanChain<T> askTarget(@NotNull ModPlanChainBuilder builder,
                                                @NotNull Function<ModPlanChainBuilder, ModPlanChain<T>> afterTarget) {
    return builder.ask(findExpressionQuestion(builder.getRequest()), afterExpression ->
      askFunctionalTarget(afterExpression, afterTarget, afterFunctional ->
        afterFunctional.ask(findEnclosingMethodQuestion(afterFunctional.getRequest()), afterMethod ->
          afterMethod.ask(findOccurrencesQuestion(afterMethod.getRequest()), afterTarget))));
  }

  /**
   * The popups of {@code IntroduceParameterHandler.introduceStrategy} for {@link ModPlanIntroduceParameterOptions#FUNCTIONAL}: the
   * destination class of the extract method, if several classes can hold the method, then the functional interface, if several fit. If
   * the elements cannot be extracted, nothing more is asked: {@code afterFailure} goes on, and the final step refuses with the error of the
   * handler, see {@link #findFunctionalError}.
   * <p>
   * For example, for {@code System.out.println(i);} in {@code void foo() { int i = 1; System.out.println(i); }} it asks {@code Consumer}
   * or {@code IntConsumer}; {@code IntConsumer} with the name {@code sum} gives {@code void foo(IntConsumer sum) { int i = 1; sum.accept(i); }}
   * ({@code IntroduceFunctionalParameterOnModPlanTest#testTheInterfaceIsAnOptionValue}).
   */
  private static <T> @NotNull ModPlanChain<T> askFunctionalTarget(@NotNull ModPlanChainBuilder builder,
                                                                 @NotNull Function<ModPlanChainBuilder, ModPlanChain<T>> afterFailure,
                                                                 @NotNull Function<ModPlanChainBuilder, ModPlanChain<T>> afterFunctional) {
    ModPlanRequest request = builder.getRequest();
    ModPlanOptionValues values = request.optionValues();
    if (!values.get(FUNCTIONAL) || values.has(FUNCTIONAL_INTERFACE)) return afterFunctional.apply(builder);
    PsiElement[] elements = Located.findFunctionalElements(request.project(), values);
    try {
      ExtractMethodProcessor processor = prepareFunctionalParameter(request.project(), values, elements);
      if (processor == null) return afterFailure.apply(builder);
      if (!values.has(FUNCTIONAL_TARGET_CLASS)) {
        PsiFile file = Located.findFile(request.project(), Located.findFunctionalLocation(request.project(), values));
        ModPlanQuestion classQuestion = createTargetClassChooser(file, IntroduceParameterHandler.getTargetClassChoices(processor));
        if (classQuestion != null) {
          return builder.ask(classQuestion, afterClass -> askFunctionalTarget(afterClass, afterFailure, afterFunctional));
        }
      }
      // The context of the method, as the handler gives it, to check the compatibility of the exceptions.
      PsiMethod emptyMethod = processor.generateEmptyMethod("name", elements[0]);
      Collection<? extends PsiType> types = FunctionalInterfaceSuggester.suggestFunctionalInterfaces(emptyMethod);
      if (types.isEmpty()) return afterFailure.apply(builder);
      return builder.ask(IntroduceParameterHandler.createInterfaceChooser(emptyMethod, types), afterFunctional);
    }
    catch (PrepareFailedException | IncorrectOperationException e) {
      return afterFailure.apply(builder);
    }
  }

  /**
   * @return the chooser of the popup "Choose Destination Class" for {@code classes} of {@link IntroduceParameterHandler#getTargetClassChoices},
   * which are in a copy of {@code file}; null if there are fewer than 2. The value of an answer is the location of the class in {@code file}.
   * For example, for the classes of {@code Object inner = new Object() {...}} in {@code Object outer = new Object() {...}} of {@code class A},
   * the answers are "Anonymous in inner in Anonymous in outer in A" and "Anonymous in outer in A".
   */
  private static @Nullable ModPlanQuestion createTargetClassChooser(@Nullable PsiFile file, @NotNull List<PsiClass> classes) {
    if (file == null || classes.size() < 2) return null;
    return new ModPlanQuestion.Chooser<>(FUNCTIONAL_TARGET_CLASS, RefactoringBundle.message("choose.destination.class"),
                                         ContainerUtil.map(classes, aClass -> new ModPlanQuestion.Chooser.Answer<>(
                                           locationOf(file, aClass.getTextRange()), IntroduceParameterHandler.formatClass(aClass))));
  }

  /** @return the extract method of {@code elements} into the class of {@link ModPlanIntroduceParameterOptions#FUNCTIONAL_TARGET_CLASS}; null without elements */
  private static @Nullable ExtractMethodProcessor prepareFunctionalParameter(@NotNull Project project, @NotNull ModPlanOptionValues values,
                                                                            PsiElement @NotNull [] elements) throws PrepareFailedException {
    String location = Located.findFunctionalLocation(project, values);
    PsiFile file = Located.findFile(project, location);
    if (elements.length == 0 || file == null) return null;
    // A part of a string literal is a literal in no file, whose extraction writes its parent: the extraction takes it from a copy of the file.
    PsiElement[] extractedElements = elements[0].isPhysical()
                                     ? elements
                                     : ExtractMethodHandler.getElements(project, (PsiFile)file.copy(), Located.parseRange(location));
    if (extractedElements.length == 0) return null;
    String targetClass = values.get(FUNCTIONAL_TARGET_CLASS);
    return IntroduceParameterHandler.prepareFunctionalParameter(
      project, null, file, extractedElements, targetClass.isEmpty() ? null : Located.parseRange(targetClass));
  }

  /**
   * @return the error that the handler shows if the elements of the functional parameter cannot be extracted, without "Cannot perform
   * refactoring."; null if the request has no functional parameter. For example, the statements {@code if (a > 0) break; if (a < 0) continue;}
   * of a loop give "There are multiple exit points in the selected code fragment"
   * ({@code IntroduceFunctionalParameterOnModPlanTest#testSeveralExitPointsAreRefused}).
   */
  private static @Nullable @Nls String findFunctionalError(@NotNull ModPlanRequest request) {
    ModPlanOptionValues values = request.optionValues();
    if (!values.get(FUNCTIONAL)) return null;
    try {
      prepareFunctionalParameter(request.project(), values, Located.findFunctionalElements(request.project(), values));
    }
    catch (PrepareFailedException e) {
      return StringUtil.trimStart(e.getMessage(), RefactoringBundle.getCannotRefactorMessage(""));
    }
    return RefactoringBundle.message("is.not.supported.in.the.current.context", IntroduceFunctionalParameterAction.getRefactoringName());
  }

  /**
   * The question of {@code IntroduceTargetChooser} of the handler for {@link ModPlanIntroduceParameterOptions#CARET}: the expressions
   * around the caret, the one that the chooser selects first at the top. With {@link ModPlanIntroduceParameterOptions#FUNCTIONAL}, the
   * expressions of {@link Located#collectFunctionalExpressions}: the caret before {@code 3} in {@code System.out.println(2 + 3);} asks
   * {@code 3}, {@code 2 + 3} or {@code System.out.println(2 + 3)}. Only LSP asks it; the IDE chooses with the chooser itself.
   */
  private static @Nullable ModPlanQuestion findExpressionQuestion(@NotNull ModPlanRequest request) {
    ModPlanOptionValues values = request.optionValues();
    List<PsiExpression> expressions;
    if (values.get(FUNCTIONAL)) {
      expressions = Located.collectFunctionalExpressions(request.project(), values.get(CARET));
      if (expressions.size() < 2) return null;
    }
    else {
      ElementToWorkOn.CaretTarget.Expressions target = Located.findCaretTarget(request.project(), values.get(CARET));
      if (target == null) return null;
      expressions = target.expressions();
    }
    return new ModPlanQuestion.Chooser<>(EXPRESSION, RefactoringBundle.message("introduce.target.chooser.expressions.title"),
                                         ContainerUtil.map(expressions, expression -> new ModPlanQuestion.Chooser.Answer<>(
                                           locationOf(expression), PsiExpressionTrimRenderer.render(expression))));
  }

  /**
   * The question of the popup of the handler: its list of the methods around the expression, innermost first, and its checkbox "Refactor
   * super method", which starts checked, as the deepest super method of a method right before the method; null if there is one answer.
   * <p>
   * For example, {@code a + 1} in {@code Local.baz()} of a local class in {@code A.foo(int)}, where {@code A.foo} overrides
   * {@code Base.foo(int)}, asks {@code Local.baz()}, {@code Base.foo(int)} or {@code A.foo(int)}; {@code Base.foo(int)} changes both
   * {@code foo} methods and the calls of {@code Base.foo}.
   */
  private static @Nullable ModPlanQuestion findEnclosingMethodQuestion(@NotNull ModPlanRequest request) {
    if (request.optionValues().has(ENCLOSING_METHOD)) return null;
    Located located = Located.findMethods(request);
    PsiMethod containingMethod = located == null ? null : Util.getContainingMethod(located.context());
    if (containingMethod == null) return null;
    List<ModPlanQuestion.Chooser.Answer<String>> answers = new ArrayList<>();
    for (PsiMethod method : CommonJavaRefactoringUtil.getEnclosingMethods(containingMethod)) {
      PsiMethod superMethod = findDeepestSuperMethod(method);
      if (superMethod != null) {
        answers.add(new ModPlanQuestion.Chooser.Answer<>(locationOf(superMethod), formatMethod(superMethod)));
      }
      answers.add(new ModPlanQuestion.Chooser.Answer<>(locationOf(method), formatMethod(method)));
    }
    if (answers.size() < 2) return null;
    return new ModPlanQuestion.Chooser<>(ENCLOSING_METHOD, RefactoringBundle.message("refactoring.introduce.parameter.popup.title"), answers);
  }

  /**
   * @return the first deepest super method of {@code method}, as the checkbox of the popup of the handler takes it; null if there is none,
   * or it is in no file, which a location cannot name
   */
  private static @Nullable PsiMethod findDeepestSuperMethod(@NotNull PsiMethod method) {
    PsiMethod superMethod = ArrayUtil.getFirstElement(method.findDeepestSuperMethods());
    PsiFile file = superMethod == null ? null : superMethod.getContainingFile();
    return file == null || file.getVirtualFile() == null ? null : superMethod;
  }

  /**
   * The occurrences chooser of the handler, if the expression occurs several times in the method; a local variable is not asked, as the
   * dialog replaces all its references. The answers are the choices of {@link IntroduceVariableBase.OccurrencesInfo#buildOccurrencesMap}
   * with the texts of the handler, one per value of {@link ModPlanIntroduceParameterOptions#formatReplaceChoice}; all occurrences come
   * first, as the dialog starts with them.
   * <p>
   * For example, for the first {@code Math.abs(-1)} in {@code int x = Math.abs(-1); int y = Math.abs(-1);} the answers are both
   * occurrences and the selected one only, which gives {@code int x = anObject; int y = Math.abs(-1);}.
   */
  private static @Nullable ModPlanQuestion findOccurrencesQuestion(@NotNull ModPlanRequest request) {
    Located located = Located.findMethods(request);
    // The object of the functional parameter is in no file, and its expression is null here.
    PsiExpression expression = located == null ? null : located.expression();
    if (expression == null) return null;
    PsiExpression[] occurrences = located.findOccurrences();
    if (occurrences.length < 2) return null;
    List<ModPlanQuestion.Chooser.Answer<String>> answers = new ArrayList<>();
    new IntroduceVariableBase.OccurrencesInfo(occurrences, false).buildOccurrencesMap(expression).forEach((choice, choiceOccurrences) -> {
      String value = formatReplaceChoice(choice);
      if (!ContainerUtil.exists(answers, answer -> answer.value().equals(value))) {
        answers.add(new ModPlanQuestion.Chooser.Answer<>(value, choice.formatDescription(choiceOccurrences.size())));
      }
    });
    String startValue = formatReplaceChoice(IntroduceVariableBase.JavaReplaceChoice.ALL);
    answers.sort(Comparator.comparing(answer -> !answer.value().equals(startValue)));
    return new ModPlanQuestion.Chooser<>(
      REPLACE_OCCURRENCES, JavaRefactoringBundle.message("introduce.parameter.modplan.question.replace.all", occurrences.length), answers);
  }

  /** @return the method as {@code A.foo(int)}, as {@code MethodCellRenderer} shows it in the popup of the handler */
  public static @NotNull @NlsSafe String formatMethod(@NotNull PsiMethod method) {
    return PsiFormatUtil.formatMethod(method, PsiSubstitutor.EMPTY,
                                      PsiFormatUtilBase.SHOW_NAME | PsiFormatUtilBase.SHOW_CONTAINING_CLASS | PsiFormatUtilBase.SHOW_PARAMETERS,
                                      PsiFormatUtilBase.SHOW_TYPE);
  }

  /**
   * The multi-selector of the duplicates of the changed method in its file, all chosen at the start; null if there are none. A dry run of
   * the plan finds them in the copy that the edits changed, as the legacy processor finds them after its write.
   * <p>
   * For example, for {@code ""} in {@code { System.out.println("abc"); } void foo() { System.out.println(""); }} the copy has
   * {@code void foo(final String anObject) { System.out.println(anObject); }}, so the one chosen match is {@code System.out.println("abc")}
   * with its file and line; the plan then writes {@code foo("abc");} there.
   */
  private static @Nullable ModPlanQuestion findDuplicatesQuestion(@NotNull ModPlanRequest request) {
    ModPlanOption<String> option = DUPLICATES;
    if (request.optionValues().has(option)) return null;
    Located located = Located.findMethods(request);
    if (located == null || !MethodDuplicatesHandler.isAvailableOn(located.methodToReplaceIn())) return null;
    List<Match> matches = new ArrayList<>();
    buildPlan(request, matches);
    if (matches.isEmpty()) return null;
    List<ModPlanQuestion.Choice> choices = ContainerUtil.map(matches, match -> {
      PsiFile file = match.getFile();
      TextRange range = match.getTextRange();
      int line = StringUtil.offsetToLineNumber(file.getText(), range.getStartOffset());
      String text = StringUtil.shortenTextWithEllipsis(StringUtil.collapseWhiteSpace(range.substring(file.getText())), 60, 0);
      return new ModPlanQuestion.Choice(formatRange(match), text, file.getName() + ":" + (line + 1));
    });
    return new ModPlanQuestion.Form(
      OptPane.pane(OptPane.group(option.getDescription().get(),
                                 OptPane.multiSelector(option.getId(), choices, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY))),
      List.of(option), ModPlanQuestion.Storage.chooseAll(option, ContainerUtil.map(choices, ModPlanQuestion.Choice::key)));
  }

  private static @NotNull String formatRange(@NotNull Match match) {
    return match.getTextRange().getStartOffset() + ":" + match.getTextRange().getEndOffset();
  }

  /**
   * The plan of the options of {@code request}, with the start values of the dialog for the unanswered ones; refused if an element of the
   * options is gone, the expression at the caret cannot be introduced, the type does not parse, or the legacy processor refuses.
   * <p>
   * For example, for the first {@code p+1} in
   * <pre>{@code
   * public void subject(int p) { System.out.println(p+1); System.out.println(p+1); }
   * public void context() { subject(1); subject(2); }
   * }</pre>
   * with all the occurrences replaced and the unused {@code p} removed, the plan writes
   * <pre>{@code
   * public void subject(final int anObject) { System.out.println(anObject); System.out.println(anObject); }
   * public void context() { subject(1 +1); subject(2 +1); }
   * }</pre>
   *
   * @param foundDuplicates gets the duplicates of the changed method in its file, found in its copy after the other edits, which then
   *                        replaces none; null replaces those of {@link ModPlanIntroduceParameterOptions#DUPLICATES}
   */
  static @NotNull ModPlan buildPlan(@NotNull ModPlanRequest request, @Nullable List<Match> foundDuplicates) {
    Located located = Located.find(request);
    if (located == null) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, (PsiElement)null, findFunctionalError(request));
    }
    Project project = request.project();
    PsiMethod methodToReplaceIn = located.methodToReplaceIn();
    PsiLocalVariable localVariable = located.localVariable();
    PsiExpression expression = located.expression();
    if (expression != null && !request.optionValues().get(CARET).isEmpty() && !request.optionValues().get(FUNCTIONAL)) {
      // The error that the handler shows for the expression that its chooser gave.
      String error = localVariable == null ? IntroduceVariableUtil.getErrorMessage(expression) : null;
      if (error == null) error = IntroduceParameterHandler.findErrorReason(expression, localVariable, Util.getContainingMethod(expression), false);
      if (error != null) return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, expression, error);
    }
    ModPlanOptionValues values = withStartValues(located, request.optionValues());
    PsiExpression initializer = localVariable != null && values.get(USE_INITIALIZER) ? localVariable.getInitializer() : expression;
    String typeText = values.get(PARAMETER_TYPE);
    PsiType forcedType;
    try {
      forcedType = typeText.isEmpty() ? null : JavaPsiFacade.getElementFactory(project).createTypeFromText(typeText, methodToReplaceIn);
    }
    catch (IncorrectOperationException e) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, methodToReplaceIn, null);
    }
    IntroduceVariableBase.JavaReplaceChoice replaceChoice = findReplaceChoice(project, values.get(REPLACE_OCCURRENCES));
    if (replaceChoice == null) return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, methodToReplaceIn, null);
    IntroduceParameterProcessor processor = new IntroduceParameterProcessor(
      project, methodToReplaceIn, located.methodToSearchFor(), initializer, expression, localVariable, values.get(DELETE_LOCAL_VARIABLE),
      values.get(PARAMETER_NAME), replaceChoice, values.get(REPLACE_FIELDS_WITH_GETTERS).getLegacyValue(), values.get(DECLARE_FINAL),
      values.get(GENERATE_DELEGATE), values.get(CONVERT_TO_LAMBDA), forcedType, parseParametersToRemove(values.get(PARAMETERS_TO_REMOVE)));
    // The default scope of a request is the project, where the legacy processor searches the calls.
    processor.setSearchScope(request.searchScope().get());
    UsageInfo[] foundUsages = processor.findUsages();
    ModPlanConflicts conflicts = ModPlanConflicts.builder().addBrokenConflicts(processor.findConflicts(foundUsages)).build();
    // The preview lists the usages of the legacy processor; an excluded one is left as it is, as performRefactoring does not get it.
    List<SmartPsiFileRange> usageRanges = new ArrayList<>();
    List<UsageInfo> keptUsages = new ArrayList<>();
    for (UsageInfo usage : foundUsages) {
      PsiElement element = usage.getElement();
      Segment segment = usage.getSegment();
      SmartPsiFileRange usageRange = element == null || segment == null ? null : SmartPointerManager.getInstance(project)
        .createSmartPsiFileRangePointer(element.getContainingFile(), TextRange.create(segment));
      if (usageRange != null && ModPlanRefactoring.isExcluded(request, usageRange)) continue;
      keptUsages.add(usage);
      ContainerUtil.addIfNotNull(usageRanges, usageRange);
    }
    processor.setParameterInitializer(IntroduceParameterProcessor.convertInitializer(initializer, localVariable, processor.getForcedType(),
                                                                                     values.get(CONVERT_TO_LAMBDA)));
    UsageInfo[] usages = keptUsages.toArray(UsageInfo.EMPTY_ARRAY);
    List<ModPlanEdit> edits = createUsageEdits(processor, usages);
    edits.addAll(createDelegateEdits(processor));
    edits.add(createMethodEdit(processor, usages, values.get(DELETE_LOCAL_VARIABLE) ? localVariable : null));
    PsiElement blockParent = expression == null || expression.isPhysical() ? null : expression.getUserData(ElementToWorkOn.PARENT);
    ModPlanEdit blockEdit = blockParent == null ? null : createBlockEdit(processor.getParameterName(), expression, blockParent);
    if (blockEdit != null) edits.add(blockEdit);
    String duplicatesAnswer = values.get(DUPLICATES);
    if ((foundDuplicates != null || !duplicatesAnswer.isEmpty()) && MethodDuplicatesHandler.isAvailableOn(methodToReplaceIn)) {
      edits.add(ModPlanEdit.update(methodToReplaceIn, copy -> {
        List<Match> matches = MethodDuplicatesHandler.findDuplicatesInFile(copy);
        if (foundDuplicates != null) {
          foundDuplicates.addAll(matches);
        }
        else {
          MethodDuplicatesHandler.replaceDuplicates(copy, duplicatesAnswer.equals(ALL_DUPLICATES) ? matches : ContainerUtil.filter(
            matches, match -> values.chosenKeys(DUPLICATES).contains(formatRange(match))));
        }
      }));
    }
    String commandName = JavaRefactoringBundle.message("introduce.parameter.command", DescriptiveNameUtil.getDescriptiveName(methodToReplaceIn));
    ModPlan plan = ModPlan.createPlan(edits, conflicts, commandName, REFACTORING_ID, methodToReplaceIn, false, usageRanges,
                                      WriteEvent.ofElements(ContainerUtil.packNullables(localVariable, expression)));
    if (foundDuplicates != null || request.optionValues().has(PARAMETER_NAME) || !(plan instanceof ModPlan.AcceptedPlan acceptedPlan)) {
      return plan;
    }
    ModStartRename rename = createParameterRename(acceptedPlan, located, values.get(PARAMETER_NAME));
    return rename == null ? plan : acceptedPlan.withRename(rename);
  }

  /**
   * The inplace rename of the new parameter that a request without {@link ModPlanIntroduceParameterOptions#PARAMETER_NAME} ends with, such
   * as the one of LSP, which asks no name: the parameter gets {@code name}, the start name of the dialog, then the client renames it. The
   * rename is in the method to search for, as the rename of a parameter renames the parameters of the overriding methods too.
   * <p>
   * For example, for {@code a + 1} in {@code void foo(int a) { System.out.println(a + 1); }} the plan writes
   * {@code void foo(int a, int x) { System.out.println(x); }}, and the rename is at {@code int x} of the text after the writes.
   *
   * @return null if the plan does not write the file of that method, or the parameter is not in its text after the writes
   */
  private static @Nullable ModStartRename createParameterRename(@NotNull ModPlan.AcceptedPlan plan, @NotNull Located located,
                                                                @NotNull String name) {
    // The navigation element of a Kotlin function is no PsiMethod: its Java overrider gets the rename.
    PsiMethod method = located.methodToSearchFor().getNavigationElement() instanceof PsiMethod navigationMethod
                       ? navigationMethod
                       : located.methodToReplaceIn();
    PsiFile file = method.getContainingFile();
    VirtualFile virtualFile = file.getVirtualFile();
    List<ModUpdateFileText> updates = ContainerUtil.filterIsInstance(plan.getExecution().getCommand().unpack(), ModUpdateFileText.class);
    ModUpdateFileText update = ContainerUtil.find(updates, fileUpdate -> fileUpdate.file().equals(virtualFile));
    if (update == null) return null;
    PsiFile newFile = PsiFileFactory.getInstance(file.getProject()).createFileFromText(file.getName(), file.getLanguage(), update.newText());
    PsiMethod newMethod = PsiTreeUtil.getParentOfType(newFile.findElementAt(update.translateOffset(method.getTextOffset(), false)),
                                                      PsiMethod.class);
    PsiParameter parameter = newMethod == null ? null : ContainerUtil.findLast(
      List.of(newMethod.getParameterList().getParameters()), candidate -> name.equals(candidate.getName()));
    PsiIdentifier identifier = parameter == null ? null : parameter.getNameIdentifier();
    if (identifier == null) return null;
    return new ModStartRename(virtualFile, new ModStartRename.RenameSymbolRange(parameter.getTextRange(), identifier.getTextRange()),
                              List.of(findNameSuggestions(located)));
  }

  /**
   * The usage processor of Java expands a diamond that the call cannot take over, but a copy has no expected type of its place: the diamond
   * is expanded here, by the type of the physical expression. For example, {@code new ArrayList<>()} of {@code List<String> ls = new ArrayList<>();}
   * gives the call {@code foo(new ArrayList<String>())}.
   */
  private static @NotNull PsiElement expandDiamond(@NotNull PsiElement initializer) {
    if (!(initializer instanceof PsiNewExpression newExpression) || !(newExpression.getType() instanceof PsiClassType type)) return initializer;
    PsiJavaCodeReferenceElement reference = newExpression.getClassReference();
    PsiReferenceParameterList parameterList = reference == null ? null : reference.getParameterList();
    if (parameterList == null || parameterList.getTypeParameterElements().length != 1 ||
        !(parameterList.getTypeParameterElements()[0].getType() instanceof PsiDiamondType) ||
        PsiDiamondTypeUtil.canChangeContextForDiamond(newExpression, type)) {
      return initializer;
    }
    PsiNewExpression copy = (PsiNewExpression)initializer.copy();
    String arguments = StringUtil.join(type.getParameters(), PsiType::getCanonicalText, ",");
    PsiJavaCodeReferenceElement explicitReference = JavaPsiFacade.getElementFactory(initializer.getProject())
      .createReferenceFromText(reference.getQualifiedName() + "<" + arguments + ">", copy);
    PsiJavaCodeReferenceElement copyReference = copy.getClassReference();
    PsiReferenceParameterList copyParameterList = copyReference == null ? null : copyReference.getParameterList();
    PsiReferenceParameterList explicitParameterList = explicitReference.getParameterList();
    if (copyParameterList == null || explicitParameterList == null) return initializer;
    copyParameterList.replace(explicitParameterList);
    return copy;
  }

  /**
   * The edits of the usages of the method, in the order in which {@link IntroduceParameterProcessor#performRefactoring} writes them: the
   * constructors, the calls outside the method, then the signatures of the overriding methods. What the legacy processor decides after a
   * write, such as whether the method that holds a call changes too, is decided here on the physical PSI.
   * <p>
   * For example, for {@code x+1} in
   * <pre>{@code
   * class C { int foo(int x) { return x+1; } }
   * class D extends C { int foo(int x) { return super.foo(x); } }
   * }</pre>
   * the overrider {@code D.foo} changes too, so its call passes the new parameter, not the expression:
   * <pre>{@code
   * class C { int foo(int x, int anObject) { return anObject; } }
   * class D extends C { int foo(int x, int anObject) { return super.foo(x, anObject); } }
   * }</pre>
   */
  private static @NotNull List<ModPlanEdit> createUsageEdits(@NotNull IntroduceParameterProcessor processor, UsageInfo @NotNull [] usages) {
    PsiMethod methodToReplaceIn = processor.getMethodToReplaceIn();
    PsiManager manager = PsiManager.getInstance(processor.getProject());
    PsiElement initializer = expandDiamond(processor.getParameterInitializer().getExpression());
    List<ModPlanEdit> edits = new ArrayList<>();
    List<PsiElement> overridingMethods = new ArrayList<>();
    for (UsageInfo usage : usages) {
      PsiElement element = usage.getElement();
      // The element of the usage is invalid: there is nothing to write.
      if (element == null) continue;
      switch (usage) {
        // Skipped: an occurrence of the expression, such as `a + 1` of `bar(a + 1)`, or a call of the method in its own body,
        // such as `foo(false, i)` of `void foo(boolean flag, int i) { ... foo(false, i); }`: createMethodEdit writes them in
        // the edit of the signature.
        case InternalUsageInfo ignored -> {
        }
        // A constructor of a subclass with no explicit super call, `public B() { k = 10; }`, gets `super(27);`
        // (IntroduceParameterTest#testImplicitSuperCall).
        case DefaultConstructorImplicitUsageInfo ignored ->
          edits.add(ModPlanEdit.update(element, copy -> IntroduceParameterUtil.addSuperCall(new UsageInfo(copy), UsageInfo.EMPTY_ARRAY, processor)));
        // A subclass with no constructor, `class B extends A {}`, gets `B() { super(27); }`
        // (IntroduceParameterTest#testImplicitDefaultConstructor).
        case NoConstructorClassUsageInfo ignored ->
          edits.add(ModPlanEdit.update(element, copy -> IntroduceParameterUtil.addDefaultConstructor(new UsageInfo(copy), UsageInfo.EMPTY_ARRAY, processor)));
        // A call outside the method, `c.foo(1)`, gets the expression as the argument: `c.foo(1, 1 + 1)`. Skipped with a
        // delegate, as legacy processUsages: the delegate keeps the old signature, so the call stays as it is.
        case ExternalUsageInfo ignored -> {
          if (processor.isGenerateDelegate()) continue;
          PsiMethod enclosingMethod = PsiTreeUtil.getParentOfType(element, PsiMethod.class);
          boolean enclosingMethodChanges = enclosingMethod != null && IntroduceParameterUtil.isMethodInUsages(processor, enclosingMethod, usages);
          edits.add(ModPlanEdit.update(element, copy -> {
            // The method that holds the call changes too: the call gets the name of the new parameter. The copy is not equivalent to the
            // physical method of the usages, so the usages of the copy are the method of the copy.
            PsiMethod enclosingCopy = PsiTreeUtil.getParentOfType(copy, PsiMethod.class);
            UsageInfo[] copyUsages = enclosingMethodChanges && enclosingCopy != null ? new UsageInfo[]{new UsageInfo(enclosingCopy)} : UsageInfo.EMPTY_ARRAY;
            IntroduceParameterUtil.changeExternalUsage(new UsageInfo(copy), copyUsages,
                                                       new CallData(processor, (PsiExpression)initializer.copy()));
          }));
        }
        // An overriding method, `int foo(int x)` of `class D extends C`, gets the new parameter after the calls. It may be a Kotlin
        // function, which is no PsiMethod: the edit of its super function searches the overriders of a copy and finds none. Skipped:
        // the method to replace in, found as an overrider of the super method that the parameter goes into; createMethodEdit writes it.
        default -> {
          if (!manager.areElementsEquivalent(element, methodToReplaceIn)) overridingMethods.add(element);
        }
      }
    }
    for (PsiElement method : overridingMethods) {
      edits.add(ModPlanEdit.update(method, copy ->
        IntroduceParameterUtil.changeMethodSignatureAndResolveFieldConflicts(new UsageInfo(copy), UsageInfo.EMPTY_ARRAY, processor)));
    }
    return edits;
  }

  /**
   * The edits that {@link IntroduceParameterProcessor#performRefactoring} writes after the usages: the delegates of the method and of its
   * super method, then the signature of the super method, if the parameter goes into it too.
   */
  private static @NotNull List<ModPlanEdit> createDelegateEdits(@NotNull IntroduceParameterProcessor processor) {
    PsiMethod methodToReplaceIn = processor.getMethodToReplaceIn();
    PsiMethod methodToSearchFor = processor.getMethodToSearchFor();
    List<ModPlanEdit> edits = new ArrayList<>();
    if (processor.isGenerateDelegate()) {
      edits.add(ModPlanEdit.update(methodToReplaceIn, processor::generateDelegate));
      if (methodToReplaceIn != methodToSearchFor) {
        edits.add(ModPlanEdit.update(methodToSearchFor, copy -> {
          PsiMethod delegate = processor.generateDelegate(copy);
          PsiClass containingClass = delegate.getContainingClass();
          if (containingClass != null && containingClass.isInterface() && delegate.getBody() != null) {
            delegate.getBody().delete();
          }
        }));
      }
    }
    if (methodToReplaceIn != methodToSearchFor) {
      // The navigation element, as UsageInfo of the legacy processor: a Kotlin function, not its light method, which the engine cannot write.
      edits.add(ModPlanEdit.update(methodToSearchFor.getNavigationElement(), copy ->
        IntroduceParameterUtil.changeMethodSignatureAndResolveFieldConflicts(new UsageInfo(copy), UsageInfo.EMPTY_ARRAY, processor)));
    }
    return edits;
  }

  /**
   * The edit of the method itself, in one edit as the field conflicts of the name are resolved after it all: its signature, then the calls
   * of the method in its body, the occurrences, which {@link IntroduceVariableUtil#replace} would replace, and {@code removedLocalVariable}.
   * The main occurrence of an expression in no file, such as {@code a + b} of {@code a + b + c}, is left to {@link #createBlockEdit}.
   * <p>
   * For example, for {@code xs.length} in {@code void foo(int n, int... xs) { System.out.println(xs.length); if (n > 0) foo(n - 1, new int[0]); }}
   * with {@code xs} removed, the method becomes {@code void foo(int n, int anObject) { System.out.println(anObject); if (n > 0) foo(n - 1, anObject); }}
   * ({@code IntroduceParameterTest#testRemovedVarargInRecursiveCall}).
   */
  private static @NotNull ModPlanEdit createMethodEdit(@NotNull IntroduceParameterProcessor processor, UsageInfo @NotNull [] usages,
                                                       @Nullable PsiLocalVariable removedLocalVariable) {
    PsiMethod methodToReplaceIn = processor.getMethodToReplaceIn();
    PsiMethod methodToSearchFor = processor.getMethodToSearchFor();
    List<PsiElement> calls = new ArrayList<>();
    List<PsiElement> occurrences = new ArrayList<>();
    for (UsageInfo usage : usages) {
      PsiElement element = usage.getElement();
      // A call of the method in its body, `foo(false, i)`, gets the new parameter: `foo(false, i, anObject)`.
      if (usage instanceof ChangedMethodCallInfo && element != null) {
        // Skipped: the call that holds the expression, `foo(false, i, i + 1)` for `i + 1`; the replace of the occurrence gives
        // `foo(false, i, anObject)` (IntroduceParameterTest#testSelfReference).
        if (!(element.getParent() instanceof PsiMethodCallExpression methodCall && methodToReplaceIn == methodToSearchFor &&
              PsiTreeUtil.isAncestor(methodCall, processor.getParameterInitializer().getExpression(), false))) {
          calls.add(element);
        }
      }
      // An occurrence, `xs.length` of `System.out.println(xs.length)`, becomes the parameter name. Skipped: the main occurrence
      // in no file, `a + b` of `a + b + c`, which createBlockEdit replaces, and the usages that createUsageEdits writes.
      else if (usage instanceof InternalUsageInfo && element instanceof PsiExpression occurrence && occurrence.isPhysical()) {
        occurrences.add(IntroduceVariableUtil.findReplacedExpression(occurrence));
      }
    }
    List<PsiElement> elements = new ArrayList<>();
    elements.add(methodToReplaceIn);
    elements.addAll(calls);
    elements.addAll(occurrences);
    ContainerUtil.addIfNotNull(elements, removedLocalVariable);
    boolean removesOverride = processor.isGenerateDelegate() && methodToReplaceIn == methodToSearchFor;
    return ModPlanEdit.update(elements, copies -> {
      PsiMethod method = (PsiMethod)copies.getFirst();
      // The signature change can replace an occurrence, as it qualifies a field that the new parameter hides: the usage finds it again.
      List<UsageInfo> callUsages = ContainerUtil.map(copies.subList(1, 1 + calls.size()), UsageInfo::new);
      List<UsageInfo> occurrenceUsages =
        ContainerUtil.map(copies.subList(1 + calls.size(), 1 + calls.size() + occurrences.size()), UsageInfo::new);
      FieldConflictsResolver fieldConflictsResolver = new FieldConflictsResolver(processor.getParameterName(), method.getBody());
      IntroduceParameterUtil.changeMethodSignatureAndResolveFieldConflicts(new UsageInfo(method), UsageInfo.EMPTY_ARRAY, processor);
      if (removesOverride && method.findSuperMethods().length == 0) {
        PsiAnnotation annotation = AnnotationUtil.findAnnotation(method, true, Override.class.getName());
        if (annotation != null) annotation.delete();
      }
      for (UsageInfo callUsage : callUsages) {
        PsiElement call = callUsage.getElement();
        if (call != null) processor.processChangedMethodCall(call, method);
      }
      for (UsageInfo occurrenceUsage : occurrenceUsages) {
        PsiElement occurrence = occurrenceUsage.getElement();
        if (occurrence == null) continue;
        if (occurrence.getParent() instanceof PsiExpressionStatement) {
          occurrence.getParent().delete();
        }
        else {
          occurrence.replace(JavaPsiFacade.getElementFactory(method.getProject()).createExpressionFromText(processor.getParameterName(), occurrence));
        }
      }
      if (removedLocalVariable != null) {
        PsiLocalVariable variable = (PsiLocalVariable)copies.getLast();
        variable.normalizeDeclaration();
        variable.getParent().delete();
      }
      fieldConflictsResolver.fix();
    });
  }

  /**
   * The edit that replaces the code that {@code expression}, which is in no file, stands for, as {@link IntroduceVariableUtil#replace}
   * reads its data: {@code blockParent} is built again from the text of its copy, after the other occurrences in it are replaced. For
   * example, for {@code a + b} of {@code System.out.println(a + b + c + (a + b));} with the name {@code x}, the copy of the parent is
   * {@code a + b + c + x}, which gives {@code System.out.println(x + c + x);}.
   */
  private static @Nullable ModPlanEdit createBlockEdit(@NotNull String parameterName, @NotNull PsiExpression expression,
                                                       @NotNull PsiElement blockParent) {
    RangeMarker textRange = expression.getUserData(ElementToWorkOn.TEXT_RANGE);
    if (textRange == null) return null;
    Project project = blockParent.getProject();
    String prefix = expression.getUserData(ElementToWorkOn.PREFIX);
    String suffix = expression.getUserData(ElementToWorkOn.SUFFIX);
    Class<? extends PsiElement> parentClass = blockParent.getClass();
    SmartPsiFileRange place = SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(
      blockParent.getContainingFile(), textRange.getTextRange());
    return new ModPlanEdit.UpdateRange(place, (file, range) -> {
      PsiElement first = file.findElementAt(range.getStartOffset());
      PsiElement last = file.findElementAt(range.getEndOffset() - 1);
      if (first == null || last == null) return;
      PsiElement commonParent = PsiTreeUtil.findCommonParent(first, last);
      PsiElement parentCopy = PsiTreeUtil.getParentOfType(commonParent, parentClass, false);
      if (parentCopy == null) return;
      parentCopy.replace(IntroduceVariableUtil.createReplacement(parameterName, project, prefix, suffix, parentCopy, range, new int[1]));
    });
  }

  /**
   * The data of {@code processor} with an own initializer for one call: the usage processor of Java changes the initializer it gets, so
   * each call gets a copy that resolves where the original does, and the processor is not changed during the write.
   */
  private record CallData(@NotNull IntroduceParameterProcessor processor, @NotNull PsiExpression initializer)
    implements IntroduceParameterData {
    @Override
    public @NotNull Project getProject() {
      return processor.getProject();
    }

    @Override
    public PsiMethod getMethodToReplaceIn() {
      return processor.getMethodToReplaceIn();
    }

    @Override
    public @NotNull PsiMethod getMethodToSearchFor() {
      return processor.getMethodToSearchFor();
    }

    @Override
    public ExpressionWrapper<?> getParameterInitializer() {
      return new JavaExpressionWrapper(initializer);
    }

    @Override
    public @NotNull String getParameterName() {
      return processor.getParameterName();
    }

    @Override
    public int getReplaceFieldsWithGetters() {
      return processor.getReplaceFieldsWithGetters();
    }

    @Override
    public boolean isDeclareFinal() {
      return processor.isDeclareFinal();
    }

    @Override
    public boolean isGenerateDelegate() {
      return processor.isGenerateDelegate();
    }

    @Override
    public @NotNull PsiType getForcedType() {
      return processor.getForcedType();
    }

    @Override
    public IntList getParameterListToRemove() {
      return processor.getParameterListToRemove();
    }
  }

  /** @return {@code values} with the start values of the dialog for each option that {@code values} do not answer */
  static @NotNull ModPlanOptionValues withStartValues(@NotNull Located located, @NotNull ModPlanOptionValues values) {
    if (ModPlanIntroduceParameterQuestion.areAllAnswered(values)) return values;
    return ModPlanIntroduceParameterQuestion.withMissing(values, findStartValues(located, values));
  }

  /** @return the names that the dialog and the inplace template suggest for the parameter, the start name first */
  static String @NotNull [] findNameSuggestions(@NotNull Located located) {
    PsiType type = IntroduceParameterProcessor.getInitializerType(null, located.expression(), located.localVariable());
    return IntroduceParameterHandler.createNameSuggestionGenerator(located.expression(), located.localVariable(),
                                                                   located.methodToReplaceIn().getProject(), null)
      .getSuggestedNameInfo(type).names;
  }

  /**
   * The values that {@link IntroduceParameterDialog} starts with: its name suggestion, the remembered settings and the parameters that no
   * other occurrence uses, of the occurrences that {@link ModPlanIntroduceParameterOptions#REPLACE_OCCURRENCES} of {@code values} replaces.
   * <p>
   * For example, for {@code p+1} in {@code public void subject(int p) { System.out.println(p+1); System.out.println(p+1); }} the parameter
   * {@code p} is removed, but not if only the selected occurrence is replaced; for {@code a + 1} in
   * {@code void foo(int a) { System.out.println(a + 1); System.out.println(a); }} no parameter is removed, and the name starts as {@code x}.
   */
  static @NotNull ModPlanOptionValues findStartValues(@NotNull Located located, @NotNull ModPlanOptionValues values) {
    PsiMethod method = located.methodToReplaceIn();
    PsiExpression expression = located.expression();
    PsiLocalVariable localVariable = located.localVariable();
    Project project = method.getProject();
    JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
    PsiExpression[] occurrences = located.findReplacedOccurrences(findReplaceChoice(project, values.get(REPLACE_OCCURRENCES)));
    String[] names = findNameSuggestions(located);
    boolean hasWriteAccess = ContainerUtil.exists(occurrences, PsiUtil::isAccessedForWriting);
    Boolean createFinals = settings.INTRODUCE_PARAMETER_CREATE_FINALS;
    boolean declareFinal = Util.isFinalRequired(method, expression, occurrences) ||
                           !hasWriteAccess && (createFinals == null
                                               ? JavaCodeStyleSettings.getInstance(method.getContainingFile()).GENERATE_FINAL_PARAMETERS
                                               : createFinals);
    PsiAnonymousClass anonymousClass = expression instanceof PsiNewExpression newExpression ? newExpression.getAnonymousClass() : null;
    boolean canConvertToLambda = anonymousClass != null && AnonymousCanBeLambdaInspection.isLambdaForm(anonymousClass, false, Set.of());
    return ModPlanOptionValues.EMPTY
      .with(PARAMETER_NAME, names.length > 0 ? names[0] : "")
      .with(PARAMETER_TYPE, "")
      .with(REPLACE_OCCURRENCES, formatReplaceChoice(IntroduceVariableBase.JavaReplaceChoice.ALL))
      .with(DECLARE_FINAL, declareFinal)
      .with(GENERATE_DELEGATE, false)
      .with(CONVERT_TO_LAMBDA, canConvertToLambda && PropertiesComponent.getInstance(project).getBoolean(LAMBDA_PROPERTY, true))
      .with(DELETE_LOCAL_VARIABLE, localVariable != null && (expression == null || settings.INTRODUCE_PARAMETER_DELETE_LOCAL_VARIABLE))
      .with(USE_INITIALIZER, localVariable != null && localVariable.getInitializer() != null &&
                             (expression == null || settings.INTRODUCE_PARAMETER_USE_INITIALIZER))
      .with(REPLACE_FIELDS_WITH_GETTERS, ReplaceFieldsWithGetters.ofLegacyValue(settings.INTRODUCE_PARAMETER_REPLACE_FIELDS_WITH_GETTERS))
      .with(PARAMETERS_TO_REMOVE, formatParametersToRemove(
        Util.findParametersToRemove(method, located.methodToSearchFor(), expression, localVariable, occurrences, false)));
  }

  /** What the options of the request point at. The elements are physical and live as long as the read action of the step. */
  record Located(@NotNull PsiMethod methodToReplaceIn, @NotNull PsiMethod methodToSearchFor, @Nullable PsiExpression expression,
                 @Nullable PsiLocalVariable localVariable, @NotNull PsiElement context) {
    /** @return the occurrences of the expression in the method to replace in, or the references of the local variable */
    PsiExpression @NotNull [] findOccurrences() {
      return expression != null
             ? new ExpressionOccurrenceManager(expression, methodToReplaceIn, null).findExpressionOccurrences()
             : CodeInsightUtil.findReferenceExpressions(methodToReplaceIn, localVariable);
    }

    /**
     * @return the occurrences that {@code replaceChoice} replaces, which the handler gives to its dialog; all of them for a local variable
     * or a null choice
     */
    PsiExpression @NotNull [] findReplacedOccurrences(@Nullable IntroduceVariableBase.JavaReplaceChoice replaceChoice) {
      if (expression == null || replaceChoice == null) return findOccurrences();
      ExpressionOccurrenceManager occurrenceManager = new ExpressionOccurrenceManager(expression, methodToReplaceIn, null);
      occurrenceManager.findExpressionOccurrences();
      return replaceChoice.filter(occurrenceManager);
    }

    /**
     * The elements of the options of {@code request}; null if one is gone, or no method around the expression is the method to search for
     * or overrides it.
     * <p>
     * For example, for {@code a + 1} in
     * <pre>{@code
     * class Base { void foo(int a) {} }
     * class A extends Base { @Override void foo(int a) { System.out.println(a + 1); } }
     * }</pre>
     * with {@code Base.foo} in {@link ModPlanIntroduceParameterOptions#ENCLOSING_METHOD}, or none, the method to search for is
     * {@code Base.foo} and the method to replace in is {@code A.foo}; with {@code A.foo} both are {@code A.foo}.
     * <p>
     * With {@link ModPlanIntroduceParameterOptions#CARET}, the expression is the chosen one of {@link #findCaretTarget}, the first one if
     * none is chosen yet, and the local variable is the one around the caret whose initializer it is, as the chooser of the handler takes
     * them: for the caret before {@code 1} in {@code int b = a + 1;}, {@code a + 1} is the expression and {@code b} the variable.
     * <p>
     * With {@link ModPlanIntroduceParameterOptions#FUNCTIONAL}, the expression is the object of the functional interface, which runs
     * the extract method analysis; {@link #findMethods} does not build it.
     */
    static @Nullable Located find(@NotNull ModPlanRequest request) {
      Located located = findMethods(request);
      ModPlanOptionValues values = request.optionValues();
      if (located == null || !values.get(FUNCTIONAL)) return located;
      PsiExpression functionalObject =
        createFunctionalObject(request.project(), values, findFunctionalElements(request.project(), values));
      return functionalObject == null
             ? null
             : new Located(located.methodToReplaceIn(), located.methodToSearchFor(), functionalObject, located.localVariable(),
                           located.context());
    }

    /**
     * The elements of {@link #find} without the object of the functional interface: with {@link ModPlanIntroduceParameterOptions#FUNCTIONAL}
     * the expression is null and the context is the first selected element, as the questions before the dialog need only the methods.
     */
    static @Nullable Located findMethods(@NotNull ModPlanRequest request) {
      ModPlanOptionValues values = request.optionValues();
      Project project = request.project();
      boolean isFunctional = values.get(FUNCTIONAL);
      PsiElement[] functionalElements = isFunctional ? findFunctionalElements(project, values) : PsiElement.EMPTY_ARRAY;
      if (isFunctional && functionalElements.length == 0) return null;
      PsiExpression expression = isFunctional ? null : findExpression(project, values.get(EXPRESSION));
      PsiLocalVariable localVariable = findElement(project, values.get(LOCAL_VARIABLE), PsiLocalVariable.class);
      String caret = values.get(CARET);
      if (!caret.isEmpty() && !isFunctional) {
        ElementToWorkOn.CaretTarget.Expressions target = findCaretTarget(project, caret);
        String chosenLocation = values.get(EXPRESSION);
        expression = target == null ? null : ContainerUtil.find(target.expressions(), candidate ->
          chosenLocation.isEmpty() || locationOf(candidate).equals(chosenLocation));
        if (expression == null) return null;
        PsiLocalVariable caretVariable = target.variable();
        localVariable = caretVariable != null && caretVariable.getInitializer() == expression ? caretVariable : null;
      }
      PsiElement context = isFunctional ? functionalElements[0] : expression != null ? expression : localVariable;
      PsiMethod containingMethod = context == null ? null : Util.getContainingMethod(context);
      if (containingMethod == null) return null;
      List<PsiMethod> enclosingMethods = CommonJavaRefactoringUtil.getEnclosingMethods(containingMethod);
      PsiMethod methodToSearchFor = findMethodToSearchFor(request, enclosingMethods);
      if (methodToSearchFor == null) return null;
      PsiMethod methodToReplaceIn = ContainerUtil.find(enclosingMethods, method ->
        method.equals(methodToSearchFor) || PsiSuperMethodUtil.isSuperMethod(method, methodToSearchFor));
      return methodToReplaceIn == null ? null : new Located(methodToReplaceIn, methodToSearchFor, expression, localVariable, context);
    }

    /**
     * @return the elements of the functional parameter, at {@link #findFunctionalLocation}, as {@link ExtractMethodHandler#getElements}
     * finds them in the selection; empty if there are none or they are gone. For {@code bc} of {@code System.out.println("abcd");} the
     * element is {@code "bc"}, a literal of its own in no file.
     */
    static PsiElement @NotNull [] findFunctionalElements(@NotNull Project project, @NotNull ModPlanOptionValues values) {
      String location = findFunctionalLocation(project, values);
      PsiFile file = findFile(project, location);
      return file == null ? PsiElement.EMPTY_ARRAY : ExtractMethodHandler.getElements(project, file, parseRange(location));
    }

    /**
     * @return the location of the statements or the expression of the functional parameter: {@link ModPlanIntroduceParameterOptions#EXPRESSION};
     * if it is empty, the first of {@link #collectFunctionalExpressions} of {@link ModPlanIntroduceParameterOptions#CARET}, as a run that
     * asks nothing takes the first answer of the chooser; empty if there is none
     */
    static @NotNull String findFunctionalLocation(@NotNull Project project, @NotNull ModPlanOptionValues values) {
      String location = values.get(EXPRESSION);
      if (!location.isEmpty()) return location;
      PsiExpression firstExpression = ContainerUtil.getFirstItem(collectFunctionalExpressions(project, values.get(CARET)));
      return firstExpression == null ? "" : locationOf(firstExpression);
    }

    /**
     * @return the expressions around {@code caret}, as the chooser of the handler of the functional parameter lists them; empty if the
     * caret is empty or gone
     */
    static @NotNull List<PsiExpression> collectFunctionalExpressions(@NotNull Project project, @NotNull String caret) {
      PsiFile file = findFile(project, caret);
      Document document = file == null ? null : file.getViewProvider().getDocument();
      if (document == null) return List.of();
      return CommonJavaRefactoringUtil.collectExpressions(file, document, parseRange(caret).getStartOffset(), true);
    }

    /**
     * @return the object of the interface of {@link ModPlanIntroduceParameterOptions#FUNCTIONAL_INTERFACE}, or of the only one that fits,
     * which wraps {@code elements}, see {@link IntroduceParameterHandler#createWrappedCodeBlock}; null if the elements cannot be extracted
     */
    private static @Nullable PsiExpression createFunctionalObject(@NotNull Project project, @NotNull ModPlanOptionValues values,
                                                                  PsiElement @NotNull [] elements) {
      try {
        ExtractMethodProcessor processor = prepareFunctionalParameter(project, values, elements);
        if (processor == null) return null;
        Collection<? extends PsiType> types =
          FunctionalInterfaceSuggester.suggestFunctionalInterfaces(processor.generateEmptyMethod("name", elements[0]));
        PsiType chosenType = ContainerUtil.find(types, type -> type.getCanonicalText().equals(values.get(FUNCTIONAL_INTERFACE)));
        PsiType type = chosenType != null ? chosenType : ContainerUtil.getFirstItem(types);
        return type == null ? null : IntroduceParameterHandler.createWrappedCodeBlock(project, type, processor, elements);
      }
      catch (PrepareFailedException | IncorrectOperationException e) {
        return null;
      }
    }

    /**
     * @return the expression of {@link ModPlanIntroduceParameterOptions#EXPRESSION}; for a range that is no expression of the file, the
     * expression in no file that the handler builds from that selection, such as {@code a + b} of {@code a + b + c}; null if there is none
     */
    private static @Nullable PsiExpression findExpression(@NotNull Project project, @NotNull String location) {
      PsiFile file = findFile(project, location);
      if (file == null) return null;
      TextRange range = parseRange(location);
      PsiExpression expression = PsiTreeUtil.findElementOfClassAtRange(file, range.getStartOffset(), range.getEndOffset(), PsiExpression.class);
      // The expression at the start of the range may be shorter: file of file + ":" + line
      if (expression != null && expression.getTextRange().equals(range)) return expression;
      ElementToWorkOn selected = ElementToWorkOn.findSelectedElement(file, range);
      PsiExpression selectedExpression = selected == null ? null : selected.getExpression();
      return selectedExpression != null && (selectedExpression.isPhysical() || isReplaceable(selectedExpression)) ? selectedExpression : null;
    }

    /** @return whether {@code expression}, which is in no file, has the data that tell the code it stands for, as {@link IntroduceVariableUtil#replace} reads them */
    static boolean isReplaceable(@NotNull PsiExpression expression) {
      PsiElement parent = expression.getUserData(ElementToWorkOn.PARENT);
      RangeMarker marker = expression.getUserData(ElementToWorkOn.TEXT_RANGE);
      return !expression.isPhysical() && parent != null && parent.isPhysical() && marker != null && marker.isValid() &&
             expression.getUserData(ElementToWorkOn.OUT_OF_CODE_BLOCK) == null;
    }

    /**
     * @return the method of {@link ModPlanIntroduceParameterOptions#ENCLOSING_METHOD}: one of {@code enclosingMethods} or a deepest super
     * method of one. If it is empty, the subject of the request, or the first of {@code enclosingMethods} for a request of
     * {@link ModPlanIntroduceParameterOptions#CARET} or of the functional parameter, whose subject may be inside the chosen expression; then
     * its deepest super method if it has one, as the checkbox of the popup of the handler starts checked. Null if the method is gone.
     */
    private static @Nullable PsiMethod findMethodToSearchFor(@NotNull ModPlanRequest request, @NotNull List<PsiMethod> enclosingMethods) {
      ModPlanOptionValues values = request.optionValues();
      String location = values.get(ENCLOSING_METHOD);
      if (!location.isEmpty()) {
        // A location does not find a super method of a library or of another language again, so it is compared with the candidates: any
        // deepest super method, as the legacy processor takes any, such as the Kotlin one of a class that implements a Java interface too.
        for (PsiMethod method : enclosingMethods) {
          if (locationOf(method).equals(location)) return method;
          for (PsiMethod superMethod : method.findDeepestSuperMethods()) {
            PsiFile file = superMethod.getContainingFile();
            if (file != null && file.getVirtualFile() != null && locationOf(superMethod).equals(location)) return superMethod;
          }
        }
        return null;
      }
      PsiMethod chosenMethod = !values.get(CARET).isEmpty() || values.get(FUNCTIONAL)
                               ? enclosingMethods.getFirst()
                               : request.subjects().getFirst().element() instanceof PsiMethod subject ? subject : null;
      if (chosenMethod == null) return null;
      PsiMethod superMethod = findDeepestSuperMethod(chosenMethod);
      return superMethod != null ? superMethod : chosenMethod;
    }

    /**
     * @return what {@code IntroduceTargetChooser} of the handler shows for {@code caret}, see
     * {@link ElementToWorkOn#findCaretTarget(PsiFile, int, java.util.function.Predicate)}, with the expression that it selects first moved
     * to the top; null if the caret is empty, gone or takes an element without a choice. For example, the caret before {@code 1} in
     * {@code System.out.println(a + 1);} gives {@code 1} and {@code a + 1}.
     */
    static @Nullable ElementToWorkOn.CaretTarget.Expressions findCaretTarget(@NotNull Project project, @NotNull String caret) {
      PsiFile file = findFile(project, caret);
      if (file == null ||
          !(ElementToWorkOn.findCaretTarget(file, parseRange(caret).getStartOffset(), _ -> true)
              instanceof ElementToWorkOn.CaretTarget.Expressions(List<PsiExpression> found, int preferredIndex, PsiLocalVariable variable))) {
        return null;
      }
      List<PsiExpression> expressions = new ArrayList<>(found);
      expressions.addFirst(expressions.remove(Math.max(preferredIndex, 0)));
      return new ElementToWorkOn.CaretTarget.Expressions(expressions, 0, variable);
    }

    static <T extends PsiElement> @Nullable T findElement(@NotNull Project project, @NotNull String location, @NotNull Class<T> aClass) {
      PsiFile psiFile = findFile(project, location);
      if (psiFile == null) return null;
      TextRange range = parseRange(location);
      return PsiTreeUtil.findElementOfClassAtRange(psiFile, range.getStartOffset(), range.getEndOffset(), aClass);
    }

    /** @return the file of {@code location}, {@code <url>:<offset>:<length>}; null if it is no location, the file is gone or the range is not in it */
    static @Nullable PsiFile findFile(@NotNull Project project, @NotNull String location) {
      int offsetSeparator = location.lastIndexOf(':', location.lastIndexOf(':') - 1);
      if (offsetSeparator < 0) return null;
      VirtualFile file = VirtualFileManager.getInstance().findFileByUrl(location.substring(0, offsetSeparator));
      PsiFile psiFile = file == null ? null : PsiManager.getInstance(project).findFile(file);
      try {
        return psiFile != null && parseRange(location).getEndOffset() <= psiFile.getTextLength() ? psiFile : null;
      }
      catch (NumberFormatException e) {
        return null;
      }
    }

    /** @return the range of {@code location}, whose file {@link #findFile} found */
    static @NotNull TextRange parseRange(@NotNull String location) {
      int lengthSeparator = location.lastIndexOf(':');
      int offsetSeparator = location.lastIndexOf(':', lengthSeparator - 1);
      return TextRange.from(Integer.parseInt(location.substring(offsetSeparator + 1, lengthSeparator)),
                            Integer.parseInt(location.substring(lengthSeparator + 1)));
    }
  }
}

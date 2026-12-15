// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection;

import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.codeInsight.ExceptionUtil;
import com.intellij.java.JavaBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.ModUpdateFileText;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaElementVisitor;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiCallExpression;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.controlFlow.AnalysisCanceledException;
import com.intellij.psi.controlFlow.ControlFlow;
import com.intellij.psi.controlFlow.ControlFlowFactory;
import com.intellij.psi.controlFlow.ControlFlowUtil;
import com.intellij.psi.controlFlow.LocalsOrMyInstanceFieldsControlFlowPolicy;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.util.PsiPrecedenceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.refactoring.IntroduceSite;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.RenameMode;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.ToVariableContext;
import com.intellij.refactoring.introduceVariable.JavaIntroduceVariableModCommandService.ToVariableContext.OccurrenceChoice;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.PsiReplacementUtil;
import com.siyeh.ig.psiutils.CommentTracker;
import com.siyeh.ig.psiutils.ExpectedTypeUtils;
import com.siyeh.ig.psiutils.ExpressionUtils;
import com.siyeh.ig.psiutils.TypeUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

public final class IOStreamConstructorInspection extends AbstractBaseJavaLocalInspectionTool {

  @Override
  public @NotNull PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder,
                                                 boolean isOnTheFly) {
    if (!PsiUtil.isLanguageLevel7OrHigher(holder.getFile())) return PsiElementVisitor.EMPTY_VISITOR;
    return new JavaElementVisitor() {
      @Override
      public void visitNewExpression(@NotNull PsiNewExpression newExpression) {
        super.visitNewExpression(newExpression);
        IOStreamConstructorModel constructorModel = IOStreamConstructorModel.create(newExpression);
        if (constructorModel == null) return;
        StreamType streamType = constructorModel.myStreamType;
        PsiType expectedType = ExpectedTypeUtils.findExpectedType(newExpression, false);
        if (expectedType == null) return;
        if (isFileNotFoundHandled(newExpression)) return;
        boolean canUseBaseType = TypeConversionUtil.isAssignable(expectedType, streamType.baseType(newExpression));
        if (!canUseBaseType) return;
        boolean isInfoLevel = PsiUtil.getLanguageLevel(holder.getFile()).isAtLeast(LanguageLevel.JDK_10);
        if (isInfoLevel && !isOnTheFly) return;
        ProblemHighlightType highlightType = isInfoLevel ? ProblemHighlightType.INFORMATION : ProblemHighlightType.WARNING;
        ReplaceWithNioCallFix fix = new ReplaceWithNioCallFix(streamType.myReplacement, isOnTheFly);
        holder.registerProblem(newExpression, JavaBundle.message(streamType.myErrorText), highlightType, fix);
      }
    };
  }

  private static boolean isFileNotFoundHandled(@NotNull PsiExpression context) {
    PsiClassType fileNotFoundType = TypeUtils.getType("java.io.FileNotFoundException", context);
    ExceptionUtil.HandlePlace place = ExceptionUtil.getHandlePlace(context, fileNotFoundType, null);
    ExceptionUtil.HandlePlace.TryCatch fileNotFoundCatch = ObjectUtils.tryCast(place, ExceptionUtil.HandlePlace.TryCatch.class);
    if (fileNotFoundCatch == null) return false;
    PsiParameter catchParameter = fileNotFoundCatch.getParameter();
    if (catchParameter == null) return false;
    PsiClassType ioException = TypeUtils.getType("java.io.IOException", context);
    return !TypeConversionUtil.isAssignable(catchParameter.getType(), ioException);
  }

  private static @Nullable PsiExpression getOnlyArgument(@NotNull PsiCallExpression expression) {
    PsiExpressionList argumentList = expression.getArgumentList();
    if (argumentList == null) return null;
    PsiExpression[] arguments = argumentList.getExpressions();
    if (arguments.length != 1) return null;
    return PsiUtil.skipParenthesizedExprDown(arguments[0]);
  }

  private enum StreamType {
    INPUT_STREAM(CommonClassNames.JAVA_IO_FILE_INPUT_STREAM,
                 "java.io.InputStream", "inspection.input.stream.constructor.message",
                 "Files.newInputStream"),
    OUTPUT_STREAM(CommonClassNames.JAVA_IO_FILE_OUTPUT_STREAM,
                  "java.io.OutputStream", "inspection.output.stream.constructor.message",
                  "Files.newOutputStream");

    private final String myTypeText;
    private final String myBaseTypeText;
    private final String myErrorText;
    private final String myReplacement;

    StreamType(String typeText, String baseTypeText, String errorText, String replacement) {
      myTypeText = typeText;
      myBaseTypeText = baseTypeText;
      myErrorText = errorText;
      myReplacement = replacement;
    }

    public @NotNull PsiType baseType(@NotNull PsiElement context) {
      PsiElementFactory factory = PsiElementFactory.getInstance(context.getProject());
      return factory.createTypeFromText(myBaseTypeText, context);
    }
  }

  private interface ArgumentModel {

    String createReplacement();

    PsiExpression getExpression();

    private static @Nullable ArgumentModel create(@NotNull PsiExpression argument) {
      PsiType argType = argument.getType();
      if (argType == null) return null;
      if (argType.equalsToText(CommonClassNames.JAVA_LANG_STRING)) {
        return new StringExpr(argument);
      }
      if (argType.equalsToText(CommonClassNames.JAVA_IO_FILE)) {
        return new FileExpr(argument);
      }
      return null;
    }

    class FileExpr implements ArgumentModel {

      private final PsiExpression myFileExpr;

      private FileExpr(@NotNull PsiExpression fileExpr) {
        myFileExpr = fileExpr;
      }

      @Override
      public String createReplacement() {
        boolean needsParenthesis = PsiPrecedenceUtil.getPrecedence(myFileExpr) > PsiPrecedenceUtil.METHOD_CALL_PRECEDENCE;
        if (needsParenthesis) return "(" + myFileExpr.getText() + ").toPath()";
        return myFileExpr.getText() + ".toPath()";
      }

      @Override
      public PsiExpression getExpression() {
        return myFileExpr;
      }
    }

    class StringExpr implements ArgumentModel {
      private final PsiExpression myStringExpr;

      private StringExpr(@NotNull PsiExpression stringExpr) {
        myStringExpr = stringExpr;
      }

      @Override
      public String createReplacement() {
        return PsiUtil.getLanguageLevel(myStringExpr).isAtLeast(LanguageLevel.JDK_11)
               ? "java.nio.file.Path.of(" + myStringExpr.getText() + ")"
               : "java.nio.file.Paths.get(" + myStringExpr.getText() + ")";
      }

      @Override
      public PsiExpression getExpression() {
        return myStringExpr;
      }
    }
  }

  private static class IOStreamConstructorModel {

    private final StreamType myStreamType;
    private final ArgumentModel myArgument;

    private IOStreamConstructorModel(@NotNull StreamType type, @NotNull ArgumentModel argument) {
      myStreamType = type;
      myArgument = argument;
    }

    private static @Nullable IOStreamConstructorModel create(@NotNull PsiNewExpression expression) {
      PsiType expressionType = expression.getType();
      if (expressionType == null) return null;
      StreamType streamType = ContainerUtil.find(StreamType.values(), t -> expressionType.equalsToText(t.myTypeText));
      if (streamType == null) return null;
      PsiExpression argument = getOnlyArgument(expression);
      if (argument == null) return null;
      ArgumentModel argModel = ArgumentModel.create(argument);
      if (argModel == null) return null;
      return new IOStreamConstructorModel(streamType, argModel);
    }
  }

  private static class ReplaceWithNioCallFix extends ModCommandQuickFix {

    private final String myReplacement;
    private final boolean myIsOnTheFly;

    private ReplaceWithNioCallFix(String replacement, boolean isOnTheFly) {
      myReplacement = replacement;
      myIsOnTheFly = isOnTheFly;
    }

    @Override
    public @NotNull String getFamilyName() {
      return CommonQuickFixBundle.message("fix.replace.with.x", myReplacement + "()");
    }

    @Override
    public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
      PsiElement element = descriptor.getStartElement();
      ModCommand replaceCommand = ModCommand.psiUpdate(element, e -> replaceWithNioCall(e));
      JavaIntroduceVariableModCommandService service = JavaIntroduceVariableModCommandService.getInstance();
      if (!myIsOnTheFly || service == null) return replaceCommand;
      // the variable is introduced for an expression that exists only after the replacement, so its occurrences are found in a copy
      // formatted as ModCommand.psiUpdate formats its copy, so that the texts match when imports are added or comments moved
      PsiFile analysisCopy = (PsiFile)element.getContainingFile().copy();
      PostprocessReformattingAspect formattingAspect = PostprocessReformattingAspect.getInstance(project);
      Ref<PsiMethodCallExpression> conversionRef = new Ref<>();
      formattingAspect.forcePostprocessFormatInside(analysisCopy, () -> conversionRef.set(formattingAspect.postponeFormattingInside(
        () -> replaceWithNioCall(PsiTreeUtil.findSameElementInCopy(element, analysisCopy)))));
      PsiMethodCallExpression toPathConversion = conversionRef.get();
      if (toPathConversion == null || !toPathConversion.isValid() ||
          !(service.getContext(toPathConversion) instanceof ToVariableContext.Available analysis)) {
        return replaceCommand;
      }
      PsiMethodCallExpression filesCall = PsiTreeUtil.getParentOfType(toPathConversion, PsiMethodCallExpression.class);
      if (filesCall == null) return replaceCommand;
      if (!(replaceCommand instanceof ModUpdateFileText replacement) || !replacement.newText().equals(analysisCopy.getText())) {
        return replaceCommand;
      }
      return service.introduceVariableCommand(ActionContext.from(descriptor), new NioCallSite(SmartPointerManager.createPointer(element)),
                                              withPhysicalRanges(analysis, replacement.updatedRanges(), element.getTextRange(),
                                                                 filesCall.getTextRange()),
                                              getFamilyName(), RenameMode.INLINE);
    }

    /**
     * {@code analysis} of the copy where the call is replaced, with the ranges of its occurrences moved to the physical file: the
     * occurrence the replacement creates is shown as the call it replaces, the others are moved back over the {@code fragments}
     * the replacement changed (the added imports, the comments moved in front of the statement, the replacement itself).
     *
     * @param fragments        the fragments of the copy text changed by the replacement, in ascending order
     * @param replacedRange    the range of the replaced call in the physical file
     * @param replacementRange the range of the {@code Files} call that replaces it in the copy
     */
    private static @NotNull ToVariableContext.Available withPhysicalRanges(@NotNull ToVariableContext.Available analysis,
                                                                           @NotNull List<ModUpdateFileText.Fragment> fragments,
                                                                           @NotNull TextRange replacedRange,
                                                                           @NotNull TextRange replacementRange) {
      List<OccurrenceChoice> choices = ContainerUtil.map(analysis.choices(), choice -> new OccurrenceChoice(
        choice.index(), choice.description(), ContainerUtil.map(choice.occurrences(), range -> {
          if (replacementRange.contains(range)) return replacedRange;
          return new TextRange(toPhysicalOffset(fragments, range.getStartOffset()), toPhysicalOffset(fragments, range.getEndOffset()));
        })));
      return new ToVariableContext.Available(analysis.chooserTitle(), choices);
    }

    private static int toPhysicalOffset(@NotNull List<ModUpdateFileText.Fragment> fragments, int offset) {
      for (ModUpdateFileText.Fragment fragment : fragments.reversed()) {
        if (offset >= fragment.offset() + fragment.newLength()) {
          offset += fragment.oldLength() - fragment.newLength();
        }
        else if (offset > fragment.offset()) {
          offset = fragment.offset();
        }
      }
      return offset;
    }

    /**
     * Replaces {@code element}, a stream constructor call, with the {@code Files} call.
     *
     * @return the path conversion argument of the new call to introduce a variable for, {@code null} if none is needed
     */
    private static @Nullable PsiMethodCallExpression replaceWithNioCall(@NotNull PsiElement element) {
      PsiNewExpression newExpression = ObjectUtils.tryCast(element, PsiNewExpression.class);
      if (newExpression == null) return null;
      IOStreamConstructorModel constructorModel = IOStreamConstructorModel.create(newExpression);
      if (constructorModel == null) return null;
      PsiMethod containingMethod = PsiTreeUtil.getParentOfType(newExpression, PsiMethod.class);
      if (containingMethod == null) return null;
      boolean isEffectivelyFinal = isEffectivelyFinal(newExpression, constructorModel.myArgument.getExpression());
      String filesCallText = "java.nio.file." + constructorModel.myStreamType.myReplacement +
                             "(" + constructorModel.myArgument.createReplacement() + ")";
      PsiElement result = PsiReplacementUtil.replaceExpressionAndShorten(newExpression, filesCallText, new CommentTracker());
      if (!isEffectivelyFinal) return null;
      PsiMethodCallExpression filesMethodCall = ObjectUtils.tryCast(result, PsiMethodCallExpression.class);
      if (filesMethodCall == null) return null;
      PsiMethodCallExpression toPathConversion = ObjectUtils.tryCast(getOnlyArgument(filesMethodCall), PsiMethodCallExpression.class);
      if (toPathConversion == null) return null;
      PsiExpression[] occurrences = CodeInsightUtil.findExpressionOccurrences(containingMethod, toPathConversion);
      if (occurrences.length < 2) return null;
      // maybe we can reuse already created file.toPath() / Path.of(...) variable
      List<PsiVariable> pathVars = Arrays.stream(occurrences).map(o -> findVariableAssignedTo(o))
        .filter(var -> var != null && ControlFlowUtil.isEffectivelyFinal(var, toPathConversion))
        .toList();
      if (!pathVars.isEmpty()) {
        PsiCodeBlock body = containingMethod.getBody();
        if (body == null) return null;
        ControlFlow flow = createControlFlow(body);
        if (flow == null) return null;
        int conversionOffset = flow.getStartOffset(toPathConversion);
        if (conversionOffset == -1) return null;
        Collection<PsiVariable> writtenVariables = ControlFlowUtil.getWrittenVariables(flow, 0, conversionOffset, true);
        PsiVariable pathVar = ContainerUtil.find(pathVars, var -> writtenVariables.contains(var));
        if (pathVar != null) {
          String varName = pathVar.getName();
          if (varName == null) return null;
          PsiReplacementUtil.replaceExpressionAndShorten(toPathConversion, varName, new CommentTracker());
          return null;
        }
      }
      return toPathConversion;
    }

    private static @Nullable PsiVariable findVariableAssignedTo(@NotNull PsiExpression occurrence) {
      PsiElement parent = PsiUtil.skipParenthesizedExprUp(occurrence);
      PsiElement context = PsiTreeUtil.getParentOfType(parent, PsiVariable.class, PsiAssignmentExpression.class);
      PsiVariable variable = ObjectUtils.tryCast(context, PsiVariable.class);
      if (variable != null) {
        if (variable.getInitializer() != parent) return null;
        return variable;
      }
      if (context == null) return null;
      PsiAssignmentExpression assignment = (PsiAssignmentExpression)context;
      if (assignment.getRExpression() != parent) return null;
      PsiReferenceExpression ref = ObjectUtils.tryCast(assignment.getLExpression(), PsiReferenceExpression.class);
      if (ref == null) return null;
      PsiVariable target = ObjectUtils.tryCast(ref.resolve(), PsiVariable.class);
      if (!PsiUtil.isJvmLocalVariable(target)) return null;
      return target;
    }

    private static boolean isEffectivelyFinal(PsiElement context, PsiExpression expression) {
      return ExpressionUtils.nonStructuralChildren(expression).allMatch(c -> isEffectivelyFinal(context, expression, c));
    }

    private static boolean isEffectivelyFinal(PsiElement context, PsiExpression parent, PsiExpression child) {
      if (child != parent) return isEffectivelyFinal(context, child);
      if (child instanceof PsiLiteralExpression) return true;
      if (!(child instanceof PsiReferenceExpression)) return false;
      PsiVariable target = ObjectUtils.tryCast(((PsiReferenceExpression)child).resolve(), PsiVariable.class);
      if (!PsiUtil.isJvmLocalVariable(target)) return false;
      return ControlFlowUtil.isEffectivelyFinal(target, context);
    }

    private static @Nullable ControlFlow createControlFlow(@NotNull PsiCodeBlock block) {
      try {
        LocalsOrMyInstanceFieldsControlFlowPolicy flowPolicy = LocalsOrMyInstanceFieldsControlFlowPolicy.getInstance();
        return ControlFlowFactory.getInstance(block.getProject()).getControlFlow(block, flowPolicy);
      }
      catch (AnalysisCanceledException ignored) {
        return null;
      }
    }

    /**
     * Makes the replacement in the copy being updated, then finds there the path conversion that {@link #replaceWithNioCall} returned.
     *
     * @param newExpression the stream constructor call to replace
     */
    private record NioCallSite(@NotNull SmartPsiElementPointer<PsiElement> newExpression) implements IntroduceSite {
      private static final Object TO_PATH_CONVERSION = new Object();

      @Override
      public @Nullable PsiExpression locate(@NotNull ModPsiUpdater updater) {
        PsiElement toPathConversion = PsiTreeUtil.releaseMark(updater.getPsiFile(), TO_PATH_CONVERSION);
        if (toPathConversion == null) return null;
        ElementToWorkOn.REPLACE_NON_PHYSICAL.set(toPathConversion, true);
        return (PsiExpression)toPathConversion;
      }

      @Override
      public @NotNull ModCommand psiUpdate(@NotNull ActionContext context, @NotNull Consumer<@NotNull ModPsiUpdater> action) {
        return ModCommand.psiUpdate(context, updater -> {
          PsiElement element = newExpression.getElement();
          if (element == null) return;
          PsiMethodCallExpression toPathConversion = replaceWithNioCall(updater.getWritable(element));
          if (toPathConversion == null) return;
          PsiTreeUtil.mark(toPathConversion, TO_PATH_CONVERSION);
          action.accept(updater);
        });
      }
    }
  }
}

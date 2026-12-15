// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint.api.impls;

import com.intellij.codeInsight.AnnotationTargetUtil;
import com.intellij.codeInsight.AnnotationUtil;
import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.completion.CompletionMemory;
import com.intellij.codeInsight.completion.JavaMethodCallElement;
import com.intellij.codeInsight.daemon.impl.ParameterHintsPresentationManager;
import com.intellij.codeInsight.hint.ParameterInfoControllerBase;
import com.intellij.codeInsight.hint.api.JavaParameterInfo;
import com.intellij.codeInsight.hint.api.JavaParameterPresentation;
import com.intellij.codeInsight.hint.api.JavaSignaturePresentation;
import com.intellij.codeInsight.hint.api.ReadOnlyJavaParameterInfoHandler;
import com.intellij.codeInsight.hint.api.ReadOnlyJavaParameterUpdateInfoContext;
import com.intellij.codeInsight.hints.ParameterHintsPass;
import com.intellij.codeInsight.javadoc.JavaDocInfoGenerator;
import com.intellij.codeInsight.javadoc.JavaDocInfoGeneratorFactory;
import com.intellij.codeInsight.javadoc.JavaDocInfoMarkdownPrinter;
import com.intellij.ide.highlighter.JavaHighlightingColors;
import com.intellij.injected.editor.EditorWindow;
import com.intellij.lang.documentation.QuickDocHighlightingHelper;
import com.intellij.lang.parameterInfo.CreateParameterInfoContext;
import com.intellij.lang.parameterInfo.DeleteParameterInfoContext;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax.ParameterInfoHandlerWithColoredSyntaxData;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithTabActionSupport;
import com.intellij.lang.parameterInfo.ParameterInfoUIContext;
import com.intellij.lang.parameterInfo.ParameterInfoUtils;
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiCall;
import com.intellij.psi.PsiCallExpression;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiEllipsisType;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFunctionalExpression;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParenthesizedExpression;
import com.intellij.psi.PsiQualifiedReference;
import com.intellij.psi.PsiResolveHelper;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.PsiImplUtil;
import com.intellij.psi.impl.source.resolve.CompletionParameterTypeInferencePolicy;
import com.intellij.psi.impl.source.resolve.DefaultParameterTypeInferencePolicy;
import com.intellij.psi.impl.source.resolve.graphInference.PsiPolyExpressionUtil;
import com.intellij.psi.infos.CandidateInfo;
import com.intellij.psi.infos.MethodCandidateInfo;
import com.intellij.psi.scope.MethodProcessorSetupFailedException;
import com.intellij.psi.scope.PsiConflictResolver;
import com.intellij.psi.scope.processor.MethodCandidatesProcessor;
import com.intellij.psi.scope.processor.MethodResolverProcessor;
import com.intellij.psi.scope.util.PsiScopesUtil;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.util.DocumentUtil;
import com.intellij.util.Range;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * @author Maxim.Mossienko
 */
public final class MethodParameterInfoHandler
  extends ParameterInfoHandlerWithColoredSyntax<PsiExpressionList, MethodParameterInfoHandler.MethodSignaturePresentation>
  implements ParameterInfoHandlerWithTabActionSupport<PsiExpressionList, ParameterInfoHandlerWithColoredSyntaxData, PsiExpression>,
             ReadOnlyJavaParameterInfoHandler,
             DumbAware {
  private static final Set<Class<?>> ourArgumentListAllowedParentClassesSet = ContainerUtil.newHashSet(
    PsiMethodCallExpression.class, PsiNewExpression.class, PsiAnonymousClass.class, PsiEnumConstant.class);
  private static final Set<Class<?>> ourStopSearch = Collections.singleton(PsiMethod.class);
  private static final String WHITESPACE_OR_LINE_BREAKS = " \t\n";
  private static final Key<Inlay<?>> CURRENT_HINT = Key.create("current.hint");
  private static final Key<List<Inlay<?>>> HIGHLIGHTED_HINTS = Key.create("highlighted.hints");
  private static final Set<String> NON_DOCUMENTED_JETBRAINS_ANNOTATIONS = Set.of(
    "org.jetbrains.annotations.Debug.Renderer",
    "org.intellij.lang.annotations.Flow",
    "org.intellij.lang.annotations.Subst",
    "org.jetbrains.annotations.Async.Schedule",
    "org.jetbrains.annotations.Async.Execute"
  );

  @Override
  protected @NotNull String getParameterListSeparator() {
    return ",";
  }

  @Override
  protected @Nullable PsiExpressionList findParameterOwner(@NotNull PsiFile file, int offset) {
    return findArgumentList(file, offset, -1, true);
  }

  @Override
  protected @Nullable PsiExpressionList findParameterOwner(@NotNull CreateParameterInfoContext context) {
    return findArgumentList(context.getFile(), context.getOffset(), context.getParameterListStart(), true);
  }

  @Override
  protected @NotNull List<MethodSignaturePresentation> buildSignaturePresentations(@NotNull PsiExpressionList argumentList) {
    return getMethodsWithPresentation(argumentList, JavaDocFormat.HTML);
  }

  /// The presentations depend on the arguments only through the inferred substitutor, and they need the JavaDoc of each parameter.
  @Override
  protected boolean getRebuildSignaturesOnFileChange() {
    return false;
  }

  private PsiExpressionList findArgumentList(final PsiFile file, int offset, int parameterStart, boolean allowOuter) {
    PsiExpressionList argumentList = ParameterInfoUtils.findArgumentList(file, offset, parameterStart, this, allowOuter);
    if (argumentList == null && allowOuter) {
      PsiCall call = ParameterInfoUtils.findParentOfTypeWithStopElements(file, offset, PsiCallExpression.class, PsiMethod.class);
      if (call != null) {
        argumentList = call.getArgumentList();
        if (argumentList != null && !argumentList.getTextRange().containsOffset(offset)) {
          if (PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiParenthesizedExpression.class, false, PsiCall.class) != null) {
            return null;
          }
        }
      }
    }
    return argumentList;
  }

  @Override
  public @Nullable JavaParameterInfo getParameterInfo(@NotNull PsiFile file, int offset) {
    PsiExpressionList expressionList = findArgumentList(file, offset, -1, true);
    if (expressionList == null) return null;
    List<MethodSignaturePresentation> signatures = getMethodsWithPresentation(expressionList, JavaDocFormat.MARKDOWN);
    if (signatures.isEmpty()) return null;

    SignaturesState state = computeSignaturesState(signatures, expressionList, new ReadOnlyJavaParameterUpdateInfoContext(file, null, offset));
    Integer currentParameterIndex = state.getCurrentParameter() == -1 ? null : state.getCurrentParameter();
    return new JavaParameterInfo(
      ContainerUtil.map(
        signatures, signature -> {
          UIPresentation presentation = getUIPresentation(
            signature.methodPresentation(),
            state.getCurrentParameter(),
            true, false, true
          );
          return new JavaSignaturePresentation(presentation.text(), presentation.parameterList(), presentation.activeParameterIndex());
        }
      ),
      state.getHighlightedSignature() == -1 ? null : state.getHighlightedSignature(),
      currentParameterIndex
    );
  }

  private static @NotNull List<MethodSignaturePresentation> getMethodsWithPresentation(@NotNull PsiExpressionList argumentList,
                                                                                       @NotNull JavaDocFormat javaDocFormat) {
    CandidateInfo[] candidates = getMethods(argumentList);
    if (candidates.length == 0) {
      return List.of();
    }
    PsiMethod method = argumentList.getParent() instanceof PsiCall call ? call.resolveMethod() : null;
    boolean overloaded = candidates.length > 1;
    return ContainerUtil.map(candidates, c -> new MethodSignaturePresentation(c, MethodPresentation.from(
      (PsiMethod)c.getElement(),
      getCandidateInfoSubstitutor(c, method != null && c.getElement() == method),
      javaDocFormat
    ), overloaded));
  }

  @Override
  protected void beforeShowParameterInfo(@NotNull PsiExpressionList element, @NotNull CreateParameterInfoContext context) {
    int offset = element.getTextRange().getStartOffset();
    if (CodeInsightSettings.getInstance().SHOW_PARAMETER_NAME_HINTS_ON_COMPLETION) {
      ParameterInfoControllerBase controller = ParameterInfoControllerBase.findControllerAtOffset(context.getEditor(), offset);
      PsiElement parent = element.getParent();
      if (parent instanceof PsiCall && controller != null && controller.isHintShown(false)) {
        Object highlighted = controller.getHighlighted();
        Object[] objects = controller.getObjects();
        if (objects != null && objects.length > 0 && (highlighted != null || objects.length == 1)) {
          PsiCall methodCall = (PsiCall)parent;
          JavaMethodCallElement.setCompletionModeIfNotSet(methodCall, controller);
          PsiMethod targetMethod = getMethodFromCandidate(highlighted == null ? objects[0] : highlighted);
          CompletionMemory.registerChosenMethod(targetMethod, methodCall);
          controller.setPreservedOnHintHidden(true);
          ParameterHintsPass.asyncUpdate(methodCall, context.getEditor());
        }
      }
    }
  }

  @Override
  protected @Nullable PsiExpressionList findParameterOwner(@NotNull UpdateParameterInfoContext context) {
    if (context.isPreservedOnHintHidden() && isOutsideOfCompletedInvocation(context)) {
      context.setPreservedOnHintHidden(false);
      return null;
    }
    PsiExpressionList expressionList = findArgumentList(context.getFile(), context.getOffset(), context.getParameterListStart(),
                                                        !context.isSingleParameterInfo());
    if (expressionList != null) {
      Object[] candidates = context.getObjectsToView();
      if (candidates != null && candidates.length != 0) {
        Object highlighted = context.getHighlightedParameter();
        PsiMethod method = highlighted instanceof PsiMethod highlightedMethod &&
                           ContainerUtil.exists(candidates, c -> getMethodFromCandidate(c).equals(highlightedMethod))
                           ? highlightedMethod
                           : tryGetMethodFromCandidate(highlighted != null ? highlighted : candidates[0]);
        if (method == null) method = getMethodFromCandidate(candidates[0]);
        PsiElement parent = expressionList.getParent();

        String originalMethodName = method.getName();
        PsiQualifiedReference currentMethodReference = null;
        if (parent instanceof PsiMethodCallExpression call && !method.isConstructor()) {
          currentMethodReference = call.getMethodExpression();
        }
        else if (parent instanceof PsiNewExpression newExpression) {
          currentMethodReference = newExpression.getClassReference();
        }
        else if (parent instanceof PsiAnonymousClass anonymousClass) {
          currentMethodReference = anonymousClass.getBaseClassReference();
        }
        if (currentMethodReference == null || originalMethodName.equals(currentMethodReference.getReferenceName())) {
          return expressionList;
        }
      }
    }
    return null;
  }

  @Override
  public void processFoundElementForUpdatingParameterInfo(@Nullable PsiExpressionList expressionList, @NotNull UpdateParameterInfoContext context) {
    if (expressionList != null) {
      Object[] candidates = context.getObjectsToView();
      if (candidates != null && candidates.length != 0) {
        PsiElement parent = expressionList.getParent();

        int currentNumberOfParameters = expressionList.getExpressionCount();
        PsiDocumentManager psiDocumentManager = PsiDocumentManager.getInstance(context.getProject());
        Document document = psiDocumentManager.getCachedDocument(context.getFile());
        if (parent instanceof PsiCallExpression call && JavaMethodCallElement.isCompletionMode(call)) {
          PsiMethod chosenMethod = CompletionMemory.getChosenMethod(call);
          if ((context.getHighlightedParameter() != null || candidates.length == 1) && chosenMethod != null &&
              document != null && psiDocumentManager.isCommitted(document) &&
              isIncompatibleParameterCount(chosenMethod, currentNumberOfParameters)) {
            JavaMethodCallElement.setCompletionMode(call, false);
            // make sure the statement above takes effect
            asyncHighlightHints(context.getEditor(), null, -1, context.getCustomContext());
          }
          else {
            int index = ParameterInfoUtils.getCurrentParameterIndex(expressionList.getNode(),
                                                                    context.getOffset(), JavaTokenType.COMMA);
            TextRange textRange = expressionList.getTextRange();
            if (context.getOffset() <= textRange.getStartOffset() || context.getOffset() >= textRange.getEndOffset()) index = -1;
            asyncHighlightHints(context.getEditor(), expressionList, context.isInnermostContext() ? index : -1,
                                context.getCustomContext());
          }
        }
      }
    }
    else {
      asyncHighlightHints(context.getEditor(), null, -1, context.getCustomContext());
    }
  }

  private static boolean isOutsideOfCompletedInvocation(UpdateParameterInfoContext context) {
    PsiElement owner = context.getParameterOwner();
    if (owner != null && owner.isValid()) {
      TextRange ownerTextRange = getRelatedRange(owner, context.getEditor());
      int caretOffset = context.getOffset();
      if (ownerTextRange != null) {
        if (caretOffset >= ownerTextRange.getStartOffset() && caretOffset <= ownerTextRange.getEndOffset()) {
          return false;
        }
        else {
          for (PsiElement element = owner.getFirstChild(); element != null; element = element.getNextSibling()) {
            if (element instanceof PsiErrorElement) return false;
          }
          PsiElement parent = owner.getParent();
          if (owner instanceof PsiExpressionList && parent instanceof PsiCall) {
            PsiMethod chosenMethod = CompletionMemory.getChosenMethod((PsiCall)parent);
            if (chosenMethod != null) {
              int parametersCount = chosenMethod.getParameterList().getParametersCount();
              boolean varArgs = chosenMethod.isVarArgs();
              int requiredParameters = varArgs ? parametersCount - 1 : parametersCount;
              int actualParameters = ((PsiExpressionList)owner).getExpressionCount();
              if (actualParameters < requiredParameters && ((PsiCall)parent).resolveMethod() == null) return false;
              }
            }
          }
        }
      }
    return true;
  }

  private static TextRange getRelatedRange(PsiElement owner, Editor editor) {
    TextRange range = owner.getTextRange();
    if (range == null) return null;
    Document document = editor.getDocument();
    if (!Registry.is("editor.keep.completion.hints.longer")) return range;
    return new TextRange(DocumentUtil.getLineStartOffset(range.getStartOffset(), document),
                         DocumentUtil.getLineEndOffset(range.getEndOffset(), document));
  }

  private static boolean isIncompatibleParameterCount(@NotNull PsiMethod method, int numberOfParameters) {
    int originalNumberOfParameters = method.getParameterList().getParametersCount();
    return !PsiImplUtil.isVarArgs(method) && numberOfParameters > originalNumberOfParameters;
  }

  @Override
  protected @NotNull SignaturesState computeSignaturesState(@NotNull List<? extends MethodSignaturePresentation> signatures,
                                                            @NotNull PsiExpressionList argumentList,
                                                            @NotNull UpdateParameterInfoContext context) {
    return DumbService.getInstance(argumentList.getProject()).computeWithAlternativeResolveEnabled(
      () -> doComputeSignaturesState(signatures, argumentList, context));
  }

  private static @NotNull SignaturesState doComputeSignaturesState(@NotNull List<? extends MethodSignaturePresentation> signatures,
                                                                   @NotNull PsiExpressionList o,
                                                                   @NotNull UpdateParameterInfoContext context) {
    int offset = context.getOffset();
    TextRange elRange = o.getTextRange();
    int index = offset <= elRange.getStartOffset() || offset >= elRange.getEndOffset()
                ? -1 : ParameterInfoUtils.getCurrentParameterIndex(o.getNode(), offset, JavaTokenType.COMMA);

    PsiExpression[] args = o.getExpressions();
    PsiCall call = getCall(o);
    PsiElement realResolve = call != null ? call.resolveMethod() : null;

    PsiMethod chosenMethod = CompletionMemory.getChosenMethod(call);
    int chosenInfo = -1;
    int completeMatch = -1;
    List<SignatureState> states = new ArrayList<>(signatures.size());

    for (int i = 0; i < signatures.size(); i++) {
      MethodSignaturePresentation signature = signatures.get(i);
      CandidateInfo candidate = signature.candidateInfo();
      PsiMethod method = signature.getMethod();
      if (!method.isValid() ||
          candidate instanceof MethodCandidateInfo methodCandidateInfo && !methodCandidateInfo.getSiteSubstitutor().isValid()) {
        states.add(new SignatureState(-1, Set.of(), false));
        continue;
      }
      PsiSubstitutor substitutor = getCandidateInfoSubstitutor(candidate, method == realResolve);
      assert substitutor != null;

      if (!method.isValid() || !substitutor.isValid()) {
          // this may sometimes happen e,g, when editing method call in field initializer candidates in the same file get invalidated
        states.add(new SignatureState(-1, Set.of(), false));
        continue;
      }

      PsiParameter[] parms = method.getParameterList().getParameters();
      boolean enabled = true;
      if (parms.length <= index) {
        if (parms.length > 0) {
          if (method.isVarArgs()) {
            for (int j = 0; j < parms.length - 1; j++) {
              PsiType parmType = substitutor.substitute(parms[j].getType());
              PsiType argType = args[j].getType();
              if (argType != null && !parmType.isAssignableFrom(argType)) {
                enabled = false;
                break;
              }
            }

            if (enabled) {
              PsiArrayType lastParmType = (PsiArrayType)substitutor.substitute(parms[parms.length - 1].getType());
              PsiType componentType = lastParmType.getComponentType();

              if (parms.length == args.length) {
                PsiType lastArgType = args[args.length - 1].getType();
                if (lastArgType != null && !lastParmType.isAssignableFrom(lastArgType) &&
                    !componentType.isAssignableFrom(lastArgType)) {
                  enabled = false;
                }
              }
              else {
                for (int j = parms.length; j <= index && j < args.length; j++) {
                  PsiExpression arg = args[j];
                  PsiType argType = arg.getType();
                  if (argType != null && !componentType.isAssignableFrom(argType)) {
                    enabled = false;
                    break;
                  }
                }
              }
            }
          }
          else {
            enabled = false;
          }
        }
        else {
          enabled = index == 0;
        }
      }
      else {
        enabled = isAssignableParametersBeforeGivenIndex(parms, args, index, substitutor);
      }

      Set<ParameterHtmlPresentation> mismatchedParameters = new HashSet<>();
      for (int parmIndex : getMismatchedParameterIndices(method, parms, args, substitutor)) {
        mismatchedParameters.add(signature.getParameters().get(parmIndex));
      }
      states.add(new SignatureState(getActiveParameterIndex(signature.methodPresentation(), index), mismatchedParameters, enabled));

      if (signatures.size() > 1 && enabled) {
        if (PsiManager.getInstance(context.getProject()).areElementsEquivalent(chosenMethod, method)) {
          chosenInfo = i;
        }

        if (realResolve == method) {
          if (parms.length == args.length && isAssignableParametersBeforeGivenIndex(parms, args, args.length, substitutor) ||
              method.isVarArgs() && parms.length - 1 <= args.length &&
              isAssignableParametersBeforeGivenIndex(parms, args, Math.min(parms.length, args.length), substitutor)) {
            completeMatch = i;
          }
        }
      }
    }

    int parameterToHighlight = chosenInfo;
    if (completeMatch != -1 &&
        (chosenInfo == -1 || (args.length > 0 && !(context.isPreservedOnHintHidden() &&
                                                   signatures.get(completeMatch).methodPresentation().parameters().size() <
                                                   signatures.get(chosenInfo).methodPresentation().parameters().size())))) {
      parameterToHighlight = completeMatch;
    }

    int currentParameter = index;
    int highlightedCandidate = signatures.size() == 1 ? 0 : parameterToHighlight;
    if (highlightedCandidate != -1) {
      PsiMethod method = signatures.get(highlightedCandidate).getMethod();
      if (!method.isVarArgs() && index > 0 && index >= method.getParameterList().getParametersCount()) {
        currentParameter = -1;
      }
    }
    return new SignaturesState(states, parameterToHighlight, currentParameter);
  }

  private static void asyncHighlightHints(@NotNull Editor editor,
                                          @Nullable PsiExpressionList expressionList,
                                          int currentHintIndex,
                                          @NotNull UserDataHolder context) {

    if (editor.isDisposed() || editor instanceof EditorWindow) return;
    ParameterHintsPresentationManager presentationManager = ParameterHintsPresentationManager.getInstance();
    Promise<HighlightedInlays> inlaysPromise = Promises.resolvedPromise(new HighlightedInlays(null, null));
    if (expressionList != null && expressionList.isValid()) {
      int expressionCount = expressionList.getExpressionCount();
      if (currentHintIndex == 0 || currentHintIndex > 0 && currentHintIndex < expressionCount) {
        SmartPsiElementPointer<PsiExpressionList> exprListPtr = SmartPointerManager.getInstance(expressionList.getProject())
          .createSmartPsiElementPointer(expressionList);
        inlaysPromise = ParameterHintsPass.asyncUpdate(expressionList.getParent(), editor)
          .then(_ -> collectInlaysToHighlight(editor, currentHintIndex, presentationManager, expressionCount, exprListPtr));
      }
    }
    inlaysPromise.onSuccess(inlays -> {
      List<Inlay<?>> highlightedHints = inlays.highlightedHints;
      Inlay<?> currentHint = inlays.currentHint;
      if (currentHint == context.getUserData(CURRENT_HINT) &&
          Objects.equals(highlightedHints, context.getUserData(HIGHLIGHTED_HINTS))) {
        return;
      }
      resetHints(context);
      if (currentHint != null) {
        presentationManager.setCurrent(currentHint, true);
        context.putUserData(CURRENT_HINT, currentHint);
      }
      if (!ContainerUtil.isEmpty(highlightedHints)) {
        for (Inlay<?> highlightedHint : highlightedHints) {
          presentationManager.setHighlighted(highlightedHint, true);
        }
        context.putUserData(HIGHLIGHTED_HINTS, highlightedHints);
      }
    });
  }

  private static HighlightedInlays collectInlaysToHighlight(Editor editor,
                                             int currentHintIndex,
                                             ParameterHintsPresentationManager presentationManager,
                                             int expressionCount,
                                             SmartPsiElementPointer<PsiExpressionList> exprListPtr) {
    PsiExpressionList expressionList = exprListPtr.getElement();
    if (expressionList == null || editor.isDisposed()) return new HighlightedInlays(null, null);
    Inlay<?> currentHint = null;
    List<Inlay<?>> highlightedHints = new ArrayList<>(expressionCount);
    PsiElement prevDelimiter, nextDelimiter;
    for (int i = 0; i < Math.max(expressionCount, currentHintIndex == 0 ? 1 : 0); i++) {
      if (i < expressionCount) {
        PsiExpression expression = expressionList.getExpressions()[i];
        prevDelimiter = expression;
        while (prevDelimiter != null && !(prevDelimiter instanceof PsiJavaToken)) {
          prevDelimiter = prevDelimiter.getPrevSibling();
        }
        nextDelimiter = expression;
        while (nextDelimiter != null && !(nextDelimiter instanceof PsiJavaToken)) {
          nextDelimiter = nextDelimiter.getNextSibling();
        }
      }
      else {
        prevDelimiter = expressionList.getFirstChild(); // left parenthesis
        nextDelimiter = expressionList.getLastChild(); // right parenthesis
      }
      if (prevDelimiter != null && nextDelimiter != null) {
        CharSequence text = editor.getDocument().getImmutableCharSequence();
        int firstRangeStartOffset = prevDelimiter.getTextRange().getEndOffset();
        int firstRangeEndOffset = CharArrayUtil.shiftForward(text, firstRangeStartOffset, WHITESPACE_OR_LINE_BREAKS);

        List<Inlay<?>> paramHintsInRange =
          presentationManager.getParameterHintsInRange(editor, firstRangeStartOffset, firstRangeEndOffset);
        for (Inlay<?> inlay : paramHintsInRange) {
          highlightedHints.add(inlay);
          if (i == currentHintIndex && currentHint == null) currentHint = inlay;
        }
        int secondRangeEndOffset = nextDelimiter.getTextRange().getStartOffset();
        if (secondRangeEndOffset > firstRangeEndOffset) {
          int secondRangeStartOffset = CharArrayUtil.shiftBackward(text, secondRangeEndOffset - 1, WHITESPACE_OR_LINE_BREAKS) + 1;
          highlightedHints.addAll(
            presentationManager.getParameterHintsInRange(editor, secondRangeStartOffset, secondRangeEndOffset));
        }
      }
    }
    return new HighlightedInlays(currentHint, highlightedHints);
  }

  private record HighlightedInlays(Inlay<?> currentHint, List<Inlay<?>> highlightedHints) {
  }

  private static void resetHints(@NotNull UserDataHolder context) {
    ParameterHintsPresentationManager presentationManager = ParameterHintsPresentationManager.getInstance();
    Inlay<?> currentHint = context.getUserData(CURRENT_HINT);
    if (currentHint != null) {
      presentationManager.setCurrent(currentHint, false);
      context.putUserData(CURRENT_HINT, null);
    }
    List<Inlay<?>> highlightedHints = context.getUserData(HIGHLIGHTED_HINTS);
    if (highlightedHints != null) {
      for (Inlay<?> hint : highlightedHints) {
        presentationManager.setHighlighted(hint, false);
      }
      context.putUserData(HIGHLIGHTED_HINTS, null);
    }
  }

  @Override
  public void dispose(@NotNull DeleteParameterInfoContext context) {
    Editor editor = context.getEditor();
    if (!(editor instanceof EditorWindow) && CodeInsightSettings.getInstance().SHOW_PARAMETER_NAME_HINTS_ON_COMPLETION) {
      resetHints(context.getCustomContext());
      PsiElement parameterOwner = context.getParameterOwner();
      if (!editor.isDisposed() && parameterOwner != null && parameterOwner.isValid()) {
        ParameterHintsPass.asyncUpdate(parameterOwner.getParent(), editor);
      }
    }
  }

  private static PsiSubstitutor getCandidateInfoSubstitutor(CandidateInfo candidate, boolean resolveResult) {
    return candidate instanceof MethodCandidateInfo &&
           ((MethodCandidateInfo)candidate).isInferencePossible()
           ? ((MethodCandidateInfo)candidate)
             .inferTypeArguments(resolveResult ? DefaultParameterTypeInferencePolicy.INSTANCE
                                               : CompletionParameterTypeInferencePolicy.INSTANCE, true)
           : candidate.getSubstitutor();
  }

  private static @NotNull Set<Integer> getMismatchedParameterIndices(@NotNull PsiMethod method,
                                                                    PsiParameter @NotNull [] parms,
                                                                    PsiExpression @NotNull [] args,
                                                                    @NotNull PsiSubstitutor substitutor) {
    if (parms.length == 0) return Set.of();
    Set<PsiTypeParameter> typeParameters = ContainerUtil.newHashSet(method.getTypeParameters());
    Set<Integer> result = new HashSet<>();
    for (int j = 0; j < args.length; j++) {
      int parmIndex = Math.min(j, parms.length - 1);
      if (parmIndex < j && !method.isVarArgs()) break;
      if (result.contains(parmIndex)) continue;
      PsiParameter parm = parms[parmIndex];
      if (!parm.isValid() || !args[j].isValid()) continue;
      boolean onlyArgumentOfVarArgs = j == parms.length - 1 && args.length == parms.length;
      if (!isArgumentAccepted(parm.getType(), args[j], substitutor, typeParameters, onlyArgumentOfVarArgs)) {
        result.add(parmIndex);
      }
    }
    return Set.copyOf(result);
  }

  private static boolean isArgumentAccepted(@NotNull PsiType parmType,
                                            @NotNull PsiExpression arg,
                                            @NotNull PsiSubstitutor substitutor,
                                            @NotNull Set<PsiTypeParameter> typeParameters,
                                            boolean onlyArgumentOfVarArgs) {
    if (parmType instanceof PsiEllipsisType ellipsisType) {
      return onlyArgumentOfVarArgs && isArgumentAccepted(substitutor.substitute(ellipsisType.toArrayType()), arg, typeParameters) ||
             isArgumentAccepted(substitutor.substitute(ellipsisType.getComponentType()), arg, typeParameters);
    }
    return isArgumentAccepted(substitutor.substitute(parmType), arg, typeParameters);
  }

  private static boolean isArgumentAccepted(@Nullable PsiType parmType,
                                            @NotNull PsiExpression arg,
                                            @NotNull Set<PsiTypeParameter> typeParameters) {
    // The inference did not bind a type parameter of the method, so the check can give a false mismatch.
    if (parmType == null || PsiTypesUtil.mentionsTypeParameters(parmType, typeParameters)) return true;
    // Without the index, a class can stay unresolved, and an unresolved class is assignable to nothing.
    if (PsiTypesUtil.hasUnresolvedComponents(parmType)) return true;
    if (PsiUtil.skipParenthesizedExprDown(arg) instanceof PsiFunctionalExpression functionalExpression) {
      return functionalExpression.isAcceptable(parmType);
    }
    PsiType argType = arg.getType();
    if (argType == null || PsiTypesUtil.hasUnresolvedComponents(argType)) return true;
    if (PsiPolyExpressionUtil.isPolyExpression(arg)) {
      // The type of a poly expression depends on the method that the call resolves to.
      return TypeConversionUtil.erasure(parmType).isAssignableFrom(TypeConversionUtil.erasure(argType));
    }
    return parmType.isAssignableFrom(argType);
  }

  private static boolean isAssignableParametersBeforeGivenIndex(final PsiParameter[] parms,
                                                                final PsiExpression[] args,
                                                                int length,
                                                                PsiSubstitutor substitutor) {
    for (int j = 0; j < length; j++) {
      PsiParameter parm = parms[j];
      PsiExpression arg = args[j];
      assert parm.isValid();
      assert arg.isValid();
      PsiType parmType = parm.getType();
      PsiType argType = arg.getType();
      if (argType == null) continue;
      if (parmType instanceof PsiEllipsisType ) {
        parmType = ((PsiEllipsisType)parmType).getComponentType();
      }
      parmType = substitutor.substitute(parmType);

      if (!parmType.isAssignableFrom(argType) &&
          !(parm.getType() instanceof PsiEllipsisType && argType instanceof PsiArrayType &&
            parmType.isAssignableFrom(((PsiArrayType)argType).getComponentType()))) {
        return false;
      }
    }
    return true;
  }

  @Override
  public @NotNull Class<PsiExpressionList> getArgumentListClass() {
    return PsiExpressionList.class;
  }

  @Override
  public @NotNull IElementType getActualParametersRBraceType() {
    return JavaTokenType.RBRACE;
  }

  @Override
  public @NotNull Set<Class<?>> getArgumentListAllowedParentClasses() {
    return ourArgumentListAllowedParentClassesSet;
  }

  @Override
  public @NotNull Set<? extends Class<?>> getArgListStopSearchClasses() {
    return ourStopSearch;
  }

  @Override
  public @NotNull IElementType getActualParameterDelimiterType() {
    return JavaTokenType.COMMA;
  }

  @Override
  public PsiExpression @NotNull [] getActualParameters(@NotNull PsiExpressionList psiExpressionList) {
    return psiExpressionList.getExpressions();
  }

  private static PsiCall getCall(PsiExpressionList list) {
    PsiElement listParent = list.getParent();
    if (listParent instanceof PsiMethodCallExpression) {
      return (PsiCall)listParent;
    }
    if (listParent instanceof PsiNewExpression) {
      return (PsiCall)listParent;
    }
    if (listParent instanceof PsiAnonymousClass) {
      return (PsiCall)listParent.getParent();
    }
    if (listParent instanceof PsiEnumConstant) {
      return (PsiCall)listParent;
    }
    return null;
  }



  private static CandidateInfo[] getMethods(PsiExpressionList argList) {
    final PsiCall call = getCall(argList);
    PsiResolveHelper helper = JavaPsiFacade.getInstance(argList.getProject()).getResolveHelper();

    if (call instanceof PsiCallExpression) {
      CandidateInfo[] candidates = getCandidates((PsiCallExpression)call);
      ArrayList<CandidateInfo> result = new ArrayList<>();

      if (!(argList.getParent() instanceof PsiAnonymousClass aClass)) {
        cand:
        for (CandidateInfo candidate : candidates) {
          PsiMethod methodCandidate = (PsiMethod)candidate.getElement();

          for (CandidateInfo info : result) {
            if (MethodSignatureUtil.isSuperMethod(methodCandidate, (PsiMethod)info.getElement())) {
              continue cand;
            }
          }
          if (candidate.isStaticsScopeCorrect()) {
            boolean accessible = candidate.isAccessible();
            if (!accessible && methodCandidate.getModifierList().hasModifierProperty(PsiModifier.PRIVATE)) {
              // privates are accessible within one file
              accessible = JavaPsiFacade.getInstance(methodCandidate.getProject()).getResolveHelper()
                .isAccessible(methodCandidate, methodCandidate.getModifierList(), call, null, null);
            }
            if (accessible) result.add(candidate);
          }
        }
      }
      else {
        for (CandidateInfo candidate : candidates) {
          if (candidate.isStaticsScopeCorrect() && helper.isAccessible((PsiMethod)candidate.getElement(), argList, aClass)) {
            result.add(candidate);
          }
        }
      }
      return result.isEmpty() ? candidates : result.toArray(CandidateInfo.EMPTY_ARRAY);
    }
    else {
      assert call instanceof PsiEnumConstant;
      //We are inside our own enum, no isAccessible check needed
      PsiMethod[] constructors = ((PsiEnumConstant)call).getContainingClass().getConstructors();
      CandidateInfo[] result = new CandidateInfo[constructors.length];

      for (int i = 0; i < constructors.length; i++) {
        result[i] = new CandidateInfo(constructors[i], PsiSubstitutor.EMPTY);
      }
      return result;
    }
  }

  private static CandidateInfo[] getCandidates(PsiCallExpression call) {
    final MethodCandidatesProcessor processor = new MethodResolverProcessor(call, call.getContainingFile(), new PsiConflictResolver[0]) {
      @Override
      protected boolean acceptVarargs() {
        return false;
      }
    };

    try {
      PsiScopesUtil.setupAndRunProcessor(processor, call, true);
    }
    catch (MethodProcessorSetupFailedException e) {
      return CandidateInfo.EMPTY_ARRAY;
    }
    final List<CandidateInfo> results = processor.getResults();
    return results.toArray(CandidateInfo.EMPTY_ARRAY);
  }

  /// Fills [context] with the presentation of [method] for a handler of another language.
  ///
  /// @return the plain text of the signature
  public static String updateMethodPresentation(@NotNull PsiMethod method, @Nullable PsiSubstitutor substitutor, @NotNull ParameterInfoUIContext context) {
    if (substitutor == null) {
      substitutor = PsiSubstitutor.EMPTY;
    }
    if (!method.isValid() || !substitutor.isValid()) {
      context.setUIComponentEnabled(false);
      return null;
    }

    MethodPresentation methodPresentation = MethodPresentation.from(method, substitutor, JavaDocFormat.HTML);
    if (usesPlainPresentation(context)) {
      return setupPlainPresentation(context, methodPresentation, context.getCurrentParameterIndex());
    }
    context.setupSignatureHtmlPresentation(
      ContainerUtil.map(createHtmlParameters(methodPresentation),
                        p -> new ParameterInfoUIContext.ParameterHtmlPresentation(p.getNameAndType(), null, false)),
      getActiveParameterIndex(methodPresentation, context.getCurrentParameterIndex()),
      ",",
      methodPresentation.deprecated() && !context.isSingleOverload()
    );
    return getUIPresentation(methodPresentation, context.getCurrentParameterIndex(), false, false, context.isUIComponentEnabled()).text();
  }

  @Override
  protected boolean setupCustomPresentation(@NotNull MethodSignaturePresentation signature,
                                            int currentParameter,
                                            @NotNull ParameterInfoUIContext context) {
    if (!usesPlainPresentation(context)) return false;
    setupPlainPresentation(context, signature.methodPresentation(), currentParameter);
    return true;
  }

  /// The colored presentation has no place for the javadoc of the single parameter mode and for the method header
  /// of the full signature mode.
  private static boolean usesPlainPresentation(@NotNull ParameterInfoUIContext context) {
    return context.isSingleParameterInfo() || CodeInsightSettings.getInstance().SHOW_FULL_SIGNATURES_IN_PARAMETER_INFO;
  }

  private static String setupPlainPresentation(@NotNull ParameterInfoUIContext context,
                                               @NotNull MethodPresentation methodPresentation,
                                               int currentParameter) {
    UIPresentation result = getUIPresentation(methodPresentation, currentParameter,
                                              CodeInsightSettings.getInstance().SHOW_FULL_SIGNATURES_IN_PARAMETER_INFO,
                                              context.isSingleParameterInfo(), context.isUIComponentEnabled());
    if (context.isSingleParameterInfo()) {
      context.setupRawUIComponentPresentation(result.text());
      return result.text();
    }
    int highlightStartOffset = -1;
    int highlightEndOffset = -1;
    if (result.activeParameterIndex() != null) {
      Range<@NotNull Integer> range = result.parameterList().get(result.activeParameterIndex()).getRange();
      highlightStartOffset = range.getFrom();
      highlightEndOffset = range.getTo();
    }

    return context.setupUIComponentPresentation(
      result.text(),
      highlightStartOffset,
      highlightEndOffset,
      !context.isUIComponentEnabled(),
      methodPresentation.deprecated() && !context.isSingleOverload(),
      false,
      context.getDefaultParameterColor()
    );
  }

  private static @NotNull List<ParameterHtmlPresentation> createHtmlParameters(@NotNull MethodPresentation methodPresentation) {
    List<ParameterPresentation> parameters = methodPresentation.parameters();
    if (parameters.isEmpty()) {
      return List.of(new MethodParameterHtmlPresentation(
        StringUtil.escapeXmlEntities(CodeInsightBundle.message("parameter.info.no.parameters"))));
    }
    return ContainerUtil.map(parameters, parameter -> new MethodParameterHtmlPresentation(
      parameter.html() != null
      ? parameter.html()
      : StringUtil.escapeXmlEntities(parameter.modifiers() + parameter.type() + " " + parameter.name())));
  }

  /// Returns the index of the parameter that takes the argument at [argumentIndex], or -1.
  private static int getActiveParameterIndex(@NotNull MethodPresentation methodPresentation, int argumentIndex) {
    List<ParameterPresentation> parameters = methodPresentation.parameters();
    if (argumentIndex < 0 || parameters.isEmpty()) return -1;
    if (argumentIndex < parameters.size()) return argumentIndex;
    return parameters.getLast().varArgs() ? parameters.size() - 1 : -1;
  }

  private static @NotNull UIPresentation getUIPresentation(@NotNull MethodPresentation methodPresentation,
                                                           int globalParameterIndex,
                                                           boolean showFullSignature,
                                                           boolean isSingleParameterInfo,
                                                           boolean isUIEnabled) {
    int numParams = methodPresentation.parameters().size();
    ArrayList<JavaParameterPresentation> parameterRangeList = new ArrayList<>(numParams);
    @Nls StringBuilder buffer = new StringBuilder(numParams * 8); // crude heuristics

    if (showFullSignature && !isSingleParameterInfo) {
      if (!methodPresentation.constructor()) {
        buffer.append(methodPresentation.modifiers());
        buffer.append(methodPresentation.type());
        buffer.append(" ");
      }
      buffer.append(methodPresentation.name());
      buffer.append("(");
    }

    Integer activeParameterIndex = null;
    if (numParams > 0) {
      if (isSingleParameterInfo && methodPresentation.varArgs() && globalParameterIndex >= numParams) globalParameterIndex = numParams - 1;

      for (int j = 0; j < numParams; j++) {
        if (isSingleParameterInfo && j != globalParameterIndex) continue;

        ParameterPresentation parameterPresentation = methodPresentation.parameters().get(j);

        int startOffset = buffer.length();

        if (isSingleParameterInfo) buffer.append("<b>");
        buffer.append(parameterPresentation.modifiers());
        String type = parameterPresentation.type();
        buffer.append(isSingleParameterInfo ? StringUtil.escapeXmlEntities(type) : type);
        String name = parameterPresentation.name();
        if (!isSingleParameterInfo) {
          buffer.append(" ");
          buffer.append(name);
        }
        if (isSingleParameterInfo) buffer.append("</b>");
        int endOffset = buffer.length();

        if (isSingleParameterInfo) {
          String javaDoc = parameterPresentation.javaDoc();
          if (javaDoc != null) {
            if (javaDoc.length() < 100) {
              buffer.append("&nbsp;&nbsp;<i>").append(javaDoc).append("</i>");
            }
            else {
              buffer.insert(0, "<table><tr><td valign='top'>")
                .append("</td><td style='width:400px'>&nbsp;&nbsp;<i>").append(javaDoc).append("</i></td></tr></table>");
            }
          }
        }
        else {

          if (j < numParams - 1) {
            buffer.append(", ");
          }

          if (isUIEnabled && j == getActiveParameterIndex(methodPresentation, globalParameterIndex)) {
            activeParameterIndex = parameterRangeList.size();
          }
        }

        parameterRangeList.add(new JavaParameterPresentation(
          new Range<>(startOffset, endOffset),
          parameterPresentation.javaDoc()
        ));
      }
    }
    else {
      buffer.append(CodeInsightBundle.message("parameter.info.no.parameters"));
    }

    if (showFullSignature && !isSingleParameterInfo) {
      buffer.append(")");
    }

    String text = buffer.toString();
    return new UIPresentation(text, parameterRangeList, activeParameterIndex);
  }

  private static String removeHyperlinks(String html) {
    return html.replaceAll("<a.*?>", "").replaceAll("</a>", "");
  }

  private static void appendModifierList(@NotNull StringBuilder buffer, @Nullable PsiType type, @NotNull PsiModifierListOwner owner) {
    for (String name : getAnnotationNamesToShow(type, owner, false)) {
      buffer.append('@').append(name).append(' ');
    }
  }

  private static void appendColoredModifierList(@NotNull StringBuilder buffer, @Nullable PsiType type, @NotNull PsiModifierListOwner owner) {
    for (String name : getAnnotationNamesToShow(type, owner, true)) {
      buffer.append(QuickDocHighlightingHelper.getStyledFragment('@' + name, JavaHighlightingColors.ANNOTATION_NAME_ATTRIBUTES))
        .append(' ');
    }
  }

  /// Returns the short names of the declaration annotations of [owner], which the type annotations of [type] do not show.
  ///
  /// @param coloredType `true` when [JavaDocInfoGenerator#generateType] shows [type]. It shows the annotations of each array dimension,
  ///                    but it does not show a declaration annotation, which only the presentable text of the type shows.
  private static @NotNull List<String> getAnnotationNamesToShow(@Nullable PsiType type,
                                                                @NotNull PsiModifierListOwner owner,
                                                                boolean coloredType) {
    if (DumbService.isDumb(owner.getProject())) return List.of();

    List<String> result = new ArrayList<>();
    Set<String> shownAnnotations = new HashSet<>();
    for (PsiType annotatedType = type; annotatedType != null;
         annotatedType = coloredType && annotatedType instanceof PsiArrayType arrayType ? arrayType.getComponentType() : null) {
      PsiAnnotation[] annotations = annotatedType.getAnnotations();
      for (PsiAnnotation annotation : annotations) {
        final PsiJavaCodeReferenceElement element = annotation.getNameReferenceElement();
        if (element != null) {
          String referenceName = element.getReferenceName();
          shownAnnotations.add(referenceName);
        }
      }
    }
    for (PsiAnnotation annotation : AnnotationUtil.getAllAnnotations(owner, false, null, true)) {
      final PsiJavaCodeReferenceElement element = annotation.getNameReferenceElement();
      if (element != null) {
        final PsiElement resolved = element.resolve();
        if (resolved == null) {
          String qualifiedName = annotation.getQualifiedName();
          if (NON_DOCUMENTED_JETBRAINS_ANNOTATIONS.contains(qualifiedName)) continue;
        }
        if (resolved instanceof PsiClass cls &&
            !AnnotationUtil.isInferredAnnotation(annotation) &&
            !AnnotationUtil.isExternalAnnotation(annotation) &&
            (!JavaDocInfoGenerator.isDocumentedAnnotationType(cls) ||
             !coloredType && AnnotationTargetUtil.findAnnotationTarget(cls, PsiAnnotation.TargetType.TYPE_USE) != null)) {
          continue;
        }

        String referenceName = element.getReferenceName();
        if (referenceName == null) {
          continue;
        }
        if (shownAnnotations.add(referenceName) || JavaDocInfoGenerator.isRepeatableAnnotationType(resolved)) {
          result.add(referenceName);
        }
      }
    }
    return result;
  }

  @Override
  public boolean supportsOverloadSwitching() {
    return CodeInsightSettings.getInstance().SHOW_PARAMETER_NAME_HINTS_ON_COMPLETION;
  }

  @Override
  public void syncUpdateOnCaretMove(@NotNull UpdateParameterInfoContext context) {
    Project project = context.getProject();
    Editor editor = context.getEditor();
    if (editor instanceof EditorWindow) return;
    int inlaysBeforeCaretWithComma = getInlaysBeforeCaretWithComma(editor);
    if (inlaysBeforeCaretWithComma == 0) {
      if (isAfterComma(editor)) {
        updateHintsBeforeCommandEnd(context);
      }
      return;
    }

    EditorUtil.performBeforeCommandEnd(() -> WriteIntentReadAction.run(() -> {
      if (project.isDisposed() || editor.isDisposed()) return;
      // repeat the check, just in case
      int countAgain = getInlaysBeforeCaretWithComma(editor);
      if (countAgain == 0) return;

      Caret caret = editor.getCaretModel().getCurrentCaret();
      int caretOffset = caret.getOffset();
      String textToInsert = StringUtil.repeat(", ", inlaysBeforeCaretWithComma);
      WriteAction.run(() -> editor.getDocument().insertString(caretOffset, textToInsert));
      caret.moveToOffset(caretOffset + textToInsert.length());

      PsiDocumentManager.getInstance(project).commitDocument(editor.getDocument());
      PsiElement exprList = context.getParameterOwner();
      if (!(exprList instanceof PsiExpressionList) || !exprList.isValid()) return;
      PsiElement call = exprList.getParent();
      if (call == null || !call.isValid()) return;
      int index = ParameterInfoUtils.getCurrentParameterIndex(exprList.getNode(), editor.getCaretModel().getOffset(), JavaTokenType.COMMA);
      asyncHighlightHints(editor, (PsiExpressionList)exprList, index, context.getCustomContext());
    }));
  }

  private static boolean isAfterComma(@NotNull Editor editor) {
    CharSequence text = editor.getDocument().getImmutableCharSequence();
    int offset = CharArrayUtil.shiftBackward(text, editor.getCaretModel().getOffset() - 1, WHITESPACE_OR_LINE_BREAKS);
    return offset >= 0 && text.charAt(offset) == ',';
  }

  private void updateHintsBeforeCommandEnd(@NotNull UpdateParameterInfoContext context) {
    Project project = context.getProject();
    Editor editor = context.getEditor();
    EditorUtil.performBeforeCommandEnd(() -> WriteIntentReadAction.run(() -> {
      if (project.isDisposed() || editor.isDisposed()) return;
      if (!(context.getParameterOwner() instanceof PsiExpressionList exprList) || !exprList.isValid() ||
          !(exprList.getParent() instanceof PsiCallExpression call) || !JavaMethodCallElement.isCompletionMode(call)) {
        return;
      }
      PsiDocumentManager.getInstance(project).commitDocument(editor.getDocument());
      if (exprList.isValid()) processFoundElementForUpdatingParameterInfo(exprList, context);
    }));
  }

  private static int getInlaysBeforeCaretWithComma(@NotNull Editor editor) {
    Caret caret = editor.getCaretModel().getCurrentCaret();
    int caretOffset = caret.getOffset();
    ParameterHintsPresentationManager pm = ParameterHintsPresentationManager.getInstance();
    List<Inlay<?>> inlays = pm.getParameterHintsInRange(editor, caretOffset, caretOffset);
    if (inlays.isEmpty()) {
      return 0;
    }

    VisualPosition caretPosition = caret.getVisualPosition();
    return ContainerUtil.count(inlays, inlay -> StringUtil.startsWithChar(pm.getHintText(inlay), ',') &&
                                                caretPosition.after(inlay.getVisualPosition()));
  }

  public static @NotNull PsiMethod getMethodFromCandidate(@NotNull Object object) {
    return ((MethodSignaturePresentation)((ParameterInfoHandlerWithColoredSyntaxData)object).getSignature()).getMethod();
  }

  public static @Nullable PsiMethod tryGetMethodFromCandidate(@NotNull Object object) {
    return object instanceof ParameterInfoHandlerWithColoredSyntaxData data &&
           data.getSignature() instanceof MethodSignaturePresentation signature ? signature.getMethod() : null;
  }


  private record UIPresentation(@Nls @NotNull String text, @NotNull List<JavaParameterPresentation> parameterList, @Nullable Integer activeParameterIndex) {
  }

  /// A candidate method of the call and its presentation.
  @ApiStatus.Internal
  public static final class MethodSignaturePresentation implements SignatureHtmlPresentation {
    private final @NotNull CandidateInfo myCandidateInfo;
    private final @NotNull MethodPresentation myMethodPresentation;
    private final @NotNull List<ParameterHtmlPresentation> myParameters;
    private final boolean myDeprecated;

    private MethodSignaturePresentation(@NotNull CandidateInfo candidateInfo, @NotNull MethodPresentation methodPresentation,
                                        boolean overloaded) {
      myCandidateInfo = candidateInfo;
      myMethodPresentation = methodPresentation;
      myParameters = createHtmlParameters(methodPresentation);
      myDeprecated = methodPresentation.deprecated() && overloaded;
    }

    @Override
    public @NotNull List<ParameterHtmlPresentation> getParameters() {
      return myParameters;
    }

    /// A single method has no strikeout, because no other overload replaces it.
    @Override
    public boolean getDeprecated() {
      return myDeprecated;
    }

    @NotNull CandidateInfo candidateInfo() {
      return myCandidateInfo;
    }

    @NotNull MethodPresentation methodPresentation() {
      return myMethodPresentation;
    }

    @NotNull PsiMethod getMethod() {
      return (PsiMethod)myCandidateInfo.getElement();
    }
  }

  private static final class MethodParameterHtmlPresentation implements ParameterHtmlPresentation {
    private final @NotNull String myNameAndType;

    private MethodParameterHtmlPresentation(@NotNull String nameAndType) {
      myNameAndType = nameAndType;
    }

    @Override
    public @NotNull String getNameAndType() {
      return myNameAndType;
    }

    @Override
    public @Nullable String getDefaultValue() {
      return null;
    }

    @Override
    public @Nullable TextRange getActualArgumentCodeRange() {
      return null;
    }
  }

  /// @param html the colored modifiers, type and name, or `null` for [JavaDocFormat#MARKDOWN]
  private record ParameterPresentation(@NotNull String modifiers, @NotNull String type, @NotNull String name, @Nullable String html,
                                       @Nullable String javaDoc, boolean varArgs) {
    static @NotNull ParameterPresentation from(@NotNull PsiParameter param,
                                               @NotNull PsiSubstitutor substitutor,
                                               @NotNull JavaDocFormat javaDocFormat,
                                               @Nullable JavaDocInfoGenerator typeGenerator) {
      PsiType paramType = substitutor.substitute(param.getType());
      String type = paramType.getPresentableText(!DumbService.isDumb(param.getProject()));
      StringBuilder buffer = new StringBuilder();
      appendModifierList(buffer, paramType, param);
      String modifiers = buffer.toString();
      String name = param.getName();
      // Without the index, the type generator cannot resolve a class, and it drops the type arguments.
      String html = typeGenerator == null || DumbService.isDumb(param.getProject()) ? null : buildHtml(param, paramType, typeGenerator);
      String javaDoc = switch (javaDocFormat) {
        case HTML -> {
          String javaDocHtml = JavaDocInfoGeneratorFactory.create(param.getProject(), param).generateMethodParameterJavaDoc(false);
          yield javaDocHtml == null ? null : removeHyperlinks(javaDocHtml);
        }
        case MARKDOWN -> JavaDocInfoGeneratorFactory.getBuilder(param.getProject())
          .setPsiElement(param)
          .setPrinter(new LinklessMarkdownPrinter())
          .create()
          .generateMethodParameterJavaDoc(true);
      };
      return new ParameterPresentation(modifiers, type, name, html, javaDoc, param.isVarArgs());
    }

    private static @NotNull String buildHtml(@NotNull PsiParameter param, @NotNull PsiType paramType,
                                             @NotNull JavaDocInfoGenerator typeGenerator) {
      StringBuilder buffer = new StringBuilder();
      appendColoredModifierList(buffer, paramType, param);
      typeGenerator.generateType(buffer, paramType, param, false, true);
      buffer.append(' ').append(StringUtil.escapeXmlEntities(param.getName()));
      return buffer.toString();
    }
  }

  private record MethodPresentation(@NotNull String modifiers, @NotNull String type, @NotNull String name, boolean constructor,
                                    boolean deprecated, boolean varArgs,
                                    @NotNull List<@NotNull ParameterPresentation> parameters) {
    static @NotNull MethodPresentation from(@NotNull PsiMethod method, @NotNull PsiSubstitutor substitutor, @NotNull JavaDocFormat javaDocFormat) {
      PsiType returnType = substitutor.substitute(method.getReturnType());
      String type = returnType == null ? "" : returnType.getPresentableText(true);
      StringBuilder buffer = new StringBuilder();
      appendModifierList(buffer, returnType, method);
      String modifiers = buffer.toString();
      JavaDocInfoGenerator typeGenerator = switch (javaDocFormat) {
        case HTML -> JavaDocInfoGeneratorFactory.getBuilder(method.getProject()).setDoHighlightSignatures(true).create();
        case MARKDOWN -> null;
      };
      List<ParameterPresentation> parameters = ContainerUtil.map(
        method.getParameterList().getParameters(), param -> ParameterPresentation.from(param, substitutor, javaDocFormat, typeGenerator));
      return new MethodPresentation(modifiers, type, method.getName(), method.isConstructor(), method.isDeprecated(),
                                    method.isVarArgs(), parameters);
    }
  }

  private enum JavaDocFormat {
    HTML,
    MARKDOWN
  }

  private static final class LinklessMarkdownPrinter extends JavaDocInfoMarkdownPrinter {
    @Override
    public @NotNull StringBuilder printLinkURI(@NotNull StringBuilder builder, @NotNull PsiElement targetElement) {
      return builder;
    }
  }
}

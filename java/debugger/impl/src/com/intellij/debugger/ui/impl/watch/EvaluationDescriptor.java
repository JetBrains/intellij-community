// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.ui.impl.watch;

import com.intellij.debugger.DebuggerContext;
import com.intellij.debugger.DebuggerManagerEx;
import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.engine.ContextUtil;
import com.intellij.debugger.engine.DebuggerManagerThreadImpl;
import com.intellij.debugger.engine.JavaValue;
import com.intellij.debugger.engine.JavaValueModifier;
import com.intellij.debugger.engine.evaluation.DebuggerEvaluationExpressionConverter;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluateExceptionUtil;
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl;
import com.intellij.debugger.engine.evaluation.TextWithImports;
import com.intellij.debugger.engine.evaluation.expression.ExpressionEvaluator;
import com.intellij.debugger.engine.evaluation.expression.Modifier;
import com.intellij.debugger.engine.evaluation.expression.UnsupportedExpressionException;
import com.intellij.debugger.impl.DebuggerContextImpl;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiCodeFragment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionCodeFragment;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.frame.XValueModifier;
import com.intellij.xdebugger.impl.evaluate.XEvaluationOrigin;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.ObjectCollectedException;
import com.sun.jdi.Type;
import com.sun.jdi.Value;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;

public abstract class EvaluationDescriptor extends ValueDescriptorImpl {
  private Modifier myModifier;
  protected TextWithImports myText;

  public static final Key<ExpressionEvaluator> EXPRESSION_EVALUATOR_KEY = Key.create("EXPRESSION_EVALUATOR");

  protected EvaluationDescriptor(TextWithImports text, Project project, Value value) {
    super(project, value);
    myText = text;
  }

  protected EvaluationDescriptor(TextWithImports text, Project project) {
    super(project);
    setLvalue(false);
    myText = text;
  }

  protected abstract EvaluationContextImpl getEvaluationContext(EvaluationContextImpl evaluationContext);

  /**
   * Builds a code fragment from the PSI context that the caller has already prepared.
   * Runs under a read action. Overrides may use a different PSI context but must perform only PSI work.
   * Collect any required JVM data before calling this method.
   */
  @RequiresReadLock
  protected PsiCodeFragment getEvaluationCode(PsiElement context) throws EvaluateException {
    return createCodeFragment(context);
  }

  @RequiresReadLock
  public PsiCodeFragment createCodeFragment(PsiElement context) {
    TextWithImports text = getEvaluationText();
    return DebuggerUtilsEx.findAppropriateCodeFragmentFactory(text, context).createPsiCodeFragment(text, context, myProject);
  }

  @ApiStatus.Experimental
  @RequiresReadLockAbsence
  protected @NotNull ExpressionEvaluator getEvaluator(EvaluationContextImpl evaluationContext) throws EvaluateException {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    var preparedContext = ContextUtil.prepareContext(evaluationContext);
    return ReadAction.computeBlocking(() -> {
      PsiElement psiContext = preparedContext.getContextElement();
      PsiCodeFragment code = getEvaluationCode(psiContext);
      try {
        if (Registry.is("debugger.compiling.evaluator.force")) throw new UnsupportedExpressionException("force compilation");
        return DebuggerUtilsEx.findAppropriateCodeFragmentFactory(getEvaluationText(), psiContext).getEvaluatorBuilder()
          .build(code, preparedContext.getSourcePosition());
      }
      catch (UnsupportedExpressionException ex) {
        ExpressionEvaluator eval = CompilingEvaluatorImpl.create(myProject, code.getContext(), element -> code);
        if (eval != null) {
          return eval;
        }
        throw ex;
      }
    });
  }

  @Override
  @RequiresReadLockAbsence
  public final Value calcValue(EvaluationContextImpl evaluationContext) throws EvaluateException {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    try {
      PsiDocumentManager.getInstance(myProject).commitAndRunReadAction(() -> {});

      EvaluationContextImpl thisEvaluationContext = getEvaluationContext(evaluationContext);

      ExpressionEvaluator evaluator = getEvaluator(thisEvaluationContext);
      putUserData(EXPRESSION_EVALUATOR_KEY, evaluator);

      if (!thisEvaluationContext.getDebugProcess().isAttached()) {
        throw EvaluateExceptionUtil.PROCESS_EXITED;
      }
      StackFrameProxyImpl frameProxy = thisEvaluationContext.getFrameProxy();
      if (frameProxy == null) {
        throw EvaluateExceptionUtil.NULL_STACK_FRAME;
      }

      XEvaluationOrigin descriptorOrigin = XEvaluationOrigin.getOrigin(this);
      Value value;
      if (descriptorOrigin != XEvaluationOrigin.UNSPECIFIED) {
        value = XEvaluationOrigin.computeWithOrigin(thisEvaluationContext, descriptorOrigin,
                                                          () -> evaluator.evaluate(thisEvaluationContext));
      }
      else {
        value = evaluator.evaluate(thisEvaluationContext);
      }
      thisEvaluationContext.keep(value);

      myModifier = evaluator.getModifier();
      setLvalue(myModifier != null);

      return value;
    }
    catch (IndexNotReadyException ex) {
      throw new EvaluateException(JavaDebuggerBundle.message("evaluation.error.during.indexing"), ex);
    }
    catch (final EvaluateException ex) {
      throw new EvaluateException(ex.getLocalizedMessage(), ex);
    }
    catch (ObjectCollectedException ex) {
      throw EvaluateExceptionUtil.OBJECT_WAS_COLLECTED;
    }
  }

  @Override
  @RequiresReadLock
  public PsiExpression getDescriptorEvaluation(DebuggerContext context) throws EvaluateException {
    PsiCodeFragment evaluationCode = getEvaluationCode(((DebuggerContextImpl)context).getContextElement());
    if (evaluationCode instanceof PsiExpressionCodeFragment fragment) {
      return fragment.getExpression();
    }
    // A user expression evaluates against its parent object, not as a tree root.
    PsiExpression watchRoot = this instanceof WatchItemDescriptor && evaluationCode != null ? createWatchRoot(evaluationCode) : null;
    if (watchRoot == null) {
      throw new EvaluateException(JavaDebuggerBundle.message("error.cannot.create.expression.from.code.fragment"), null);
    }
    return watchRoot;
  }

  /**
   * Returns the Java placeholder for the value of a watch in another language, so that its children get evaluation expressions
   * in that language, or {@code null} if the language does not name the watch.
   */
  private @Nullable PsiExpression createWatchRoot(@NotNull PsiCodeFragment fragment) {
    Language language = fragment.getLanguage();
    DebuggerEvaluationExpressionConverter converter = DebuggerEvaluationExpressionConverter.forLanguage(language);
    String rootText = converter != null ? converter.watchRootText(fragment) : null;
    if (rootText == null) return null;
    PsiExpression root = JavaPsiFacade.getElementFactory(myProject).createExpressionFromText(DebuggerTreeNodeExpression.WATCH_ROOT_NAME, null);
    root.putUserData(DebuggerTreeNodeExpression.WATCH_ROOT_KEY, new DebuggerTreeNodeExpression.WatchRoot(rootText, language));
    String imports = getEvaluationText().getImports();
    if (!StringUtil.isEmpty(imports)) {
      root.putUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY, new HashSet<>(StringUtil.split(imports, ",")));
    }
    return root;
  }

  @Override
  protected boolean isPrintExceptionToConsole() {
    return false;
  }

  public @Nullable Modifier getModifier() {
    return myModifier;
  }

  @Override
  public boolean canSetValue() {
    return super.canSetValue() && myModifier != null && myModifier.canSetValue();
  }

  public TextWithImports getEvaluationText() {
    return myText;
  }

  @Override
  public XValueModifier getModifier(JavaValue value) {
    return new JavaValueModifier(value) {
      @Override
      protected void setValueImpl(@NotNull XExpression expression, @NotNull XModificationCallback callback) {
        final EvaluationDescriptor evaluationDescriptor = EvaluationDescriptor.this;
        if (evaluationDescriptor.canSetValue()) {
          final DebuggerContextImpl debuggerContext = DebuggerManagerEx.getInstanceEx(getProject()).getContext();
          set(expression, callback, debuggerContext, new SetValueRunnable() {
            @Override
            public void setValue(EvaluationContextImpl evaluationContext, Value newValue)
              throws ClassNotLoadedException, InvalidTypeException, EvaluateException {
              //noinspection ConstantConditions
              evaluationDescriptor.getModifier().setValue(preprocessValue(evaluationContext, newValue, getLType()));
              update(debuggerContext);
            }

            @Override
            public @NotNull Type getLType() throws EvaluateException, ClassNotLoadedException {
              //noinspection ConstantConditions
              return evaluationDescriptor.getModifier().getExpectedType();
            }
          });
        }
      }
    };
  }
}
// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.ui.impl.watch;

import com.intellij.debugger.DebuggerContext;
import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.engine.DebugProcessImpl;
import com.intellij.debugger.engine.DebuggerManagerThreadImpl;
import com.intellij.debugger.engine.JavaValue;
import com.intellij.debugger.engine.evaluation.CodeFragmentFactoryContextWrapper;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl;
import com.intellij.debugger.impl.DebuggerContextImpl;
import com.intellij.debugger.impl.DebuggerUtilsAsync;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.debugger.impl.DebuggerUtilsImpl;
import com.intellij.debugger.memory.utils.NamesUtils;
import com.intellij.debugger.settings.DebuggerSettings;
import com.intellij.debugger.settings.NodeRendererSettings;
import com.intellij.debugger.ui.overhead.OverheadTimings;
import com.intellij.debugger.ui.tree.DebuggerTreeNode;
import com.intellij.debugger.ui.tree.NodeDescriptor;
import com.intellij.debugger.ui.tree.NodeDescriptorNameAdjuster;
import com.intellij.debugger.ui.tree.ValueDescriptor;
import com.intellij.debugger.ui.tree.render.ClassRenderer;
import com.intellij.debugger.ui.tree.render.CompoundReferenceRenderer;
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener;
import com.intellij.debugger.ui.tree.render.NodeRenderer;
import com.intellij.debugger.ui.tree.render.NodeRendererImpl;
import com.intellij.debugger.ui.tree.render.OnDemandPresentationProvider;
import com.intellij.debugger.ui.tree.render.OnDemandRenderer;
import com.intellij.debugger.ui.tree.render.Renderer;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.debugger.impl.shared.CoroutineUtilsKt;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.ui.JBColor;
import com.intellij.xdebugger.frame.XValueModifier;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.frame.presentation.XRegularValuePresentation;
import com.intellij.xdebugger.impl.frame.XValueMarkers;
import com.intellij.xdebugger.impl.ui.tree.ValueMarkup;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.DoubleValue;
import com.sun.jdi.FloatValue;
import com.sun.jdi.ObjectCollectedException;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.StringReference;
import com.sun.jdi.Type;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import kotlin.Unit;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.flow.MutableSharedFlow;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import javax.swing.Icon;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

public abstract class ValueDescriptorImpl extends NodeDescriptorImpl implements ValueDescriptor {
  protected final Project myProject;
  private final CompletableFuture<Void> myInitFuture;

  NodeRenderer myRenderer = null;
  NodeRenderer myAutoRenderer = null;
  private final MutableSharedFlow<Unit> myRenderersChangedFlow = CoroutineUtilsKt.createMutableSharedFlow(1, 1);

  private Value myValue;
  private Value myPreviousValue;

  private EvaluateException myValueException;
  protected EvaluationContextImpl myStoredEvaluationContext = null;

  private String myIdLabel;
  private String myValueText;
  private String myCompactValueText;
  private boolean myFullValue = false;
  private final AtomicInteger myPendingLabelUpdates = new AtomicInteger();

  private @Nullable Icon myValueIcon;
  private @Nullable Icon myInlayIcon;

  protected boolean myIsNew = true;
  private boolean myIsDirty = false;
  private boolean myIsLvalue = false;
  private boolean myIsExpandable;

  private boolean myShowIdLabel = true;

  private OnDemandPresentationProvider myOnDemandPresentationProvider = node -> {
    node.setFullValueEvaluator(OnDemandRenderer.createFullValueEvaluator(node, this, JavaDebuggerBundle.message("message.node.evaluate")));
    node.setPresentation(AllIcons.Debugger.Db_watch, new XRegularValuePresentation("", null, ""), false);
  };

  protected ValueDescriptorImpl(Project project, Value value) {
    myProject = project;
    myValue = value;
    myInitFuture = CompletableFuture.completedFuture(null);
  }

  protected ValueDescriptorImpl(Project project) {
    myProject = project;
    myInitFuture = new CompletableFuture<>();
  }

  private void assertValueReady() {
    if (!isValueReady()) {
      LOG.error("Value is not yet calculated for " + getClass());
    }
  }

  @Override
  public boolean isArray() {
    assertValueReady();
    return myValue instanceof ArrayReference;
  }


  public boolean isDirty() {
    assertValueReady();
    return myIsDirty;
  }

  @Override
  public boolean isLvalue() {
    assertValueReady();
    return myIsLvalue;
  }

  @Override
  public boolean isNull() {
    assertValueReady();
    return myValue == null;
  }

  @Override
  public boolean isString() {
    assertValueReady();
    return myValue instanceof StringReference;
  }

  @Override
  public boolean isPrimitive() {
    assertValueReady();
    return myValue instanceof PrimitiveValue;
  }

  public boolean isEnumConstant() {
    assertValueReady();
    return myValue instanceof ObjectReference objectReference
           && isEnumConstant(objectReference);
  }

  public boolean isValueValid() {
    return myValueException == null;
  }

  public boolean isShowIdLabel() {
    return myShowIdLabel && DebuggerSettings.getInstance().SHOW_TYPES;
  }

  public void setShowIdLabel(boolean showIdLabel) {
    myShowIdLabel = showIdLabel;
  }

  public boolean isValueReady() {
    return myInitFuture.isDone() && !myInitFuture.isCancelled() && !myInitFuture.isCompletedExceptionally();
  }

  @Override
  public Value getValue() {
    assertValueReady();
    return myValue;
  }

  @Override
  public boolean isExpandable() {
    return myIsExpandable;
  }

  public abstract Value calcValue(EvaluationContextImpl evaluationContext) throws EvaluateException;

  @Override
  public final void setContext(EvaluationContextImpl evaluationContext) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    myStoredEvaluationContext = evaluationContext;
    Value value;
    try {
      value = calcValue(evaluationContext);

      if (!myIsNew) {
        try {
          if (myPreviousValue instanceof DoubleValue doubleValue && Double.isNaN(doubleValue.doubleValue())) {
            myIsDirty = !(value instanceof DoubleValue);
          }
          else if (myPreviousValue instanceof FloatValue floatValue && Float.isNaN(floatValue.floatValue())) {
            myIsDirty = !(value instanceof FloatValue);
          }
          else {
            myIsDirty = !Objects.equals(value, myPreviousValue);
          }
        }
        catch (ObjectCollectedException ignored) {
          myIsDirty = true;
        }
      }
      myValue = value;
      myValueException = null;
    }
    catch (EvaluateException e) {
      myValueException = e;
      setFailed(e);
      myValue = getTargetExceptionWithStackTraceFilled(evaluationContext, e,
                                                       isPrintExceptionToConsole() || ApplicationManager.getApplication().isUnitTestMode());
      myIsExpandable = false;
    }
    finally {
      myInitFuture.complete(null);
    }

    myIsNew = false;
  }

  protected boolean isPrintExceptionToConsole() {
    return true;
  }

  public void applyOnDemandPresentation(@NotNull XValueNode node) {
    myOnDemandPresentationProvider.setPresentation(node);
  }

  public void setOnDemandPresentationProvider(@NotNull OnDemandPresentationProvider onDemandPresentationProvider) {
    myOnDemandPresentationProvider = onDemandPresentationProvider;
  }

  @ApiStatus.Internal
  public CompletableFuture<Void> getInitFuture() {
    // return a new derived future to avoid undesired cancellations
    return myInitFuture.thenApply(Function.identity());
  }

  private static @Nullable ObjectReference getTargetExceptionWithStackTraceFilled(@Nullable EvaluationContextImpl evaluationContext,
                                                                                  EvaluateException ex,
                                                                                  boolean printToConsole) {
    final ObjectReference exceptionObj = ex.getExceptionFromTargetVM();
    if (exceptionObj != null && evaluationContext != null) {
      try {
        Value trace = DebuggerUtilsImpl.invokeThrowableGetStackTrace(exceptionObj, evaluationContext, false);

        // print to console as well
        if (printToConsole && trace != null) {
          evaluationContext.getDebugProcess().printToConsole(DebuggerUtilsImpl.getExceptionText(evaluationContext, exceptionObj));
        }
      }
      catch (EvaluateException ignored) {
      }
      catch (Throwable e) {
        LOG.info(e); // catch all exceptions to ensure the method returns gracefully
      }
    }
    return exceptionObj;
  }

  @Override
  public void setAncestor(NodeDescriptor oldDescriptor) {
    super.setAncestor(oldDescriptor);
    myIsNew = false;
    ValueDescriptorImpl other = (ValueDescriptorImpl)oldDescriptor;
    if (other.isValueReady()) {
      myPreviousValue = other.getValue();
    }
  }

  protected void setLvalue(boolean value) {
    myIsLvalue = value;
  }

  @Override
  protected String calcRepresentation(EvaluationContextImpl context, DescriptorLabelListener labelListener) {
    DebuggerManagerThreadImpl.assertIsManagerThread();

    DebugProcessImpl debugProcess = context.getDebugProcess();
    var finishInitialUpdate = startPendingLabelUpdate();
    getRenderer(debugProcess)
      .thenCompose(renderer -> calcRepresentation(context, labelListener, finishInitialUpdate, debugProcess, renderer))
      .exceptionally(throwable -> {
        setValueLabelFailed(this, throwable);
        finishInitialUpdate.run();
        labelListener.labelChanged();
        return null;
      });

    return "";
  }

  private @NotNull CompletableFuture<Void> calcRepresentation(EvaluationContextImpl context,
                                                              DescriptorLabelListener originalListener,
                                                              Runnable finishInitialUpdate,
                                                              DebugProcessImpl debugProcess,
                                                              NodeRenderer renderer) {
    var labelListener = new DelayedDescriptorLabelListener(originalListener);
    DebuggerManagerThreadImpl.assertIsManagerThread();

    EvaluateException valueException = myValueException;
    CompletableFuture<Boolean> expandableFuture;
    if (valueException == null || valueException.getExceptionFromTargetVM() != null) {
      expandableFuture = getChildrenRenderer(debugProcess)
        .thenCompose(r -> r.isExpandableAsync(getValue(), context, this));
    }
    else {
      expandableFuture = CompletableFuture.completedFuture(false);
    }

    if (!OnDemandRenderer.isOnDemandForced(debugProcess)) {
      try {
        setValueIcon(renderer.calcValueIcon(this, context, labelListener));
      }
      catch (EvaluateException e) {
        LOG.info(e);
        setValueIcon(null);
      }
      try {
        setInlayIcon(renderer.calcInlayIcon(this, context, labelListener));
      }
      catch (EvaluateException e) {
        LOG.info(e);
        setInlayIcon(null);
      }
    }

    //set label id
    if (isShowIdLabel() && renderer instanceof NodeRendererImpl renderer1) {
      setIdLabel(renderer1.calcIdLabel(this, debugProcess, labelListener));
    }

    if (valueException == null) {
      long start = renderer instanceof NodeRendererImpl nodeRenderer && nodeRenderer.hasOverhead() ? System.currentTimeMillis() : 0;
      try {
        setValueLabel(renderer.calcLabel(this, context, labelListener));
      }
      catch (EvaluateException e) {
        setValueLabelFailed(e);
      }
      finally {
        if (start > 0) {
          OverheadTimings.add(debugProcess, new NodeRendererImpl.Overhead((NodeRendererImpl)renderer), 1, System.currentTimeMillis() - start);
        }
      }
    }
    else {
      setValueLabelFailed(valueException);
    }

    // only call labelChanged when we have expandable value
    CompletableFuture<Void> initialRepresentation = expandableFuture.handle((res, ex) -> {
      if (ex == null) {
        myIsExpandable = res;
      }
      else {
        ex = DebuggerUtilsAsync.unwrap(ex);
        if (ex instanceof EvaluateException) {
          LOG.warn(new Throwable(ex));
        }
        else if (!(ex instanceof CancellationException) && !(ex instanceof VMDisconnectedException)) {
          LOG.error(new Throwable(ex));
        }
      }
      finishInitialUpdate.run();
      return null;
    });
    // The notification is not part of the returned future: a listener that throws must not fail the representation
    initialRepresentation.thenRun(labelListener::labelChanged);

    labelListener.start();

    return initialRepresentation;
  }

  @Override
  public String getLabel() {
    @NlsSafe String label = calcValueName() + getDeclaredTypeLabel() + " = " + getValueLabel();
    return label;
  }

  public ValueDescriptorImpl getFullValueDescriptor() {
    Value value = getValue();
    ValueDescriptorImpl descriptor = new ValueDescriptorImpl(myProject, value) {
      @Override
      public Value calcValue(EvaluationContextImpl evaluationContext) {
        return value;
      }

      @Override
      public PsiExpression getDescriptorEvaluation(DebuggerContext context) {
        return null;
      }

      @Override
      public CompletableFuture<NodeRenderer> getRenderer(DebugProcessImpl debugProcess) {
        return ValueDescriptorImpl.this.getRenderer(debugProcess);
      }

      @Override
      public <T> T getUserData(@NotNull Key<T> key) {
        return ValueDescriptorImpl.this.getUserData(key);
      }
    };
    descriptor.myFullValue = true;
    return descriptor;
  }

  @Override
  public void setValueLabel(@NotNull String label) {
    myValueText = myFullValue ? label : DebuggerUtilsEx.truncateString(label);
  }

  /**
   * @return true if a renderer still computes a part of the label
   */
  @ApiStatus.Internal
  public boolean hasPendingLabelUpdate() {
    return myPendingLabelUpdates.get() > 0;
  }

  /**
   * The label stays temporary until the update reports the result.
   *
   * @return the listener that the update must call one time when it finishes
   */
  @ApiStatus.Internal
  public @NotNull DescriptorLabelListener startLabelUpdate(@NotNull DescriptorLabelListener delegate) {
    var finishUpdate = startPendingLabelUpdate();
    return () -> {
      finishUpdate.run();
      delegate.labelChanged();
    };
  }

  private @NotNull Runnable startPendingLabelUpdate() {
    myPendingLabelUpdates.incrementAndGet();
    AtomicBoolean finished = new AtomicBoolean();
    return () -> {
      if (finished.compareAndSet(false, true)) {
        myPendingLabelUpdates.decrementAndGet();
      }
    };
  }

  /**
   * A renderer gets the {@link ValueDescriptor} interface, so it needs this form of {@link #startLabelUpdate}.
   */
  @ApiStatus.Internal
  public static @NotNull DescriptorLabelListener startLabelUpdate(@NotNull ValueDescriptor descriptor,
                                                                  @NotNull DescriptorLabelListener delegate) {
    return descriptor instanceof ValueDescriptorImpl impl ? impl.startLabelUpdate(delegate) : delegate;
  }

  public void setCompactValueLabel(String label) {
    myCompactValueText = label;
  }

  public @Nullable String getCompactValueText() {
    return myCompactValueText;
  }

  @Override
  public String setValueLabelFailed(EvaluateException e) {
    final String label = setFailed(e);
    setValueLabel(label);
    return label;
  }

  @ApiStatus.Internal
  public static @NotNull String setValueLabelFailed(@NotNull ValueDescriptor descriptor, @NotNull Throwable throwable) {
    throwable = DebuggerUtilsAsync.unwrap(throwable);
    if (throwable instanceof EvaluateException evaluateException) {
      return descriptor.setValueLabelFailed(evaluateException);
    }

    String message;
    if (throwable instanceof CancellationException) {
      message = JavaDebuggerBundle.message("error.context.has.changed");
    }
    else if (throwable instanceof VMDisconnectedException || throwable instanceof RejectedExecutionException) {
      message = JavaDebuggerBundle.message("error.vm.disconnected");
    }
    else {
      message = JavaDebuggerBundle.message("internal.debugger.error");
      LOG.error(new Throwable(throwable));
    }
    return descriptor.setValueLabelFailed(new EvaluateException(message));
  }

  @Override
  public Icon setValueIcon(Icon icon) {
    return myValueIcon = icon;
  }

  public @Nullable Icon getValueIcon() {
    return myValueIcon;
  }

  public @Nullable Icon getInlayIcon() {
    return myInlayIcon;
  }

  public void setInlayIcon(@Nullable Icon icon) {
    myInlayIcon = icon;
  }

  public String calcValueName() {
    String name = getName();
    NodeDescriptorNameAdjuster nameAdjuster = NodeDescriptorNameAdjuster.findFor(this);
    if (nameAdjuster != null) {
      return nameAdjuster.fixName(name, this);
    }
    return name;
  }

  public @Nullable String getDeclaredType() {
    return null;
  }

  @Override
  public void displayAs(NodeDescriptor descriptor) {
    if (descriptor instanceof ValueDescriptorImpl valueDescriptor) {
      myRenderer = valueDescriptor.myRenderer;
      myRenderersChangedFlow.tryEmit(Unit.INSTANCE);
    }
    super.displayAs(descriptor);
  }

  @ApiStatus.Internal
  public Flow<@Nullable Renderer> getLastRendererFlow() {
    return CoroutineUtilsKt.mapFlow(myRenderersChangedFlow, _ -> getLastRenderer());
  }

  public Renderer getLastRenderer() {
    return myRenderer != null ? myRenderer : myAutoRenderer;
  }

  public Renderer getLastLabelRenderer() {
    Renderer lastRenderer = getLastRenderer();
    if (lastRenderer instanceof CompoundReferenceRenderer renderer) {
      lastRenderer = renderer.getLabelRenderer();
    }
    return lastRenderer;
  }

  public CompletableFuture<NodeRenderer> getChildrenRenderer(DebugProcessImpl debugProcess) {
    if (OnDemandRenderer.isOnDemandForced(debugProcess)) {
      return myInitFuture.thenApply(_ -> DebugProcessImpl.getDefaultRenderer(getValue()));
    }
    return getRenderer(debugProcess);
  }

  public CompletableFuture<NodeRenderer> getRenderer(DebugProcessImpl debugProcess) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    return myInitFuture
      .thenCompose(_ -> DebuggerUtilsAsync.type(getValue()))
      .thenCompose(type -> getRenderer(type, debugProcess));
  }

  protected final CompletableFuture<NodeRenderer> getRenderer(Type type, DebugProcessImpl debugProcess) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    CompletableFuture<Boolean> customCheck = CompletableFuture.completedFuture(false);
    if (type != null && myRenderer != null) {
      customCheck = myRenderer.isApplicableAsync(type);
    }
    return customCheck.thenCompose(custom -> {
      DebuggerManagerThreadImpl.assertIsManagerThread();
      if (custom) {
        return CompletableFuture.completedFuture(myRenderer);
      }
      else {
        return DebuggerUtilsAsync.reschedule(debugProcess.getAutoRendererAsync(type))
          .thenApply(r -> {
            myAutoRenderer = r;
            myRenderersChangedFlow.tryEmit(Unit.INSTANCE);
            return r;
          });
      }
    });
  }

  public void setRenderer(NodeRenderer renderer) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    myRenderer = renderer;
    myAutoRenderer = null;
    myRenderersChangedFlow.tryEmit(Unit.INSTANCE);
  }


  //returns expression that evaluates tree to this descriptor
  public @NotNull CompletableFuture<PsiElement> getTreeEvaluation(JavaValue value, DebuggerContextImpl context) throws EvaluateException {
    JavaValue parent = value.getParent();
    if (parent != null) {
      ValueDescriptorImpl vDescriptor = parent.getDescriptor();

      return vDescriptor.getTreeEvaluation(parent, context).thenCompose(parentEvaluation -> {
        if (!(parentEvaluation instanceof PsiExpression)) {
          return CompletableFuture.completedFuture(null);
        }

        return vDescriptor.getChildrenRenderer(context.getDebugProcess())
          .thenApply(childrenRenderer -> {
            try {
              // A renderer child, such as the value of a Map entry, has a runtime type but no static type, which means
              // that `getDeclaredType()` will return the runtime type.
              // In `substituteThis`, the runtime type would lead to a skipped cast, which would cause incorrect expressions to be rendered.
              // Instead, we use `null` which means `substituteThis` decides the cast from the static type of the parent expression.
              String declaredType = vDescriptor instanceof UserExpressionDescriptorImpl ? null : vDescriptor.getDeclaredType();
              return ReadAction.compute(() -> DebuggerTreeNodeExpression.substituteThis(
                childrenRenderer.getChildValueExpression(new DebuggerTreeNodeMock(value), context),
                ((PsiExpression)parentEvaluation), vDescriptor.getValue(), declaredType
              ));
            }
            catch (EvaluateException e) {
              throw new CompletionException(e);
            }
          });
      });
    }

    Promise<PsiElement> res;
    try {
      PsiElement result = ReadAction.nonBlocking(() -> getDescriptorEvaluation(context)).executeSynchronously();
      res = Promises.resolvedPromise(result);
    }
    catch (Exception wrapper) {
      if (!(wrapper.getCause() instanceof EvaluateException)) throw wrapper;
      if (!(wrapper.getCause() instanceof NeedMarkException e)) throw (EvaluateException)wrapper.getCause();

      XValueMarkers<?, ?> markers = DebuggerUtilsImpl.getValueMarkers(context.getDebugProcess());
      if (markers != null) {
        ValueMarkup existing = markers.getMarkup(value);
        String markName;
        Promise<Object> promise;
        if (existing != null) {
          markName = existing.getText();
          promise = Promises.resolvedPromise();
        }
        else {
          markName = e.getMarkName();
          promise = markers.markValue(value, new ValueMarkup(markName, new JBColor(0, 0), null));
        }
        res = promise.then(_ -> ReadAction.nonBlocking(() -> JavaPsiFacade.getElementFactory(myProject)
          .createExpressionFromText(markName + CodeFragmentFactoryContextWrapper.DEBUG_LABEL_SUFFIX,
                                    context.getContextElement())).executeSynchronously());
      }
      else {
        res = Promises.resolvedPromise(null);
      }
    }
    return Promises.asCompletableFuture(res);
  }

  protected static class NeedMarkException extends EvaluateException {
    private final String myMarkName;

    public NeedMarkException(ObjectReference reference) {
      super(null);
      myMarkName = NamesUtils.getUniqueName(reference).replace("@", "");
    }

    @Override
    public Throwable fillInStackTrace() {
      return this;
    }

    public String getMarkName() {
      return myMarkName;
    }
  }

  private static class DebuggerTreeNodeMock implements DebuggerTreeNode {
    private final JavaValue value;

    DebuggerTreeNodeMock(JavaValue value) {
      this.value = value;
    }

    @Override
    public DebuggerTreeNode getParent() {
      return new DebuggerTreeNodeMock(value.getParent());
    }

    @Override
    public ValueDescriptorImpl getDescriptor() {
      return value.getDescriptor();
    }

    @Override
    public Project getProject() {
      return value.getProject();
    }
  }

  //returns expression that evaluates descriptor value
  //use 'this' to reference parent node
  //for ex. FieldDescriptorImpl should return
  //this.fieldName
  @Override
  public abstract PsiExpression getDescriptorEvaluation(DebuggerContext context) throws EvaluateException;

  public static String getIdLabel(ObjectReference objRef) {
    return calcIdLabel(objRef, null, null);
  }

  public static @Nullable String calcIdLabel(ValueDescriptor descriptor, @NotNull DescriptorLabelListener labelListener) {
    Value value = descriptor.getValue();
    if (!(value instanceof ObjectReference reference)) {
      return null;
    }
    return calcIdLabel(reference, descriptor, labelListener);
  }

  private static @Nullable String calcIdLabel(ObjectReference objRef,
                                              @Nullable ValueDescriptor descriptor,
                                              @Nullable DescriptorLabelListener labelListener) {
    final ClassRenderer classRenderer = NodeRendererSettings.getInstance().getClassRenderer();
    if (objRef instanceof StringReference && !classRenderer.SHOW_STRINGS_TYPE) {
      return null;
    }
    StringBuilder buf = new StringBuilder();
    final boolean showConcreteType =
      !classRenderer.SHOW_DECLARED_TYPE ||
      (!(objRef instanceof StringReference) && !(objRef instanceof ClassObjectReference) && !isEnumConstant(objRef));
    if (showConcreteType || classRenderer.SHOW_OBJECT_ID) {
      //buf.append('{');
      if (showConcreteType) {
        buf.append(classRenderer.renderTypeName(objRef.type().name()));
      }
      if (classRenderer.SHOW_OBJECT_ID) {
        buf.append('@');
        if (ApplicationManager.getApplication().isUnitTestMode()) {
          buf.append("uniqueID");
        }
        else {
          buf.append(objRef.uniqueID());
        }
      }
      //buf.append('}');
    }

    if (objRef instanceof ArrayReference reference) {
      int idx = buf.indexOf("[");
      if (idx >= 0) {
        if (labelListener == null || descriptor == null) {
          buf.insert(idx + 1, reference.length());
        }
        else {
          CompletableFuture<String> asyncId = DebuggerUtilsAsync.length(reference)
            .thenApply(length -> buf.insert(idx + 1, length).toString());
          if (asyncId.isDone()) {
            return asyncId.join();
          }
          else {
            DescriptorLabelListener updateListener = startLabelUpdate(descriptor, labelListener);
            asyncId
              .thenAccept(descriptor::setIdLabel)
              .whenComplete((_, _) -> updateListener.labelChanged());
          }
        }
      }
    }

    return buf.toString();
  }

  private static boolean isEnumConstant(final ObjectReference objRef) {
    try {
      Type type = objRef.type();
      return type instanceof ClassType classType && classType.isEnum();
    }
    catch (ObjectCollectedException ignored) {
    }
    return false;
  }

  public boolean canSetValue() {
    return isValueReady() && isLvalue();
  }

  @ApiStatus.Internal
  public CompletableFuture<Boolean> canSetValueAsync() {
    return myInitFuture.thenApply(_ -> isLvalue());
  }

  public XValueModifier getModifier(JavaValue value) {
    return null;
  }

  public String getIdLabel() {
    return myIdLabel;
  }

  @Override
  public void setIdLabel(String idLabel) {
    myIdLabel = idLabel;
  }

  public String getValueLabel() {
    String label = getIdLabel();
    if (!StringUtil.isEmpty(label)) {
      return '{' + label + '}' + getValueText();
    }
    return getValueText();
  }

  public @NotNull String getValueText() {
    return StringUtil.notNullize(myValueText);
  }

  //Context is set to null
  @Override
  public void clear() {
    super.clear();
    setValueLabel("");
    myIsExpandable = false;
  }

  public boolean canMark() {
    if (!isValueReady()) {
      return false;
    }
    return getValue() instanceof ObjectReference;
  }

  public Project getProject() {
    return myProject;
  }

  public @NotNull String getDeclaredTypeLabel() {
    ClassRenderer classRenderer = NodeRendererSettings.getInstance().getClassRenderer();
    if (classRenderer.SHOW_DECLARED_TYPE) {
      String declaredType = getDeclaredType();
      if (!StringUtil.isEmpty(declaredType)) {
        return ": " + classRenderer.renderTypeName(declaredType);
      }
    }
    return "";
  }

  public EvaluationContextImpl getStoredEvaluationContext() {
    return myStoredEvaluationContext;
  }

  private static class DelayedDescriptorLabelListener implements DescriptorLabelListener {
    private final DescriptorLabelListener myLabelListener;
    private volatile boolean started = false;
    private volatile boolean fired = false;

    DelayedDescriptorLabelListener(DescriptorLabelListener labelListener) {
      myLabelListener = labelListener;
    }

    @Override
    public void labelChanged() {
      fired = true;
      if (started) {
        myLabelListener.labelChanged();
      }
    }

    public void start() {
      started = true;
      if (fired) {
        myLabelListener.labelChanged();
      }
    }
  }
}

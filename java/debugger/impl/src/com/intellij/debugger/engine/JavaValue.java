// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine;

import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.actions.JavaReferringObjectsValue;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl;
import com.intellij.debugger.engine.evaluation.TextWithImports;
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl;
import com.intellij.debugger.engine.evaluation.expression.Modifier;
import com.intellij.debugger.engine.events.DebuggerCommandImpl;
import com.intellij.debugger.engine.events.SuspendContextCommandImpl;
import com.intellij.debugger.impl.DebuggerContextImpl;
import com.intellij.debugger.impl.DebuggerUtilsAsync;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.debugger.jdi.MethodBytecodeUtil;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.debugger.memory.agent.MemoryAgent;
import com.intellij.debugger.memory.agent.MemoryAgentPathsToClosestGCRootsProvider;
import com.intellij.debugger.settings.DebuggerSettings;
import com.intellij.debugger.ui.impl.DebuggerTreeRenderer;
import com.intellij.debugger.ui.impl.watch.DebuggerTreeNodeExpression;
import com.intellij.debugger.ui.impl.watch.MessageDescriptor;
import com.intellij.debugger.ui.impl.watch.NodeDescriptorProvider;
import com.intellij.debugger.ui.impl.watch.NodeManagerImpl;
import com.intellij.debugger.ui.impl.watch.ThisDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.WatchItemDescriptor;
import com.intellij.debugger.ui.tree.ArrayElementDescriptor;
import com.intellij.debugger.ui.tree.DebuggerTreeNode;
import com.intellij.debugger.ui.tree.FieldDescriptor;
import com.intellij.debugger.ui.tree.NodeDescriptor;
import com.intellij.debugger.ui.tree.NodeDescriptorFactory;
import com.intellij.debugger.ui.tree.NodeManager;
import com.intellij.debugger.ui.tree.ValueDescriptor;
import com.intellij.debugger.ui.tree.render.ArrayRenderer;
import com.intellij.debugger.ui.tree.render.ChildrenBuilder;
import com.intellij.debugger.ui.tree.render.CompoundReferenceRenderer;
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener;
import com.intellij.debugger.ui.tree.render.NodeRenderer;
import com.intellij.debugger.ui.tree.render.OnDemandRenderer;
import com.intellij.debugger.ui.tree.render.Renderer;
import com.intellij.debugger.ui.tree.render.XValuePresentationProvider;
import com.intellij.lang.Language;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiClass;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ThreeState;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.xdebugger.Obsolescent;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.evaluation.XInstanceEvaluator;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink;
import com.intellij.xdebugger.frame.XDescriptor;
import com.intellij.xdebugger.frame.XFullValueEvaluator;
import com.intellij.xdebugger.frame.XInlineDebuggerDataCallback;
import com.intellij.xdebugger.frame.XNamedValue;
import com.intellij.xdebugger.frame.XNavigatable;
import com.intellij.xdebugger.frame.XPinToTopData;
import com.intellij.xdebugger.frame.XReferrersProvider;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XValue;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueModifier;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.frame.XValuePlace;
import com.intellij.xdebugger.frame.presentation.XErrorValuePresentation;
import com.intellij.xdebugger.frame.presentation.XValuePresentation;
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl;
import com.intellij.xdebugger.impl.pinned.items.PinToTopMemberValue;
import com.intellij.xdebugger.impl.pinned.items.PinToTopParentValue;
import com.intellij.xdebugger.impl.ui.XValueTextProvider;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeEx;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeImpl;
import com.intellij.xdebugger.impl.ui.visualizedtext.VisualizedTextPopupUtil;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayType;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.ClassNotPreparedException;
import com.sun.jdi.ClassType;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.Type;
import kotlin.Unit;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import javax.swing.Icon;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class JavaValue extends XNamedValue implements NodeDescriptorProvider, XValueTextProvider,
                                                      PinToTopParentValue, PinToTopMemberValue {
  private static final Logger LOG = Logger.getInstance(JavaValue.class);

  private final boolean myCanBePinned;
  private final JavaValue myParent;
  private final @NotNull ValueDescriptorImpl myValueDescriptor;
  private final @NotNull EvaluationContextImpl myEvaluationContext;
  private final NodeManagerImpl myNodeManager;
  private final boolean myContextSet;
  private final CompletableFuture<XDescriptor> myXDescriptorFuture;
  private final CompletableFuture<XPinToTopData> myPinToTopDataFuture;

  protected JavaValue(JavaValue parent,
                      @NotNull ValueDescriptorImpl valueDescriptor,
                      @NotNull EvaluationContextImpl evaluationContext,
                      NodeManagerImpl nodeManager,
                      boolean contextSet) {
    this(parent, valueDescriptor.calcValueName(), valueDescriptor, evaluationContext, nodeManager, contextSet);
  }

  protected JavaValue(JavaValue parent,
                      String name,
                      @NotNull ValueDescriptorImpl valueDescriptor,
                      @NotNull EvaluationContextImpl evaluationContext,
                      NodeManagerImpl nodeManager,
                      boolean contextSet) {
    super(name);
    myParent = parent;
    myValueDescriptor = valueDescriptor;
    myEvaluationContext = evaluationContext;
    myNodeManager = nodeManager;
    myContextSet = contextSet;
    myCanBePinned = doComputeCanBePinned();
    myXDescriptorFuture = myValueDescriptor.getInitFuture()
      .thenCompose(_ -> {
        return JavaValueUtilsKt.getJavaValueXDescriptor(this);
      });
    myPinToTopDataFuture = myValueDescriptor.getInitFuture()
      .thenCompose(_ -> JavaValueUtilsKt.getJavaValuePinToTopData(this));
  }

  @Override
  public @Nullable String getTag() {
    Type type = myValueDescriptor.getType();
    return type == null ? null : type.name();
  }

  @Override
  public @Nullable CompletableFuture<XPinToTopData> getPinToTopDataFuture() {
    return myPinToTopDataFuture;
  }

  @Override
  public boolean canBePinned() {
    return myCanBePinned;
  }

  private boolean doComputeCanBePinned() {
    if (myValueDescriptor instanceof ArrayElementDescriptor) {
      return false;
    }
    return myParent != null;
  }

  public static JavaValue create(JavaValue parent,
                                 @NotNull ValueDescriptorImpl valueDescriptor,
                                 @NotNull EvaluationContextImpl evaluationContext,
                                 NodeManagerImpl nodeManager,
                                 boolean contextSet) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    return new JavaValue(parent, valueDescriptor, evaluationContext, nodeManager, contextSet);
  }

  static JavaValue create(@NotNull ValueDescriptorImpl valueDescriptor,
                          @NotNull EvaluationContextImpl evaluationContext,
                          NodeManagerImpl nodeManager) {
    return create(null, valueDescriptor, evaluationContext, nodeManager, false);
  }

  public JavaValue getParent() {
    return myParent;
  }

  @Override
  public @NotNull ValueDescriptorImpl getDescriptor() {
    return myValueDescriptor;
  }

  public @NotNull EvaluationContextImpl getEvaluationContext() {
    return myEvaluationContext;
  }

  public NodeManagerImpl getNodeManager() {
    return myNodeManager;
  }

  private boolean isOnDemand() {
    return OnDemandRenderer.ON_DEMAND_CALCULATED.isIn(myValueDescriptor);
  }

  private boolean isCalculated() {
    return OnDemandRenderer.isCalculated(myValueDescriptor);
  }

  @Override
  public void computePresentation(final @NotNull XValueNode node, @NotNull XValuePlace place) {
    if (isOnDemand() && !isCalculated()) {
      myValueDescriptor.applyOnDemandPresentation(node);
      return;
    }
    myEvaluationContext.getManagerThread().schedule(new SuspendContextCommandImpl(myEvaluationContext.getSuspendContext()) {
      @Override
      public Priority getPriority() {
        return Priority.NORMAL;
      }

      @Override
      protected void commandCancelled() {
        node.setPresentation(null, new XErrorValuePresentation(JavaDebuggerBundle.message("error.context.has.changed")), false);
        cancelInitFuture();
      }

      @Override
      public void contextAction(@NotNull SuspendContextImpl suspendContext) {
        if (node.isObsolete()) {
          cancelInitFuture();
          return;
        }
        if (!myContextSet) {
          myValueDescriptor.setContext(myEvaluationContext);
        }
        myValueDescriptor.updateRepresentationNoNotify(myEvaluationContext, new DescriptorLabelListener() {
          @Override
          public void labelChanged() {
            Icon nodeIcon = place == XValuePlace.TOOLTIP
                            ? myValueDescriptor.getValueIcon()
                            : DebuggerTreeRenderer.getValueIcon(myValueDescriptor, myParent != null ? myParent.getDescriptor() : null);

            Icon inlayIcon = myValueDescriptor.getInlayIcon();
            if (node instanceof XValueNodeEx xValueNode) {
              xValueNode.setInlayIcon(inlayIcon);
            }
            XValuePresentation presentation = createPresentation(myValueDescriptor);
            node.setPresentation(nodeIcon, presentation, myValueDescriptor.isExpandable());
            scheduleCommand(myEvaluationContext, node, new SuspendContextCommandImpl(suspendContext) {
              @Override
              public void contextAction(@NotNull SuspendContextImpl suspendContext) {
                initFullValueEvaluator();
              }
            });
          }

          private void initFullValueEvaluator() {
            Renderer lastRenderer = myValueDescriptor.getLastRenderer();
            boolean fullEvaluatorSet = setFullValueEvaluator(lastRenderer);
            if (!fullEvaluatorSet && lastRenderer instanceof CompoundReferenceRenderer renderer) {
              fullEvaluatorSet = setFullValueEvaluator(renderer.getLabelRenderer());
            }
            if (!fullEvaluatorSet) {
              String text = myValueDescriptor.getValueText();
              if (text.length() > XValueNode.MAX_VALUE_LENGTH) {
                node.setFullValueEvaluator(new JavaFullValueEvaluator(myEvaluationContext) {
                  @Override
                  public void evaluate(final @NotNull XFullValueEvaluationCallback callback) {
                    final ValueDescriptorImpl fullValueDescriptor = myValueDescriptor.getFullValueDescriptor();
                    fullValueDescriptor.updateRepresentation(myEvaluationContext, new DescriptorLabelListener() {
                      @Override
                      public void labelChanged() {
                        callback.evaluated(fullValueDescriptor.getValueText());
                      }
                    });
                  }
                });
              }
              else if (VisualizedTextPopupUtil.isVisualizable(text)) {
                node.setFullValueEvaluator(new XFullValueEvaluator() {
                  @Override
                  public void startEvaluation(@NotNull XFullValueEvaluationCallback callback) {
                    callback.evaluated(text);
                  }
                });
              }
            }
          }

          private boolean setFullValueEvaluator(Renderer renderer) {
            if (renderer instanceof FullValueEvaluatorProvider provider) {
              XFullValueEvaluator evaluator = provider.getFullValueEvaluator(node, myEvaluationContext, myValueDescriptor);
              if (evaluator != null) {
                node.setFullValueEvaluator(evaluator);
                return true;
              }
            }
            return false;
          }
        });
      }

      private void cancelInitFuture() {
        var future = myValueDescriptor.getInitFuture();
        if (!future.isDone()) {
          future.cancel(false);
        }
      }
    });
  }

  public static XValuePresentation createPresentation(ValueDescriptorImpl descriptor) {
    Renderer lastLabelRenderer = descriptor.getLastLabelRenderer();
    if (lastLabelRenderer instanceof XValuePresentationProvider presentationProvider) {
      return presentationProvider.getPresentation(descriptor);
    }
    return new JavaValuePresentation(descriptor);
  }

  public abstract static class JavaFullValueEvaluator extends XFullValueEvaluator {
    protected final EvaluationContextImpl myEvaluationContext;

    public JavaFullValueEvaluator(@NotNull @Nls String linkText, EvaluationContextImpl evaluationContext) {
      super(linkText);
      myEvaluationContext = evaluationContext;
    }

    public JavaFullValueEvaluator(EvaluationContextImpl evaluationContext) {
      myEvaluationContext = evaluationContext;
    }

    public abstract void evaluate(@NotNull XFullValueEvaluationCallback callback) throws Exception;

    protected EvaluationContextImpl getEvaluationContext() {
      return myEvaluationContext;
    }

    @Override
    public void startEvaluation(final @NotNull XFullValueEvaluationCallback callback) {
      if (callback.isObsolete()) return;
      myEvaluationContext.getManagerThread().schedule(new SuspendContextCommandImpl(myEvaluationContext.getSuspendContext()) {
        @Override
        public Priority getPriority() {
          return Priority.NORMAL;
        }

        @Override
        protected void commandCancelled() {
          callback.errorOccurred(JavaDebuggerBundle.message("error.context.has.changed"));
        }

        @Override
        public void contextAction(@NotNull SuspendContextImpl suspendContext) throws Exception {
          if (callback.isObsolete()) return;
          evaluate(callback);
        }
      });
    }
  }

  @Override
  public void computeChildren(final @NotNull XCompositeNode node) {
    computeChildren(-1, 0, node);
  }

  /**
   * Computes the children like {@link #computeChildren(XCompositeNode)}, but from the element {@code startIndex} when an
   * {@link ArrayRenderer} builds them (an array, or a collection shown as its {@code toArray()}): one page, then
   * {@link XCompositeNode#tooManyChildren}. A start at or past the end gives no children. Any other value computes its
   * children from the first.
   */
  @ApiStatus.Internal
  public void computeChildrenFrom(int startIndex, @NotNull XCompositeNode node) {
    computeChildren(-1, Math.max(0, startIndex), node);
  }

  private void computeChildren(int remainingElements, int startIndex, final @NotNull XCompositeNode node) {
    myValueDescriptor.getInitFuture().thenRun(() -> {
      scheduleCommand(myEvaluationContext, node, new SuspendContextCommandImpl(myEvaluationContext.getSuspendContext()) {
        @Override
        public Priority getPriority() {
          return Priority.NORMAL;
        }

        @Override
        public void contextAction(@NotNull SuspendContextImpl suspendContext) {
          myValueDescriptor.getChildrenRenderer(myEvaluationContext.getDebugProcess())
            .thenAccept(r -> {
              r.buildChildren(myValueDescriptor.getValue(), new MyChildrenBuilder(remainingElements, startIndex, node), myEvaluationContext);
            });
        }
      });
    });
  }

  private class MyChildrenBuilder implements ChildrenBuilder {
    private final int remainingElements;
    private final int startIndex;
    private final @NotNull XCompositeNode node;

    MyChildrenBuilder(int remainingElements, int startIndex, @NotNull XCompositeNode node) {
      this.remainingElements = remainingElements;
      this.startIndex = startIndex;
      this.node = node;
    }

    @Override
    public NodeDescriptorFactory getDescriptorManager() {
      return myNodeManager;
    }

    @Override
    public NodeManager getNodeManager() {
      return myNodeManager;
    }

    @Override
    public ValueDescriptor getParentDescriptor() {
      return myValueDescriptor;
    }

    @Override
    public void initChildrenArrayRenderer(ArrayRenderer renderer, int arrayLength) {
      renderer.START_INDEX = startIndex;
      if (remainingElements >= 0) {
        renderer.START_INDEX = Math.max(0, arrayLength - remainingElements);
      }
    }

    @Override
    public void addChildren(List<? extends DebuggerTreeNode> nodes, boolean last) {
      XValueChildrenList childrenList = XValueChildrenList.EMPTY;
      if (!nodes.isEmpty()) {
        childrenList = new XValueChildrenList(nodes.size());
        for (DebuggerTreeNode treeNode : nodes) {
          NodeDescriptor descriptor = treeNode.getDescriptor();
          if (descriptor instanceof ValueDescriptorImpl valueDescriptor) {
            // Value is calculated already in NodeManagerImpl
            childrenList.add(create(JavaValue.this, valueDescriptor, myEvaluationContext, myNodeManager, false));
          }
          else if (descriptor instanceof MessageDescriptor) {
            childrenList.add(
              new JavaStackFrame.DummyMessageValueNode(descriptor.getLabel(),
                                                       DebuggerTreeRenderer.getDescriptorIcon(descriptor)));
          }
        }
      }
      node.addChildren(childrenList, last);
    }

    @Override
    public void setChildren(List<? extends DebuggerTreeNode> nodes) {
      addChildren(nodes, true);
    }

    @Override
    public void setMessage(@NotNull String message,
                           @Nullable Icon icon,
                           @NotNull SimpleTextAttributes attributes,
                           @Nullable XDebuggerTreeNodeHyperlink link) {
      node.setMessage(message, icon, attributes, link);
    }

    @Override
    public void addChildren(@NotNull XValueChildrenList children, boolean last) {
      node.addChildren(children, last);
    }

    @Override
    public void tooManyChildren(int remaining) {
      node.tooManyChildren(remaining, () -> computeChildren(remaining, 0, node));
    }

    @Override
    public void tooManyChildren(int remaining, @NotNull Runnable addNextChildren) {
      node.tooManyChildren(remaining, addNextChildren);
    }

    @Override
    public void setAlreadySorted(boolean alreadySorted) {
      node.setAlreadySorted(alreadySorted);
    }

    @Override
    public void setErrorMessage(@NotNull String errorMessage) {
      node.setErrorMessage(errorMessage);
    }

    @Override
    public void setErrorMessage(@NotNull String errorMessage, @Nullable XDebuggerTreeNodeHyperlink link) {
      node.setErrorMessage(errorMessage, link);
    }

    @Override
    public boolean isObsolete() {
      return node.isObsolete();
    }
  }

  protected static boolean scheduleCommand(@NotNull EvaluationContextImpl evaluationContext,
                                           final @NotNull Obsolescent node,
                                           @NotNull SuspendContextCommandImpl command) {
    if (node.isObsolete()) {
      return false;
    }
    SuspendContextImpl suspendContext = evaluationContext.getSuspendContext();
    suspendContext.getManagerThread().schedule(new SuspendContextCommandImpl(suspendContext) {
      @Override
      public void contextAction(@NotNull SuspendContextImpl suspendContext) throws Exception {
        if (node.isObsolete()) {
          return;
        }
        command.contextAction(suspendContext);
      }

      @Override
      protected void commandCancelled() {
        if (node instanceof XCompositeNode compositeNode) {
          compositeNode.setErrorMessage(JavaDebuggerBundle.message("error.context.has.changed"));
        }
        else if (node instanceof XValueNode valueNode) {
          valueNode.setPresentation(null, new XErrorValuePresentation(JavaDebuggerBundle.message("error.context.has.changed")), false);
        }
        else {
          LOG.error("Unknown node type: " + node);
        }
      }
    });
    return true;
  }

  @Override
  public void computeSourcePosition(final @NotNull XNavigatable navigatable) {
    AtomicBoolean computed = new AtomicBoolean(false);
    JavaValueUtilsKt.scheduleSourcePositionCompute(myEvaluationContext, myValueDescriptor, false, xPos -> {
      if (computed.compareAndSet(false, true)) {
        navigatable.setSourcePosition(xPos);
      }
      return Unit.INSTANCE;
    });
  }

  @Override
  public @NotNull ThreeState computeInlineDebuggerData(final @NotNull XInlineDebuggerDataCallback callback) {
    // show fields only for 'this' node
    if (myValueDescriptor instanceof FieldDescriptor && myParent != null && !(myParent.myValueDescriptor instanceof ThisDescriptorImpl)) {
      return ThreeState.NO;
    }
    JavaValueUtilsKt.scheduleSourcePositionCompute(myEvaluationContext, myValueDescriptor, true, xPos -> {
      callback.computed(xPos);
      return Unit.INSTANCE;
    });
    return ThreeState.YES;
  }

  private DebuggerContextImpl getDebuggerContext() {
    return myEvaluationContext.getDebugProcess().getDebuggerContext();
  }

  /**
   * The context of the frame this value was computed in: the session's when it is that frame, else a context of the
   * value's own frame, like {@link JavaStackFrame#getFrameDebuggerContext}. So the expression of a value of another frame
   * (a caller frame, a frame of another thread) is built and converted for that frame and its language.
   */
  private @NotNull DebuggerContextImpl getFrameDebuggerContext() {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    DebuggerContextImpl context = getDebuggerContext();
    StackFrameProxyImpl frameProxy = myEvaluationContext.getFrameProxy();
    if (frameProxy == null || !context.isInitialised() || frameProxy.equals(context.getFrameProxy())) {
      return context;
    }
    DebuggerContextImpl frameContext = DebuggerContextImpl.createDebuggerContext(
      myEvaluationContext.getDebugProcess().getSession(), myEvaluationContext.getSuspendContext(), frameProxy.threadProxy(), frameProxy);
    frameContext.initCaches();
    return frameContext;
  }

  public Project getProject() {
    return myValueDescriptor.getProject();
  }

  @Override
  public boolean canNavigateToTypeSource() {
    return true;
  }

  @Override
  public void computeTypeSourcePosition(final @NotNull XNavigatable navigatable) {
    if (myEvaluationContext.getSuspendContext().isResumed()) return;
    DebugProcessImpl debugProcess = myEvaluationContext.getDebugProcess();
    myEvaluationContext.getManagerThread().schedule(new NavigateCommand(getDebuggerContext(), myValueDescriptor, debugProcess, null) {
      @Override
      public Priority getPriority() {
        return Priority.HIGH;
      }

      @Override
      protected void doAction(final @Nullable SourcePosition sourcePosition) {
        if (sourcePosition != null) {
          ReadAction.nonBlocking(() -> navigatable.setSourcePosition(DebuggerUtilsEx.toXSourcePosition(sourcePosition)))
            .executeSynchronously();
        }
      }
    });
  }

  @Override
  public @NotNull CompletableFuture<XDescriptor> getXValueDescriptorAsync() {
    return myXDescriptorFuture;
  }

  @Override
  public @Nullable XValueModifier getModifier() {
    return myValueDescriptor.canSetValue() ? myValueDescriptor.getModifier(this) : null;
  }

  @ApiStatus.Internal
  @Override
  public @NotNull CompletableFuture<@Nullable XValueModifier> getModifierAsync() {
    return myValueDescriptor.canSetValueAsync().thenApply((canSetValue) -> canSetValue ? myValueDescriptor.getModifier(this) : null);
  }

  @Override
  public @NotNull CompletableFuture<Void> isReady() {
    return myValueDescriptor.getInitFuture();
  }

  private volatile XExpression evaluationExpression = null;

  @Override
  public @NotNull Promise<XExpression> calculateEvaluationExpression() {
    if (evaluationExpression != null) {
      return Promises.resolvedPromise(evaluationExpression);
    }
    else {
      // like the base XValue, resolve null when the value has no expression (e.g. Kotlin `<set-?>`)
      final AsyncPromise<XExpression> result = new AsyncPromise<>();
      myEvaluationContext.getManagerThread().schedule(new SuspendContextCommandImpl(myEvaluationContext.getSuspendContext()) {
        @Override
        public Priority getPriority() {
          return Priority.HIGH;
        }

        @Override
        public void contextAction(@NotNull SuspendContextImpl suspendContext) {
          try {
            DebuggerContextImpl frameContext = getFrameDebuggerContext();
            getDescriptor().getTreeEvaluation(JavaValue.this, frameContext)
              .whenComplete((psiExpression, ex) -> {
                if (ex != null) {
                  result.setResult(null);
                }
                else if (psiExpression != null) {
                  ReadAction.nonBlocking(() -> {
                    SourcePosition sourcePosition = frameContext.getSourcePosition();
                    DebuggerTreeNodeExpression.WatchRoot watchRoot = psiExpression.getUserData(DebuggerTreeNodeExpression.WATCH_ROOT_KEY);
                    // A tree evaluation built on a watch is converted to the language of the watch.
                    Language language = watchRoot != null ? watchRoot.language()
                                        : (sourcePosition != null) ? sourcePosition.getFile().getLanguage() : psiExpression.getLanguage();
                    TextWithImports convertedTextWithImports = TextWithImportsImpl.convertToLanguage(psiExpression, language);
                    XExpression res = TextWithImportsImpl.toXExpression(convertedTextWithImports);
                    // add runtime imports if any
                    Set<String> imports = psiExpression.getUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY);
                    if (imports != null && res != null) {
                      if (res.getCustomInfo() != null) {
                        imports.add(res.getCustomInfo());
                      }
                      res = new XExpressionImpl(res.getExpression(), res.getLanguage(), StringUtil.join(imports, ","), res.getMode());
                    }
                    evaluationExpression = res;
                    result.setResult(res);
                  }).executeSynchronously();
                }
                else {
                  result.setResult(null);
                }
              });
          }
          catch (EvaluateException e) {
            LOG.info(e);
            result.setResult(null);
          }
          catch (Throwable t) {
            // getTreeEvaluation may throw other exceptions; resolve so the promise does not stay pending
            result.setResult(null);
            rethrowControlFlowException(t);
            throw t;
          }
        }

        @Override
        protected void commandCancelled() {
          result.setError("Cancelled");
        }
      });
      return result;
    }
  }

  @Override
  public @Nullable String getValueText() {
    return myValueDescriptor.getValueText();
  }

  @Override
  public boolean shouldShowTextValue() {
    if (myValueDescriptor.isValueReady()) {
      return myValueDescriptor.isString();
    }
    return false;
  }

  @Override
  public @Nullable XReferrersProvider getReferrersProvider() {
    return new XReferrersProvider() {
      @Override
      public XValue getReferringObjectsValue() {
        ReferringObjectsProvider provider = ReferringObjectsProvider.BASIC_JDI;

        if (DebuggerSettings.getInstance().ENABLE_MEMORY_AGENT) {
          provider = new MemoryAgentPathsToClosestGCRootsProvider(
            MemoryAgent.DEFAULT_GC_ROOTS_PATHS_LIMIT,
            MemoryAgent.DEFAULT_GC_ROOTS_OBJECTS_LIMIT,
            provider
          );
        }

        return new JavaReferringObjectsValue(JavaValue.this, provider, null);
      }
    };
  }

  @Override
  public @Nullable XInstanceEvaluator getInstanceEvaluator() {
    return new XInstanceEvaluator() {
      @Override
      public void evaluate(final @NotNull XDebuggerEvaluator.XEvaluationCallback callback, final @NotNull XStackFrame frame) {
        myEvaluationContext.getManagerThread().schedule(new DebuggerCommandImpl() {
          @Override
          protected void commandCancelled() {
            callback.errorOccurred(JavaDebuggerBundle.message("error.context.has.changed"));
          }

          @Override
          protected void action() {
            ValueDescriptorImpl inspectDescriptor = myValueDescriptor;
            if (myValueDescriptor instanceof WatchItemDescriptor descriptor) {
              Modifier modifier = descriptor.getModifier();
              if (modifier != null) {
                NodeDescriptor item = modifier.getInspectItem(getProject());
                if (item != null) {
                  inspectDescriptor = (ValueDescriptorImpl)item;
                }
              }
            }
            EvaluationContextImpl evaluationContext = ((JavaStackFrame)frame).getFrameDebuggerContext(null).createEvaluationContext();
            if (evaluationContext != null) {
              callback.evaluated(create(inspectDescriptor, evaluationContext, myNodeManager));
            }
            else {
              callback.errorOccurred(JavaDebuggerBundle.message("error.context.not.available"));
            }
          }
        });
      }
    };
  }

  @ApiStatus.Internal
  public void setRenderer(NodeRenderer nodeRenderer) {
    setRenderer(nodeRenderer, null);
  }

  public void setRenderer(NodeRenderer nodeRenderer, @Nullable final XValueNodeImpl node) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    myValueDescriptor.setRenderer(nodeRenderer);
    reBuild(node);
  }

  public void reBuild(final @Nullable XValueNodeImpl node) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    if (node == null) {
      return;
    }
    node.invokeNodeUpdate(() -> {
      node.clearChildren();
      computePresentation(node, XValuePlace.TREE);
    });
  }

  private static class NavigateCommand extends SourcePositionCommand {
    NavigateCommand(final DebuggerContextImpl debuggerContext,
                    final ValueDescriptor descriptor,
                    final DebugProcessImpl debugProcess,
                    final AnActionEvent e) {
      super(debuggerContext, descriptor, debugProcess, e);
    }

    @Override
    protected NavigateCommand createRetryCommand() {
      return new NavigateCommand(myDebuggerContext, myDescriptor, myDebugProcess, myActionEvent);
    }

    @Override
    protected void doAction(final SourcePosition sourcePosition) {
      if (sourcePosition != null) {
        sourcePosition.navigate(true);
      }
    }
  }

  private abstract static class SourcePositionCommand extends SuspendContextCommandImpl {
    protected final DebuggerContextImpl myDebuggerContext;
    protected final ValueDescriptor myDescriptor;
    protected final DebugProcessImpl myDebugProcess;
    protected final AnActionEvent myActionEvent;

    SourcePositionCommand(final DebuggerContextImpl debuggerContext,
                          final ValueDescriptor descriptor,
                          final DebugProcessImpl debugProcess,
                          final AnActionEvent actionEvent) {
      super(debuggerContext.getSuspendContext());
      myDebuggerContext = debuggerContext;
      myDescriptor = descriptor;
      myDebugProcess = debugProcess;
      myActionEvent = actionEvent;
    }

    @Override
    public void contextAction(@NotNull SuspendContextImpl suspendContext) {
      try {
        doAction(calcPosition(myDescriptor, myDebugProcess));
      }
      catch (ClassNotLoadedException ex) {
        final String className = ex.className();
        if (loadClass(className) != null) {
          suspendContext.getManagerThread().schedule(createRetryCommand());
        }
      }
    }

    protected abstract SourcePositionCommand createRetryCommand();

    protected abstract void doAction(@Nullable SourcePosition sourcePosition);

    private ReferenceType loadClass(final String className) {
      final EvaluationContextImpl eContext = myDebuggerContext.createEvaluationContext();
      try {
        return myDebugProcess.loadClass(eContext, className, eContext.getClassLoader());
      }
      catch (Throwable ignored) {
      }
      return null;
    }

    private static SourcePosition calcPosition(final ValueDescriptor descriptor, final DebugProcessImpl debugProcess)
      throws ClassNotLoadedException {
      Type type = descriptor.getType();
      if (type == null) {
        return null;
      }

      try {
        if (type instanceof ArrayType arrayType) {
          type = arrayType.componentType();
        }
        if (type instanceof ClassType clsType) {

          Method lambdaMethod =
            MethodBytecodeUtil.getLambdaMethod(clsType, type.virtualMachine()::classesByName);
          Location location = lambdaMethod != null ? ContainerUtil.getFirstItem(DebuggerUtilsEx.allLineLocations(lambdaMethod)) : null;

          if (location == null) {
            location = ContainerUtil.getFirstItem(DebuggerUtilsAsync.allLineLocationsSync(clsType));
          }

          if (location != null) {
            SourcePosition position = debugProcess.getPositionManager().getSourcePosition(location);
            return ReadAction.compute(() -> {
              // adjust position for non-anonymous classes
              if (clsType.name().indexOf('$') < 0) {
                PsiClass classAt = JVMNameUtil.getClassAt(position);
                if (classAt != null) {
                  SourcePosition classPosition = SourcePosition.createFromElement(classAt);
                  if (classPosition != null) {
                    return classPosition;
                  }
                }
              }
              return position;
            });
          }
        }
      }
      catch (ClassNotPreparedException | AbsentInformationException e) {
        LOG.debug(e);
      }
      return null;
    }
  }
}

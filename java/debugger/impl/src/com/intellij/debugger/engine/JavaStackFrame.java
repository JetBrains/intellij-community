// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine;

import com.intellij.debugger.JavaDebuggerBundle;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.actions.ThreadDumpAction;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl;
import com.intellij.debugger.engine.evaluation.TextWithImports;
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl;
import com.intellij.debugger.engine.events.DebuggerContextCommandImpl;
import com.intellij.debugger.engine.requests.MethodReturnValue;
import com.intellij.debugger.impl.DebuggerContextImpl;
import com.intellij.debugger.impl.DebuggerSession;
import com.intellij.debugger.impl.DebuggerUtilsAsync;
import com.intellij.debugger.impl.DebuggerUtilsEx;
import com.intellij.debugger.jdi.DecompiledLocalVariable;
import com.intellij.debugger.jdi.JvmtiError;
import com.intellij.debugger.jdi.LocalVariableProxyImpl;
import com.intellij.debugger.jdi.LocalVariablesUtil;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.debugger.jdi.ThreadReferenceProxyImpl;
import com.intellij.debugger.settings.DebuggerSettings;
import com.intellij.debugger.settings.NodeRendererSettings;
import com.intellij.debugger.ui.impl.watch.FieldDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.MessageDescriptor;
import com.intellij.debugger.ui.impl.watch.NodeManagerImpl;
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.StaticDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl;
import com.intellij.debugger.ui.impl.watch.WatchItemDescriptor;
import com.intellij.debugger.ui.tree.ExtraDebugNodesProvider;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaRecursiveElementVisitor;
import com.intellij.psi.PsiArrayAccessExpression;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassInitializer;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDeclarationStatement;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiLambdaExpression;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XNamedValue;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XStackFrameUiPresentationContainer;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.frame.XValuePlace;
import com.intellij.xdebugger.frame.presentation.XValuePresentation;
import com.intellij.xdebugger.impl.ui.XDebuggerUIConstants;
import com.intellij.xdebugger.settings.XDebuggerSettingsManager;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.InternalException;
import com.sun.jdi.InvalidStackFrameException;
import com.sun.jdi.Location;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VoidValue;
import com.sun.jdi.event.ExceptionEvent;
import com.sun.jdi.event.MethodExitEvent;
import kotlinx.coroutines.flow.Flow;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public class JavaStackFrame extends XStackFrame implements JVMStackFrameInfoProvider {
  private static final Logger LOG = Logger.getInstance(JavaStackFrame.class);
  public static final DummyMessageValueNode LOCAL_VARIABLES_INFO_UNAVAILABLE_MESSAGE_NODE =
    new DummyMessageValueNode(MessageDescriptor.LOCAL_VARIABLES_INFO_UNAVAILABLE.getLabel(), XDebuggerUIConstants.INFORMATION_MESSAGE_ICON);

  private final DebugProcessImpl myDebugProcess;
  private final @Nullable XSourcePosition myXSourcePosition;
  private final NodeManagerImpl myNodeManager;
  private final @NotNull StackFrameDescriptorImpl myDescriptor;
  private JavaDebuggerEvaluator myEvaluator = null;
  private final String myEqualityObject;

  public JavaStackFrame(@NotNull StackFrameDescriptorImpl descriptor, boolean update) {
    myDescriptor = descriptor;
    myEqualityObject = update ? NodeManagerImpl.getContextKeyForFrame(myDescriptor.getFrameProxy()) : null;
    myDebugProcess = ((DebugProcessImpl)descriptor.getDebugProcess());
    myNodeManager = myDebugProcess.getXdebugProcess().getNodeManager();
    myXSourcePosition = DebuggerUtilsEx.toXSourcePosition(myDescriptor.getSourcePosition());
  }

  public @NotNull StackFrameDescriptorImpl getDescriptor() {
    return myDescriptor;
  }

  @Override
  public @Nullable XDebuggerEvaluator getEvaluator() {
    if (myEvaluator == null) {
      myEvaluator = new JavaDebuggerEvaluator(myDebugProcess, this);
    }
    return myEvaluator;
  }

  @ApiStatus.Internal
  @Override
  public boolean isDocumentEvaluator() {
    return true;
  }

  @Override
  public @Nullable XSourcePosition getSourcePosition() {
    return myXSourcePosition;
  }

  @Override
  public void customizeTextPresentation(@NotNull ColoredTextContainer component) {
    Location location = myDescriptor.getLocation();
    if (location == null) {
      return;
    }
    //noinspection HardCodedStringLiteral
    component.append(ThreadDumpAction.renderLocation(location), SimpleTextAttributes.REGULAR_ATTRIBUTES);
  }

  @Override
  public void customizePresentation(@NotNull ColoredTextContainer component) {
    StackFrameDescriptorImpl selectedDescriptor = getSelectedDescriptor();
    JavaFramesListRenderer.customizePresentation(myDescriptor, component, selectedDescriptor);
  }

  @Override
  public @NotNull Flow<@NotNull XStackFrameUiPresentationContainer> customizePresentation() {
    StackFrameDescriptorImpl selectedDescriptor = getSelectedDescriptor();
    return JavaFramesListRendererUtilsKt.computeUiPresentation(myDescriptor, selectedDescriptor);
  }

  private StackFrameDescriptorImpl getSelectedDescriptor() {
    StackFrameDescriptorImpl result = null;
    DebuggerSession session = myDebugProcess.getSession();
    if (session != null) {
      XDebugSession xSession = session.getXDebugSession();
      if (xSession != null) {
        XStackFrame frame = xSession.getCurrentStackFrame();
        if (frame instanceof JavaStackFrame stackFrame) {
          result = stackFrame.getDescriptor();
        }
      }
    }
    return result;
  }

  @Override
  public void computeChildren(final @NotNull XCompositeNode node) {
    if (node.isObsolete()) return;
    DebuggerContextImpl debuggerContext = myDebugProcess.getDebuggerContext();
    Objects.requireNonNull(debuggerContext.getManagerThread()).schedule(
      new DebuggerContextCommandImpl(debuggerContext, myDescriptor.getFrameProxy().threadProxy()) {
        @Override
        public @NotNull Priority getPriority() {
          return Priority.NORMAL;
        }

        @Override
        public void threadAction(@NotNull SuspendContextImpl suspendContext) {
          if (node.isObsolete()) return;
          XValueChildrenList children = new XValueChildrenList();
          buildVariablesThreadAction(getFrameDebuggerContext(getDebuggerContext()), children, node);
          node.addChildren(children, true);
        }

        @Override
        protected void commandCancelled() {
          if (!node.isObsolete()) {
            node.addChildren(XValueChildrenList.EMPTY, true);
          }
        }
      }
    );
  }

  DebuggerContextImpl getFrameDebuggerContext(@Nullable DebuggerContextImpl context) {
    DebuggerManagerThreadImpl.assertIsManagerThread();
    if (context == null) {
      context = myDebugProcess.getDebuggerContext();
    }
    if (context.getFrameProxy() != getStackFrameProxy()) {
      SuspendManager suspendManager = myDebugProcess.getSuspendManager();
      ThreadReferenceProxyImpl thread = getStackFrameProxy().threadProxy();
      SuspendContextImpl pausedSuspendingContext = SuspendManagerUtil.getPausedSuspendingContext(suspendManager, thread);
      SuspendContextImpl threadSuspendContext =
        pausedSuspendingContext != null ? pausedSuspendingContext : SuspendManagerUtil.findContextByThread(suspendManager, thread);

      context = DebuggerContextImpl.createDebuggerContext(
        myDebugProcess.mySession,
        threadSuspendContext,
        thread,
        getStackFrameProxy());
      context.setPositionCache(myDescriptor.getSourcePosition());
      context.initCaches();
    }
    return context;
  }

  protected @Nullable XNamedValue createThisNode(EvaluationContextImpl evaluationContext) {
    ObjectReference thisObjectReference = myDescriptor.getThisObject();
    if (thisObjectReference != null) {
      return JavaValue.create(myNodeManager.getThisDescriptor(null, thisObjectReference), evaluationContext, myNodeManager);
    }
    return null;
  }

  /**
   * Creates the group of the static fields of the class of the frame.
   */
  @ApiStatus.Internal
  protected @NotNull JavaStaticGroup createStaticGroup(@NotNull StaticDescriptorImpl staticDescriptor,
                                                       @NotNull EvaluationContextImpl evaluationContext,
                                                       @NotNull NodeManagerImpl nodeManager) {
    return new JavaStaticGroup(staticDescriptor, evaluationContext, nodeManager);
  }

  protected void addStaticGroup(EvaluationContextImpl evaluationContext, XCompositeNode node) {
    Location location = myDescriptor.getLocation();
    if (location != null && myDescriptor.getThisObject() == null) {
      ReferenceType type = location.declaringType();
      // preload fields
      DebuggerUtilsAsync.allFields(type).thenAccept(_ -> {
        StaticDescriptorImpl staticDescriptor = myNodeManager.getStaticDescriptor(myDescriptor, type);
        if (staticDescriptor.isExpandable()) {
          node.addChildren(
            XValueChildrenList.topGroups(List.of(createStaticGroup(staticDescriptor, evaluationContext, myNodeManager))), false);
        }
      });
    }
  }

  protected @NotNull List<? extends XNamedValue> createReturnValueNodes(EvaluationContextImpl evaluationContext) {
    if (!DebuggerSettings.getInstance().WATCH_RETURN_VALUES) {
      return Collections.emptyList();
    }
    MethodReturnValue lastReturnValue = myDebugProcess.getLastMethodReturnValue();
    if (lastReturnValue != null && myDescriptor.getUiIndex() == 0) {
      Value returnValue = lastReturnValue.getValue();
      // try to keep the value as early as possible
      if (returnValue instanceof ObjectReference returnValueObject) {
        evaluationContext.getSuspendContext().keepAsync(returnValueObject);
      }
      ValueDescriptorImpl returnValueDescriptor =
        myNodeManager.getMethodReturnValueDescriptor(myDescriptor, lastReturnValue.getMethod(), returnValue);
      return Collections.singletonList(JavaValue.create(returnValueDescriptor, evaluationContext, myNodeManager));
    }
    return Collections.emptyList();
  }

  protected @Nullable XNamedValue createCurrentMethodReturnValueNode(@NotNull EvaluationContextImpl evaluationContext,
                                                                     @NotNull MethodExitEvent methodExitEvent) {
    if (!evaluationContext.getVirtualMachineProxy().canGetMethodReturnValues() ||
        myDescriptor.getUiIndex() != 0 ||
        !myDescriptor.getFrameProxy().threadProxy().getThreadReference().equals(methodExitEvent.thread())) {
      return null;
    }

    Value returnValue = methodExitEvent.returnValue();
    if (returnValue instanceof VoidValue) {
      return null;
    }

    var descriptor = myNodeManager.getCurrentMethodReturnValueDescriptor(myDescriptor, methodExitEvent.method(), returnValue);
    return JavaValue.create(descriptor, evaluationContext, myNodeManager);
  }

  private void addReturnValueNodes(@NotNull EvaluationContextImpl evaluationContext, @NotNull XValueChildrenList children) {
    // Add the current method return value when stopped at a method exit.
    MethodExitEvent exitEvent = evaluationContext.getSuspendContext().getCurrentMethodExitEvent();
    if (exitEvent != null) {
      XNamedValue currentMethodReturnValueNode = createCurrentMethodReturnValueNode(evaluationContext, exitEvent);
      if (currentMethodReturnValueNode != null) {
        children.add(currentMethodReturnValueNode);
        // Do not add the last method return value if the watcher captured the same method exit.
        // This can happen when a method exit breakpoint interrupts a step.
        if (new MethodReturnValue(exitEvent.method(), exitEvent.returnValue()).equals(myDebugProcess.getLastMethodReturnValue())) {
          return;
        }
      }
    }
    // Add the last method return value, if available.
    createReturnValueNodes(evaluationContext).forEach(children::add);
  }

  protected @NotNull List<? extends XNamedValue> createExceptionNodes(EvaluationContextImpl evaluationContext) {
    if (myDescriptor.getUiIndex() != 0) {
      return Collections.emptyList();
    }
    SuspendContextImpl suspendContext = evaluationContext.getSuspendContext();
    return StreamEx.of(DebuggerUtilsEx.getEventDescriptors(suspendContext))
      .map(p -> p.getSecond())
      .select(ExceptionEvent.class)
      .map(ExceptionEvent::exception)
      .append(suspendContext.getThrownException())
      .nonNull()
      .distinct()
      .map(e -> JavaValue.create(myNodeManager.getThrownExceptionObjectDescriptor(myDescriptor, e), evaluationContext, myNodeManager))
      .toList();
  }

  protected void buildVariablesThreadAction(DebuggerContextImpl debuggerContext, XValueChildrenList children, XCompositeNode node) {
    try {
      final EvaluationContextImpl evaluationContext = debuggerContext.createEvaluationContext();
      if (evaluationContext == null) {
        return;
      }

      // the message is disabled, see IDEA-281129
      //if (!debuggerContext.isEvaluationPossible()) {
      //  node.setErrorMessage(MessageDescriptor.EVALUATION_NOT_POSSIBLE.getLabel());
      //}

      // this node
      XNamedValue thisNode = createThisNode(evaluationContext);
      if (thisNode != null) {
        children.add(thisNode);
      }

      // static group
      addStaticGroup(evaluationContext, node);

      // method return values
      addReturnValueNodes(evaluationContext, children);

      // context exceptions
      createExceptionNodes(evaluationContext).forEach(children::add);

      try {
        buildVariables(debuggerContext, evaluationContext, myDebugProcess, children, myDescriptor.getThisObject(),
                       myDescriptor.getLocation());
      }
      catch (EvaluateException e) {
        node.setErrorMessage(e.getMessage());
      }
      DebuggerUtils.forEachSafe(ExtraDebugNodesProvider.getProviders(), p -> p.addExtraNodes(evaluationContext, children));
    }
    catch (InvalidStackFrameException e) {
      LOG.info(e);
    }
    catch (InternalException e) {
      if (e.errorCode() == JvmtiError.INVALID_SLOT) {
        node.setErrorMessage(JavaDebuggerBundle.message("error.corrupt.debug.info", e.getMessage()));
      }
      else {
        throw e;
      }
    }
  }

  private static final Pair<Set<String>, Set<TextWithImports>> EMPTY_USED_VARS =
    Pair.create(Collections.emptySet(), Collections.emptySet());

  // copied from FrameVariablesTree
  private void buildVariables(DebuggerContextImpl debuggerContext,
                              final @NotNull EvaluationContextImpl evaluationContext,
                              @NotNull DebugProcessImpl debugProcess,
                              XValueChildrenList children,
                              ObjectReference thisObjectReference,
                              Location location) throws EvaluateException {
    final Set<String> visibleLocals = new HashSet<>();
    int positionOfLocalVariablesAsFields = children.size();
    final List<FieldDescriptorImpl> outerLocalVariablesAsFields = new SmartList<>();
    if (NodeRendererSettings.getInstance().getClassRenderer().SHOW_VAL_FIELDS_AS_LOCAL_VARIABLES) {
      if (thisObjectReference != null && evaluationContext.getVirtualMachineProxy().canGetSyntheticAttribute()) {
        final ReferenceType thisRefType = thisObjectReference.referenceType();
        if (thisRefType instanceof ClassType && location != null
            && thisRefType.equals(location.declaringType()) && thisRefType.name().contains("$")) { // makes sense for nested classes only
          for (Field field : thisRefType.fields()) {
            if (DebuggerUtils.isSynthetic(field) && StringUtil.startsWith(field.name(), FieldDescriptorImpl.OUTER_LOCAL_VAR_FIELD_PREFIX)) {
              final FieldDescriptorImpl fieldDescriptor = myNodeManager.getFieldDescriptor(myDescriptor, thisObjectReference, field);
              outerLocalVariablesAsFields.add(fieldDescriptor);
              visibleLocals.add(fieldDescriptor.calcValueName());
            }
          }
        }
      }
    }

    boolean myAutoWatchMode = DebuggerSettings.getInstance().AUTO_VARIABLES_MODE;

    try {
      if (!XDebuggerSettingsManager.getInstance().getDataViewSettings().isAutoExpressions() && !myAutoWatchMode) {
        // optimization
        superBuildVariables(evaluationContext, children);
      }
      else {
        final SourcePosition sourcePosition = debuggerContext.getSourcePosition();
        final Map<String, LocalVariableProxyImpl> visibleVariables =
          ContainerUtil.map2Map(getVisibleVariables(),
                                var -> Pair.create(var.name(), var));

        Pair<Set<String>, Set<TextWithImports>> usedVars = EMPTY_USED_VARS;
        if (sourcePosition != null) {
          usedVars = ReadAction.nonBlocking(
            () -> DumbService.isDumb(debugProcess.getProject())
                  ? EMPTY_USED_VARS
                  : findReferencedVars(ContainerUtil.union(visibleVariables.keySet(), visibleLocals), sourcePosition))
            .executeSynchronously();
        }
        // add locals
        if (myAutoWatchMode) {
          List<LocalVariableProxyImpl> localVariables = usedVars.first.stream()
            .map(var -> visibleVariables.get(var))
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
          buildLocalVariables(evaluationContext, children, localVariables);
        }
        else {
          superBuildVariables(evaluationContext, children);
        }
        final EvaluationContextImpl evalContextCopy = evaluationContext.withAutoLoadClasses(false);

        if (sourcePosition != null) {
          Set<TextWithImports> extraVars = computeExtraVars(usedVars, sourcePosition, evaluationContext);
          // add extra vars
          addToChildrenFrom(extraVars, children, evaluationContext);
        }

        // add expressions
        addToChildrenFrom(usedVars.second, children, evalContextCopy);
      }
    }
    catch (EvaluateException e) {
      if (e.getCause() instanceof AbsentInformationException) {
        children.add(LOCAL_VARIABLES_INFO_UNAVAILABLE_MESSAGE_NODE);
        // trying to collect values from variable slots
        try {
          for (Map.Entry<DecompiledLocalVariable, Value> entry : LocalVariablesUtil.fetchValues(getStackFrameProxy(), debugProcess, true).entrySet()) {
            children.add(JavaValue.create(myNodeManager.getArgumentValueDescriptor(
              null, entry.getKey(), entry.getValue()), evaluationContext, myNodeManager));
          }
        }
        catch (VMDisconnectedException ex) {
          throw ex;
        }
        catch (Exception ex) {
          LOG.info(ex);
        }
      }
      else {
        throw e;
      }
    }

    if (!outerLocalVariablesAsFields.isEmpty()) {
      // Insert all non-yet added fields before other variables preserving the original order, see IDEA-318062.
      HashSet<String> alreadyAdded = new HashSet<>();
      for (int i = 0; i < children.size(); i++) {
        alreadyAdded.add(children.getName(i));
      }
      for (FieldDescriptorImpl f : outerLocalVariablesAsFields) {
        if (!alreadyAdded.contains(f.calcValueName())) {
          children.add(positionOfLocalVariablesAsFields++, JavaValue.create(f, evaluationContext, myNodeManager));
        }
      }
    }
  }

  protected void buildLocalVariables(final EvaluationContextImpl evaluationContext, XValueChildrenList children, List<LocalVariableProxyImpl> localVariables) {
    for (LocalVariableProxyImpl variable : localVariables) {
      children.add(JavaValue.create(myNodeManager.getLocalVariableDescriptor(null, variable), evaluationContext, myNodeManager));
    }
  }

  private static Set<TextWithImports> computeExtraVars(Pair<Set<String>, Set<TextWithImports>> usedVars,
                                                       @NotNull SourcePosition sourcePosition,
                                                       @NotNull EvaluationContextImpl evalContext) {
    Set<String> alreadyCollected = new HashSet<>(usedVars.first);
    usedVars.second.stream().map(TextWithImports::getText).forEach(alreadyCollected::add);
    Set<TextWithImports> extra = new HashSet<>();
    DebuggerUtils.forEachSafe(FrameExtraVariablesProvider.EP_NAME,
                              provider -> {
                                if (provider.isAvailable(sourcePosition, evalContext)) {
                                  extra.addAll(provider.collectVariables(sourcePosition, evalContext, alreadyCollected));
                                }
                              });
    return extra;
  }

  private void addToChildrenFrom(Set<TextWithImports> expressions, XValueChildrenList children, EvaluationContextImpl evaluationContext) {
    for (TextWithImports text : expressions) {
      WatchItemDescriptor descriptor = myNodeManager.getWatchItemDescriptor(null, text, null);
      children.add(JavaValue.create(descriptor, evaluationContext, myNodeManager));
    }
  }

  public static XNamedValue createMessageNode(String text, Icon icon) {
    return new DummyMessageValueNode(text, icon);
  }

  static class DummyMessageValueNode extends XNamedValue {
    private final String myMessage;
    private final Icon myIcon;

    DummyMessageValueNode(String message, Icon icon) {
      super("");
      myMessage = message;
      myIcon = icon;
    }

    @Override
    public void computePresentation(@NotNull XValueNode node, @NotNull XValuePlace place) {
      node.setPresentation(myIcon, new XValuePresentation() {
        @Override
        public @NotNull String getSeparator() {
          return "";
        }

        @Override
        public void renderValue(@NotNull XValueTextRenderer renderer) {
          renderer.renderValue(myMessage);
        }
      }, false);
    }

    @Override
    public String toString() {
      return myMessage;
    }
  }

  protected void superBuildVariables(final EvaluationContextImpl evaluationContext, XValueChildrenList children) throws EvaluateException {
    buildLocalVariables(evaluationContext, children, getVisibleVariables());
  }

  public @NotNull StackFrameProxyImpl getStackFrameProxy() {
    return myDescriptor.getFrameProxy();
  }

  @Override
  public @Nullable Object getEqualityObject() {
    return myEqualityObject;
  }

  @Override
  public String toString() {
    if (myXSourcePosition != null) {
      return "JavaFrame " + myXSourcePosition.getFile().getName() + ":" + myXSourcePosition.getLine();
    }
    else {
      return "JavaFrame position unknown";
    }
  }

  private static class VariablesCollector extends JavaRecursiveElementVisitor {
    private final Set<String> myVisibleLocals;
    private final TextRange myLineRange;
    private final Set<TextWithImports> myExpressions = new HashSet<>();
    private final Set<String> myVars = new HashSet<>();
    private final boolean myCollectExpressions = XDebuggerSettingsManager.getInstance().getDataViewSettings().isAutoExpressions();

    VariablesCollector(Set<String> visibleLocals, TextRange lineRange) {
      myVisibleLocals = visibleLocals;
      myLineRange = lineRange;
    }

    public Set<String> getVars() {
      return myVars;
    }

    public Set<TextWithImports> getExpressions() {
      return myExpressions;
    }

    @Override
    public void visitElement(final @NotNull PsiElement element) {
      if (doesIntersect(element)) {
        super.visitElement(element);
      }
    }

    private boolean doesIntersect(@NotNull PsiElement element) {
      return myLineRange.intersects(element.getTextRange());
    }

    @Override
    public void visitMethodCallExpression(final @NotNull PsiMethodCallExpression expression) {
      if (myCollectExpressions) {
        final PsiMethod psiMethod = expression.resolveMethod();
        if (psiMethod != null && !DebuggerUtils.hasSideEffectsOrReferencesMissingVars(expression, myVisibleLocals)) {
          myExpressions.add(new TextWithImportsImpl(expression));
        }
      }
      super.visitMethodCallExpression(expression);
    }

    @Override
    public void visitReferenceExpression(final @NotNull PsiReferenceExpression reference) {
      if (doesIntersect(reference) && reference.resolve() instanceof PsiVariable var) {
        if (var instanceof PsiField) {
          if (myCollectExpressions && !DebuggerUtils.hasSideEffectsOrReferencesMissingVars(reference, myVisibleLocals)) {
            /*
            if (var instanceof PsiEnumConstant && reference.getQualifier() == null) {
              final PsiClass enumClass = ((PsiEnumConstant)var).getContainingClass();
              if (enumClass != null) {
                final PsiExpression expression = JavaPsiFacade.getInstance(var.getProject()).getParserFacade().createExpressionFromText(enumClass.getName() + "." + var.getName(), var);
                final PsiReference ref = expression.getReference();
                if (ref != null) {
                  ref.bindToElement(var);
                  myExpressions.add(new TextWithImportsImpl(expression));
                }
              }
            }
            else {
              myExpressions.add(new TextWithImportsImpl(reference));
            }
            */
            final PsiModifierList modifierList = var.getModifierList();
            boolean isConstant = (var instanceof PsiEnumConstant) ||
                                 (modifierList != null && 
                                  modifierList.hasModifierProperty(PsiModifier.STATIC) && modifierList.hasModifierProperty(PsiModifier.FINAL));
            if (!isConstant) {
              myExpressions.add(new TextWithImportsImpl(reference));
            }
          }
        }
        else {
          if (myVisibleLocals.contains(var.getName())) {
            myVars.add(var.getName());
          }
          else {
            // fix for variables used in inner classes
            if (!Comparing.equal(PsiTreeUtil.getParentOfType(reference, PsiClass.class),
                                 PsiTreeUtil.getParentOfType(var, PsiClass.class))) {
              myExpressions.add(new TextWithImportsImpl(reference));
            }
          }
        }
      }
      super.visitReferenceExpression(reference);
    }

    @Override
    public void visitArrayAccessExpression(final @NotNull PsiArrayAccessExpression expression) {
      if (myCollectExpressions && !DebuggerUtils.hasSideEffectsOrReferencesMissingVars(expression, myVisibleLocals)) {
        myExpressions.add(new TextWithImportsImpl(expression));
      }
      super.visitArrayAccessExpression(expression);
    }

    @Override
    public void visitParameter(final @NotNull PsiParameter parameter) {
      processVariable(parameter);
      super.visitParameter(parameter);
    }

    @Override
    public void visitLocalVariable(final @NotNull PsiLocalVariable variable) {
      processVariable(variable);
      super.visitLocalVariable(variable);
    }

    private void processVariable(final PsiVariable variable) {
      if (doesIntersect(variable) && myVisibleLocals.contains(variable.getName())) {
        myVars.add(variable.getName());
      }
    }

    @Override
    public void visitClass(final @NotNull PsiClass aClass) {
      // Do not step in to local and anonymous classes...
    }

    @Override
    public void visitLambdaExpression(final @NotNull PsiLambdaExpression expression) {
      if (!doesIntersect(expression)) {
        return;
      }
      // If any lambda parameter is in the visible locals, we're inside the lambda.
      // Otherwise, don't step in to it.
      var insideLambda = false;
      for (PsiParameter parameter : expression.getParameterList().getParameters()) {
        if (myVisibleLocals.contains(parameter.getName())) {
          insideLambda = true;
          break;
        }
      }
      if (insideLambda) {
        super.visitLambdaExpression(expression);
      }
    }
  }

  protected List<LocalVariableProxyImpl> getVisibleVariables() throws EvaluateException {
    return getStackFrameProxy().visibleVariables();
  }

  private static boolean shouldSkipLine(final PsiFile file, Document doc, int line) {
    final int start = doc.getLineStartOffset(line);
    final int end = doc.getLineEndOffset(line);
    final int _start = CharArrayUtil.shiftForward(doc.getCharsSequence(), start, " \n\t");
    if (_start >= end) {
      return true;
    }

    TextRange alreadyChecked = null;
    for (PsiElement elem = file.findElementAt(_start); elem != null && elem.getTextOffset() <= end && (alreadyChecked == null || !alreadyChecked.contains(elem.getTextRange())); elem = elem.getNextSibling()) {
      for (PsiElement _elem = elem; _elem.getTextOffset() >= _start; _elem = _elem.getParent()) {
        alreadyChecked = _elem.getTextRange();

        if (_elem instanceof PsiDeclarationStatement statement) {
          final PsiElement[] declared = statement.getDeclaredElements();
          for (PsiElement declaredElement : declared) {
            if (declaredElement instanceof PsiVariable) {
              return false;
            }
          }
        }

        if (_elem instanceof PsiJavaCodeReferenceElement element) {
          try {
            final PsiElement resolved = element.resolve();
            if (resolved instanceof PsiVariable) {
              return false;
            }
          }
          catch (IndexNotReadyException e) {
            return false;
          }
        }
      }
    }
    return true;
  }

  private static Pair<Set<String>, Set<TextWithImports>> findReferencedVars(Set<String> visibleVars, @NotNull SourcePosition position) {
    final int line = position.getLine();
    if (line < 0) {
      return Pair.create(Collections.emptySet(), Collections.emptySet());
    }
    final PsiFile positionFile = position.getFile();
    if (!positionFile.isValid() || !positionFile.getLanguage().isKindOf(JavaLanguage.INSTANCE)) {
      return Pair.create(visibleVars, Collections.emptySet());
    }

    final Document doc = PsiDocumentManager.getInstance(positionFile.getProject()).getLastCommittedDocument(positionFile);
    if (doc == null || doc.getLineCount() == 0 || line > (doc.getLineCount() - 1)) {
      return Pair.create(Collections.emptySet(), Collections.emptySet());
    }

    final TextRange limit = calculateLimitRange(positionFile, doc, line);

    int startLine = Math.max(limit.getStartOffset(), line - 1);
    startLine = Math.min(startLine, limit.getEndOffset());
    while (startLine > limit.getStartOffset() && shouldSkipLine(positionFile, doc, startLine)) {
      startLine--;
    }
    final int startOffset = doc.getLineStartOffset(startLine);

    int endLine = Math.min(line + 2, limit.getEndOffset());
    while (endLine < limit.getEndOffset() && shouldSkipLine(positionFile, doc, endLine)) {
      endLine++;
    }
    final int endOffset = doc.getLineEndOffset(endLine);

    final TextRange lineRange = new TextRange(startOffset, endOffset);
    if (!lineRange.isEmpty()) {
      final int offset = CharArrayUtil.shiftForward(doc.getCharsSequence(), doc.getLineStartOffset(line), " \t");
      PsiElement element = positionFile.findElementAt(offset);
      if (element != null) {
        PsiMethod method = PsiTreeUtil.getNonStrictParentOfType(element, PsiMethod.class);
        if (method != null) {
          element = method;
        }
        else {
          PsiField field = PsiTreeUtil.getNonStrictParentOfType(element, PsiField.class);
          if (field != null) {
            element = field;
          }
          else {
            final PsiClassInitializer initializer = PsiTreeUtil.getNonStrictParentOfType(element, PsiClassInitializer.class);
            if (initializer != null) {
              element = initializer;
            }
          }
        }

        if (element instanceof PsiCompiledElement) {
          return Pair.create(visibleVars, Collections.emptySet());
        }
        else {
          VariablesCollector collector = new VariablesCollector(visibleVars, adjustRange(element, lineRange));
          element.accept(collector);
          return Pair.create(collector.getVars(), collector.getExpressions());
        }
      }
    }
    return Pair.create(Collections.emptySet(), Collections.emptySet());
  }

  private static TextRange calculateLimitRange(final PsiFile file, final Document doc, final int line) {
    final int offset = doc.getLineStartOffset(line);
    if (offset > 0) {
      PsiMethod method = PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiMethod.class, false);
      if (method != null) {
        final TextRange elemRange = method.getTextRange();
        return new TextRange(doc.getLineNumber(elemRange.getStartOffset()), doc.getLineNumber(elemRange.getEndOffset()));
      }
    }
    return new TextRange(0, doc.getLineCount() - 1);
  }

  private static TextRange adjustRange(final PsiElement element, final TextRange originalRange) {
    final Ref<TextRange> rangeRef = new Ref<>(originalRange);
    element.accept(new JavaRecursiveElementVisitor() {
      @Override
      public void visitExpressionStatement(final @NotNull PsiExpressionStatement statement) {
        final TextRange stRange = statement.getTextRange();
        if (originalRange.intersects(stRange)) {
          final TextRange currentRange = rangeRef.get();
          final int start = Math.min(currentRange.getStartOffset(), stRange.getStartOffset());
          final int end = Math.max(currentRange.getEndOffset(), stRange.getEndOffset());
          rangeRef.set(new TextRange(start, end));
        }
      }
    });
    return rangeRef.get();
  }

  @Override
  public boolean isSynthetic() {
    return myDescriptor.isSynthetic();
  }

  @Override
  public boolean isInLibraryContent() {
    return myDescriptor.isInLibraryContent();
  }

  @Override
  public boolean shouldHide() {
    return myDescriptor.shouldHide();
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || getClass() != o.getClass()) return false;

    JavaStackFrame frame = (JavaStackFrame)o;

    if (!myDescriptor.getFrameProxy().equals(frame.myDescriptor.getFrameProxy())) return false;

    return true;
  }

  @Override
  public int hashCode() {
    return myDescriptor.getFrameProxy().hashCode();
  }
}

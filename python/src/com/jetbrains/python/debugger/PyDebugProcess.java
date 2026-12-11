// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger;

import com.google.common.collect.Maps;
import com.intellij.debugger.ui.DebuggerContentInfo;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.execution.ui.ExecutionConsole;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.execution.ui.layout.LayoutAttractionPolicy;
import com.intellij.notification.NotificationGroup;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts.ProgressText;
import com.intellij.openapi.util.NlsContexts.ProgressTitle;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.remote.RemoteSdkException;
import com.intellij.ui.ExperimentalUI;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerBundle;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointHandler;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XSuspendContext;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.impl.ui.XDebuggerUIConstants;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeEx;
import com.intellij.xdebugger.stepping.XSmartStepIntoHandler;
import com.intellij.xdebugger.ui.XDebugTabLayouter;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.ast.PyAstFunction;
import com.jetbrains.python.console.PythonConsoleView;
import com.jetbrains.python.console.PythonDebugLanguageConsoleView;
import com.jetbrains.python.console.pydev.PydevCompletionVariant;
import com.jetbrains.python.debugger.containerview.PyViewNumericContainerAction;
import com.jetbrains.python.debugger.pydev.AbstractCommand;
import com.jetbrains.python.debugger.pydev.ClientModeMultiProcessDebugger;
import com.jetbrains.python.debugger.pydev.MultiProcessDebugger;
import com.jetbrains.python.debugger.pydev.ProcessDebugger;
import com.jetbrains.python.debugger.pydev.PyDebugCallback;
import com.jetbrains.python.debugger.pydev.RemoteDebugger;
import com.jetbrains.python.debugger.pydev.RemoteDebuggerCloseListener;
import com.jetbrains.python.debugger.pydev.ResumeOrStepCommand;
import com.jetbrains.python.debugger.pydev.dataviewer.DataViewerCommandBuilder;
import com.jetbrains.python.debugger.pydev.dataviewer.DataViewerCommandResult;
import com.jetbrains.python.debugger.settings.PyDebuggerSettings;
import com.jetbrains.python.debugger.smartstepinto.PySmartStepIntoContext;
import com.jetbrains.python.debugger.smartstepinto.PySmartStepIntoVariant;
import com.jetbrains.python.debugger.variablesview.usertyperenderers.PyUserNodeRenderer;
import com.jetbrains.python.debugger.variablesview.usertyperenderers.PyUserTypeRenderersSettings;
import com.jetbrains.python.remote.RemoteProcessControl;
import com.jetbrains.python.tables.TableCommandParameters;
import com.jetbrains.python.tables.TableCommandType;
import com.jetbrains.python.testing.PythonTestRunConfiguration;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.jetbrains.python.debugger.variablesview.usertyperenderers.PyUserNodeRendererKt.getTypeRenderer;
import static com.jetbrains.python.debugger.variablesview.usertyperenderers.PyUserNodeRendererKt.loadTypeRendererChildren;
import static com.jetbrains.python.statistics.PythonDebuggerIdsHolder.CONNECTION_FAILED;

public class PyDebugProcess extends XDebugProcess
  implements IPyDebugProcess, ProcessListener, PyDebugProcessWithConsole, PyStepIntoSupport, PyStepOutOfBlockSupport {
  private static final Logger LOG = Logger.getInstance(PyDebugProcess.class);
  private static final int CONNECTION_TIMEOUT = 60000;

  public static NotificationGroup getNotificationGroup() {
    return NotificationGroupManager.getInstance().getNotificationGroup("Python Debugger");
  }

  private final ProcessDebugger myDebugger;
  private final XBreakpointHandler<?>[] myBreakpointHandlers;
  private final XDebuggerEditorsProvider myEditorsProvider;
  private final ProcessHandler myProcessHandler;
  private final ExecutionConsole myExecutionConsole;
  private final Map<PySourcePosition, XLineBreakpoint<?>> myRegisteredBreakpoints = new ConcurrentHashMap<>();
  private final Map<String, XBreakpoint<? extends ExceptionBreakpointProperties<?>>> myRegisteredExceptionBreakpoints =
    new ConcurrentHashMap<>();

  private final Set<PyThreadInfo> mySuspendedThreads = Collections.synchronizedSet(new HashSet<>());

  private record BreakpointHitContext(@NotNull XBreakpoint<?> breakpoint,
                                      @Nullable String evaluatedLogExpression,
                                      @NotNull XSuspendContext suspendContext) {
  }

  private final List<BreakpointHitContext> myBreakpointHits = new LinkedList<>();

  private final PyCodeBlockStepper<String> myBlockStepper = new PyCodeBlockStepper<>();

  private final Map<String, XValueChildrenList> myStackFrameCache = Maps.newConcurrentMap();
  private final Object myFrameCacheObject = new Object();
  private final Map<String, PyDebugValue> myNewVariableValue = Maps.newHashMap();
  private boolean myDownloadSources = false;

  protected PyPositionConverter myPositionConverter;
  private final @Nullable XSmartStepIntoHandler<?> mySmartStepIntoHandler;
  private boolean myWaitingForConnection = false;
  private PyStackFrame myConsoleContextFrame = null;
  private PyReferrersLoader myReferrersProvider;
  private final List<PyFrameListener> myFrameListeners = ContainerUtil.createLockFreeCopyOnWriteList();
  private @Nullable XCompositeNode myCurrentRootNode;

  private final Map<String, Map<String, PyDebugValueDescriptor>> myDescriptorsCache = Maps.newConcurrentMap();

  private final AtomicBoolean myInlayForFailedTestIsAlreadyShownSentinel = new AtomicBoolean();

  private final @NotNull CoroutineScope myCoroutineScope;

  public PyDebugProcess(@NotNull XDebugSession session,
                        @NotNull ServerSocket serverSocket,
                        @NotNull ExecutionConsole executionConsole,
                        @Nullable ProcessHandler processHandler, boolean multiProcess) {
    this(session, multiProcess ? process -> process.createMultiprocessDebugger(serverSocket)
                               : process -> new RemoteDebugger(process, serverSocket, process.getConnectTimeout()),
         executionConsole, processHandler);
  }

  /**
   * @deprecated the single-port/client-mode launch path is no longer wired up; nothing in the IDE constructs this
   * any more.
   */
  @Deprecated(forRemoval = true)
  public PyDebugProcess(final @NotNull XDebugSession session,
                        final @NotNull ExecutionConsole executionConsole,
                        final @Nullable ProcessHandler processHandler,
                        @NotNull String serverHost, int serverPort) {
    this(session, process -> new ClientModeMultiProcessDebugger(process, serverHost, serverPort), executionConsole, processHandler);
  }

  private PyDebugProcess(@NotNull XDebugSession session,
                         @NotNull DebuggerFactory debuggerFactory,
                         @NotNull ExecutionConsole executionConsole,
                         @Nullable ProcessHandler processHandler) {
    super(session);
    myCoroutineScope = PythonDebuggerScope.childScope(session.getProject(), "PyDebugProcess");

    session.setPauseActionSupported(true);

    myDebugger = debuggerFactory.createDebugger(this);

    List<XBreakpointHandler<?>> breakpointHandlers = new ArrayList<>();
    breakpointHandlers.add(new PyLineBreakpointHandler(this));
    breakpointHandlers.add(new PyExceptionBreakpointHandler(this));
    for (PyBreakpointHandlerFactory factory : PyBreakpointHandlerFactory.EP_NAME.getExtensionList()) {
      breakpointHandlers.add(factory.createBreakpointHandler(this));
    }
    myBreakpointHandlers = breakpointHandlers.toArray(XBreakpointHandler.EMPTY_ARRAY);

    myEditorsProvider = PyDebuggerFacade.getInstance().createEditorsProvider(this);
    myProcessHandler = processHandler;
    myExecutionConsole = executionConsole;
    if (myProcessHandler != null) {
      myProcessHandler.addProcessListener(this);
    }
    if (processHandler instanceof PositionConverterProvider provider) {
      myPositionConverter = provider.createPositionConverter(this);
    }
    else {
      myPositionConverter = new PyLocalPositionConverter();
    }

    mySmartStepIntoHandler = PyDebuggerFacade.getInstance().createSmartStepIntoHandler(this);

    PyDebugValueExecutionService executionService = PyDebugValueExecutionService.getInstance(getProject());
    executionService.sessionStarted(this);
    session.addSessionListener(new XDebugSessionListener() {
      @Override
      public void sessionStopped() {
        executionService.sessionStopped(PyDebugProcess.this);
      }
    });

    myDebugger.addCloseListener(new RemoteDebuggerCloseListener() {
      @Override
      public void closed() {
        handleStop();
      }

      @Override
      public void communicationError() {
        detachDebuggedProcess();
      }

      @Override
      public void detached() {
        detachDebuggedProcess();
      }
    });

    session.addSessionListener(new XDebugSessionListener() {
      @Override
      public void stackFrameChanged() {
        String currentFrameThreadId = null;
        final XStackFrame currentFrame = session.getCurrentStackFrame();
        if (currentFrame instanceof PyStackFrame stackFrame) {
          currentFrameThreadId = stackFrame.getThreadId();
        }
        var suspendContext = session.getSuspendContext();
        if (suspendContext == null) {
          return;
        }
        XExecutionStack activeStack = suspendContext.getActiveExecutionStack();
        if ((activeStack == null) || (currentFrameThreadId == null)) {
          return;
        }
        final XStackFrame frameFromSuspendContext = activeStack.getTopFrame();
        String activeStackThreadId = null;
        if (frameFromSuspendContext instanceof PyStackFrame stackFrame) {
          activeStackThreadId = stackFrame.getThreadId();
        }
        if (!currentFrameThreadId.equals(activeStackThreadId)) {
          // another thread was selected, we should update suspendContext
          PyThreadInfo threadInfo = null;
          for (PyThreadInfo info : mySuspendedThreads) {
            if (info.getId().equals(currentFrameThreadId)) {
              threadInfo = info;
              break;
            }
          }
          if (threadInfo != null) {
            getSession().positionReached(createSuspendContext(threadInfo));
          }
        }
        PyFrameListener.publisher().frameChanged();
        for (PyFrameListener listener : myFrameListeners) {
          listener.frameChanged();
        }
      }

      @Override
      public void sessionStopped() {
        PyFrameListener.publisher().sessionStopped(null);
        XDebugSessionListener.super.sessionStopped();
        for (PyFrameListener listener : myFrameListeners) {
          listener.sessionStopped(null);
        }
      }
    });

    session.addSessionListener(new XDebugSessionListener() {
      @Override
      public void sessionStopped() {
        PyUnitTestsDebuggingService.removeInlaysAssociatedWithSession(session);
      }
    });
  }

  private MultiProcessDebugger createMultiprocessDebugger(ServerSocket serverSocket) {
    boolean useDispatcher = Registry.get("python.debugger.use.dispatcher").asBoolean();
    MultiProcessDebugger debugger = new MultiProcessDebugger(this, serverSocket, getConnectTimeout(), useDispatcher);
    debugger.addOtherDebuggerCloseListener(new MultiProcessDebugger.DebuggerProcessListener() {
      @Override
      public void threadsClosed(Set<String> threadIds) {
        for (PyThreadInfo t : mySuspendedThreads) {
          if (threadIds.contains(t.getId())) {
            if (getSession().isSuspended()) {
              getSession().resume();
              break;
            }
          }
        }
      }
    });
    return debugger;
  }

  protected void detachDebuggedProcess() {
    // We can get here because the debugger reader socket is closed, which means the debugger is exiting.
    // Now we have to wait for the main debuggee process to finish. Otherwise, `XDebugSession` will terminate it,
    // which causes the process to finish with a non-zero exit code or the `KeyboardInterrupt` exception.
    // This issue happens frequently with multiprocess debugging.
    handleStop(); // In case of normal debug, we stop the session
  }

  protected void handleStop() {
    getSession().stop();
  }

  public void setPositionConverter(PyPositionConverter positionConverter) {
    myPositionConverter = positionConverter;
  }


  @Override
  public PyPositionConverter getPositionConverter() {
    return myPositionConverter;
  }

  @Override
  public XBreakpointHandler<?> @NotNull [] getBreakpointHandlers() {
    return myBreakpointHandlers;
  }

  @Override
  public @NotNull XDebuggerEditorsProvider getEditorsProvider() {
    return myEditorsProvider;
  }

  @Override
  protected @Nullable ProcessHandler doGetProcessHandler() {
    return myProcessHandler;
  }

  @Override
  public @NotNull ExecutionConsole createConsole() {
    return myExecutionConsole;
  }

  @Override
  public @Nullable XSmartStepIntoHandler<?> getSmartStepIntoHandler() {
    return mySmartStepIntoHandler;
  }

  @Override
  public void sessionInitialized() {
    waitForConnection(getConnectionMessage(), getConnectionTitle());
  }

  @Override
  public @NotNull XDebugTabLayouter createTabLayouter() {
    return new XDebugTabLayouter() {
      @Override
      public void registerAdditionalContent(@NotNull RunnerLayoutUi ui) {
        if (ExperimentalUI.isNewUI()) {
          ui.getDefaults().initContentAttraction(DebuggerContentInfo.CONSOLE_CONTENT,
                                                 XDebuggerUIConstants.LAYOUT_VIEW_FINISH_CONDITION,
                                                 new LayoutAttractionPolicy.FocusOnce());
        }
      }
    };
  }

  protected void waitForConnection(final @ProgressText String connectionMessage, @ProgressTitle String connectionTitle) {
    ProgressManager.getInstance().run(new Task.Backgroundable(getSession().getProject(), connectionTitle, false) {
      @Override
      public void run(final @NotNull ProgressIndicator indicator) {
        indicator.setText(connectionMessage);
        try {
          beforeConnect();
          myWaitingForConnection = true;
          myDebugger.waitForConnect();
          myWaitingForConnection = false;
          afterConnect();

          handshake();
          init();
          myDebugger.run();
        }
        catch (final Exception e) {
          myWaitingForConnection = false;
          if (myProcessHandler != null) {
            myProcessHandler.destroyProcess();
          }
          if (shouldLogConnectionException(e)) {
            getNotificationGroup()
              .createNotification(PyBundle.message("debug.notification.title.connection.failed"), e.getMessage(), NotificationType.ERROR)
              .setDisplayId(CONNECTION_FAILED)
              .notify(myProject);
          }
        }
      }
    });
  }

  protected boolean shouldLogConnectionException(final Exception e) {
    return true;
  }

  @Override
  @ApiStatus.Internal
  public boolean canLoadLazyImports() {
    return true;
  }

  @Override
  @ApiStatus.Internal
  public void loadLazyImport(@NotNull PyDebugValue value) {
    PyLoadLazyImportHyperlinkKt.launchLazyImportLoad(myCoroutineScope, this, value, getSession());
  }

  @Override
  public void init() {
    getSession().rebuildViews();
    registerBreakpoints();
    setUserTypeRenderersSettings();
    setUnitTestDebuggingMode();
    myDebugger.setShowReturnValues(PyDebuggerSettings.getInstance().isWatchReturnValues());
  }

  @Override
  public int handleDebugPort(int localPort) throws IOException {
    if (myProcessHandler instanceof RemoteProcessControl processControl) {
      return getRemoteHostPortForDebuggerConnection(localPort, processControl).getSecond();
    }
    else {
      return localPort;
    }
  }

  protected static Pair<String, Integer> getRemoteHostPortForDebuggerConnection(int localPort, @NotNull RemoteProcessControl handler)
    throws IOException {
    try {
      return handler.getRemoteSocket(localPort);
    }
    catch (RemoteSdkException e) {
      throw new IOException(e);
    }
  }

  @Override
  public void recordSignature(PySignature signature) {
    PySignatureCacheManager.getInstance(getSession().getProject()).recordSignature(myPositionConverter.convertSignature(signature));
  }

  @Override
  public void showConsole(PyThreadInfo thread) {
    myConsoleContextFrame = new PyExecutionStack(this, thread).getTopFrame();
    if (myExecutionConsole instanceof PythonDebugLanguageConsoleView consoleView) {
      UIUtil.invokeLaterIfNeeded(() -> {
        consoleView.enableConsole(false);
        consoleView.getPydevConsoleView().setConsoleEnabled(true);
      });
    }
  }

  @Override
  public void consoleInputRequested(boolean isStarted) {
    if (myExecutionConsole instanceof PythonDebugLanguageConsoleView languageConsoleView) {
      PythonConsoleView consoleView = languageConsoleView.getPydevConsoleView();
      if (isStarted) {
        consoleView.inputRequested();
      }
      else {
        consoleView.inputReceived();
      }
    }
  }

  @Override
  public void showWarning(String warningId) {
    if (warningId.equals("cython")) {
      if (!PyDebugShowingNotificationsService.getInstance().isCythonNotificationShown()) {
        PyDebugNotificationForCythonExtension.showCythonExtensionWarning(getSession().getProject());
        PyDebugShowingNotificationsService.getInstance().setCythonNotificationShown(true);
      }
    }
  }

  protected void afterConnect() {
  }

  protected void beforeConnect() {
  }

  protected @ProgressText String getConnectionMessage() {
    return PyBundle.message("python.debugger.settings.waiting.for.connection");
  }

  protected @ProgressTitle String getConnectionTitle() {
    return PyBundle.message("python.debugger.settings.connecting.to.debugger");
  }

  private void handshake() throws PyDebuggerException {
    String remoteVersion = myDebugger.handshake();
    String currentBuild = ApplicationInfo.getInstance().getBuild().asStringWithoutProductCode();
    if ("@@BUILD_NUMBER@@".equals(remoteVersion)) {
      remoteVersion = currentBuild;
    }
    else {
      remoteVersion = StringUtil.trimStart(remoteVersion, "PY-");
    }
    printToConsole(PyBundle.message("debugger.connected.to.pydev.debugger.build", remoteVersion), ConsoleViewContentType.SYSTEM_OUTPUT);

    if (!remoteVersion.startsWith(currentBuild)) {
      LOG.warn(String.format("Wrong debugger version. Remote version: %s Current build: %s", remoteVersion, currentBuild));
      printToConsole(PyBundle.message("debugger.warning.wrong.debugger.version", currentBuild), ConsoleViewContentType.ERROR_OUTPUT);
    }
  }

  @Override
  public void printToConsole(@Nls String text, ConsoleViewContentType contentType) {
    ((ConsoleView)myExecutionConsole).print(text, contentType);
  }

  private void registerBreakpoints() {
    registerLineBreakpoints();
    registerExceptionBreakpoints();
  }

  private void registerExceptionBreakpoints() {
    for (XBreakpoint<? extends ExceptionBreakpointProperties<?>> bp : myRegisteredExceptionBreakpoints.values()) {
      addExceptionBreakpoint(bp);
    }
  }

  @Override
  public void setUserTypeRenderersSettings() {
    PyUserTypeRenderersSettings settings = PyUserTypeRenderersSettings.getInstance();
    if (settings == null) {
      return;
    }
    if (isConnected()) {
      List<PyUserTypeRenderer> renderersList = settings.getApplicableRenderers();
      if (!renderersList.isEmpty()) {
        myDebugger.setUserTypeRenderers(renderersList);
      }
    }
  }

  @Override
  public @Nullable XDebuggerTreeNodeHyperlink getUserTypeRenderersLink(@NotNull String typeRendererId) {
    return PyDebuggerFacade.getInstance().createConfigureTypeRendererLink(typeRendererId, getProject(), null);
  }

  public void registerLineBreakpoints() {
    for (Map.Entry<PySourcePosition, XLineBreakpoint<?>> entry : myRegisteredBreakpoints.entrySet()) {
      addBreakpoint(entry.getKey(), entry.getValue());
    }
  }

  @Override
  public void registerAdditionalActions(@NotNull DefaultActionGroup leftToolbar,
                                        @NotNull DefaultActionGroup topToolbar,
                                        @NotNull DefaultActionGroup settings) {
    super.registerAdditionalActions(leftToolbar, topToolbar, settings);
    PyVariableViewSettings.registerSettingsActions(settings, this, new WatchReturnValuesAction(this, myDebugger::setShowReturnValues),
                                                    true);
  }

  public void setUnitTestDebuggingMode() {
    ExecutionEnvironment environment = getSession().getExecutionEnvironment();
    if (environment == null) return;
    RunProfile runProfile = environment.getRunProfile();
    if (runProfile instanceof PythonTestRunConfiguration
        && PyDebuggerOptionsProvider.getInstance(getProject()).isDropIntoDebuggerOnFailedTest()) {
      myDebugger.setUnitTestDebuggingMode();
    }
  }

  @Override
  public void startStepOver(@Nullable XSuspendContext context) {
    passToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_OVER);
  }

  @Override
  public void startStepInto(@Nullable XSuspendContext context) {
    passToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_INTO);
  }

  public void startStepIntoMyCode(@Nullable XSuspendContext context) {
    if (!checkCanPerformCommands()) return;
    getSession().sessionResumed();
    passToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_INTO_MY_CODE);
  }

  @ApiStatus.Internal
  @Override
  public boolean isStepIntoMyCodeAvailable() {
    return true;
  }

  @ApiStatus.Internal
  @Override
  public @Nullable String getStepIntoMyCodeUnavailableReason() {
    return null;
  }

  @ApiStatus.Internal
  @Override
  public void performStepIntoMyCode() {
    startStepIntoMyCode(getSession().getSuspendContext());
  }

  public void startSetNextStatement(@Nullable XSuspendContext context,
                                    @NotNull XSourcePosition sourcePosition,
                                    @NotNull PyDebugCallback<Pair<Boolean, String>> callback) {
    if (!checkCanPerformCommands()) return;
    dropFrameCaches();
    if (isConnected()) {
      String threadId = threadIdBeforeResumeOrStep(context);
      for (PyThreadInfo suspendedThread : mySuspendedThreads) {
        if (threadId != null && threadId.equals(suspendedThread.getId())) {
          myDebugger.setNextStatement(threadId, sourcePosition, getFunctionName(sourcePosition), callback);
          break;
        }
      }
    }
  }

  @Override
  public void startStepOut(@Nullable XSuspendContext context) {
    passToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_OUT);
  }

  @ApiStatus.Internal
  @Override
  public void performStepOutOfBlock() {
    if (!checkCanPerformCommands()) return;
    XSuspendContext context = getSession().getSuspendContext();
    if (!(context instanceof PySuspendContext suspendContext)) return;
    PyExecutionStack stack = suspendContext.getActiveExecutionStack();
    List<PyStackFrameInfo> frames = stack.getThreadInfo().getFrames();
    PyStackFrame topFrame = stack.getTopFrame();
    XSourcePosition position = topFrame != null ? topFrame.getSourcePosition() : null;
    if (frames == null || position == null) {
      stepOutOfBlock(suspendContext, null);
      return;
    }
    // the PSI of the paused file can be unloaded, so the block is found off the EDT
    ReadAction.nonBlocking(() -> PyCodeBlockStepping.find(getProject(), position, frames.size()))
      .submit(AppExecutorUtil.getAppExecutorService())
      .onSuccess(block -> stepOutOfBlock(suspendContext, block));
  }

  private void stepOutOfBlock(@NotNull PySuspendContext context, @Nullable PyCodeBlockStepping block) {
    // the user can resume or step while the block is found
    if (getSession().getSuspendContext() != context) return;
    getSession().sessionResumed();
    PyCodeBlockStepper.Command command = myBlockStepper.start(context.getActiveExecutionStack().getThreadId(), block);
    if (command instanceof PyCodeBlockStepper.Command.RunTo runTo) {
      runToPosition(runTo.getExit(), context);
    }
    else if (command instanceof PyCodeBlockStepper.Command.StepOver) {
      // passToCurrentThread would cancel the steps that start has just set
      sendToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_OVER);
    }
    else {
      passToCurrentThread(context, ResumeOrStepCommand.Mode.STEP_OUT);
    }
  }

  /** Steps over again when the step out of the code block is still in its block. The session then does not see the stop. */
  private boolean continueBlockStepping(@NotNull PyThreadInfo threadInfo) {
    if (!myBlockStepper.isActive()) return false;
    List<PyStackFrameInfo> frames = threadInfo.getFrames();
    PyStackFrameInfo topFrame = frames != null && !frames.isEmpty() ? frames.getFirst() : null;
    XSourcePosition position = topFrame != null ? getPositionConverter().convertFromPython(topFrame.getPosition(), topFrame.getName()) : null;
    // pydevd reports a step stop on a line with a breakpoint as a step, so the breakpoint must end the steps here
    boolean isStepStop = threadInfo.getStopReason() == AbstractCommand.STEP_OVER && topFrame != null &&
                         !myRegisteredBreakpoints.containsKey(myPositionConverter.convertFrameToPython(topFrame.getPosition()));
    PyCodeBlockStepper.Stop stop = new PyCodeBlockStepper.Stop(position != null ? position.getFile() : null,
                                                               position != null ? position.getLine() : -1,
                                                               frames != null ? frames.size() : 0, isStepStop);
    // pydevd keeps a temporary breakpoint until a stop on it, so a stop elsewhere must remove it
    boolean continues = myBlockStepper.onStop(threadInfo.getId(), stop, target -> {
      PySourcePosition pyTarget = myPositionConverter.convertToPython(target);
      myDebugger.removeTempBreakpoint(pyTarget.getFile(), pyTarget.getLine());
    });
    if (continues) myDebugger.resumeOrStep(threadInfo.getId(), ResumeOrStepCommand.Mode.STEP_OVER);
    return continues;
  }

  public void startSmartStepInto(@NotNull PySmartStepIntoVariant variant) {
    String threadId = variant.getContext().getFrame().getThreadId();
    String frameId = variant.getContext().getFrame().getFrameId();
    myBlockStepper.cancel();
    if (isConnected()) {
      dropFrameCaches();
      for (PyThreadInfo suspendedThread : mySuspendedThreads) {
        if (threadId.equals(suspendedThread.getId())) {
          PySmartStepIntoContext context = variant.getContext();
          myDebugger.smartStepInto(threadId, frameId, variant.getFunctionName(), variant.getCallOrder(),
                                   context.getStartLine(), context.getEndLine());
          break;
        }
      }
    }
  }

  public @NotNull List<Pair<String, Boolean>> getSmartStepIntoVariants(int startContextLine, int endContextLine) {
    try {
      PyStackFrame frame = currentFrame();
      var smartStepIntoVariants = myDebugger.getSmartStepIntoVariants(
        frame.getThreadId(), frame.getFrameId(), startContextLine, endContextLine);
      return smartStepIntoVariants != null ? smartStepIntoVariants : Collections.emptyList();
    }
    catch (PyDebuggerException e) {
      return Collections.emptyList();
    }
  }

  @Override
  public void stop() {
    CoroutineScopeKt.cancel(myCoroutineScope, null);
    myDebugger.close();
  }

  @Override
  public void resume(@Nullable XSuspendContext context) {
    if (myBreakpointHits.isEmpty()) {
      passResumeToAllThreads();
    }
    else {
      var breakpointHitContext = myBreakpointHits.removeFirst();
      var shouldStop = getSession().breakpointReached(breakpointHitContext.breakpoint, breakpointHitContext.evaluatedLogExpression,
                                                      breakpointHitContext.suspendContext);
      if (!shouldStop) {
        resume(breakpointHitContext.suspendContext);
      }
    }
  }

  @Override
  public void startPausing() {
    if (isConnected()) {
      myDebugger.suspendAllThreads();
    }
  }

  @Override
  public void suspendAllOtherThreads(PyThreadInfo thread) {
    myDebugger.suspendOtherThreads(thread);
  }

  /**
   * Check if there is the thread suspended on the breakpoint with the "Suspend all" policy
   *
   * @return true if this thread exists
   */
  @Override
  public boolean isSuspendedOnAllThreadsPolicy() {
    if (getSession().isSuspended()) {
      for (PyThreadInfo threadInfo : getThreads()) {
        final List<PyStackFrameInfo> frames = threadInfo.getFrames();
        if ((threadInfo.getState() == PyThreadInfo.State.SUSPENDED) && (frames != null)) {
          XBreakpoint<?> breakpoint = null;
          if (threadInfo.isStopOnBreakpoint()) {
            final PySourcePosition position = frames.getFirst().getPosition();
            breakpoint = myRegisteredBreakpoints.get(position);
          }
          else if (threadInfo.isExceptionBreak()) {
            String exceptionName = threadInfo.getMessage();
            if (exceptionName != null) {
              breakpoint = myRegisteredExceptionBreakpoints.get(exceptionName);
            }
          }
          if ((breakpoint != null) && (breakpoint.getType().isSuspendThreadSupported()) &&
              (breakpoint.getSuspendPolicy() == SuspendPolicy.ALL)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private void passResumeToAllThreads() {
    myBlockStepper.cancel();
    dropFrameCaches();
    myInlayForFailedTestIsAlreadyShownSentinel.set(false);
    if (isConnected()) {
      for (PyThreadInfo thread : myDebugger.getThreads()) {
        myDebugger.resumeOrStep(thread.getId(), ResumeOrStepCommand.Mode.RESUME);
      }
    }
  }

  private void passToCurrentThread(@Nullable XSuspendContext context, final ResumeOrStepCommand.Mode mode) {
    myBlockStepper.cancel();
    sendToCurrentThread(context, mode);
  }

  private void sendToCurrentThread(@Nullable XSuspendContext context, final ResumeOrStepCommand.Mode mode) {
    dropFrameCaches();
    myBreakpointHits.clear();
    if (isConnected()) {
      String threadId = threadIdBeforeResumeOrStep(context);

      for (PyThreadInfo suspendedThread : mySuspendedThreads) {
        if (threadId == null || threadId.equals(suspendedThread.getId())) {
          myDebugger.resumeOrStep(suspendedThread.getId(), mode);
          break;
        }
      }
    }
  }

  private static @Nullable String threadIdBeforeResumeOrStep(@Nullable XSuspendContext context) {
    if (context instanceof PySuspendContext pySuspendContext) {
      return pySuspendContext.getActiveExecutionStack().getThreadId();
    }
    else {
      return null;
    }
  }

  public boolean isConnected() {
    return myDebugger.isConnected();
  }

  protected void disconnect() {
    myDebugger.disconnect();
    cleanUp();
  }

  public boolean isDownloadSources() {
    return myDownloadSources;
  }

  public void setDownloadSources(boolean downloadSources) {
    myDownloadSources = downloadSources;
  }

  protected void cleanUp() {
    mySuspendedThreads.clear();
    myDownloadSources = false;
  }

  @Override
  public void runToPosition(final @NotNull XSourcePosition position, @Nullable XSuspendContext context) {
    dropFrameCaches();
    if (isConnected() && !mySuspendedThreads.isEmpty()) {
      final PySourcePosition pyPosition = myPositionConverter.convertToPython(position);
      String type =
        ReadAction.compute(() -> {
          String breakpointTypeId = PyLineBreakpointType.ID;
          final Document document = FileDocumentManager.getInstance().getDocument(position.getFile());
          if (document != null) {
            for (XBreakpointType<?, ?> breakpointType : XBreakpointType.EXTENSION_POINT_NAME.getExtensionList()) {
              if (breakpointType instanceof PyBreakpointType pyBreakpointType &&
                  pyBreakpointType.isBreakpointTypeAllowedInDocument(getSession().getProject(), document)) {
                breakpointTypeId = breakpointType.getId();
                break;
              }
            }
          }
          return breakpointTypeId;
        });
      myDebugger.setTempBreakpoint(type, pyPosition.getFile(), pyPosition.getLine());

      passToCurrentThread(context, ResumeOrStepCommand.Mode.RESUME);
    }
  }

  @Override
  public PyDebugValue evaluate(final String expression, final boolean execute, boolean doTrunc) throws PyDebuggerException {
    dropFrameCaches();
    final PyStackFrame frame = currentFrame();
    return evaluate(expression, execute, frame, doTrunc);
  }

  private PyDebugValue evaluate(String expression, boolean execute, PyStackFrame frame, boolean trimResult) throws PyDebuggerException {
    PyDebuggerOptionsProvider settings = PyDebuggerOptionsProvider.getInstance(getProject());
    return myDebugger.evaluate(frame.getThreadId(), frame.getFrameId(), expression, execute,
                               settings.getEvaluationResponseTimeout(), trimResult);
  }

  @Override
  public void consoleExec(String command, @NotNull PyDebugCallback<String> callback) {
    dropFrameCaches();
    try {
      final PyStackFrame frame = currentFrame();
      myDebugger.consoleExec(frame.getThreadId(), frame.getFrameId(), command, callback);
    }
    catch (PyDebuggerException e) {
      callback.error(e);
    }
  }

  @Override
  public String execTableCommand(String command, TableCommandType commandType, TableCommandParameters tableCommandParameters)
    throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    return myDebugger.execTableCommand(frame.getThreadId(), frame.getFrameId(), command, commandType, tableCommandParameters);
  }

  @Override
  public String execTableImageCommand(String command, TableCommandType commandType, TableCommandParameters tableCommandParameters)
    throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    return myDebugger.execTableImageCommand(frame.getThreadId(), frame.getFrameId(), command, commandType, tableCommandParameters);
  }

  @Override
  public boolean isFrameCached(@NotNull XStackFrame contextFrame) {
    synchronized (myFrameCacheObject) {
      final PyStackFrame frame = (PyStackFrame)contextFrame;
      return myStackFrameCache.containsKey(frame.getThreadFrameId());
    }
  }

  @Override
  public @Nullable XValueChildrenList loadFrame(final @Nullable XStackFrame contextFrame) throws PyDebuggerException {
    final PyStackFrame frame = contextFrame == null ? currentFrame() : (PyStackFrame)contextFrame;
    synchronized (myFrameCacheObject) {
      // Do not reload the frame every time it is necessary, because due to a bug in pdb, reloading the frame clears all variable changes.
      if (!myStackFrameCache.containsKey(frame.getThreadFrameId())) {
        XValueChildrenList values = myDebugger.loadFrame(frame.getThreadId(), frame.getFrameId(), ProcessDebugger.GROUP_TYPE.DEFAULT);
        // Could be null when the current function is called for a thread that is already dead.
        // In this case, a new element shouldn't be added to myStackFrameCache.
        if (values == null) {
          return null;
        }
        myStackFrameCache.put(frame.getThreadFrameId(), values);
      }
      showFailedTestInfoIfNecessary(frame);
    }
    return applyNewValue(getFrameFromCache(frame), frame.getThreadFrameId());
  }

  @Override
  public @NotNull XValueChildrenList loadSpecialVariables(ProcessDebugger.GROUP_TYPE groupType) throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    XValueChildrenList values = myDebugger.loadFrame(frame.getThreadId(), frame.getFrameId(), groupType);
    if (values != null) {
      PyDebugValue.getAsyncValues(frame, this, values);
    }
    else {
      values = XValueChildrenList.EMPTY;
    }

    return values;
  }

  private void showFailedTestInfoIfNecessary(@NotNull PyStackFrame frame) throws PyDebuggerException {
    PyExecutionStack pyExecutionStack = null;
    XSuspendContext suspendContext = getSession().getSuspendContext();
    if (suspendContext != null) {
      XExecutionStack executionStack = suspendContext.getActiveExecutionStack();
      pyExecutionStack = executionStack != null ? (PyExecutionStack)executionStack : null;
    }

    if (pyExecutionStack == null || !isFailedTestStop(pyExecutionStack.getThreadInfo())) return;

    XValueChildrenList values = getFrameFromCache(frame);
    if (values == null) return;

    if (!myInlayForFailedTestIsAlreadyShownSentinel.getAndSet(true)) {
      PyDebugValue exceptionDataContainer = getExceptionDataFromFrame(values);
      if (exceptionDataContainer == null) return;

      XValueChildrenList exceptionDataValues = loadVariable(exceptionDataContainer);
      if (exceptionDataValues == null || exceptionDataValues.size() < 2) return;

      PyDebugValue exceptionData = ((PyDebugValue)exceptionDataValues.getValue(1));
      String exceptionType = exceptionData.getType();
      String errorMessage = exceptionData.getValue();
      if (exceptionType == null || errorMessage == null) return;

      if (exceptionType.equals("EqualsAssertionError") && errorMessage.startsWith(" :: ")) {
        errorMessage = errorMessage.replaceFirst(" :: ", "");
      }

      PyThreadInfo threadInfo = pyExecutionStack.getThreadInfo();
      List<PyStackFrameInfo> threadFrames = threadInfo.getFrames();
      boolean isTestSetUpFail = false;
      if (threadFrames != null &&
          (threadFrames.size() == 1 || threadFrames.size() > 1 && PyUnitTestsDebuggingService.isErrorInTestSetUpOrTearDown(threadFrames))) {
        isTestSetUpFail = true;
      }
      getProject().getService(PyUnitTestsDebuggingService.class).showFailedTestInlay(
        getSession(), frame, exceptionType, errorMessage, isTestSetUpFail);
    }
  }

  @Override
  public void loadAsyncVariablesValues(@Nullable XStackFrame contextFrame, final @NotNull List<PyAsyncValue<String>> pyAsyncValues) {
    PyDebugValueExecutionService.getInstance(getProject()).submitTask(this, () -> {
      try {
        if (isConnected()) {
          final PyStackFrame frame = contextFrame == null ? currentFrame() : (PyStackFrame)contextFrame;
          XSuspendContext context = getSession().getSuspendContext();
          String threadId = threadIdBeforeResumeOrStep(context);
          for (PyThreadInfo suspendedThread : mySuspendedThreads) {
            if (threadId == null || threadId.equals(suspendedThread.getId())) {
              myDebugger.loadFullVariableValues(frame.getThreadId(), frame.getFrameId(), pyAsyncValues);
              break;
            }
          }
        }
      }
      catch (PyDebuggerException e) {
        if (!isConnected()) return;
        for (PyAsyncValue<String> asyncValue : pyAsyncValues) {
          PyDebugValue value = asyncValue.getDebugValue();
          for (XValueNode node : value.getValueNodes()) {
            if (node != null && !node.isObsolete()) {
              if (e.getMessage().startsWith("Timeout")) {
                value.updateNodeValueAfterLoading(node, " ", "", PyBundle.message("debugger.variables.view.loading.timed.out"));
                XDebuggerTreeNodeHyperlink configureLink = PyDebuggerFacade.getInstance().createConfigureTypeRendererLink(null, getProject(), value);
                if (node instanceof XValueNodeEx valueNode) {
                  valueNode.clearAdditionalHyperlinks();
                  if (configureLink != null) {
                    valueNode.addAdditionalHyperlink(configureLink);
                  }
                }
              }
              else {
                LOG.error(e);
              }
            }
          }
        }
      }
    });
  }

  private XValueChildrenList applyNewValue(XValueChildrenList pyDebugValues, String threadFrameId) {
    if (myNewVariableValue.containsKey(threadFrameId)) {
      PyDebugValue newValue = myNewVariableValue.get(threadFrameId);
      XValueChildrenList res = new XValueChildrenList();
      for (int i = 0; i < pyDebugValues.size(); i++) {
        final String name = pyDebugValues.getName(i);
        if (name.equals(newValue.getName())) {
          res.add(name, newValue);
        }
        else {
          res.add(name, pyDebugValues.getValue(i));
        }
      }
      return res;
    }
    else {
      return pyDebugValues;
    }
  }

  @Override
  public @NotNull XValueChildrenList loadVariableDefaultView(final PyDebugValue variable) throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    PyDebugValue debugValue = new PyDebugValue(variable, variable.getFullName());
    var result = myDebugger.loadVariable(frame.getThreadId(), frame.getFrameId(), debugValue);
    if (result == null) {
      throw new PyDebuggerException("Failed to load a variable");
    }
    return result;
  }

  @Override
  public @Nullable XValueChildrenList loadVariable(final PyDebugValue var) throws PyDebuggerException {
    PyDebugValue debugValue = new PyDebugValue(var, var.getFullName());
    PyUserNodeRenderer typeRenderer = getTypeRenderer(var);
    if (typeRenderer != null) {
      return loadTypeRendererChildren(this, debugValue, typeRenderer);
    }
    else {
      return loadVariableDefaultView(debugValue);
    }
  }

  @Override
  public void loadReferrers(PyReferringObjectsValue var, PyDebugCallback<? super XValueChildrenList> callback) {
    try {
      final PyStackFrame frame = currentFrame();
      myDebugger.loadReferrers(frame.getThreadId(), frame.getFrameId(), var, callback);
    }
    catch (PyDebuggerException e) {
      callback.error(e);
    }
  }

  @Override
  public void changeVariable(final PyDebugValue var, final String value) throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    PyDebugValue newValue = myDebugger.changeVariable(frame.getThreadId(), frame.getFrameId(), var, value);
    myNewVariableValue.put(frame.getThreadFrameId(), newValue);
  }

  @Override
  public @Nullable PyReferrersLoader getReferrersLoader() {
    if (myReferrersProvider == null) {
      myReferrersProvider = new PyReferrersLoader(this);
    }
    return myReferrersProvider;
  }

  @Override
  public ArrayChunk getArrayItems(PyDebugValue var, int rowOffset, int colOffset, int rows, int cols, String format)
    throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    return myDebugger.loadArrayItems(frame.getThreadId(), frame.getFrameId(), var, rowOffset, colOffset, rows, cols, format);
  }

  @Override
  public DataViewerCommandResult executeDataViewerCommand(DataViewerCommandBuilder builder) throws PyDebuggerException {
    final PyStackFrame frame = currentFrame();
    builder.setThreadId(frame.getThreadId());
    builder.setFrameId(frame.getFrameId());
    return myDebugger.executeDataViewerCommand(builder);
  }

  public @Nullable String loadSource(String path) {
    return myDebugger.loadSource(path);
  }

  @Override
  public boolean canSaveToTemp(String name) {
    final Project project = getSession().getProject();
    return PyDebugSupportUtils.canSaveToTemp(project, name);
  }

  @Override
  public void setCurrentRootNode(@Nullable XCompositeNode currentRootNode) {
    myCurrentRootNode = currentRootNode;
  }

  @Override
  public @Nullable XCompositeNode getCurrentRootNode() {
    return myCurrentRootNode;
  }

  private @NotNull PyStackFrame currentFrame() throws PyDebuggerException {
    if (!isConnected()) {
      throw new PyDebuggerException("Disconnected");
    }

    final PyStackFrame frame = (PyStackFrame)getSession().getCurrentStackFrame();

    if (frame == null && myConsoleContextFrame != null) {
      return myConsoleContextFrame;
    }

    if (frame == null) {
      throw new PyDebuggerException(PyBundle.message("debugger.debug.process.running"));
    }

    return frame;
  }

  private String getFunctionNameForBreakpoint(final XLineBreakpoint<?> breakpoint) {
    XSourcePosition sourcePosition = breakpoint.getSourcePosition();
    return sourcePosition == null ? null : getFunctionName(sourcePosition);
  }

  private @Nullable String getFunctionName(final @NotNull XSourcePosition position) {
    final VirtualFile file = position.getFile();
    return ReadAction.compute(() -> {
      final Document document = FileDocumentManager.getInstance().getDocument(file);
      final Project project = getSession().getProject();
      if (document != null) {
        if (FileTypeRegistry.getInstance().isFileOfType(file, PythonFileType.INSTANCE)) {
          int breakpointLine = position.getLine();
          if (breakpointLine < document.getLineCount()) {
            PsiElement psiElement = XDebuggerUtil.getInstance().
              findContextElement(file, document.getLineStartOffset(breakpointLine), project, false);
            PyAstFunction function = PsiTreeUtil.getParentOfType(psiElement, PyAstFunction.class);
            if (function != null) {
              return function.getName();
            }
          }
        }
      }
      return null;
    });
  }

  public void addBreakpoint(final PySourcePosition position, final XLineBreakpoint<?> breakpoint) {
    myRegisteredBreakpoints.put(position, breakpoint);
    if (isConnected()) {
      final String conditionExpression = breakpoint.getConditionExpression() == null
                                         ? null
                                         : breakpoint.getConditionExpression().getExpression();
      final String logExpression = breakpoint.getLogExpressionObject() == null
                                   ? null
                                   : breakpoint.getLogExpressionObject().getExpression();
      SuspendPolicy policy = breakpoint.getType().isSuspendThreadSupported() ? breakpoint.getSuspendPolicy() : SuspendPolicy.NONE;
      myDebugger.setBreakpoint(breakpoint.getType().getId(),
                               position.getFile(),
                               position.getLine(),
                               conditionExpression,
                               logExpression,
                               getFunctionNameForBreakpoint(breakpoint),
                               policy
      );
    }
  }

  public void removeBreakpoint(final PySourcePosition position) {
    XLineBreakpoint<?> breakpoint = myRegisteredBreakpoints.get(position);
    if (breakpoint != null) {
      myRegisteredBreakpoints.remove(position);
      if (isConnected()) {
        myDebugger.removeBreakpoint(breakpoint.getType().getId(), position.getFile(), position.getLine());
      }
    }
  }

  public void addExceptionBreakpoint(XBreakpoint<? extends ExceptionBreakpointProperties<?>> breakpoint) {
    myRegisteredExceptionBreakpoints.put(breakpoint.getProperties().getExceptionBreakpointId(), breakpoint);
    if (isConnected()) {
      String conditionExpression = breakpoint.getConditionExpression() == null
                                   ? null
                                   : breakpoint.getConditionExpression().getExpression();
      breakpoint.getProperties().setCondition(conditionExpression);
      String logExpression = breakpoint.getLogExpressionObject() == null
                             ? null
                             : breakpoint.getLogExpressionObject().getExpression();
      breakpoint.getProperties().setLogExpression(logExpression);
      myDebugger.addExceptionBreakpoint(breakpoint.getProperties());
    }
  }

  public void removeExceptionBreakpoint(XBreakpoint<? extends ExceptionBreakpointProperties<?>> breakpoint) {
    myRegisteredExceptionBreakpoints.remove(breakpoint.getProperties().getExceptionBreakpointId());
    if (isConnected()) {
      myDebugger.removeExceptionBreakpoint(breakpoint.getProperties());
    }
  }

  public Collection<PyThreadInfo> getThreads() {
    return myDebugger.getThreads();
  }

  @Override
  public void threadSuspended(final PyThreadInfo threadInfo, boolean updateSourcePosition) {
    if (!mySuspendedThreads.contains(threadInfo)) {
      if (continueBlockStepping(threadInfo)) return;
      mySuspendedThreads.add(threadInfo);

      final List<PyStackFrameInfo> frames = threadInfo.getFrames();
      if (frames != null) {
        final PySuspendContext suspendContext = createSuspendContext(threadInfo);

        XBreakpoint<?> breakpoint = null;
        if (threadInfo.isStopOnBreakpoint()) {
          final PySourcePosition framePosition = frames.getFirst().getPosition();
          PySourcePosition position = myPositionConverter.convertFrameToPython(framePosition);
          breakpoint = myRegisteredBreakpoints.get(position);
          if (breakpoint == null) {
            myDebugger.removeTempBreakpoint(position.getFile(), position.getLine());
          }
        }
        else if (threadInfo.isExceptionBreak()) {
          String exceptionName = threadInfo.getMessage();
          if (exceptionName != null) {
            breakpoint = myRegisteredExceptionBreakpoints.get(exceptionName);
          }
        }
        if (breakpoint != null) {
          if ((breakpoint.getType().isSuspendThreadSupported()) && (breakpoint.getSuspendPolicy() == SuspendPolicy.ALL)) {
            suspendAllOtherThreads(threadInfo);
          }
        }

        if (updateSourcePosition) {
          if (breakpoint != null) {
            if (!getSession().breakpointReached(breakpoint, threadInfo.getMessage(), suspendContext)) {
              resume(suspendContext);
            }
          }
          else {
            getSession().positionReached(suspendContext, isFailedTestStop(threadInfo));
          }
        }
        else {
          if (breakpoint != null) {
            // Hit a breakpoint while already suspended. We have to remember it and stop on this breakpoint later.
            myBreakpointHits.add(new BreakpointHitContext(breakpoint, threadInfo.getMessage(), suspendContext));
          }
        }
      }
    }
  }

  protected @NotNull PySuspendContext createSuspendContext(PyThreadInfo threadInfo) {
    return new PySuspendContext(this, threadInfo);
  }

  @Override
  public void threadResumed(final PyThreadInfo threadInfo) {
    mySuspendedThreads.remove(threadInfo);
  }

  public void dropFrameCaches() {
    myStackFrameCache.clear();
    myNewVariableValue.clear();
  }

  @Override
  public @NotNull List<PydevCompletionVariant> getCompletions(String prefix) throws Exception {
    if (isConnected()) {
      final PyStackFrame frame = currentFrame();
      return myDebugger.getCompletions(frame.getThreadId(), frame.getFrameId(), prefix);
    }
    return new ArrayList<>();
  }

  @Override
  public @NotNull String getDescription(String prefix) throws Exception {
    if (isConnected()) {
      final PyStackFrame frame = currentFrame();
      return myDebugger.getDescription(frame.getThreadId(), frame.getFrameId(), prefix);
    }
    return "";
  }

  @Override
  public void interruptDebugConsole() {
    if (isConnected()) {
      myDebugger.interruptDebugConsole();
    }
  }

  @Override
  public void processTerminated(@NotNull ProcessEvent event) {
    myDebugger.close();
  }

  public PyStackFrame createStackFrame(PyStackFrameInfo frameInfo) {
    final PyStackFrame frame = new PyStackFrame(getSession().getProject(), this, frameInfo,
                                                getPositionConverter().convertFromPython(frameInfo.getPosition(), frameInfo.getName()));
    frame.restoreChildrenDescriptors(myDescriptorsCache);
    return frame;
  }

  @Override
  public @ProgressText String getCurrentStateMessage() {
    if (getSession().isStopped()) {
      return XDebuggerBundle.message("debugger.state.message.disconnected");
    }
    else if (isConnected()) {
      return XDebuggerBundle.message("debugger.state.message.connected");
    }
    else {
      return getConnectionMessage();
    }
  }

  public void addProcessListener(ProcessListener listener) {
    ProcessHandler handler = doGetProcessHandler();
    if (handler != null) {
      handler.addProcessListener(listener);
    }
  }

  public boolean isWaitingForConnection() {
    return myWaitingForConnection;
  }

  public void setWaitingForConnection(boolean waitingForConnection) {
    myWaitingForConnection = waitingForConnection;
  }

  public int getConnectTimeout() {
    return CONNECTION_TIMEOUT;
  }

  @Override
  public @NotNull Project getProject() {
    return getSession().getProject();
  }

  @Override
  public @Nullable XSourcePosition getSourcePositionForName(String name, String parentType) {
    try {
      PyStackFrame frame = currentFrame();
      PySourcePositionResolverBase resolver = PyDebuggerFacade.getInstance().createSourcePositionResolver(frame, getProject());
      return resolver != null ? resolver.getSourcePositionForName(name, parentType) : null;
    } catch (PyDebuggerException e) {
      LOG.warn("Could not retrieve current frame for source position resolution", e);
      return null;
    }
  }

  @Override
  public @Nullable XSourcePosition getSourcePositionForType(String typeName) {
    try {
      PyStackFrame frame = currentFrame();
      PySourcePositionResolverBase resolver = PyDebuggerFacade.getInstance().createSourcePositionResolver(frame, getProject());
      return resolver != null ? resolver.getSourcePositionForType(typeName) : null;
    } catch (PyDebuggerException e) {
      LOG.warn("Could not retrieve current frame for source position resolution", e);
      return null;
    }
  }

  @Override
  public void showNumericContainer(@NotNull PyDebugValue value) {
    PyViewNumericContainerAction.showNumericViewer(getProject(), value);
  }

  @Override
  public void addFrameListener(@NotNull PyFrameListener listener) {
    myFrameListeners.add(listener);
  }

  @Override
  public boolean isSimplifiedView() {
    return PyDebuggerSettings.getInstance().isSimplifiedView();
  }

  boolean isFailedTestStop(@NotNull PyThreadInfo threadInfo) {
    return threadInfo.isExceptionBreak() && !myRegisteredExceptionBreakpoints.containsKey(threadInfo.getMessage());
  }

  private @Nullable XValueChildrenList getFrameFromCache(@NotNull PyStackFrame frame) {
    return myStackFrameCache.getOrDefault(frame.getThreadFrameId(), null);
  }

  private static @Nullable PyDebugValue getExceptionDataFromFrame(@NotNull XValueChildrenList values) {
    for (int i = 0; i < values.size(); i++) {
      if (values.getName(i).equals("__exception__")) {
        return (PyDebugValue)values.getValue(i);
      }
    }
    return null;
  }

  private interface DebuggerFactory {
    @NotNull
    ProcessDebugger createDebugger(@NotNull PyDebugProcess process);
  }
}

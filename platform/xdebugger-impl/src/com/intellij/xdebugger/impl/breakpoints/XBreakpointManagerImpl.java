// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.breakpoints;

import com.intellij.configurationStore.ComponentSerializationUtil;
import com.intellij.configurationStore.XmlSerializer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileEvent;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileUrlChangeAdapter;
import com.intellij.openapi.vfs.ex.http.HttpFileSystem;
import com.intellij.openapi.vfs.impl.BulkVirtualFileListenerAdapterBackgroundable;
import com.intellij.platform.debugger.impl.rpc.XBreakpointId;
import com.intellij.platform.debugger.impl.shared.BreakpointRequestCounter;
import com.intellij.platform.debugger.impl.shared.proxy.XLineBreakpointProxy;
import com.intellij.util.EventDispatcher;
import com.intellij.util.SmartList;
import com.intellij.util.concurrency.SequentialTaskExecutor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import com.intellij.util.messages.SimpleMessageBusConnection;
import com.intellij.util.ui.UIUtil;
import com.intellij.xdebugger.BreakpointErrorData;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointListener;
import com.intellij.xdebugger.breakpoints.XBreakpointManager;
import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.breakpoints.XLineBreakpointAdditionalInfo;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpointVerticalPlacement;
import com.intellij.xdebugger.impl.BreakpointManagerState;
import com.intellij.xdebugger.impl.XDebuggerManagerImpl;
import com.intellij.xdebugger.impl.XDebuggerUtilImpl;
import com.intellij.xdebugger.impl.proxy.MonolithBreakpointManagerKt;
import kotlinx.coroutines.CoroutineScope;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static com.intellij.util.progress.CancellationUtil.withLockMaybeCancellable;
import static com.intellij.xdebugger.impl.proxy.MonolithBreakpointProxyKt.asProxy;

@ApiStatus.Internal
public final class XBreakpointManagerImpl implements XBreakpointManager {
  private static final Logger LOG = Logger.getInstance(XBreakpointManagerImpl.class);

  private final ReentrantLock myLock = new ReentrantLock();

  private final MultiMap<XBreakpointType, XBreakpointBase<?, ?, ?>> myBreakpoints = MultiMap.createLinkedSet();
  private final Map<XBreakpointType, Set<XBreakpointBase<?, ?, ?>>> myDefaultBreakpoints = new LinkedHashMap<>();
  private final Map<XBreakpointType, BreakpointState> myBreakpointsDefaults = new LinkedHashMap<>();
  private final PendingBreakpoints myPendingBreakpoints = new PendingBreakpoints();
  private final Set<XBreakpointBase<?, ?, ?>> myAllBreakpoints = new LinkedHashSet<>();
  private final Map<XBreakpointType, EventDispatcher<XBreakpointListener>> myDispatchers = new ConcurrentHashMap<>();
  private volatile XBreakpointsDialogState myBreakpointsDialogSettings;
  private final XLineBreakpointManager<XLineBreakpointProxy> myLineBreakpointManager;
  private final Project myProject;
  private final XDebuggerManagerImpl myDebuggerManager;
  private final XDependentBreakpointManager myDependentBreakpointManager;
  @NotNull private final CoroutineScope myCoroutineScope;
  private final BreakpointRequestCounter myRequestCounter = new BreakpointRequestCounter();
  private long myTime;
  private volatile @Nullable String myDefaultGroup;
  private final RemovedBreakpointsHistory myRemovalHistory = new RemovedBreakpointsHistory(myLock);
  private volatile boolean myFirstLoadDone = false;

  public XBreakpointManagerImpl(@NotNull Project project,
                                @NotNull XDebuggerManagerImpl debuggerManager,
                                SimpleMessageBusConnection messageBusConnection,
                                @NotNull CoroutineScope coroutineScope) {
    myProject = project;
    myDebuggerManager = debuggerManager;
    myCoroutineScope = coroutineScope;
    myDependentBreakpointManager = new XDependentBreakpointManager(this);
    myLineBreakpointManager = new XLineBreakpointManager<>(project, MonolithBreakpointManagerKt.asProxy(this));

    XBreakpointType.EXTENSION_POINT_NAME.addExtensionPointListener(coroutineScope, new ExtensionPointListener<>() {
      @SuppressWarnings("unchecked")
      @Override
      public void extensionAdded(@NotNull XBreakpointType type, @NotNull PluginDescriptor pluginDescriptor) {
        //the project may be 'temporarily disposed' in tests if this class was created from a light test
        if (project.isDisposed()) return;
        myPendingBreakpoints.typeAdded(type);
        var breakpoint = createDefaultBreakpoint(type);
        if (breakpoint != null) {
          boolean breakpointAdded = withLockMaybeCancellable(myLock, () -> {
            if (!myPendingBreakpoints.canAddDefaultOnRegistration(type)) return false;
            var defaultBreakpoints = myDefaultBreakpoints.get(type);
            if (defaultBreakpoints == null ||
                !hasSimilarBreakpointState(breakpoint.getState(), ContainerUtil.map(defaultBreakpoints, XBreakpointBase::getState))) {
              addBreakpointImpl(breakpoint, true, false);
              return true;
            }
            return false;
          });
          if (breakpointAdded) {
            sendBreakpointEvent(type, listener -> listener.breakpointAdded(breakpoint));
          }
          else {
            breakpoint.dispose();
          }
        }
      }

      @Override
      public void extensionRemoved(@NotNull XBreakpointType type, @NotNull PluginDescriptor pluginDescriptor) {
        withLockMaybeCancellable(myLock, () -> {
          myPendingBreakpoints.typeRemoved(type);
          //noinspection unchecked
          for (Object b : getBreakpoints(type)) {
            XBreakpoint<?> breakpoint = (XBreakpoint<?>)b;
            doRemoveBreakpointImpl(breakpoint, isDefaultBreakpoint(breakpoint));
          }
          myRemovalHistory.forget(type);
          myBreakpointsDefaults.remove(type);
          myDefaultBreakpoints.remove(type);
        });
      }
    });

    messageBusConnection.subscribe(VirtualFileManager.VFS_CHANGES_BG, new BulkVirtualFileListenerAdapterBackgroundable(new VirtualFileUrlChangeAdapter() {
      @Override
      public void fileDeleted(@NotNull VirtualFileEvent event) {
        myLineBreakpointManager.onFileDeleted(event.getFile());
      }

      @Override
      protected void fileUrlChanged(String oldUrl, String newUrl) {
        myLineBreakpointManager.onFileUrlChanged(oldUrl, newUrl);
      }
    }));
  }

  public void init() {
    Project project = myProject;
    if (!project.isDefault()) {
      if (!ApplicationManager.getApplication().isUnitTestMode()) {
        HttpFileSystem.getInstance().addFileListener(this::updateBreakpointInHttpFile, project);
      }
    }
  }

  private final ExecutorService myHttpBreakpointUpdater =
    SequentialTaskExecutor.createSequentialApplicationPoolExecutor("HttpFileSystem breakpoints updater");

  private void updateBreakpointInHttpFile(final VirtualFile file) {
    ReadAction
      .nonBlocking(() -> changedBreakpoints(file))
      .coalesceBy(Pair.create(this, file))
      .expireWith(myProject)
      .finishOnUiThread(ModalityState.defaultModalityState(), this::fireBreakpointsChanged)
      .submit(myHttpBreakpointUpdater);
  }

  private @NotNull Collection<? extends XBreakpointBase<?, ?, ?>> changedBreakpoints(VirtualFile file) {
    Collection<XBreakpointBase<?, ?, ?>> result = new ArrayList<>();
    for (XBreakpointBase<?, ?, ?> breakpoint : getAllBreakpoints()) {
      ProgressManager.checkCanceled();
      XSourcePosition position = breakpoint.getSourcePosition();
      if (position != null && Comparing.equal(position.getFile(), file)) {
        result.add(breakpoint);
      }
    }
    return result;
  }

  public XLineBreakpointManager<XLineBreakpointProxy> getLineBreakpointManager() {
    return myLineBreakpointManager;
  }

  public XDependentBreakpointManager getDependentBreakpointManager() {
    return myDependentBreakpointManager;
  }

  public XDebuggerManagerImpl getDebuggerManager() {
    return myDebuggerManager;
  }

  public Project getProject() {
    return myProject;
  }

  @ApiStatus.Internal
  public @NotNull CoroutineScope getCoroutineScope() {
    return myCoroutineScope;
  }

  @ApiStatus.Internal
  public BreakpointRequestCounter getRequestCounter() {
    return myRequestCounter;
  }

  @Override
  public @NotNull <T extends XBreakpointProperties> XBreakpoint<T> addBreakpoint(final XBreakpointType<XBreakpoint<T>,T> type, final @Nullable T properties) {
    return doAddBreakpoint(type, properties, false, null);
  }

  @Override
  @ApiStatus.Internal
  public @NotNull <T extends XBreakpointProperties> XBreakpoint<T> addBreakpoint(XBreakpointType<XBreakpoint<T>, T> type, @Nullable T properties, @Nullable SuspendPolicy suspendPolicy) {
    return doAddBreakpoint(type, properties, false, suspendPolicy);
  }

  public @NotNull <T extends XBreakpointProperties> XBreakpoint<T> addDefaultBreakpoint(final XBreakpointType<XBreakpoint<T>,T> type, final @Nullable T properties) {
    return doAddBreakpoint(type, properties, true, null);
  }

  private @NotNull <T extends XBreakpointProperties> XBreakpoint<T> doAddBreakpoint(XBreakpointType<XBreakpoint<T>, T> type, @Nullable T properties, boolean defaultBreakpoint, @Nullable SuspendPolicy suspendPolicy) {
    return withLockMaybeCancellable(myLock, () -> {
      XBreakpointBase<?, T, ?> breakpoint = createBreakpoint(type, properties, true, defaultBreakpoint);
      if (suspendPolicy != null) breakpoint.setSuspendPolicy(suspendPolicy);
      addBreakpoint(breakpoint, defaultBreakpoint, true);
      return breakpoint;
    });
  }

  private <T extends XBreakpointProperties> XBreakpointBase<XBreakpoint<T>, T, BreakpointState> createBreakpoint(
    XBreakpointType<XBreakpoint<T>, T> type,
    T properties,
    boolean enabled,
    boolean defaultBreakpoint
  ) {
    assert myLock.isHeldByCurrentThread();
    BreakpointState state = new BreakpointState(enabled, type.getId(), defaultBreakpoint ? 0 : ++myTime, type.getDefaultSuspendPolicy());
    getBreakpointDefaults(type).applyDefaults(state);
    state.setGroup(myDefaultGroup);
    return new XBreakpointBase<>(type, this, properties, state);
  }

  private void addBreakpoint(final XBreakpointBase<?, ?, ?> breakpoint, final boolean defaultBreakpoint, boolean isNewBreakpoint) {
    assert myLock.isHeldByCurrentThread();
    addBreakpointImpl(breakpoint, defaultBreakpoint, isNewBreakpoint);
    sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointAdded(breakpoint));
  }

  private void addBreakpointImpl(XBreakpointBase<?, ?, ?> breakpoint, boolean defaultBreakpoint, boolean isNewBreakpoint) {
    assert myLock.isHeldByCurrentThread();
    XBreakpointType<?, ?> type = breakpoint.getType();
    if (defaultBreakpoint) {
      myDefaultBreakpoints.computeIfAbsent(type, _ -> new LinkedHashSet<>()).add(breakpoint);
    }
    else {
      myBreakpoints.putValue(type, breakpoint);
      if (isNewBreakpoint) {
        BreakpointsUsageCollector.reportNewBreakpoint(breakpoint, type, getDebuggerManager().getCurrentSession() != null);
      }
    }
    myAllBreakpoints.add(breakpoint);
    if (breakpoint instanceof XLineBreakpointImpl<?> lineBreakpoint) {
      myLineBreakpointManager.registerBreakpoint(asProxy(lineBreakpoint));
    }
  }

  private @NotNull XBreakpointListener<XBreakpoint<?>> getBreakpointDispatcherMulticaster() {
    //noinspection unchecked
    return myProject.getMessageBus().syncPublisher(XBreakpointListener.TOPIC);
  }

  private void fireBreakpointsChanged(Collection<? extends XBreakpointBase<?, ?, ?>> breakpoints) {
    for (XBreakpointBase<?, ?, ?> breakpoint : breakpoints) {
      fireBreakpointChanged(breakpoint);
    }
  }

  private boolean isRegistered(XBreakpoint<?> breakpoint) {
    return withLockMaybeCancellable(myLock, () -> myAllBreakpoints.contains(breakpoint));
  }

  public void fireBreakpointChanged(XBreakpointBase<?, ?, ?> breakpoint) {
    if (isRegistered(breakpoint)) {
      sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointChanged(breakpoint));
    }
  }

  public void fireBreakpointPresentationUpdated(XBreakpoint<?> breakpoint, @Nullable XDebugSession session) {
    if (isRegistered(breakpoint)) {
      sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointPresentationUpdated(breakpoint, session));
    }
  }

  public void fireBreakpointError(@NotNull XBreakpoint<?> breakpoint,
                                  @NotNull XDebugSession session,
                                  @NotNull BreakpointErrorData error) {
    if (isRegistered(breakpoint)) {
      sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointError(breakpoint, session, error));
    }
  }

  public void fireBreakpointLogMessage(@NotNull XBreakpoint<?> breakpoint,
                                       @NotNull XDebugSession session,
                                       @NotNull String message) {
    if (isRegistered(breakpoint)) {
      sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointLogMessage(breakpoint, session, message));
    }
  }

  @Override
  public void removeBreakpoint(final @NotNull XBreakpoint<?> breakpoint) {
    removeBreakpoints(List.of(breakpoint));
  }

  void removeBreakpoints(@NotNull Collection<? extends XBreakpoint> toRemove) {
    withLockMaybeCancellable(myLock, () -> toRemove.forEach(this::doRemoveBreakpoint));
  }

  /**
   * Removes the breakpoint and keeps it in the undo history, so {@link #restoreRemovedBreakpoint} can re-create it.
   * Use it for a breakpoint that a document change removes.
   */
  public void removeBreakpointUndoable(@NotNull XBreakpoint<?> breakpoint) {
    withLockMaybeCancellable(myLock, () -> {
      if (!isDefaultBreakpoint(breakpoint)) {
        // The data must be taken before the removal clears the dependencies.
        myRemovalHistory.add(new RemovedBreakpointData((XBreakpointBase<?, ?, ?>)breakpoint));
      }
      doRemoveBreakpoint(breakpoint);
    });
  }

  public void removeAllBreakpoints() {
    withLockMaybeCancellable(myLock, () -> List.copyOf(myAllBreakpoints).forEach(this::doRemoveBreakpoint));
  }

  @SuppressWarnings("unused")
  public void removeDefaultBreakpoint(final @NotNull XBreakpoint<?> breakpoint) {
    withLockMaybeCancellable(myLock, () -> {
      if (!isDefaultBreakpoint(breakpoint)) {
        throw new IllegalStateException("Trying to remove not default breakpoint " + breakpoint);
      }
      doRemoveBreakpointImpl(breakpoint, true);
    });
  }

  private void doRemoveBreakpoint(XBreakpoint<?> breakpoint) {
    assert myLock.isHeldByCurrentThread();
    if (isDefaultBreakpoint(breakpoint)) {
      // removing default breakpoint should just disable it
      breakpoint.setEnabled(false);
    }
    else {
      doRemoveBreakpointImpl(breakpoint, false);
    }
  }

  private void doRemoveBreakpointImpl(XBreakpoint<?> breakpoint, boolean isDefaultBreakpoint) {
    XBreakpointBase<?, ?, ?> breakpointBase = (XBreakpointBase<?, ?, ?>)breakpoint;
    unregisterBreakpoint(breakpointBase, isDefaultBreakpoint);
    List<XBreakpoint<?>> breakpointsToClear = myDependentBreakpointManager.onBreakpointRemoved(breakpoint);

    UIUtil.invokeLaterIfNeeded(() -> breakpointBase.dispose());
    sendBreakpointEvent(breakpoint.getType(), listener -> listener.breakpointRemoved(breakpoint));
    myDependentBreakpointManager.fireDependenciesCleared(breakpointsToClear);
  }

  private void unregisterBreakpoint(XBreakpointBase<?, ?, ?> breakpoint, boolean isDefaultBreakpoint) {
    assert myLock.isHeldByCurrentThread();
    if (isDefaultBreakpoint) {
      Set<XBreakpointBase<?, ?, ?>> typeDefaultBreakpoints = myDefaultBreakpoints.get(breakpoint.getType());
      if (typeDefaultBreakpoints != null) {
        typeDefaultBreakpoints.remove(breakpoint);
      }
    }
    else {
      myBreakpoints.remove(breakpoint.getType(), breakpoint);
    }
    myAllBreakpoints.remove(breakpoint);
    if (breakpoint instanceof XLineBreakpointImpl<?> lineBreakpoint) {
      myLineBreakpointManager.unregisterBreakpoint(asProxy(lineBreakpoint));
    }
  }

  private void sendBreakpointEvent(XBreakpointType type, Consumer<? super XBreakpointListener<XBreakpoint<?>>> event) {
    if (myFirstLoadDone) {
      EventDispatcher<XBreakpointListener> dispatcher = myDispatchers.get(type);
      if (dispatcher != null) {
        //noinspection unchecked
        XBreakpointListener<XBreakpoint<?>> multicaster = dispatcher.getMulticaster();
        event.accept(multicaster);
      }
      event.accept(getBreakpointDispatcherMulticaster());
    }
  }

  @Override
  public @NotNull <T extends XBreakpointProperties> XLineBreakpoint<T> addLineBreakpoint(final XLineBreakpointType<T> type,
                                                                                         final @NotNull String fileUrl,
                                                                                         final int line,
                                                                                         final @Nullable T properties) {
    return addLineBreakpoint(type, fileUrl, line, properties, false);
  }

  @Override
  public @NotNull <T extends XBreakpointProperties> XLineBreakpoint<T> addLineBreakpoint(final XLineBreakpointType<T> type,
                                                                                         final @NotNull String fileUrl,
                                                                                         final int line,
                                                                                         final @Nullable T properties,
                                                                                         boolean temporary) {
    XLineBreakpointAdditionalInfo additionalInfo = new XLineBreakpointAdditionalInfo.Builder()
      .setTemporary(temporary)
      .build();
    return addLineBreakpoint(type, fileUrl, line, properties, additionalInfo);
  }

  @Override
  public @NotNull <T extends XBreakpointProperties> XLineBreakpoint<T> addLineBreakpoint(XLineBreakpointType<T> type,
                                                                                         @NotNull String fileUrl,
                                                                                         int line,
                                                                                         @Nullable T properties,
                                                                                         @NotNull XLineBreakpointAdditionalInfo additionalInfo) {
    return withLockMaybeCancellable(myLock, () -> {
      LineBreakpointState state = new LineBreakpointState(true, type.getId(), fileUrl, line, additionalInfo.getVerticalPlacement(),
                                                          ++myTime, type.getDefaultSuspendPolicy());
      state.setTemporary(additionalInfo.isTemporary());
      getBreakpointDefaults(type).applyDefaults(state);
      state.setGroup(myDefaultGroup);
      XLineBreakpointImpl<T> breakpoint = new XLineBreakpointImpl<>(type, this, properties, state);
      applyAdditionalInfo(breakpoint, additionalInfo);
      addBreakpoint(breakpoint, false, true);
      return breakpoint;
    });
  }

  private static <T extends XBreakpointProperties> void applyAdditionalInfo(@NotNull XLineBreakpointImpl<T> breakpoint,
                                                                            @NotNull XLineBreakpointAdditionalInfo additionalInfo) {
    if (additionalInfo.getSuspendPolicy() != null) {
      breakpoint.setSuspendPolicy(additionalInfo.getSuspendPolicy());
    }
    if (additionalInfo.getLogExpressionIfEnabled() != null) {
      breakpoint.setLogExpressionEnabled(true);
      breakpoint.setLogExpressionObject(additionalInfo.getLogExpressionIfEnabled());
    }
  }

  @Override
  public XBreakpointBase<?,?,?> @NotNull [] getAllBreakpoints() {
    return withLockMaybeCancellable(myLock, () -> myAllBreakpoints.toArray(new XBreakpointBase[0]));
  }

  @Override
  @SuppressWarnings("unchecked")
  public @NotNull <B extends XBreakpoint<?>> Collection<? extends B> getBreakpoints(final @NotNull XBreakpointType<B,?> type) {
    return withLockMaybeCancellable(myLock, () -> {
      List<B> result = new ArrayList<>(getDefaultBreakpoints(type));
      result.addAll((Collection<? extends B>)myBreakpoints.get(type));
      return Collections.unmodifiableList(result);
    });
  }

  @Override
  public @NotNull <B extends XBreakpoint<?>> Collection<? extends B> getBreakpoints(@NotNull Class<? extends XBreakpointType<B, ?>> typeClass) {
    XBreakpointType<B, ?> type = XDebuggerUtil.getInstance().findBreakpointType(typeClass);
    LOG.assertTrue(type != null, "Unregistered breakpoint type " + typeClass + ", registered: " + Arrays.toString(XBreakpointType.EXTENSION_POINT_NAME.getExtensions()));
    return getBreakpoints(type);
  }

  @Override
  public @NotNull <B extends XBreakpoint<?>> Set<B> getDefaultBreakpoints(@NotNull XBreakpointType<B, ?> type) {
    return withLockMaybeCancellable(myLock, () -> {
      Set<XBreakpointBase<?, ?, ?>> breakpointsSet = myDefaultBreakpoints.get(type);
      if (breakpointsSet == null) {
        return Collections.emptySet();
      }
      //noinspection unchecked
      return (Set<B>)Set.copyOf(breakpointsSet);
    });
  }

  @Override
  public @NotNull <B extends XLineBreakpoint<P>, P extends XBreakpointProperties> Collection<B> findBreakpointsAtLine(@NotNull XLineBreakpointType<P> type,
                                                                                                         @NotNull VirtualFile file,
                                                                                                         int line) {
    return doFindBreakpointsAtLine(type, file, line, XLineBreakpointVerticalPlacement.ON_LINE);
  }

  @Override
  public @NotNull <B extends XLineBreakpoint<P>, P extends XBreakpointProperties> Collection<B> findBreakpointsAtLine(@NotNull XLineBreakpointType<P> type,
                                                                                                                     @NotNull VirtualFile file,
                                                                                                                     int line,
                                                                                                                     @NotNull XLineBreakpointVerticalPlacement placement) {
    return doFindBreakpointsAtLine(type, file, line, placement);
  }

  private @NotNull <B extends XLineBreakpoint<P>, P extends XBreakpointProperties> Collection<B> doFindBreakpointsAtLine(@NotNull XLineBreakpointType<P> type,
                                                                                                                          @NotNull VirtualFile file,
                                                                                                                          int line,
                                                                                                                          @NotNull XLineBreakpointVerticalPlacement placement) {
    return withLockMaybeCancellable(myLock, () -> {
      //noinspection unchecked
      return (Collection<B>)myBreakpoints.get(type).stream()
        .filter(XLineBreakpoint.class::isInstance)
        .map(b -> (XLineBreakpoint<P>)b)
        .filter(b -> b.getFileUrl().equals(file.getUrl()) && b.getLine() == line)
        .filter(b -> b.getPlacement() == placement)
        .toList();
    });
  }

  @Override
  public @Nullable <P extends XBreakpointProperties> XLineBreakpoint<P> findBreakpointAtLine(final @NotNull XLineBreakpointType<P> type,
                                                                                             final @NotNull VirtualFile file,
                                                                                             final int line) {
    return findBreakpointAtLine(type, file, line, XLineBreakpointVerticalPlacement.ON_LINE);
  }

  public @Nullable <P extends XBreakpointProperties> XLineBreakpoint<P> findBreakpointAtLine(final @NotNull XLineBreakpointType<P> type,
                                                                                             final @NotNull VirtualFile file,
                                                                                             final int line,
                                                                                             final @NotNull XLineBreakpointVerticalPlacement placement) {
    return ContainerUtil.getFirstItem(doFindBreakpointsAtLine(type, file, line, placement));
  }

  @Override
  public boolean isDefaultBreakpoint(@NotNull XBreakpoint<?> breakpoint) {
    return withLockMaybeCancellable(myLock, () ->
      ContainerUtil.exists(myDefaultBreakpoints.values(), s -> s.contains(breakpoint)));
  }

  private <T extends XBreakpointProperties<?>> EventDispatcher<XBreakpointListener> getOrCreateDispatcher(final XBreakpointType<?,T> type) {
    return myDispatchers.computeIfAbsent(type, _ -> EventDispatcher.create(XBreakpointListener.class));
  }

  @Override
  public <B extends XBreakpoint<P>, P extends XBreakpointProperties> void addBreakpointListener(final @NotNull XBreakpointType<B,P> type, final @NotNull XBreakpointListener<B> listener) {
    getOrCreateDispatcher(type).addListener(listener);
  }

  @Override
  public <B extends XBreakpoint<P>, P extends XBreakpointProperties> void removeBreakpointListener(final @NotNull XBreakpointType<B,P> type,
                                                                                                   final @NotNull XBreakpointListener<B> listener) {
    getOrCreateDispatcher(type).removeListener(listener);
  }

  @Override
  public <B extends XBreakpoint<P>, P extends XBreakpointProperties> void addBreakpointListener(final @NotNull XBreakpointType<B,P> type, final @NotNull XBreakpointListener<B> listener,
                                                                                                final Disposable parentDisposable) {
    getOrCreateDispatcher(type).addListener(listener, parentDisposable);
  }

  @Override
  public void updateBreakpointPresentation(@NotNull XLineBreakpoint<?> breakpoint, @Nullable Icon icon, @Nullable String errorMessage) {
    XLineBreakpointImpl lineBreakpoint = (XLineBreakpointImpl)breakpoint;
    CustomizedBreakpointPresentation presentation = lineBreakpoint.getCustomizedPresentation();
    if (presentation == null) {
      if (icon == null && errorMessage == null) {
        return;
      }
      presentation = new CustomizedBreakpointPresentation();
    }
    else if (Comparing.equal(presentation.getIcon(), icon) && Comparing.strEqual(presentation.getErrorMessage(), errorMessage)) {
      return;
    }

    presentation.setErrorMessage(errorMessage);
    presentation.setIcon(icon);
    lineBreakpoint.setCustomizedPresentation(presentation);
    // we call update directly since visual presentation is disabled on the backend
    lineBreakpoint.fireBreakpointPresentationUpdated(null);
  }

  @ApiStatus.Internal
  public @NotNull BreakpointManagerState saveState(@NotNull BreakpointManagerState state) {
    assert !myLock.isHeldByCurrentThread();
    while (true) {
      Map<XBreakpointBase<?, ?, ?>, BreakpointState> breakpointStates = new LinkedHashMap<>();
      for (XBreakpointBase<?, ?, ?> breakpoint : getAllBreakpoints()) {
        breakpointStates.put(breakpoint, breakpoint.getState());
      }
      Map<XBreakpointType<?, ?>, BreakpointState> breakpointTypeToDefaultState = new HashMap<>();
      for (var type : XBreakpointUtil.breakpointTypes()) {
        var breakpoint = createDefaultBreakpoint(type);
        if (breakpoint == null) continue;
        try {
          breakpointTypeToDefaultState.put(breakpoint.getType(), breakpoint.getState());
        }
        finally {
          breakpoint.dispose();
        }
      }

      boolean saved = withLockMaybeCancellable(myLock, () -> {
        if (!myAllBreakpoints.equals(breakpointStates.keySet())) {
          return false;
        }
        saveStateImpl(state, breakpointTypeToDefaultState, breakpointStates);
        return true;
      });

      if (saved) {
        return state;
      }
    }
  }

  private void saveStateImpl(@NotNull BreakpointManagerState state,
                             Map<? extends XBreakpointType<?, ?>, ? extends BreakpointState> breakpointTypeToDefaultState,
                             Map<XBreakpointBase<?, ?, ?>, ? extends BreakpointState> breakpointStates) {
    assert myLock.isHeldByCurrentThread();
    for (var breakpointState : breakpointStates.values()) {
      breakpointState.setDependencyState(null);
    }
    myDependentBreakpointManager.saveState(myPendingBreakpoints.dependencyIds());

    List<BreakpointState> defaultBreakpoints = new SmartList<>();
    for (var entry : myDefaultBreakpoints.entrySet()) {
      var defaultState = breakpointTypeToDefaultState.get(entry.getKey());
      if (defaultState == null) continue;
      var breakpoints = entry.getValue();
      var states = ContainerUtil.map(breakpoints, breakpointStates::get);
      if (ContainerUtil.exists(states, breakpointState -> statesAreDifferent(breakpointState, defaultState, false))) {
        defaultBreakpoints.addAll(states);
      }
    }

    List<BreakpointState> breakpoints = ContainerUtil.map(myBreakpoints.values(), breakpointStates::get);

    List<BreakpointState> breakpointsDefaults = new SmartList<>();
    for (Map.Entry<XBreakpointType, BreakpointState> entry : myBreakpointsDefaults.entrySet()) {
      if (statesAreDifferent(entry.getValue(), createBreakpointDefaults(entry.getKey()), false)) {
        breakpointsDefaults.add(entry.getValue());
      }
    }

    state.getDefaultBreakpoints().clear();
    state.getDefaultBreakpoints().addAll(defaultBreakpoints);
    state.getBreakpoints().clear();
    state.getBreakpoints().addAll(breakpoints);
    state.getBreakpointsDefaults().clear();
    state.getBreakpointsDefaults().addAll(breakpointsDefaults);
    myPendingBreakpoints.addTo(state);

    state.setBreakpointsDialogProperties(myBreakpointsDialogSettings);
    state.setDefaultGroup(myDefaultGroup);
  }

  public static boolean statesAreDifferent(BreakpointState state1, BreakpointState state2, boolean ignoreTimestamp) {
    long timeStamp1 = state1.getTimeStamp();
    long timeStamp2 = state2.getTimeStamp();
    if (ignoreTimestamp) {
      state1.setTimeStamp(timeStamp2);
    }

    Element elem1 = XmlSerializer.serialize(state1);
    Element elem2 = XmlSerializer.serialize(state2);
    boolean res = !JDOMUtil.areElementsEqual(elem1, elem2);

    if (ignoreTimestamp) {
      state1.setTimeStamp(timeStamp1);
    }
    return res;
  }

  private static @NotNull List<BreakpointState> distinctDefaultBreakpoints(@NotNull List<BreakpointState> defaultBreakpoints) {
    List<BreakpointState> uniqueStates = new SmartList<>();
    for (BreakpointState breakpointState : defaultBreakpoints) {
      if (hasSimilarBreakpointState(breakpointState, uniqueStates)) {
        continue;
      }
      uniqueStates.add(breakpointState);
    }
    return uniqueStates;
  }

  private static boolean hasSimilarBreakpointState(BreakpointState breakpointState, Collection<? extends BreakpointState> states) {
    return ContainerUtil.exists(states, existingState -> !statesAreDifferent(existingState, breakpointState, true));
  }

  @ApiStatus.Internal
  public void loadState(@NotNull BreakpointManagerState state) {
    assert !myLock.isHeldByCurrentThread();
    // Prepare plug-in data before taking myLock.
    var defaultTypesToReplace = withStateLock(() -> new HashSet<>(myDefaultBreakpoints.keySet()));
    var types = XBreakpointUtil.breakpointTypes();
    defaultTypesToReplace.addAll(types);
    Map<String, XBreakpointType<?, ?>> typesById = new HashMap<>();
    types.forEach(type -> typesById.putIfAbsent(type.getId(), type));
    var generatedDefaultBreakpoints = createDefaultBreakpoints(types);
    var savedDefaults = distinctDefaultBreakpoints(state.getDefaultBreakpoints());
    var pending = new LinkedHashMap<String, BreakpointManagerState>();
    Function<String, BreakpointManagerState> pendingGroup = id -> pending.computeIfAbsent(id, _ -> new BreakpointManagerState());
    Consumer<BreakpointState> deferDefault = saved -> pendingGroup.apply(saved.getTypeId()).getDefaultBreakpoints().add(saved);
    Consumer<BreakpointState> deferBreakpoint = saved -> pendingGroup.apply(saved.getTypeId()).getBreakpoints().add(saved);
    var preparedDefaultBreakpoints = prepareBreakpoints(savedDefaults, typesById, deferDefault);
    var preparedBreakpoints = prepareBreakpoints(state.getBreakpoints(), typesById, deferBreakpoint);

    // Replace manager state while holding myLock.
    withStateLock(() -> {
      if (typesById.values().removeIf(myPendingBreakpoints::isTypeRemoved)) {
        pending.clear();
        Predicate<BreakpointState> missingType = saved -> !typesById.containsKey(saved.getTypeId());
        savedDefaults.stream().filter(missingType).forEach(deferDefault);
        state.getBreakpoints().stream().filter(missingType).forEach(deferBreakpoint);
        preparedDefaultBreakpoints.removeIf(prepared -> missingType.test(prepared.state()));
        preparedBreakpoints.removeIf(prepared -> missingType.test(prepared.state()));
      }
      myPendingBreakpoints.setSavedDefaultTypes(savedDefaults);
      myBreakpointsDialogSettings = state.getBreakpointsDialogProperties();

      for (var breakpoint : List.copyOf(myAllBreakpoints)) {
        boolean isDefault = isDefaultBreakpoint(breakpoint);
        if (isDefault && myPendingBreakpoints.keepDefaultAddedDuringLoad(breakpoint.getType(), defaultTypesToReplace)) continue;
        doRemoveBreakpointImpl(breakpoint, isDefault);
      }
      myDefaultBreakpoints.values().removeIf(Set::isEmpty);
      myBreakpointsDefaults.clear();
      for (var saved : ContainerUtil.concat(state.getDefaultBreakpoints(), state.getBreakpoints())) {
        myTime = Math.max(myTime, saved.getTimeStamp());
      }

      for (var prepared : preparedDefaultBreakpoints) {
        loadBreakpoint(prepared, true);
      }

      for (XBreakpointBase<?, ?, ?> b : generatedDefaultBreakpoints) {
        if (!myPendingBreakpoints.isTypeRemoved(b.getType()) && !myDefaultBreakpoints.containsKey(b.getType())) {
          addBreakpoint(b, true, false);
        }
        else {
          b.dispose();
        }
      }

      for (var prepared : preparedBreakpoints) {
        loadBreakpoint(prepared, false);
      }

      for (var defaults : state.getBreakpointsDefaults()) {
        var type = typesById.get(defaults.getTypeId());
        if (type != null) myBreakpointsDefaults.put(type, defaults);
        else pendingGroup.apply(defaults.getTypeId()).getBreakpointsDefaults().add(defaults);
      }

      myDependentBreakpointManager.loadState();
      myDefaultGroup = state.getDefaultGroup();
      myFirstLoadDone = true;
      myPendingBreakpoints.replaceWith(pending);
    });
    myPendingBreakpoints.restoreRegistered(pending);
  }

  public void noStateLoaded() {
    assert !myLock.isHeldByCurrentThread();
    // create default breakpoint without locking
    var defaultBreakpoints = createDefaultBreakpoints(XBreakpointUtil.breakpointTypes());

    withLockMaybeCancellable(myLock, () -> {
      myDefaultBreakpoints.clear();
      defaultBreakpoints.forEach(b -> addBreakpoint(b, true, false));
      myFirstLoadDone = true;
    });
  }

  private List<? extends XBreakpointBase<?, ?, ?>> createDefaultBreakpoints(List<XBreakpointType<?, ?>> types) {
    assert !myLock.isHeldByCurrentThread();
    return types.stream().map(this::createDefaultBreakpoint).filter(Objects::nonNull).toList();
  }

  private @Nullable <P extends XBreakpointProperties> XBreakpointBase<?, P, ?> createDefaultBreakpoint(final XBreakpointType<? extends XBreakpoint<P>, P> type) {
    assert !myLock.isHeldByCurrentThread();
    return (XBreakpointBase<?, P, ?>)type.createDefaultBreakpoint(properties -> {
      //noinspection unchecked
      return withLockMaybeCancellable(myLock, () ->
        createBreakpoint((XBreakpointType<XBreakpoint<P>, P>)type, properties, false, true));
    });
  }

  private @NotNull List<PreparedBreakpoint> prepareBreakpoints(List<? extends BreakpointState> states,
                                                               Map<String, XBreakpointType<?, ?>> typesById,
                                                               Consumer<BreakpointState> defer) {
    assert !myLock.isHeldByCurrentThread();
    List<PreparedBreakpoint> result = new ArrayList<>();
    for (var state : states) {
      var type = typesById.get(state.getTypeId());
      if (type == null) defer.accept(state);
      else ContainerUtil.addIfNotNull(result, prepareSavedBreakpoint(type, state));
    }
    return result;
  }

  private <B extends XBreakpoint<P>, P extends XBreakpointProperties<?>> @NotNull PreparedBreakpoint prepareBreakpoint(
    @NotNull XBreakpointType<B, P> type,
    @NotNull BreakpointState state
  ) {
    assert !myLock.isHeldByCurrentThread();
    P properties = type.createProperties();
    if (properties != null) {
      ComponentSerializationUtil.loadComponentState((PersistentStateComponent<?>)properties, state.getPropertiesElement());
    }
    return new PreparedBreakpoint(state, () -> createBreakpoint(type, properties, state));
  }

  private @Nullable PreparedBreakpoint prepareSavedBreakpoint(XBreakpointType<?, ?> type, BreakpointState state) {
    if (type instanceof XLineBreakpointType<?> &&
        (!(state instanceof LineBreakpointState line) || line.getFileUrl() == null || line.getFileUrl().isBlank())) {
      LOG.warn("Skipping a saved line breakpoint without a URL for type " + type.getId());
      return null;
    }
    return prepareBreakpoint(type, state);
  }

  private void loadBreakpoint(@NotNull PreparedBreakpoint preparedBreakpoint, boolean defaultBreakpoint) {
    loadBreakpoint(preparedBreakpoint, defaultBreakpoint, false);
  }

  private XBreakpointBase<?, ?, ?> loadBreakpoint(@NotNull PreparedBreakpoint preparedBreakpoint, boolean defaultBreakpoint, boolean initUI) {
    assert myLock.isHeldByCurrentThread();
    XBreakpointBase<?, ?, ?> breakpoint = preparedBreakpoint.breakpointFactory().get();
    addBreakpoint(breakpoint, defaultBreakpoint, initUI);
    return breakpoint;
  }

  public XBreakpointsDialogState getBreakpointsDialogSettings() {
    return myBreakpointsDialogSettings;
  }

  public void setBreakpointsDialogSettings(XBreakpointsDialogState breakpointsDialogSettings) {
    myBreakpointsDialogSettings = breakpointsDialogSettings;
  }

  public @Nullable String getDefaultGroup() {
    return withLockMaybeCancellable(myLock, () -> myDefaultGroup);
  }

  public void setDefaultGroup(@Nullable String defaultGroup) {
    withLockMaybeCancellable(myLock, () -> {
      myDefaultGroup = defaultGroup;
    });
  }

  @SuppressWarnings("unchecked")
  private <B extends XBreakpoint<P>, P extends XBreakpointProperties<?>> XBreakpointBase<B, P, ?> createBreakpoint(
    XBreakpointType<B, P> type,
    @Nullable P properties,
    BreakpointState state) {
    if (type instanceof XLineBreakpointType<?> && state instanceof LineBreakpointState lineBreakpointState) {
      XLineBreakpointType<P> lineType = (XLineBreakpointType<P>)type;
      return (XBreakpointBase<B, P, ?>)new XLineBreakpointImpl<>(lineType, this, properties, lineBreakpointState);
    }
    else {
      return new XBreakpointBase<>(type, this, properties, state);
    }
  }

  private static @Nullable XBreakpointType<?, ?> findBreakpointType(@NotNull BreakpointState state) {
    XBreakpointType<?, ?> type = XBreakpointUtil.findType(state.getTypeId());
    if (type == null) {
      LOG.warn("Unknown breakpoint type " + state.getTypeId());
    }
    return type;
  }

  private record PreparedBreakpoint(BreakpointState state, Supplier<XBreakpointBase<?, ?, ?>> breakpointFactory) {
  }

  public @NotNull BreakpointState getBreakpointDefaults(@NotNull XBreakpointType type) {
    return withLockMaybeCancellable(myLock, () ->
      myBreakpointsDefaults.computeIfAbsent(type, _ -> createBreakpointDefaults(type)));
  }

  /**
   * Returns the default suspend policy of {@code type}.
   * Unlike {@link #getBreakpointDefaults}, this method adds no defaults entry for {@code type}.
   */
  public @NotNull SuspendPolicy getDefaultSuspendPolicy(@NotNull XBreakpointType type) {
    return withLockMaybeCancellable(myLock, () -> {
      BreakpointState defaults = myBreakpointsDefaults.get(type);
      return defaults != null ? defaults.getSuspendPolicy() : type.getDefaultSuspendPolicy();
    });
  }

  public void setDefaultSuspendPolicy(@NotNull XBreakpointType type, @NotNull SuspendPolicy suspendPolicy) {
    withLockMaybeCancellable(myLock, () -> {
      getBreakpointDefaults(type).setSuspendPolicy(suspendPolicy);
    });
  }

  @Nullable
  public <T extends XBreakpointProperties> XLineBreakpoint<T> copyLineBreakpoint(@NotNull XLineBreakpoint<T> source,
                                                                                 @NotNull String fileUrl,
                                                                                 int line) {
    assert !myLock.isHeldByCurrentThread();
    if (!(source instanceof XLineBreakpointImpl<?> lineBreakpoint)) {
      return null;
    }
    LineBreakpointState sourceState = lineBreakpoint.getState();

    Element element = XmlSerializer.serialize(sourceState);
    LineBreakpointState newState =
      element == null ? new LineBreakpointState() : XmlSerializer.deserialize(element, LineBreakpointState.class);
    newState.setLine(line);
    newState.setFileUrl(fileUrl);
    newState.setDependencyState(null);

    XBreakpointType<?, ?> type = findBreakpointType(newState);
    if (type == null) {
      return null;
    }
    PreparedBreakpoint preparedBreakpoint = prepareBreakpoint(type, newState);

    return withLockMaybeCancellable(myLock, () -> {
      if (!myAllBreakpoints.contains(source)) {
        return null;
      }

      //noinspection unchecked
      XLineBreakpointImpl<T> breakpoint = (XLineBreakpointImpl<T>)loadBreakpoint(preparedBreakpoint, false, true);
      myDependentBreakpointManager.copyMasterBreakpoint(source, breakpoint);
      return breakpoint;
    });
  }

  private static @NotNull BreakpointState createBreakpointDefaults(@NotNull XBreakpointType type) {
    BreakpointState state = new BreakpointState();
    state.setTypeId(type.getId());
    state.setSuspendPolicy(type.getDefaultSuspendPolicy());
    return state;
  }

  <T> T withStateLock(@NotNull Supplier<T> action) {
    return withLockMaybeCancellable(myLock, action::get);
  }

  boolean isStateLockHeldByCurrentThread() {
    return myLock.isHeldByCurrentThread();
  }

  void withStateLock(@NotNull Runnable action) {
    withLockMaybeCancellable(myLock, action);
  }

  public void removeBreakpointsInDocument(Document document) {
    var breakpoints = XDebuggerUtilImpl.getDocumentBreakpoints(document, myLineBreakpointManager);
    removeBreakpoints(breakpoints);
  }

  public void rememberRemovedBreakpoint(@NotNull XBreakpointBase breakpoint) {
    withLockMaybeCancellable(myLock, () -> {
      myRemovalHistory.setLast(new RemovedBreakpointData(breakpoint));
    });
  }

  public @Nullable XBreakpointBase getLastRemovedBreakpoint() {
    return withLockMaybeCancellable(myLock, () -> {
      RemovedBreakpointData last = myRemovalHistory.getLast();
      return last != null ? last.myBreakpoint : null;
    });
  }

  public @Nullable XBreakpoint restoreLastRemovedBreakpoint() {
    // FIXME[inline-bp]: support multiple breakpoints restore
    RemovedBreakpointData data = withLockMaybeCancellable(myLock, () -> myRemovalHistory.takeLast());
    return data != null ? data.restore(true) : null;
  }

  public boolean canRestoreLastRemovedBreakpoint() {
    return withLockMaybeCancellable(myLock, () -> {
      RemovedBreakpointData last = myRemovalHistory.getLast();
      return last != null && last.isRestorable();
    });
  }

  /**
   * Re-creates the breakpoint with the given id that {@link #removeBreakpointUndoable} removed.
   * The restored breakpoint gets a new id. An existing breakpoint at the same position stays.
   *
   * @param line the line for a line breakpoint, or {@code null} to keep the line at the removal time
   * @return the restored breakpoint, or {@code null} when the history has no entry for the id
   */
  public @Nullable XBreakpoint<?> restoreRemovedBreakpoint(@NotNull XBreakpointId id, @Nullable Integer line) {
    assert !myLock.isHeldByCurrentThread();
    RemovedBreakpointData data = withLockMaybeCancellable(myLock, () -> myRemovalHistory.take(id));
    if (data == null) return null;
    if (line != null && data.myBreakpoint instanceof XLineBreakpointImpl<?> lineBreakpoint) {
      lineBreakpoint.getState().setLine(line);
    }
    return data.restore(false);
  }

  /** Keeps saved breakpoints until their type registers. The manager's state lock protects the groups. */
  private final class PendingBreakpoints {
    private final Map<String, BreakpointManagerState> myByType = new LinkedHashMap<>();
    private final Set<XBreakpointType<?, ?>> myRemovedTypes = ContainerUtil.createWeakSet();
    private final Set<String> mySavedDefaultTypes = new HashSet<>();

    private void setSavedDefaultTypes(List<BreakpointState> savedDefaults) {
      assert myLock.isHeldByCurrentThread();
      mySavedDefaultTypes.clear();
      for (var saved : savedDefaults) mySavedDefaultTypes.add(saved.getTypeId());
    }

    private void replaceWith(Map<String, BreakpointManagerState> pending) {
      assert myLock.isHeldByCurrentThread();
      myByType.clear();
      myByType.putAll(pending);
    }

    private void restoreRegistered(Map<String, BreakpointManagerState> pending) {
      // A type can register while loadState prepares its breakpoints.
      pending.forEach((id, group) -> {
        var type = XBreakpointUtil.findType(id);
        if (type != null) restore(type, group);
      });
    }

    private boolean keepDefaultAddedDuringLoad(XBreakpointType<?, ?> type, Set<XBreakpointType> typesToReplace) {
      assert myLock.isHeldByCurrentThread();
      return !typesToReplace.contains(type) && !mySavedDefaultTypes.contains(type.getId());
    }

    private boolean canAddDefaultOnRegistration(XBreakpointType<?, ?> type) {
      assert myLock.isHeldByCurrentThread();
      return !isTypeRemoved(type) && !mySavedDefaultTypes.contains(type.getId());
    }

    private boolean isTypeRemoved(XBreakpointType<?, ?> type) {
      assert myLock.isHeldByCurrentThread();
      return myRemovedTypes.contains(type);
    }

    private void addTo(BreakpointManagerState state) {
      assert myLock.isHeldByCurrentThread();
      for (var group : myByType.values()) {
        state.getDefaultBreakpoints().addAll(group.getDefaultBreakpoints());
        state.getBreakpoints().addAll(group.getBreakpoints());
        state.getBreakpointsDefaults().addAll(group.getBreakpointsDefaults());
      }
    }

    private Set<String> dependencyIds() {
      assert myLock.isHeldByCurrentThread();
      var ids = new HashSet<String>();
      for (var group : myByType.values()) {
        for (var saved : ContainerUtil.concat(group.getDefaultBreakpoints(), group.getBreakpoints())) {
          var dependency = saved.getDependencyState();
          if (dependency != null) {
            ContainerUtil.addIfNotNull(ids, dependency.getId());
            ContainerUtil.addIfNotNull(ids, dependency.getMasterBreakpointId());
          }
        }
      }
      return ids;
    }

    private void typeRemoved(XBreakpointType<?, ?> type) {
      assert myLock.isHeldByCurrentThread();
      myRemovedTypes.add(type);
      mySavedDefaultTypes.remove(type.getId());
      myByType.remove(type.getId());
    }

    private void typeAdded(XBreakpointType<?, ?> type) {
      var group = withStateLock(() -> {
        myRemovedTypes.remove(type);
        return myByType.get(type.getId());
      });
      if (group != null) restore(type, group);
    }

    private void restore(XBreakpointType<?, ?> type, BreakpointManagerState group) {
      var preparedDefaults = ContainerUtil.mapNotNull(group.getDefaultBreakpoints(), state -> prepareSavedBreakpoint(type, state));
      var preparedBreakpoints = ContainerUtil.mapNotNull(group.getBreakpoints(), state -> prepareSavedBreakpoint(type, state));
      var restored = new ArrayList<XBreakpointBase<?, ?, ?>>();
      var restoredDependencies = new LinkedHashMap<XBreakpoint<?>, XBreakpoint<?>>();
      withStateLock(() -> {
        if (myByType.get(type.getId()) != group || isTypeRemoved(type)) return;
        try {
          addSavedBreakpoints(preparedDefaults, true, restored);
          addSavedBreakpoints(preparedBreakpoints, false, restored);
          myByType.remove(type.getId());
        }
        finally {
          if (myByType.get(type.getId()) == group) {
            ProgressManager.getInstance().executeNonCancelableSection(() -> {
              for (var breakpoint : restored) {
                unregisterBreakpoint(breakpoint, isDefaultBreakpoint(breakpoint));
                breakpoint.dispose();
              }
            });
          }
        }
        for (var saved : group.getBreakpointsDefaults()) {
          myBreakpointsDefaults.put(type, saved);
        }
        myDependentBreakpointManager.loadDependencies(restored, restoredDependencies);
      });
      myDependentBreakpointManager.fireDependenciesSet(restoredDependencies);
      for (var breakpoint : restored) {
        sendBreakpointEvent(type, listener -> listener.breakpointAdded(breakpoint));
      }
    }

    private void addSavedBreakpoints(List<PreparedBreakpoint> preparedBreakpoints, boolean defaultBreakpoint,
                                     List<XBreakpointBase<?, ?, ?>> restored) {
      for (var prepared : preparedBreakpoints) {
        var breakpoint = prepared.breakpointFactory().get();
        restored.add(breakpoint);
        addBreakpointImpl(breakpoint, defaultBreakpoint, false);
      }
    }
  }

  /**
   * The removed breakpoints that the user can restore. It has two separate stores.
   * The last slot serves the "Restore Breakpoint" action after a manual removal.
   * The entries serve the undo of a document change. Each reader reads only its own store.
   * The caller holds the manager lock for every call.
   */
  private static final class RemovedBreakpointsHistory {
    private static final int HISTORY_SIZE = 100;

    private final ReentrantLock myLock;
    /** The breakpoints that a document change removed, oldest first. */
    private final Map<XBreakpointId, RemovedBreakpointData> myEntries = new LinkedHashMap<>() {
      @Override
      protected boolean removeEldestEntry(Map.Entry<XBreakpointId, RemovedBreakpointData> eldest) {
        return size() > HISTORY_SIZE;
      }
    };
    /** The breakpoint of the "Restore Breakpoint" action. Only a manual removal sets it. */
    private @Nullable RemovedBreakpointData myLast;

    private RemovedBreakpointsHistory(@NotNull ReentrantLock lock) {
      myLock = lock;
    }

    /** Adds the breakpoint that a document change removes. */
    void add(@NotNull RemovedBreakpointData data) {
      assert myLock.isHeldByCurrentThread();
      myEntries.put(data.myBreakpoint.getBreakpointId(), data);
    }

    /** Sets the breakpoint of the "Restore Breakpoint" action. */
    void setLast(@NotNull RemovedBreakpointData data) {
      assert myLock.isHeldByCurrentThread();
      myLast = data;
    }

    @Nullable RemovedBreakpointData getLast() {
      assert myLock.isHeldByCurrentThread();
      return myLast;
    }

    /** Clears the last slot and returns its breakpoint. */
    @Nullable RemovedBreakpointData takeLast() {
      assert myLock.isHeldByCurrentThread();
      RemovedBreakpointData last = myLast;
      myLast = null;
      return last;
    }

    /** Drops the breakpoint with {@code id} from the entries and returns it. */
    @Nullable RemovedBreakpointData take(@NotNull XBreakpointId id) {
      assert myLock.isHeldByCurrentThread();
      return myEntries.remove(id);
    }

    /** Drops every breakpoint of {@code type}, so the history does not keep the classes of an unloaded plugin alive. */
    void forget(@NotNull XBreakpointType<?, ?> type) {
      assert myLock.isHeldByCurrentThread();
      myEntries.values().removeIf(data -> data.myBreakpoint.getType() == type);
      if (myLast != null && myLast.myBreakpoint.getType() == type) {
        myLast = null;
      }
    }
  }

  private final class RemovedBreakpointData {
    private final XBreakpointBase myBreakpoint;
    private final XDependentBreakpointManager.DependenciesData myDependenciesData;

    private RemovedBreakpointData(@NotNull XBreakpointBase breakpoint) {
      assert myLock.isHeldByCurrentThread();
      myBreakpoint = breakpoint;
      myDependenciesData = myDependentBreakpointManager.new DependenciesData(breakpoint);
    }

    boolean isRestorable() {
      return !(myBreakpoint instanceof XLineBreakpointImpl<?> breakpoint) || breakpoint.getFile() != null;
    }

    /**
     * @param replaceExisting whether to remove an existing line breakpoint of the same type at the same position first
     */
    @Nullable
    XBreakpoint<?> restore(boolean replaceExisting) {
      assert !myLock.isHeldByCurrentThread();
      if (myBreakpoint instanceof XLineBreakpointImpl<?> lineBreakpoint) {
        VirtualFile file = lineBreakpoint.getFile();
        if (file == null) { // file was deleted
          return null;
        }
        if (replaceExisting) {
          XLineBreakpoint<?> existingBreakpoint = findBreakpointAtLine(lineBreakpoint.getType(), file,
                                                                       lineBreakpoint.getLine(), lineBreakpoint.getPlacement());
          if (existingBreakpoint != null) {
            removeBreakpoint(existingBreakpoint);
          }
        }
      }

      BreakpointState breakpointState = myBreakpoint.getState();
      XBreakpointType<?, ?> type = findBreakpointType(breakpointState);
      if (type == null) return null;
      PreparedBreakpoint prepared = prepareBreakpoint(type, breakpointState);
      XBreakpointBase<?, ?, ?> breakpoint = withLockMaybeCancellable(myLock, () -> {
        XBreakpointBase<?, ?, ?> restored = prepared.breakpointFactory().get();
        addBreakpointImpl(restored, false, true);
        myDependenciesData.restore(restored);
        return restored;
      });
      sendBreakpointEvent(type, listener -> listener.breakpointAdded(breakpoint));
      return breakpoint;
    }
  }
}

// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build;

import com.intellij.build.events.BuildEvent;
import com.intellij.build.events.StartBuildEvent;
import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.util.concurrency.SynchronizedClearableLazy;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Provides base implementation of the {@link ViewManager}
 *
 * @author Vladislav.Soroka
 */
public abstract class AbstractViewManager implements ViewManager, BuildProgressListener, BuildProgressObservable, Disposable {
  private static final AtomicInteger ID_GENERATOR = new AtomicInteger();

  protected final Project myProject;
  protected final BuildContentManager myBuildContentManager;
  private final SynchronizedClearableLazy<@Nullable MultipleBuildsView> myBuildsViewValue; // null value is returned after service disposal
  private final Set<MultipleBuildsView> myPinnedViews;
  private final AtomicBoolean isDisposed = new AtomicBoolean(false);
  private final BuildProgressDispatcher myDispatcher;
  final int myId = ID_GENERATOR.incrementAndGet();

  public AbstractViewManager(Project project) {
    myProject = project;
    myBuildContentManager = BuildContentManager.getInstance(project);
    myBuildsViewValue = new SynchronizedClearableLazy<>(() -> {
      Ref<MultipleBuildsView> ref = new Ref<>();
      ApplicationManager.getApplication().invokeAndWait(() -> {
        if (!isDisposed.get()) {
          MultipleBuildsView view = createMultipleBuildsView();
          // MultipleBuildsView should be disposed on EDT. Normally AbstractViewManager instances are disposed on EDT (as project services),
          // and it would suffice to call Disposer.register(this, view) here. But sometimes it's not the case (e.g. in tests which mock
          // AbstractViewManager instances and can dispose them on arbitrary thread), so we explicitly ensure disposal on EDT here.
          if (tryRegisterWithDisposalOnEdt(this, view)) {
            ref.set(view);
          } else {
            Disposer.dispose(view);
          }
        }
      });
      return ref.get();
    });
    myPinnedViews = ConcurrentCollectionFactory.createConcurrentSet();
    myDispatcher = new BuildProgressDispatcher(project);
    myDispatcher.addListener(this, this::onEventImpl);
    BuildStartPreparationKt.startBuildStartClassesPreparation();
  }

  private MultipleBuildsView createMultipleBuildsView() {
    return Registry.is("build.toolwindow.split") ? new BackendMultipleBuildsView(myProject, this)
                                                 : new MultipleBuildsViewImpl(myProject, myBuildContentManager, this);
  }

  @Override
  public boolean isConsoleEnabledByDefault() {
    return false;
  }

  @Override
  public boolean isBuildContentView() {
    return true;
  }

  @Override
  @ApiStatus.Experimental
  public void addListener(@NotNull BuildProgressListener listener, @NotNull Disposable disposable) {
    myDispatcher.addListener(disposable, listener);
  }

  protected abstract @NotNull @NlsContexts.TabTitle String getViewName();

  protected Map<BuildDescriptor, BuildView> getBuildsMap() {
    MultipleBuildsView view = myBuildsViewValue.getValue();
    return view == null ? Collections.emptyMap() : view.getBuildsMap();
  }

  /**
   * Reports an event of a build. The threading contract is described in {@link BuildProgressDispatcher}.
   */
  @Override
  public void onEvent(@NotNull Object buildId, @NotNull BuildEvent event) {
    if (isDisposed.get()) return;

    myDispatcher.notifyBuildEvent(buildId, event);
  }

  private void onEventImpl(@NotNull Object buildId, @NotNull BuildEvent event) {
    MultipleBuildsView buildsView;
    if (event instanceof StartBuildEvent) {
      BuildStartPreparationKt.prepareClassesBeforeBuildStart();
      configurePinnedContent();
      buildsView = myBuildsViewValue.getValue();
    }
    else {
      buildsView = getMultipleBuildsView(buildId);
    }
    if (buildsView != null) {
      buildsView.onEvent(buildId, event);
    }
  }

  private @Nullable MultipleBuildsView getMultipleBuildsView(@NotNull Object buildId) {
    if (myProject.isDisposed()) return null;
    MultipleBuildsView buildsView = myBuildsViewValue.getValue();
    if (buildsView != null && !buildsView.shouldConsume(buildId)) {
      buildsView = ContainerUtil.find(myPinnedViews, pinnedView -> pinnedView.shouldConsume(buildId));
    }
    return buildsView;
  }

  @ApiStatus.Internal
  public @Nullable BuildView getBuildView(@NotNull Object buildId) {
    MultipleBuildsView buildsView = getMultipleBuildsView(buildId);
    if (buildsView == null) return null;

    return buildsView.getBuildView(buildId);
  }

  protected @Nullable Icon getContentIcon() {
    return null;
  }

  protected void onBuildStart(BuildDescriptor buildDescriptor) {
  }

  protected void onBuildFinish(BuildDescriptor buildDescriptor) {
  }

  @Override
  public void dispose() {
    isDisposed.set(true);
    myPinnedViews.clear();
    myBuildsViewValue.drop();
  }

  void onBuildsViewRemove(@NotNull MultipleBuildsView buildsView) {
    if (isDisposed.get()) return;

    if (myBuildsViewValue.getValue() == buildsView) {
      myBuildsViewValue.drop();
    }
    else {
      myPinnedViews.remove(buildsView);
    }
  }

  private void configurePinnedContent() {
    MultipleBuildsView buildsView = myBuildsViewValue.getValue();
    if (buildsView != null && buildsView.isPinned()) {
      buildsView.lockContent();
      myPinnedViews.add(buildsView);
      myBuildsViewValue.drop();
    }
  }

  // equivalent of Disposer.tryRegister, but the child will always be disposed on EDT
  private static boolean tryRegisterWithDisposalOnEdt(Disposable parent, Disposable child) {
    Disposable mediator = Disposer.newDisposable();
    if (Disposer.tryRegister(parent, () -> {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        Disposer.dispose(mediator);
      });
    })) {
      return Disposer.tryRegister(mediator, child);
    }
    else {
      return false;
    }
  }
}

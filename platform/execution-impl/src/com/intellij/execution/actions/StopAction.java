// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.actions;

import com.intellij.build.events.BuildEventsNls;
import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.KillableProcess;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.impl.ExecutionManagerImpl;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.ui.FrameRunConfigurations;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.execution.ui.RunToolbarPopupKt;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.ExecutionDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.IPopupChooserBuilder;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.ui.popup.ListItemDescriptorAdapter;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.impl.IdeFrameGuests;
import com.intellij.reference.SoftReference;
import com.intellij.ui.popup.list.GroupedItemsListRenderer;
import com.intellij.util.IconUtil;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.awt.Component;
import java.awt.event.InputEvent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.intellij.execution.StoppableRunDescriptorsKt.getStoppableDescriptors;

public class StopAction extends DumbAwareAction implements ActionRemoteBehaviorSpecification.FrontendOtherwiseBackend {
  private static final Logger LOG = Logger.getInstance(StopAction.class);

  private WeakReference<JBPopup> myActivePopupRef = null;

  private static boolean isPlaceGlobal(@NotNull AnActionEvent e) {
    return ActionPlaces.isMainMenuOrActionSearch(e.getPlace())
           || ActionPlaces.NEW_UI_RUN_TOOLBAR.equals(e.getPlace())
           || ActionPlaces.MAIN_TOOLBAR.equals(e.getPlace())
           || ActionPlaces.NAVIGATION_BAR_TOOLBAR.equals(e.getPlace())
           || ActionPlaces.TOUCHBAR_GENERAL.equals(e.getPlace());
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(final @NotNull AnActionEvent e) {
    boolean enable = false;
    Icon icon = getActionIcon(e);
    String description = getTemplatePresentation().getDescription();
    Presentation presentation = e.getPresentation();
    if (isPlaceGlobal(e)) {
      List<RunContentDescriptor> stoppableDescriptors = getActiveStoppableDescriptors(getProjectsToStopIn(e));
      int stopCount = stoppableDescriptors.size();
      enable = stopCount >= 1;

      if (!enable && e.getPlace().equals(ActionPlaces.NEW_UI_RUN_TOOLBAR)) {
        presentation.setEnabledAndVisible(false);
        return;
      }

      if (stopCount > 1) {
        presentation.setText(getTemplatePresentation().getText() + "...");
        String text = RunToolbarPopupKt.runCounterToString(e, stopCount);
        icon = IconUtil.addText(icon, text);
      }
      else if (stopCount == 1) {
          presentation.setText(ExecutionBundle.messagePointer("stop.configuration.action.name",
                                                       StringUtil.escapeMnemonics(
                                                         StringUtil.notNullize(stoppableDescriptors.get(0).getDisplayName()))));
      }
    }
    else {
      RunContentDescriptor contentDescriptor = getRecentlyStartedContentDescriptor(e.getDataContext());
      ProcessHandler processHandler = contentDescriptor == null ? null : contentDescriptor.getProcessHandler();
      if (processHandler != null && !processHandler.isProcessTerminated()) {
        if (!processHandler.isProcessTerminating()) {
          enable = true;
        }
        else if (processHandler instanceof KillableProcess && ((KillableProcess)processHandler).canKillProcess()) {
          enable = true;
          icon = AllIcons.Debugger.KillProcess;
          description = ExecutionBundle.message("action.terminating.process.progress.kill.description");
        }
      }

      RunProfile runProfile = e.getData(ExecutionDataKeys.RUN_PROFILE);
      if (runProfile == null && contentDescriptor == null) {
        presentation.setText(getTemplatePresentation().getText());
      }
      else {
        presentation.setText(ExecutionBundle.messagePointer("stop.configuration.action.name",
                                                     StringUtil.escapeMnemonics(runProfile == null
                                                                                ? StringUtil.notNullize(contentDescriptor.getDisplayName())
                                                                                : runProfile.getName())));
      }
    }

    presentation.setEnabled(enable);
    presentation.setIcon(icon);
    presentation.setDescription(description);
  }

  protected Icon getActionIcon(final @NotNull AnActionEvent e) {
    return getTemplatePresentation().getIcon();
  }

  @Override
  public void actionPerformed(final @NotNull AnActionEvent e) {
    final DataContext dataContext = e.getDataContext();
    Project project = e.getProject();
    if (isPlaceGlobal(e)) {
      // the popups show in the window of the project of the event, and they list the processes of the run projects of the frame
      List<Project> runProjects = getProjectsToStopIn(e);
      List<StoppableDescriptor> stoppableDescriptors = getActiveStoppableDescriptorsWithProjects(runProjects);
      int stopCount = stoppableDescriptors.size();
      if (stopCount == 1) {
        ExecutionManagerImpl.stopProcess(stoppableDescriptors.get(0).descriptor());
        return;
      }

      if (ActionPlaces.NEW_UI_RUN_TOOLBAR.equals(e.getPlace()) && project != null) {
        JBPopup popup = RunToolbarPopupKt.createStopPopup(dataContext, runProjects);
        showStopPopup(e, dataContext, project, popup);
        return;
      }

      Project startProject = project == null || project.isDisposed() ? project : FrameRunConfigurations.startProjectOf(project);
      Pair<List<HandlerItem>, HandlerItem>
        handlerItems = getItemsList(stoppableDescriptors, getRecentlyStartedContentDescriptor(dataContext, startProject));
      if (handlerItems == null || handlerItems.first.isEmpty()) {
        return;
      }

      HandlerItem stopAllItem =
        new HandlerItem(ExecutionBundle.message("stop.all", KeymapUtil.getFirstKeyboardShortcutText("Stop")), getActionIcon(e),
                        true) {
          @Override
          void stop() {
            for (HandlerItem item : handlerItems.first) {
              if(item == this) continue;
              item.stop();
            }
          }
        };
      JBPopup activePopup = SoftReference.dereference(myActivePopupRef);
      if (activePopup != null) {
        stopAllItem.stop();
        activePopup.cancel();
        return;
      }

      List<HandlerItem> items = handlerItems.first;
      if (stopCount > 1) {
        items.add(stopAllItem);
      }

      IPopupChooserBuilder<HandlerItem> builder = JBPopupFactory.getInstance().createPopupChooserBuilder(items)
        .setRenderer(new GroupedItemsListRenderer<>(new ListItemDescriptorAdapter<>() {
          @Override
          public @Nullable String getTextFor(HandlerItem item) {
            return item.displayName;
          }

          @Override
          public @Nullable Icon getIconFor(HandlerItem item) {
            return item.icon;
          }

          @Override
          public boolean hasSeparatorAboveOf(HandlerItem item) {
            return item.hasSeparator;
          }
        }))
        .setMovable(true)
        .setTitle(items.size() == 1 ? ExecutionBundle.message("confirm.process.stop") : ExecutionBundle.message("stop.process"))
        .setNamerForFiltering(o -> o.displayName)
        .setItemsChosenCallback((valuesList) -> {
          for (HandlerItem item : valuesList) {
            item.stop();
          }
        })
        .addListener(new JBPopupListener() {
          @Override
          public void onClosed(@NotNull LightweightWindowEvent event) {
            myActivePopupRef = null;
          }
        })
        .setRequestFocus(true);
      if (handlerItems.second != null) {
        builder.setSelectedValue(handlerItems.second, true);
      }
      JBPopup popup = builder
        .createPopup();

      myActivePopupRef = new WeakReference<>(popup);
      showStopPopup(e, dataContext, project, popup);
    }
    else {
      RunContentDescriptor contentDescriptor = getRecentlyStartedContentDescriptor(dataContext);
      if (contentDescriptor == null) {
        LOG.warn("The stop action found no run content descriptor at place " + e.getPlace());
      }
      ExecutionManagerImpl.stopProcess(contentDescriptor);
    }
  }

  private static void showStopPopup(@NotNull AnActionEvent e, DataContext dataContext, Project project, JBPopup popup) {
    InputEvent inputEvent = e.getInputEvent();
    Component component = inputEvent != null ? inputEvent.getComponent() : null;
    if (component != null && (ActionPlaces.MAIN_TOOLBAR.equals(e.getPlace())
                              || ActionPlaces.NAVIGATION_BAR_TOOLBAR.equals(e.getPlace()))
                              || ActionPlaces.NEW_UI_RUN_TOOLBAR.equals(e.getPlace())) {
      popup.showUnderneathOf(component);
    }
    else if (project == null) {
      popup.showInBestPositionFor(dataContext);
    }
    else {
      popup.showCenteredInCurrentWindow(project);
    }
  }

  private @Nullable Pair<List<HandlerItem>, HandlerItem> getItemsList(List<StoppableDescriptor> descriptors,
                                                                      RunContentDescriptor toSelect) {
    if (descriptors.isEmpty()) {
      return null;
    }

    List<HandlerItem> items = new ArrayList<>(descriptors.size());
    HandlerItem selected = null;
    // rows of several projects can have the same name, so each row then names its project
    // a hidden guest is no project for the user, so it does not count, and its rows name no project
    boolean severalProjects = ContainerUtil.count(ContainerUtil.map2Set(descriptors, StoppableDescriptor::project),
                                                  project -> !IdeFrameGuests.isHiddenGuest(project)) > 1;
    for (StoppableDescriptor stoppable : descriptors) {
      final RunContentDescriptor descriptor = stoppable.descriptor();
      final ProcessHandler handler = descriptor.getProcessHandler();
      if (handler != null) {
        String name = getDisplayName(stoppable.project(), descriptor);
        @Nls String displayName = severalProjects && !IdeFrameGuests.isHiddenGuest(stoppable.project())
                             ? ExecutionBundle.message("stop.item.of.project", name, stoppable.project().getName())
                             : name;
        HandlerItem item = new HandlerItem(displayName, descriptor.getIcon(), false) {
          @Override
          void stop() {
            ExecutionManagerImpl.stopProcess(descriptor);
          }
        };
        items.add(item);
        if (descriptor == toSelect) {
          selected = item;
        }
      }
    }

    return Pair.create(items, selected);
  }

  protected @BuildEventsNls.Title String getDisplayName(final Project project, final RunContentDescriptor descriptor) {
    return descriptor.getDisplayName();
  }

  static @Nullable RunContentDescriptor getRecentlyStartedContentDescriptor(@NotNull DataContext dataContext) {
    return getRecentlyStartedContentDescriptor(dataContext, CommonDataKeys.PROJECT.getData(dataContext));
  }

  private static @Nullable RunContentDescriptor getRecentlyStartedContentDescriptor(@NotNull DataContext dataContext,
                                                                                    @Nullable Project project) {
    final RunContentDescriptor contentDescriptor = ExecutionDataKeys.RUN_CONTENT_DESCRIPTOR.getData(dataContext);
    if (contentDescriptor != null) {
      // toolwindow case
      return contentDescriptor;
    }
    else {
      // main menu toolbar
      return project == null ? null : RunContentManager.getInstance(project).getSelectedContent();
    }
  }

  /**
   * The projects whose processes the action stops in a global place, for example the main menu or a shortcut.
   * They are the run projects of the frame and its hidden guests, see {@link FrameRunConfigurations#stopProjectsOf}.
   * A frame without a run project gives the project of the event in the place of the run projects.
   * A context with a run content descriptor gives only the project of the event, because the user works in a run tool window of that project.
   * An event without a project gives an empty list.
   */
  @ApiStatus.Internal
  public static @NotNull List<Project> getProjectsToStopIn(@NotNull AnActionEvent e) {
    Project project = e.getProject();
    if (project == null) {
      return List.of();
    }
    if (project.isDisposed() || e.getData(ExecutionDataKeys.RUN_CONTENT_DESCRIPTOR) != null) {
      return List.of(project);
    }
    return FrameRunConfigurations.stopProjectsOf(project);
  }

  /** The descriptors of {@code projects} that the action can stop, in the order of the projects. */
  @ApiStatus.Internal
  public static @NotNull List<RunContentDescriptor> getActiveStoppableDescriptors(@NotNull List<? extends Project> projects) {
    return ContainerUtil.map(getActiveStoppableDescriptorsWithProjects(projects), StoppableDescriptor::descriptor);
  }

  private static @NotNull List<StoppableDescriptor> getActiveStoppableDescriptorsWithProjects(@NotNull List<? extends Project> projects) {
    var descriptors = new SmartList<StoppableDescriptor>();
    for (Project project : projects) {
      for (RunContentDescriptor descriptor : getActiveStoppableDescriptors(project)) {
        descriptors.add(new StoppableDescriptor(project, descriptor));
      }
    }
    return descriptors;
  }

  @ApiStatus.Internal
  public static @NotNull List<RunContentDescriptor> getActiveStoppableDescriptors(@Nullable Project project) {
    List<RunContentDescriptor> runningProcesses = project != null ?
                                                  ContainerUtil.map(getStoppableDescriptors(project), kotlin.Pair::getFirst) :
                                                  Collections.emptyList();
    if (runningProcesses.isEmpty()) {
      return Collections.emptyList();
    }

    List<RunContentDescriptor> activeDescriptors = new SmartList<>();
    for (RunContentDescriptor descriptor : runningProcesses) {
      if (canBeStopped(descriptor)) {
        activeDescriptors.add(descriptor);
      }
    }
    return activeDescriptors;
  }

  private static boolean canBeStopped(@Nullable RunContentDescriptor descriptor) {
    @Nullable ProcessHandler processHandler = descriptor != null ? descriptor.getProcessHandler() : null;
    return processHandler != null && !processHandler.isProcessTerminated()
           && (!processHandler.isProcessTerminating()
               || processHandler instanceof KillableProcess && ((KillableProcess)processHandler).canKillProcess());
  }

  /** A descriptor that the action can stop, and the project that it belongs to. */
  private record StoppableDescriptor(@NotNull Project project, @NotNull RunContentDescriptor descriptor) {
  }

  abstract static class HandlerItem {
    final @Nls String displayName;
    final Icon icon;
    final boolean hasSeparator;

    HandlerItem(@Nls String displayName, Icon icon, boolean hasSeparator) {
      this.displayName = displayName;
      this.icon = icon;
      this.hasSeparator = hasSeparator;
    }

    @Override
    public String toString() {
      return displayName;
    }

    abstract void stop();
  }
}

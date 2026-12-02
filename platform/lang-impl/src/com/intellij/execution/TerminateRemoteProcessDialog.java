// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.execution;

import com.intellij.CommonBundle;
import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.ide.GeneralSettings;
import com.intellij.ide.ProcessCloseConfirmation;
import com.intellij.lang.LangBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DoNotAskOption;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.util.ArrayUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class TerminateRemoteProcessDialog {
  @ApiStatus.Internal
  public static final Key<Boolean> ALWAYS_USE_DEFAULT_STOPPING_BEHAVIOUR_KEY = Key.create("ALWAYS_USE_DEFAULT_STOPPING_BEHAVIOUR_KEY");

  public static @NotNull ProcessCloseConfirmationResult show(
    Project project,
    @NotNull String sessionName,
    @NotNull ProcessHandler processHandler
  ) {
    return show(project, List.of(sessionName), List.of(processHandler));
  }

  /**
   * Shows a single confirmation dialog for several running processes at once.
   * {@code sessionNames} and {@code processHandlers} correspond to each other by index and are expected to be of the same size.
   */
  @ApiStatus.Experimental
  public static @NotNull ProcessCloseConfirmationResult show(
    Project project,
    @NotNull List<@NotNull String> sessionNames,
    @NotNull List<@NotNull ProcessHandler> processHandlers
  ) {
    if (sessionNames.isEmpty() || processHandlers.isEmpty()) {
      throw new IllegalArgumentException("sessionNames and processHandlers must not be empty");
    }
    if (sessionNames.size() != processHandlers.size()) {
      throw new IllegalArgumentException("sessionNames and processHandlers must have the same size");
    }

    if (ContainerUtil.all(processHandlers, TerminateRemoteProcessDialog::isSilentlyDestroyOnClose)) {
      return ProcessCloseConfirmationResult.TERMINATE;
    }

    boolean canDisconnect = ContainerUtil.all(processHandlers, TerminateRemoteProcessDialog::canDisconnect);
    ProcessCloseConfirmation settingState = GeneralSettings.getInstance().getProcessCloseConfirmation();
    if (settingState != ProcessCloseConfirmation.ASK) {
      if (settingState == ProcessCloseConfirmation.TERMINATE || settingState == ProcessCloseConfirmation.DISCONNECT && !canDisconnect) {
        return ProcessCloseConfirmationResult.TERMINATE;
      }
      return ProcessCloseConfirmationResult.DISCONNECT;
    }

    List<String> options = new ArrayList<>(3);
    options.add(LangBundle.message("button.terminate"));
    if (canDisconnect) {
      options.add(LangBundle.message("button.disconnect"));
    }
    options.add(CommonBundle.getCancelButtonText());
    DoNotAskOption.Adapter doNotAskOption = new DoNotAskOption.Adapter() {
      @Override
      public void rememberChoice(boolean isSelected, int exitCode) {
        if (isSelected) {
          ProcessCloseConfirmationResult result = getConfirmationResult(exitCode, canDisconnect);
          if (result != ProcessCloseConfirmationResult.LEAVE_RUNNING) {
            ProcessCloseConfirmation settingState = result == ProcessCloseConfirmationResult.DISCONNECT
                                                    ? ProcessCloseConfirmation.DISCONNECT
                                                    : ProcessCloseConfirmation.TERMINATE;
            GeneralSettings.getInstance().setProcessCloseConfirmation(settingState);
          }
        }
      }
    };

    Set<ProcessHandler> runningProcesses = ConcurrentCollectionFactory.createConcurrentSet();
    runningProcesses.addAll(processHandlers);
    Runnable dialogRemover = Messages.createMessageDialogRemover(project);
    ProcessListener listener = new ProcessListener() {
      @Override
      public void processWillTerminate(@NotNull ProcessEvent event, boolean willBeDestroyed) {
        // Only consider the processes "already gone" once every one of them has terminated.
        // Otherwise, the dialog would be dismissed as soon as a single process exits while others keep running.
        ProcessHandler handler = event.getProcessHandler();
        if (handler != null && runningProcesses.remove(handler) && runningProcesses.isEmpty()) {
          dialogRemover.run();
        }
      }
    };
    for (ProcessHandler processHandler : processHandlers) {
      processHandler.addProcessListener(listener);
    }

    boolean defaultDisconnect = ContainerUtil.all(processHandlers, ProcessHandler::detachIsDefault);
    int exitCode = Messages.showDialog(project,
                                       getMessageText(sessionNames),
                                       getTitleText(sessionNames),
                                       ArrayUtil.toStringArray(options),
                                       canDisconnect && defaultDisconnect ? 1 : 0,
                                       Messages.getWarningIcon(),
                                       doNotAskOption);
    for (ProcessHandler processHandler : processHandlers) {
      processHandler.removeProcessListener(listener);
    }
    if (runningProcesses.isEmpty()) {
      return ProcessCloseConfirmationResult.DISCONNECT;
    }

    return getConfirmationResult(exitCode, canDisconnect);
  }

  private static boolean isSilentlyDestroyOnClose(@NotNull ProcessHandler processHandler) {
    //noinspection deprecation
    return processHandler.isSilentlyDestroyOnClose() ||
           Boolean.TRUE.equals(processHandler.getUserData(ProcessHandler.SILENTLY_DESTROY_ON_CLOSE));
  }

  private static boolean canDisconnect(@NotNull ProcessHandler processHandler) {
    return !Boolean.TRUE.equals(processHandler.getUserData(ALWAYS_USE_DEFAULT_STOPPING_BEHAVIOUR_KEY));
  }

  private static @NlsContexts.DialogTitle String getTitleText(@NotNull List<@NotNull String> sessionNames) {
    if (sessionNames.size() == 1) {
      return LangBundle.message("one.process.is.running.dialog.title");
    }
    return LangBundle.message("processes.are.running.dialog.title");
  }

  private static @NlsContexts.DialogMessage String getMessageText(@NotNull List<@NotNull @NlsSafe String> sessionNames) {
    if (sessionNames.size() == 1) {
      return LangBundle.message("terminate.process.confirmation.text", sessionNames.getFirst());
    }
    HtmlChunk.Element list = HtmlChunk.tag("ol").children(ContainerUtil.map(sessionNames, name -> HtmlChunk.tag("li").addText(name)));
    return new HtmlBuilder()
      .append(LangBundle.message("terminate.processes.confirmation.text", sessionNames.size()))
      .append(list)
      .wrapWithHtmlBody()
      .toString();
  }

  private static ProcessCloseConfirmationResult getConfirmationResult(int button, boolean withDisconnect) {
    if (button == 0) return ProcessCloseConfirmationResult.TERMINATE;
    if (button == 1 && withDisconnect) return ProcessCloseConfirmationResult.DISCONNECT;
    return ProcessCloseConfirmationResult.LEAVE_RUNNING;
  }

  public enum ProcessCloseConfirmationResult {
    TERMINATE,
    DISCONNECT,
    LEAVE_RUNNING,
  }
}

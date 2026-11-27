// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.browsers.actions;

import com.intellij.ide.IdeBundle;
import com.intellij.ide.actions.OpenInRightSplitAction;
import com.intellij.ide.browsers.OpenInBrowserRequest;
import com.intellij.ide.browsers.WebBrowserManager;
import com.intellij.ide.browsers.WebBrowserService;
import com.intellij.ide.browsers.WebBrowserUrlProvider;
import com.intellij.ide.browsers.WebBrowserXmlService;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.idea.ActionsBundle;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequests;
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation;
import com.intellij.openapi.fileEditor.workspace.EditorTabPlaces;
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.ui.AppUIUtil;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.BitUtil;
import com.intellij.util.Url;
import com.intellij.util.concurrency.SynchronizedClearableLazy;
import org.jetbrains.annotations.NotNull;

import java.awt.event.ActionEvent;
import java.util.Collection;
import java.util.List;

import static com.intellij.ide.browsers.OpenInBrowserRequestKt.createOpenInBrowserRequest;

final class OpenHtmlInEmbeddedBrowserAction extends DumbAwareAction {
  @SuppressWarnings("ActionPresentationInstantiatedInCtor")
  OpenHtmlInEmbeddedBrowserAction() {
    super(ActionsBundle.messagePointer("action.OpenHtmlInEmbeddedBrowser.text"), null,
          new SynchronizedClearableLazy<>(() -> AppUIUtil.loadSmallApplicationIcon(ScaleContext.create(), 16, true)));
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    Project project = event.getData(CommonDataKeys.PROJECT);
    if (project == null) return;

    PsiFile psiFile = event.getData(CommonDataKeys.PSI_FILE);
    if (psiFile == null) return;

    if (!JBCefApp.isSupported()) {
      NotificationGroupManager.getInstance().getNotificationGroup("System Messages")
        .createNotification(IdeBundle.message("browser.embedded.not.supported"), NotificationType.WARNING)
        .notify(project);
      return;
    }

    VirtualFile virtualFile = psiFile.getVirtualFile();
    boolean preferLocalFileUrl = BitUtil.isSet(event.getModifiers(), ActionEvent.SHIFT_MASK);

    try {
      OpenInBrowserRequest browserRequest = createOpenInBrowserRequest(psiFile, false);
      if (browserRequest == null) return;
      browserRequest.setReloadMode(WebBrowserManager.getInstance().getWebPreviewReloadMode());
      Collection<Url> urls = WebBrowserService.getInstance().getUrlsToOpen(browserRequest, preferLocalFileUrl);
      if (!urls.isEmpty()) {
        BaseOpenInBrowserActionKt.chooseUrl(urls).onSuccess((url) -> {
          WebPreviewVirtualFile file = new WebPreviewVirtualFile(virtualFile, url);
          if (!FileEditorManager.getInstance(project).isFileOpen(file)) {
            OpenInRightSplitAction.openInRightSplit(project, List.of(file), false);
          }
          else {
            ProjectFileEditorManager.getInstance(project)
              .openBlocking(EditorOpenRequests.of(file, EditorTabActivation.SELECT, EditorTabPlaces.inputEventTabPlace(), true));
          }
        });
      }
    }
    catch (WebBrowserUrlProvider.BrowserException e) {
      Messages.showErrorDialog(e.getMessage(), IdeBundle.message("browser.error"));
    }
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    Project project = e.getProject();
    if (project == null || !TrustedProjects.isProjectTrusted(project)) {
      e.getPresentation().setEnabledAndVisible(false);
      return;
    }

    OpenInBrowserRequest request = BaseOpenInBrowserAction.Handler.doUpdate(e);
    PsiFile psiFile = e.getData(CommonDataKeys.PSI_FILE);
    boolean enabled = psiFile != null
                      && request != null
                      && psiFile.getVirtualFile() != null
                      && WebBrowserXmlService.getInstance().isHtmlFile(request.getFile());
    e.getPresentation().setEnabledAndVisible(enabled);
    if (!enabled) return;

    if (ActionPlaces.CONTEXT_TOOLBAR.equals(e.getPlace())) {
      String text = getTemplateText();
      text += " (" + IdeBundle.message("browser.shortcut") + ")";
      e.getPresentation().setText(text);
      // in toolbar show as disabled immediately, otherwise recheck on actionPerformed
      e.getPresentation().setEnabledAndVisible(JBCefApp.isSupported());
    }
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }
}

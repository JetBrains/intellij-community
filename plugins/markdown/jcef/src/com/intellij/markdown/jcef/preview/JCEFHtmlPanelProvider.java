// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.jcef.preview;

import com.intellij.idea.AppMode;
import com.intellij.openapi.client.ClientKind;
import com.intellij.openapi.client.ClientSessionsManager;
import com.intellij.openapi.progress.Cancellation;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanel;
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelProvider;
import org.intellij.plugins.markdown.ui.preview.PreviewStaticServer;
import org.intellij.plugins.markdown.ui.preview.SourceTextPreprocessor;
import org.jetbrains.annotations.NotNull;

public final class JCEFHtmlPanelProvider extends MarkdownHtmlPanelProvider {

  @Override
  public @NotNull MarkdownHtmlPanel createHtmlPanel() {
    return new MarkdownJCEFHtmlPanel();
  }

  @Override
  public @NotNull MarkdownHtmlPanel createHtmlPanel(@NotNull Project project, @NotNull VirtualFile virtualFile) {
    if (!canBeUsed()) {
      throw new IllegalStateException("Tried to create a JCEF panel, but JCEF is not supported in the current environment");
    }
    return new MarkdownJCEFHtmlPanel(project, virtualFile);
  }

  @Override
  @RequiresBackgroundThread
  public void prepare() {
    if (!canBeUsed()) {
      return;
    }
    // TODO IJPL-262437 remove the guard when JBCefApp.getInstance() is safe to cancel.
    // A cancellation inside the JCEF startup fails a class initializer, and JCEF stays broken until the IDE restarts.
    Cancellation.executeInNonCancelableSection(() -> {
      try {
        JBCefApp.getInstance();
      }
      catch (IllegalStateException ignored) {
        // createHtmlPanel calls JBCefApp.getInstance() again and reports the failure.
      }
    });
    // A new panel puts the port of the built-in server into the URL of its page.
    PreviewStaticServer.waitForStart();
  }

  @Override
  public @NotNull AvailabilityInfo isAvailable() {
    return canBeUsed() ? AvailabilityInfo.AVAILABLE : AvailabilityInfo.UNAVAILABLE;
  }

  @Override
  public @NotNull ProviderInfo getProviderInfo() {
    return new ProviderInfo("Chromium browser", JCEFHtmlPanelProvider.class.getName());
  }

  @Override
  public @NotNull SourceTextPreprocessor getSourceTextPreprocessor() {
    return new HtmlSourceTextPreprocessor();
  }

  public static boolean canBeUsed() {
    return !AppMode.isRemoteDevHost() && JBCefApp.isSupported();
  }

  /**
   * Tells whether an offscreen panel can render a file for an export.
   * On the remote development host, the panel forwards the rendering to the frontend, so a controller client must be connected.
   */
  public static boolean canBeUsedForExport() {
    if (AppMode.isRemoteDevHost() && ClientSessionsManager.getAppSessions(ClientKind.CONTROLLER).isEmpty()) {
      return false;
    }
    return JBCefApp.isSupported();
  }
}

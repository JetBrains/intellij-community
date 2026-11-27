// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.daemon.impl;

import com.intellij.codeInsight.daemon.impl.SdkSetupNotificationProvider;
import com.intellij.codeInsight.intention.IntentionActionWithOptions;
import com.intellij.idea.TestFor;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotifications;
import com.intellij.ui.EditorNotificationsImpl;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The helpers of the tests of {@link SdkSetupNotificationProvider}.
 * The helpers set the SDK of the project or of the module, open a file in an editor and give the SDK setup panel of the editor.
 * Call them from the test thread. A helper moves to the EDT only for the editor part.
 */
@TestOnly
@TestFor(classes = SdkSetupNotificationProvider.class)
public final class SdkSetupNotificationTestUtil {
  private SdkSetupNotificationTestUtil() {
  }

  /**
   * Sets {@code sdk} as the SDK of the module, or as the project SDK that the module inherits.
   * Then it opens {@code text} in an editor and returns the SDK setup panel of the editor, or {@code null} when it has none.
   */
  public static @Nullable EditorNotificationPanel configureBySdkAndText(@NotNull JavaCodeInsightTestFixture fixture,
                                                                        @Nullable Sdk sdk,
                                                                        boolean isModuleSdk,
                                                                        @NotNull String name,
                                                                        @NotNull String text) {
    if (isModuleSdk) {
      registerSdkIfNeeded(fixture, sdk);
      ModuleRootModificationUtil.setModuleSdk(fixture.getModule(), sdk);
    }
    else {
      setProjectSdk(fixture, sdk);
      ModuleRootModificationUtil.setSdkInherited(fixture.getModule());
    }

    return EdtTestUtil.runInEdtAndGet(() -> runOnText(fixture, name, text));
  }

  /**
   * Opens the text in an editor, waits for the editor notifications, and returns the SDK setup panel of the editor.
   * The editor closes when the test root disposable of {@code fixture} is disposed.
   */
  @RequiresEdt
  public static @Nullable EditorNotificationPanel runOnText(@NotNull JavaCodeInsightTestFixture fixture,
                                                            @NotNull String fileName,
                                                            @NotNull String fileText) {
    FileEditor editor = openTextInEditor(fixture, fileName, fileText);
    EditorNotificationsImpl editorNotifications = (EditorNotificationsImpl)EditorNotifications.getInstance(fixture.getProject());
    return (EditorNotificationPanel)(editorNotifications.getNotificationPanels(editor).get(SdkSetupNotificationProvider.class));
  }

  private static @NotNull FileEditor openTextInEditor(@NotNull JavaCodeInsightTestFixture fixture,
                                                      @NotNull String fileName,
                                                      @NotNull String fileText) {
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    EditorNotificationsImpl editorNotifications = (EditorNotificationsImpl)EditorNotifications.getInstance(fixture.getProject());
    editorNotifications.completeAsyncTasks();

    PsiFile psiFile = fixture.configureByText(fileName, fileText);
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(fixture.getProject());
    VirtualFile virtualFile = psiFile.getVirtualFile();

    FileEditor[] editors = fileEditorManager.openFile(virtualFile, true);
    Disposer.register(fixture.getTestRootDisposable(), new Disposable() {
      @Override
      public void dispose() {
        fileEditorManager.closeFile(virtualFile);
      }
    });
    assertThat(editors).hasSize(1);

    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    editorNotifications.completeAsyncTasks();

    return editors[0];
  }

  /**
   * Registers {@code sdk} in the SDK table until the project closes, and sets it as the project SDK.
   */
  public static void setProjectSdk(@NotNull JavaCodeInsightTestFixture fixture, @Nullable Sdk sdk) {
    registerSdkIfNeeded(fixture, sdk);
    WriteAction.runAndWait(() -> ProjectRootManager.getInstance(fixture.getProject()).setProjectSdk(sdk));
  }

  private static void registerSdkIfNeeded(@NotNull JavaCodeInsightTestFixture fixture, @Nullable Sdk sdk) {
    if (sdk != null) {
      final Sdk foundJdk = ReadAction.computeBlocking(() -> ProjectJdkTable.getInstance().findJdk(sdk.getName()));
      if (foundJdk == null) {
        WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(sdk, fixture.getProjectDisposable()));
      }
    }
  }

  /**
   * Checks that {@code panel} is an SDK setup panel whose action text starts with {@code expectedMessagePrefix}.
   */
  public static void assertSdkSetupPanelShown(EditorNotificationPanel panel, @NotNull String expectedMessagePrefix) {
    assertThat(panel).isNotNull();
    final IntentionActionWithOptions action = panel.getIntentionAction();
    assertThat(action).isNotNull();
    final String text = action.getText();
    assertThat(text).isNotNull();
    if (!text.startsWith(expectedMessagePrefix)) {
      final int length = Math.min(text.length(), expectedMessagePrefix.length());
      assertThat(text.substring(0, length)).isEqualTo(expectedMessagePrefix);
    }
  }
}

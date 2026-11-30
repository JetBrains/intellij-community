// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.ui.preview;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.TextEditorWithPreview;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBSplitter;
import com.intellij.util.ui.JBUI;
import org.intellij.plugins.markdown.MarkdownBundle;
import org.intellij.plugins.markdown.MarkdownUsageCollector;
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpecKt;
import org.intellij.plugins.markdown.settings.MarkdownPreviewMode;
import org.intellij.plugins.markdown.settings.MarkdownSettings;
import org.intellij.plugins.markdown.ui.actions.MarkdownLivePreviewLayoutAction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.awt.Point;
import java.util.Objects;

public final class MarkdownEditorWithPreview extends TextEditorWithPreview implements MarkdownHeaderNavigationHandler {
  @VisibleForTesting
  public static final String LIVE_PREVIEW_PROPERTY = "markdown.editor.live.preview.layout.v2";
  @VisibleForTesting
  public static final int MINIMUM_PANEL_SIZE = 50;
  private static final String EDITOR_ONLY_ACTION_ID = "Markdown.Layout.EditorOnly";

  private final MarkdownLivePreviewLayoutAction livePreviewAction = new MarkdownLivePreviewLayoutAction();
  private final MarkdownSettings settings;
  private boolean previewAvailable;
  private boolean autoScrollPreview;

  /**
   * @deprecated use constructor overload with {@link MarkdownSettings} parameter
   */
  @Deprecated
  public MarkdownEditorWithPreview(@NotNull TextEditor editor, @NotNull MarkdownPreviewFileEditor preview, @NotNull Project project) {
    this(editor, preview, project, MarkdownSettings.getInstance());
  }

  public MarkdownEditorWithPreview(@NotNull TextEditor editor,
                                   @NotNull MarkdownPreviewFileEditor preview,
                                   @NotNull Project project,
                                   @NotNull MarkdownSettings settings) {
    this(editor, preview, project, settings, isPreviewAvailable(settings));
  }

  private MarkdownEditorWithPreview(@NotNull TextEditor editor,
                                    @NotNull MarkdownPreviewFileEditor preview,
                                    @NotNull Project project,
                                    @NotNull MarkdownSettings settings,
                                    boolean previewAvailable) {
    super(
      editor,
      preview,
      MarkdownBundle.message("markdown.editor.name"),
      Layout.SHOW_EDITOR_AND_PREVIEW,
      !settings.isVerticalSplit(),
      // Without a preview, the last used layout of other editors must not apply.
      // An empty file must not open in "Preview only", because the user then sees no text to edit.
      !previewAvailable
      ? Layout.SHOW_EDITOR
      : (editor.getEditor().getDocument().getTextLength() == 0 &&
         Layout.SHOW_PREVIEW.getId().equals(PropertiesComponent.getInstance().getValue(MarkdownBundle.message("markdown.editor.name") + "Layout")))
        ? Layout.SHOW_EDITOR_AND_PREVIEW
        : null
    );

    this.settings = settings;
    this.previewAvailable = previewAvailable;
    var properties = PropertiesComponent.getInstance();
    MarkdownLivePreviewSpecKt.setLivePreviewEnabledness(
      editor.getEditor(), !previewAvailable && properties.getBoolean(LIVE_PREVIEW_PROPERTY, true)
    );

    // allow launching actions while in preview mode;
    // FIXME: better solution IDEA-354102
    editor.getEditor().getContentComponent().putClientProperty(ActionUtil.ALLOW_ACTION_PERFORM_WHEN_HIDDEN, true);
    preview.setMainEditor(editor.getEditor());
    editor.getComponent().setMinimumSize(JBUI.size(MINIMUM_PANEL_SIZE));
    preview.getComponent().setMinimumSize(JBUI.size(MINIMUM_PANEL_SIZE));

    autoScrollPreview = settings.isAutoScrollEnabled();

    var messageBus = ApplicationManager.getApplication().getMessageBus();
    messageBus.connect(this).subscribe(MarkdownSettings.ChangeListener.TOPIC, new MarkdownSettings.ChangeListener() {
      private boolean wasVerticalSplitBefore = settings.isVerticalSplit();

      @Override
      public void beforeSettingsChanged(@NotNull MarkdownSettings settings1) {
        wasVerticalSplitBefore = settings1.isVerticalSplit();
      }

      @Override
      public void settingsChanged(@NotNull MarkdownSettings settings1) {
        setAutoScrollPreview(settings1.isAutoScrollEnabled());
        updatePreviewAvailability(settings1);
        if (wasVerticalSplitBefore != settings1.isVerticalSplit()) {
          handleLayoutChange(!settings1.isVerticalSplit());
        }
      }
    });
    editor.getEditor().getScrollingModel().addVisibleAreaListener(new MyVisibleAreaListener(), this);
  }

  @Override
  protected @NotNull JBSplitter createSplitter() {
    JBSplitter splitter = super.createSplitter();
    // "Preview layout" must apply to a freshly created editor, not just to an already open one.
    splitter.setOrientation(!settings.isVerticalSplit());
    return splitter;
  }

  @Override
  public void setState(@NotNull FileEditorState state) {
    var restoredState = state;
    if (state instanceof MyFileEditorState editorState && editorState.getSplitLayout() != null) {
      var layout = supportedLayout(editorState.getSplitLayout());
      if (layout != Layout.SHOW_EDITOR) {
        MarkdownLivePreviewSpecKt.setLivePreviewEnabledness(myEditor.getEditor(), false);
      }
      if (layout != editorState.getSplitLayout()) {
        restoredState = new MyFileEditorState(
          layout, editorState.getFirstState(), editorState.getSecondState(), editorState.isVerticalSplit()
        );
      }
    }
    super.setState(restoredState);
    if (state instanceof MyFileEditorState editorState && editorState.getSplitLayout() != null) {
      // "Preview layout" is a global default, so it must win over the per-file orientation
      // restored from a full editor state. See IJPL-253568.
      handleLayoutChange(!settings.isVerticalSplit());
    }
  }

  @Override
  public void setLayout(@NotNull Layout layout) {
    setViewMode(layout, false);
  }

  /**
   * Shows the text editor alone with Markdown live preview on.
   */
  public void setLivePreviewLayout() {
    setViewMode(Layout.SHOW_EDITOR, true);
  }

  @Override
  protected void initialize() {
    MarkdownUsageCollector.logEditorLayoutChanged(this);
  }

  /**
   * Returns true when the text editor is shown alone with Markdown live preview on.
   */
  public boolean isLivePreviewLayout() {
    return getLayout() == Layout.SHOW_EDITOR && MarkdownLivePreviewSpecKt.isLivePreviewEnabled(myEditor.getEditor());
  }

  private void setViewMode(@NotNull Layout layout, boolean livePreview) {
    var oldLayout = getLayout();
    var oldLivePreview = isLivePreviewLayout();
    PropertiesComponent.getInstance().setValue(LIVE_PREVIEW_PROPERTY, livePreview, true);
    MarkdownLivePreviewSpecKt.setLivePreviewEnabledness(myEditor.getEditor(), livePreview);
    var newLayout = supportedLayout(layout);
    super.setLayout(newLayout);
    if (oldLayout != newLayout || oldLivePreview != isLivePreviewLayout()) {
      MarkdownUsageCollector.logEditorLayoutChanged(this);
    }
  }

  private @NotNull Layout supportedLayout(@NotNull Layout layout) {
    return previewAvailable ? layout : Layout.SHOW_EDITOR;
  }

  private void updatePreviewAvailability(@NotNull MarkdownSettings settings) {
    previewAvailable = isPreviewAvailable(settings);
    if (!previewAvailable && getLayout() != Layout.SHOW_EDITOR) {
      setLivePreviewLayout();
    }
    else if (previewAvailable && isLivePreviewLayout()) {
      setLayout(Layout.SHOW_EDITOR_AND_PREVIEW);
    }
  }

  public boolean isPreviewAvailable() {
    return previewAvailable;
  }

  private static boolean isPreviewAvailable(@NotNull MarkdownSettings settings) {
    return settings.getPreviewMode() == MarkdownPreviewMode.JCEF && MarkdownHtmlPanelProvider.hasAvailableProviders();
  }

  @Override
  protected @NotNull ActionGroup createViewActionGroup() {
    var editorAction = getShowEditorAction();
    var editorAndPreviewAction = getShowEditorAndPreviewAction();
    var previewAction = getShowPreviewAction();
    return new DefaultActionGroup(new ActionGroup() {
      @Override
      public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
        return previewAvailable
               ? new AnAction[]{editorAction, editorAndPreviewAction, previewAction}
               : new AnAction[]{editorAction, livePreviewAction};
      }

      @Override
      public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.EDT;
      }
    });
  }

  @Override
  protected @NotNull ToggleAction getShowEditorAction() {
    // The platform action is selected for any SHOW_EDITOR layout, and so also in the live preview layout.
    return (ToggleAction)Objects.requireNonNull(ActionUtil.getAction(EDITOR_ONLY_ACTION_ID));
  }

  @Override
  protected void onLayoutChange(Layout oldValue, Layout newValue) {
    super.onLayoutChange(oldValue, newValue);
    // Editor tab will lose focus after switching to JCEF preview for some reason.
    // So we should explicitly request focus for our editor here.
    if (newValue == Layout.SHOW_PREVIEW) {
      requestFocusForPreview();
    }
  }

  private void requestFocusForPreview() {
    final var preferredComponent = myPreview.getPreferredFocusedComponent();
    if (preferredComponent != null) {
      preferredComponent.requestFocus();
      return;
    }
    myPreview.getComponent().requestFocus();
  }

  public boolean isAutoScrollPreview() {
    return autoScrollPreview;
  }

  public void setAutoScrollPreview(boolean autoScrollPreview) {
    this.autoScrollPreview = autoScrollPreview;
  }

  @Override
  public void navigateToHeader(int textOffset, int lineNumber) {
    ((MarkdownPreviewFileEditor)myPreview).scrollToLine(myEditor.getEditor(), lineNumber);
  }

  private final class MyVisibleAreaListener implements VisibleAreaListener {
    private int previousLine = 0;

    @Override
    public void visibleAreaChanged(@NotNull VisibleAreaEvent event) {
      if (!isAutoScrollPreview()) {
        return;
      }

      final Editor editor = event.getEditor();
      if (event.getOldRectangle() != null && event.getOldRectangle().y == event.getNewRectangle().y) {
        return;
      }
      if (((MarkdownPreviewFileEditor)myPreview).followEditor(editor)) {
        return;
      }
      int y = editor.getScrollingModel().getVerticalScrollOffset();
      int currentLine = editor instanceof EditorImpl ? editor.xyToLogicalPosition(new Point(0, y)).getLine() : y / editor.getLineHeight();
      if (currentLine == previousLine) {
        return;
      }

      previousLine = currentLine;
      ((MarkdownPreviewFileEditor)myPreview).scrollToLine(editor, currentLine);
    }
  }
}

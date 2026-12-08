// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor;

import com.intellij.codeInsight.multiverse.CodeInsightContext;
import com.intellij.codeInsight.multiverse.CodeInsightContexts;
import com.intellij.codeInsight.multiverse.EditorContextManager;
import com.intellij.codeInsight.multiverse.SingleEditorContext;
import com.intellij.openapi.actionSystem.DataKey;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.LazyRangeMarkerFactory;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ReflectionUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.ApiStatus.Experimental;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;

/**
 * Allows opening file in editor, optionally at specific line/column position.
 */
public class OpenFileDescriptor implements FileEditorNavigatable, Comparable<OpenFileDescriptor> {
  @ApiStatus.Internal
  public static final String NAVIGATE_IN_EDITOR_KEY_NAME = "NAVIGATE_IN_EDITOR";
  /**
   * Tells descriptor to navigate in specific editor rather than file editor in the main IDE window.
   * For example, if you want to navigate in an editor embedded into modal dialog, you should provide this data.
   */
  public static final DataKey<Editor> NAVIGATE_IN_EDITOR = DataKey.create(NAVIGATE_IN_EDITOR_KEY_NAME);

  private final Project myProject;
  private final VirtualFile myFile;
  private final int myLogicalLine;
  private final int myLogicalColumn;
  private final int myOffset;
  private final RangeMarker myRangeMarker;
  private final @NotNull CodeInsightContext myContext;
  private final @Nullable IntSupplier myOffsetSupplier;

  private boolean myUseCurrentWindow;
  private boolean myUsePreviewTab;
  private ScrollType myScrollType = ScrollType.CENTER;

  @Experimental
  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file, @NotNull CodeInsightContext context, int offset) {
    this(project, file, context, -1, -1, offset, false);
  }

  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file, int offset) {
    this(project, file, CodeInsightContexts.anyContext(), - 1, -1, offset, false);
  }

  @ApiStatus.Internal
  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file, @NotNull IntSupplier offsetSupplier) {
    this(project, file, CodeInsightContexts.anyContext(), - 1, -1, -1, offsetSupplier, false);
  }

  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file, int logicalLine, int logicalColumn) {
    this(project, file, CodeInsightContexts.anyContext(), logicalLine, logicalColumn, -1, false);
  }

  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file, int logicalLine, int logicalColumn, boolean persistent) {
    this(project, file, CodeInsightContexts.anyContext(), logicalLine, logicalColumn, -1, persistent);
  }

  public OpenFileDescriptor(@NotNull Project project, @NotNull VirtualFile file) {
    this(project, file, CodeInsightContexts.anyContext(), -1, -1, -1, false);
  }
  private OpenFileDescriptor(
    @NotNull Project project,
    @NotNull VirtualFile file,
    @NotNull CodeInsightContext context,
    int logicalLine,
    int logicalColumn,
    int offset,
    boolean persistent
  ) {
    this(project, file, context, logicalLine, logicalColumn, offset, null, persistent);
  }

  private OpenFileDescriptor(
    @NotNull Project project,
    @NotNull VirtualFile file,
    @NotNull CodeInsightContext context,
    int logicalLine,
    int logicalColumn,
    int offset,
    @Nullable IntSupplier offsetSupplier,
    boolean persistent
  ) {
    myProject = project;
    myFile = file;
    myContext = context;
    myLogicalLine = logicalLine;
    myLogicalColumn = logicalColumn;
    myOffset = offset;
    myOffsetSupplier = offsetSupplier;
    if (offset >= 0) {
      myRangeMarker = LazyRangeMarkerFactory.getInstance(project).createRangeMarker(file, offset);
    }
    else if (logicalLine >= 0 ){
      myRangeMarker = LazyRangeMarkerFactory.getInstance(project).createRangeMarker(file, logicalLine, Math.max(0, logicalColumn), persistent);
    }
    else {
      myRangeMarker = null;
    }
  }

  @Override
  public @NotNull VirtualFile getFile() {
    return myFile;
  }

  @ApiStatus.Internal
  public @NotNull CodeInsightContext getContext() {
    return myContext;
  }

  public RangeMarker getRangeMarker() {
    if (myOffsetSupplier != null) {
      int offset = myOffsetSupplier.getAsInt();
      if (offset < 0) {
        return null;
      }
      return LazyRangeMarkerFactory.getInstance(myProject).createRangeMarker(myFile, offset);
    }
    return myRangeMarker;
  }

  public int getOffset() {
    if (myOffsetSupplier != null) {
      int offset = myOffsetSupplier.getAsInt();
      return offset;
    }
    return myRangeMarker != null && myRangeMarker.isValid() ? myRangeMarker.getStartOffset() : myOffset;
  }

  public int getLine() {
    return myLogicalLine;
  }

  public int getColumn() {
    return myLogicalColumn;
  }

  /**
   * Opens the file and navigates in its editor. It waits for the editors on the EDT, so prefer {@link #requestNavigate(boolean)}.
   * <p>
   * A subclass that overrides this method also implements {@code com.intellij.platform.ide.navigation.AsyncNavigatable}.
   * Without it, {@link #requestNavigate(boolean)} calls the override on the EDT, and the override waits for the editors there.
   */
  @Override
  public void navigate(boolean requestFocus) {
    FileNavigator.getInstance().navigate(this, requestFocus);
  }

  /**
   * Submits the navigation and returns at once.
   * Use it from code that cannot suspend. The future follows the rules of {@link FileNavigator#requestNavigate}.
   * <p>
   * A subclass keeps its navigation. The {@link FileNavigator} of the platform calls {@code navigateAsync} of a subclass
   * that implements {@code com.intellij.platform.ide.navigation.AsyncNavigatable}.
   * In any other case, the request calls an override of {@link #navigate(boolean)} on the EDT.
   */
  @Experimental
  public @NotNull CompletableFuture<Void> requestNavigate(boolean requestFocus) {
    return FileNavigator.getInstance().requestDescriptorNavigation(this, requestFocus);
  }

  /**
   * @return {@code true} when this descriptor navigates through {@link FileNavigator}, as the base class does;
   * {@code false} for a subclass that overrides {@link #navigate(boolean)}
   */
  @ApiStatus.Internal
  public final boolean keepsBaseNavigation() {
    var descriptorClass = getClass();
    return descriptorClass == OpenFileDescriptor.class ||
           ReflectionUtil.getMethodDeclaringClass(descriptorClass, "navigate", boolean.class) == OpenFileDescriptor.class;
  }

  public boolean navigateInEditor(@NotNull Project project, boolean requestFocus) {
    return FileNavigator.getInstance().navigateInEditor(this, requestFocus);
  }


  public void navigateIn(@NotNull Editor e) {
    navigateInEditor(this, e);
  }

  @ApiStatus.Internal
  public static void navigateInEditor(@NotNull OpenFileDescriptor descriptor, @NotNull Editor e) {
    int offset = descriptor.getOffset();
    CaretModel caretModel = e.getCaretModel();
    boolean caretMoved = false;
    if (descriptor.getLine() >= 0) {
      LogicalPosition pos = new LogicalPosition(descriptor.getLine(), Math.max(descriptor.getColumn(), 0));
      if (offset < 0 || offset == e.logicalPositionToOffset(pos)) {
        caretModel.removeSecondaryCarets();
        caretModel.moveToLogicalPosition(pos);
        caretMoved = true;
      }
    }
    if (!caretMoved && offset >= 0) {
      caretModel.removeSecondaryCarets();
      caretModel.moveToOffset(Math.min(offset, e.getDocument().getTextLength()));
      caretMoved = true;
    }

    if (caretMoved) {
      e.getSelectionModel().removeSelection();
      FileEditorManager.getInstance(descriptor.getProject()).runWhenLoaded(e, () -> {
        descriptor.scrollToCaret(e);
        unfoldCurrentLine(e);
      });
    }

    if (CodeInsightContexts.isSharedSourceSupportEnabled(descriptor.getProject())) {
      CodeInsightContext context = descriptor.getContext();
      if (context != CodeInsightContexts.anyContext()) {
        EditorContextManager.getInstance(descriptor.getProject()).setEditorContext(e, new SingleEditorContext(context));
      }
    }
  }

  @ApiStatus.Internal
  public static void unfoldCurrentLine(@NotNull Editor editor) {
    FoldRegion[] allRegions = editor.getFoldingModel().getAllFoldRegions();
    TextRange range = getRangeToUnfoldOnNavigation(editor);
    editor.getFoldingModel().runBatchFoldingOperation(() -> {
      for (FoldRegion region : allRegions) {
        if (!region.isExpanded() && range.intersects(region)) {
          region.setExpanded(true);
        }
      }
    });
  }

  public static @NotNull TextRange getRangeToUnfoldOnNavigation(@NotNull Editor editor) {
    int offset = editor.getCaretModel().getOffset();
    int line = editor.getDocument().getLineNumber(offset);
    int start = editor.getDocument().getLineStartOffset(line);
    int end = editor.getDocument().getLineEndOffset(line);
    return new TextRange(start, end);
  }

  private void scrollToCaret(@NotNull Editor e) {
    e.getScrollingModel().scrollToCaret(myScrollType);
  }

  @Override
  public boolean canNavigate() {
    return FileNavigator.getInstance().canNavigate(this);
  }

  @Override
  public boolean canNavigateToSource() {
    return FileNavigator.getInstance().canNavigateToSource(this);
  }

  public @NotNull Project getProject() {
    return myProject;
  }

  public @NotNull OpenFileDescriptor setUseCurrentWindow(boolean search) {
    myUseCurrentWindow = search;
    return this;
  }

  @Override
  public boolean isUseCurrentWindow() {
    return myUseCurrentWindow;
  }

  public @NotNull OpenFileDescriptor setUsePreviewTab(boolean usePreviewTab) {
    myUsePreviewTab = usePreviewTab;
    return this;
  }

  @Override
  public boolean isUsePreviewTab() {
    return myUsePreviewTab;
  }

  public void setScrollType(@NotNull ScrollType scrollType) {
    myScrollType = scrollType;
  }

  public void dispose() {
    if (myRangeMarker != null) {
      myRangeMarker.dispose();
    }
  }

  @Override
  public int compareTo(@NotNull OpenFileDescriptor o) {
    int i = myProject.getName().compareTo(o.myProject.getName());
    if (i != 0) return i;
    i = myFile.getName().compareTo(o.myFile.getName());
    if (i != 0) return i;
    if (myRangeMarker != null) {
      if (o.myRangeMarker == null) return 1;
      i = myRangeMarker.getStartOffset() - o.myRangeMarker.getStartOffset();
      if (i != 0) return i;
      return myRangeMarker.getEndOffset() - o.myRangeMarker.getEndOffset();
    }
    return o.myRangeMarker == null ? 0 : -1;
  }
}

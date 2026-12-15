// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;


import com.intellij.ide.dnd.DnDManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.application.TransactionGuardImpl;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorBundle;
import com.intellij.openapi.editor.EditorDropHandler;
import com.intellij.openapi.editor.ReadOnlyFragmentModificationException;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.actions.CopyAction;
import com.intellij.openapi.editor.impl.view.VisualLinesIterator;
import com.intellij.openapi.editor.markup.GutterDraggableObject;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.ui.JBColor;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.JComponent;
import javax.swing.TransferHandler;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Transparency;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.ref.WeakReference;

final class EditorTransferHandler extends TransferHandler {

  private static final TransferHandler TRANSFER_HANDLER_STUB = new TransferHandler() {
    @Override
    protected Transferable createTransferable(JComponent c) {
      return null;
    }
  };

  private static final JComponent COMPONENT_STUB = new JComponent() {
    @Override
    public TransferHandler getTransferHandler() {
      return TRANSFER_HANDLER_STUB;
    }
  };

  private static final MouseEvent MOUSE_EVENT_STUB = new MouseEvent(
    /* source = */ new Component() {},
    /* id = */ 0,
    /* when = */ 0L,
    /* modifiers = */ 0,
    /* x = */ 0,
    /* y = */ 0,
    /* clickCount = */ 0,
    /* popupTrigger = */ false,
    /* button = */ 0
  );

  private static final int OUTLINE_STROKE_WIDTH = 2;

  private WeakReference<JComponent> exportComponent = null;
  private int exportSelectionStart = -1;
  private int exportSelectionEnd = -1;
  private boolean exportCanRemove = true;

  @Override
  public boolean importData(@NotNull TransferSupport support) {
    return WriteIntentReadAction.compute(() -> {
      if (!(support.getComponent() instanceof JComponent jComp)) {
        return false;
      }
      EditorImpl editor = getEditor(jComp);
      int pos = editor.getCaretModel().getOffset();
      JComponent exportComponentRef = exportComponent == null ? null : exportComponent.get();
      if (support.getDropAction() == MOVE &&
          jComp == exportComponentRef &&
          pos >= exportSelectionStart &&
          pos < exportSelectionEnd) {
        exportCanRemove = false;
      }
      return EditorImpl.handleDrop(editor, support.getTransferable(), support.getDropAction());
    });
  }

  @Override
  public boolean canImport(@NotNull JComponent comp, DataFlavor @NotNull [] transferFlavors) {
    EditorImpl editor = getEditor(comp);
    EditorDropHandler dropHandler = editor.getDropHandler();
    if (dropHandler != null && dropHandler.canHandleDrop(transferFlavors)) {
      return true;
    }

    // IDEA-152214 Xcode like way to disable/remove breakpoints
    //should be used a better representation class
    if (EditorRegistry.current().isDebuggerClickDisablingBreakpoints() &&
        ArrayUtil.contains(GutterDraggableObject.flavor, transferFlavors)) {
      return true;
    }

    // IDEA-169993 Breakpoint remove by drag is not available in breakpoints dialog

    if (editor.isViewer()) {
      return false;
    }

    int offset = editor.getCaretModel().getOffset();
    if (editor.getDocument().getRangeGuard(offset, offset) != null) {
      return false;
    }

    return ArrayUtil.contains(DataFlavor.stringFlavor, transferFlavors);
  }

  @Override
  public int getSourceActions(@NotNull JComponent c) {
    return COPY_OR_MOVE;
  }

  @Override
  public void exportAsDrag(JComponent comp, InputEvent e, int action) {
    // IJPL-265108 Without a drag image, macOS calls getCharacterBounds for each selected character to make a default image
    if (SystemInfo.isMac && comp instanceof EditorComponentImpl component && e instanceof MouseEvent mouseEvent) {
      setOutlineDragImage(component, mouseEvent.getPoint());
    }
    super.exportAsDrag(comp, e, action);
  }

  @Override
  protected @Nullable Transferable createTransferable(@NotNull JComponent c) {
    EditorImpl editor = getEditor(c);
    SelectionModel selectionModel = editor.getSelectionModel();
    String selectedText = selectionModel.getSelectedText();
    if (selectedText == null) {
      return null;
    }
    int selectionStart = selectionModel.getSelectionStart();
    int selectionEnd = selectionModel.getSelectionEnd();

    // IJPL-235895 Drag-and-drop with mouse of code on its own spot makes the code disappear
    exportComponent = new WeakReference<>(c);
    exportSelectionStart = selectionStart;
    exportSelectionEnd = selectionEnd;
    exportCanRemove = true;

    // IDEA-134214 drag & drop sometimes copies selection
    editor.setDraggedRange(editor.getDocument().createRangeMarker(selectionStart, selectionEnd));
    Transferable transferable = CopyAction.getSelection(editor);
    // IDEA-233073 Dragging text inside a JavaScript multi-line string replaces tabs with "\t"
    return transferable == null ? new StringSelection(selectedText) : transferable;
  }

  @Override
  protected void exportDone(@NotNull JComponent source, @Nullable Transferable data, int action) {
    boolean canRemove = exportCanRemove;

    exportComponent = null;
    exportSelectionStart = -1;
    exportSelectionEnd = -1;
    exportCanRemove = true;
    setDragImage(null);

    if (data == null) {
      return;
    }

    Component last = DnDManager.getInstance().getLastDropHandler();

    // IDEA-287376 Dragging a variable into the Watch window moves it / drag'n'drop the selected value to the Evaluate fields - it's deleted from the Editor
    if (last != null) {
      if (!(last instanceof EditorComponentImpl) && !(last instanceof EditorGutterComponentImpl)) {
        return;
      }
      if (last != source && Boolean.TRUE.equals(EditorImpl.DISABLE_REMOVE_ON_DROP.get(getEditor((JComponent)last)))) {
        return;
      }
    }

    EditorImpl editor = getEditor(source);
    if (action == MOVE && canRemove && !editor.isViewer() && editor.getDraggedRange() != null) {
      ((TransactionGuardImpl)TransactionGuard.getInstance()).performUserActivity(() -> WriteIntentReadAction.run(() -> {
        removeDraggedOutFragment(editor);
      }));
    }

    editor.clearDnDContext();

    // IDEA-316937 Project leak via TransferHandler$SwingDragGestureRecognizer.
    // This is a dirty, makeshift solution.
    // Swing limits us because javax.swing.TransferHandler.recognizer
    // is a private field, and we cannot reset its value to null to avoid the memory leak.
    // To prevent project leaks, we pass a contextless componentStub for it to replace the previous value of the recognizer field.
    if (source != COMPONENT_STUB) {
      exportAsDrag(COMPONENT_STUB, MOUSE_EVENT_STUB, MOVE);
    }
  }

  /**
   * Returns the outline of the selected text in {@code visibleArea}, in the coordinates of the editor component.
   * The cost depends on the number of visual lines in {@code visibleArea}, not on the length of the selection.
   * Call it only when the editor has a selection.
   */
  @VisibleForTesting
  static Rectangle visibleSelectionOutline(EditorImpl editor, Rectangle visibleArea) {
    SelectionModel selectionModel = editor.getSelectionModel();
    int selectionStart = selectionModel.getSelectionStart();
    int selectionEnd = selectionModel.getSelectionEnd();
    int lastVisibleY = visibleArea.y + visibleArea.height - 1;
    int firstLine = Math.max(editor.offsetToVisualLine(selectionStart), editor.yToVisualLine(visibleArea.y));
    int lastLine = Math.min(editor.offsetToVisualLine(selectionEnd - 1), editor.yToVisualLine(lastVisibleY));
    Rectangle outline = new Rectangle(0, 0, -1, -1); // a negative size makes the first add take the added bounds
    VisualLinesIterator line = new VisualLinesIterator(editor, firstLine);
    while (!line.atEnd() && line.getVisualLine() <= lastLine) {
      outline.add(selectedPartBounds(editor, line, selectionStart, selectionEnd));
      line.advance();
    }
    return outline.intersection(visibleArea);
  }

  private void setOutlineDragImage(EditorComponentImpl component, Point dragOrigin) {
    GraphicsConfiguration config = component.getGraphicsConfiguration();
    EditorImpl editor = component.getEditor();
    if (config == null || !editor.getSelectionModel().hasSelection()) {
      return;
    }
    Rectangle outline = visibleSelectionOutline(editor, component.getVisibleRect());
    BufferedImage image = createOutlineImage(config, outline);
    setDragImage(image);
    setDragImageOffset(new Point(outline.x - dragOrigin.x, outline.y - dragOrigin.y));
  }

  private static void removeDraggedOutFragment(@NotNull EditorImpl editor) {
    if (!FileDocumentManager.getInstance().requestWriting(editor.getDocument(), editor.getProject())) {
      return;
    }
    CommandProcessor.getInstance().executeCommand(
      editor.getProject(),
      () -> ApplicationManager.getApplication().runWriteAction(() -> {
        Document doc = editor.getDocument();
        doc.startGuardedBlockChecking();
        try {
          doc.deleteString(editor.getDraggedRange().getStartOffset(), editor.getDraggedRange().getEndOffset());
        }
        catch (ReadOnlyFragmentModificationException e) {
          EditorActionManager.getInstance().getReadonlyFragmentModificationHandler(doc).handle(e);
        }
        finally {
          doc.stopGuardedBlockChecking();
        }
      }),
      EditorBundle.message("move.selection.command.name"),
      EditorImpl.DND_COMMAND_GROUP,
      UndoConfirmationPolicy.DEFAULT,
      editor.getDocument()
    );
  }

  private static @NotNull EditorImpl getEditor(@NotNull JComponent comp) {
    // IDEA-324204 Drag&Drop selected text onto gutter cause ClassCastException and duplicated text
    if (comp instanceof EditorComponentImpl editorComponent) {
      return editorComponent.getEditor();
    }
    return ((EditorGutterComponentImpl)comp).getEditor();
  }

  private static Rectangle selectedPartBounds(
    EditorImpl editor,
    VisualLinesIterator line,
    int selectionStart,
    int selectionEnd
  ) {
    int start = Math.max(selectionStart, line.getVisualLineStartOffset());
    int end = Math.min(selectionEnd, line.getVisualLineEndOffset());
    int startX = editor.offsetToXY(start, false, false).x;
    int endX = editor.offsetToXY(end, false, true).x;
    int[] yRange = editor.visualLineToYRange(line.getVisualLine());
    return new Rectangle(
      Math.min(startX, endX),
      yRange[0],
      Math.abs(endX - startX),
      yRange[1] - yRange[0]
    );
  }

  private static BufferedImage createOutlineImage(GraphicsConfiguration config, Rectangle outline) {
    int width = Math.max(1, outline.width);
    int height = Math.max(1, outline.height);
    int inset = OUTLINE_STROKE_WIDTH / 2;
    BufferedImage image = config.createCompatibleImage(width, height, Transparency.TRANSLUCENT);
    Graphics2D g = image.createGraphics();
    try {
      g.setPaint(JBColor.GRAY);
      g.setStroke(new BasicStroke(OUTLINE_STROKE_WIDTH));
      g.drawRect(inset, inset, width - OUTLINE_STROKE_WIDTH - 1, height - OUTLINE_STROKE_WIDTH - 1);
    } finally {
      g.dispose();
    }
    return image;
  }
}
